package com.example.ai

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import com.example.data.local.LibreSaveDatabase
import com.example.data.model.LocalModelEntity
import com.example.data.model.LocalRuntimeType
import com.example.data.model.ModelDownloadStatus
import com.example.data.repository.LedgerRepository
import com.example.notifications.DownloadForegroundService
import com.example.notifications.LibreSaveNotificationCenter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.nehuatl.llamacpp.LlamaAndroid
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

sealed interface LocalEngineState {
    data object Standby : LocalEngineState
    data class Loading(val modelName: String) : LocalEngineState
    data class Loaded(val modelId: String, val modelName: String) : LocalEngineState
    data class Generating(val modelName: String) : LocalEngineState
}

/**
 * Real-time in-memory download progress state so download cards transition instantly
 * (Connecting -> Resolving -> Downloading MB/MB -> Verifying) with zero flicker or delay.
 */
data class ModelDownloadLiveState(
    val modelId: String,
    val stage: String,
    val progressPercent: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val bytesPerSec: Double = 0.0,
    val indeterminate: Boolean = true
)

/**
 * Embedded native Android GGUF inference engine powered by llamacpp-kotlin (ARM64 dotprod/i8mm).
 */
class LocalModelManager(
    private val context: Context,
    private val repository: LedgerRepository,
    private val notificationCenter: LibreSaveNotificationCenter? = null
) {
    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engineMutex = Mutex()
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val llama: LlamaAndroid by lazy { LlamaAndroid(context.contentResolver) }

    @Volatile
    private var activeContextId: Int? = null
    @Volatile
    private var loadedModelId: String? = null
    @Volatile
    private var loadedModelPath: String? = null
    @Volatile
    private var loadedThreads: Int = 4
    @Volatile
    private var activeTokenSink: ((String) -> Unit)? = null

    private var idleUnloadJob: Job? = null

    private val _engineState = MutableStateFlow<LocalEngineState>(LocalEngineState.Standby)
    val engineState: StateFlow<LocalEngineState> = _engineState.asStateFlow()

    private val _activeDownloads = MutableStateFlow<Map<String, ModelDownloadLiveState>>(emptyMap())
    val activeDownloads: StateFlow<Map<String, ModelDownloadLiveState>> = _activeDownloads.asStateFlow()

    fun is64BitDevice(): Boolean = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()

    private fun primaryAbi(): String =
        Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "unknown" }

    private fun availableRamMb(): Long {
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            mi.availMem / (1024L * 1024L)
        }.getOrDefault(2048L)
    }

    private fun modelsDir(): File = File(context.filesDir, "gguf_models").apply { mkdirs() }

    private fun setLiveDownload(modelId: String, state: ModelDownloadLiveState) {
        _activeDownloads.update { it + (modelId to state) }
    }

    private fun clearLiveDownload(modelId: String) {
        _activeDownloads.update { it - modelId }
    }

    /**
     * Resolves the best 4-bit Q4_K_M .gguf artifact from HuggingFace automatically and downloads it
     * via the persistent foreground download service.
     */
    suspend fun downloadPresetModel(model: LocalModelEntity): Result<File> {
        if (!is64BitDevice()) {
            return Result.failure(
                IllegalStateException(
                    "On-device GGUF inference requires a 64-bit Android device (arm64-v8a / x86_64). Detected ABI: ${primaryAbi()}. Use Cloud AI instead."
                )
            )
        }
        if (_activeDownloads.value.containsKey(model.id)) {
            return Result.failure(IllegalStateException("${model.displayName} is already downloading."))
        }
        cancelledIds.remove(model.id)
        setLiveDownload(
            model.id,
            ModelDownloadLiveState(
                modelId = model.id,
                stage = "Connecting to HuggingFace...",
                progressPercent = 0,
                indeterminate = true
            )
        )
        DownloadForegroundService.updateProgress(
            context = context,
            taskId = model.id,
            title = "Downloading ${model.displayName}",
            detail = "Resolving 4-bit GGUF on HuggingFace...",
            progressPercent = 0,
            indeterminate = true
        )

        return withContext(Dispatchers.IO) {
            runCatching {
                repository.updateLocalModelDownload(
                    id = model.id,
                    status = ModelDownloadStatus.DOWNLOADING,
                    progress = 0,
                    filePath = "",
                    sizeBytes = 0L
                )

                val resolved = resolveHuggingFaceGguf(model)
                if (model.id in cancelledIds) throw CancellationException("Download cancelled")

                val safeFileName = resolved.fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val targetFile = File(modelsDir(), safeFileName)
                val tmpFile = File(modelsDir(), "$safeFileName.part")

                repository.updateLocalModelDownloadUrl(model.id, resolved.downloadUrl)

                setLiveDownload(
                    model.id,
                    ModelDownloadLiveState(
                        modelId = model.id,
                        stage = "Starting ${resolved.fileName}...",
                        progressPercent = 0,
                        downloadedBytes = 0L,
                        totalBytes = resolved.expectedBytes,
                        indeterminate = resolved.expectedBytes <= 0L
                    )
                )

                try {
                    val req = Request.Builder()
                        .url(resolved.downloadUrl)
                        .header("User-Agent", "LibreSave-Android/1.0")
                        .get()
                        .build()
                    val call = httpClient.newCall(req)
                    activeCalls[model.id] = call

                    call.execute().use { resp ->
                        if (!resp.isSuccessful) error("Download failed (HTTP ${resp.code})")
                        val body = resp.body ?: error("Empty download response")
                        val totalBytes = body.contentLength().takeIf { it > 0L } ?: resolved.expectedBytes
                        var downloaded = 0L
                        var lastUiUpdateMs = 0L
                        var lastNotifUpdateMs = 0L
                        var lastSpeedBytes = 0L
                        var lastSpeedMs = System.currentTimeMillis()
                        var currentSpeedBps = 0.0
                        var lastDbPct = 0

                        setLiveDownload(
                            model.id,
                            ModelDownloadLiveState(
                                modelId = model.id,
                                stage = "Downloading...",
                                progressPercent = 0,
                                downloadedBytes = 0L,
                                totalBytes = totalBytes,
                                indeterminate = totalBytes <= 0L
                            )
                        )

                        body.byteStream().use { input ->
                            FileOutputStream(tmpFile).use { output ->
                                val buf = ByteArray(128 * 1024)
                                while (true) {
                                    if (model.id in cancelledIds) throw CancellationException("Download cancelled")
                                    val read = input.read(buf)
                                    if (read == -1) break
                                    output.write(buf, 0, read)
                                    downloaded += read

                                    val nowMs = System.currentTimeMillis()
                                    val pct = if (totalBytes > 0L) {
                                        ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                                    } else {
                                        0
                                    }
                                    val speedElapsed = nowMs - lastSpeedMs
                                    if (speedElapsed >= 600L) {
                                        currentSpeedBps = ((downloaded - lastSpeedBytes) * 1000.0) / speedElapsed.coerceAtLeast(1L)
                                        lastSpeedBytes = downloaded
                                        lastSpeedMs = nowMs
                                    }

                                    if (nowMs - lastUiUpdateMs >= 200L) {
                                        lastUiUpdateMs = nowMs
                                        setLiveDownload(
                                            model.id,
                                            ModelDownloadLiveState(
                                                modelId = model.id,
                                                stage = "Downloading...",
                                                progressPercent = pct,
                                                downloadedBytes = downloaded,
                                                totalBytes = totalBytes,
                                                bytesPerSec = currentSpeedBps,
                                                indeterminate = totalBytes <= 0L
                                            )
                                        )
                                    }
                                    if (nowMs - lastNotifUpdateMs >= 500L) {
                                        lastNotifUpdateMs = nowMs
                                        DownloadForegroundService.updateProgress(
                                            context = context,
                                            taskId = model.id,
                                            title = "Downloading ${model.displayName}",
                                            detail = DownloadForegroundService.formatProgressDetail(
                                                downloadedBytes = downloaded,
                                                totalBytes = totalBytes,
                                                bytesPerSec = currentSpeedBps,
                                                fallbackStage = "Downloading..."
                                            ),
                                            progressPercent = pct,
                                            indeterminate = totalBytes <= 0L
                                        )
                                    }
                                    if (totalBytes > 0L && pct - lastDbPct >= 5) {
                                        lastDbPct = pct
                                        repository.updateLocalModelDownload(
                                            id = model.id,
                                            status = ModelDownloadStatus.DOWNLOADING,
                                            progress = pct,
                                            filePath = "",
                                            sizeBytes = downloaded
                                        )
                                    }
                                }
                            }
                        }

                        setLiveDownload(
                            model.id,
                            ModelDownloadLiveState(
                                modelId = model.id,
                                stage = "Verifying GGUF architecture...",
                                progressPercent = 99,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes.coerceAtLeast(downloaded),
                                indeterminate = true
                            )
                        )
                        DownloadForegroundService.updateProgress(
                            context = context,
                            taskId = model.id,
                            title = "Verifying ${model.displayName}",
                            detail = "Checking GGUF header & architecture...",
                            progressPercent = 99,
                            indeterminate = true
                        )

                        val meta = GgufHeaderInspector.inspectFile(tmpFile).getOrElse { err ->
                            error("Downloaded file is not a valid GGUF model: ${err.localizedMessage}")
                        }
                        require(meta.isSupportedByEmbeddedRuntime) {
                            "Downloaded model uses unsupported GGUF architecture '${meta.architecture ?: "unknown"}' for this embedded runtime."
                        }

                        if (targetFile.exists()) targetFile.delete()
                        if (!tmpFile.renameTo(targetFile)) {
                            tmpFile.copyTo(targetFile, overwrite = true)
                            tmpFile.delete()
                        }

                        repository.updateLocalModelDownload(
                            id = model.id,
                            status = ModelDownloadStatus.READY,
                            progress = 100,
                            filePath = targetFile.absolutePath,
                            sizeBytes = targetFile.length()
                        )
                        notificationCenter?.postDownloadResult(
                            title = "${model.displayName} ready",
                            message = "Verified ${meta.architecture ?: "GGUF"} on-device model ready for offline chat."
                        )
                        targetFile
                    }
                } catch (e: Exception) {
                    tmpFile.delete()
                    val cancelled = e is CancellationException || model.id in cancelledIds || callWasCancelled(model.id)
                    repository.updateLocalModelDownload(
                        id = model.id,
                        status = if (cancelled) ModelDownloadStatus.NOT_DOWNLOADED else ModelDownloadStatus.ERROR,
                        progress = 0,
                        filePath = "",
                        sizeBytes = 0L
                    )
                    if (cancelled) throw CancellationException("Download cancelled")
                    notificationCenter?.postDownloadResult(
                        title = "${model.displayName} download failed",
                        message = e.localizedMessage ?: "Check your connection and retry.",
                        isError = true
                    )
                    throw e
                }
            }.also {
                activeCalls.remove(model.id)
                cancelledIds.remove(model.id)
                clearLiveDownload(model.id)
                DownloadForegroundService.finishTask(context, model.id)
            }
        }
    }

    private fun callWasCancelled(modelId: String): Boolean = activeCalls[modelId]?.isCanceled() == true

    fun cancelDownload(modelId: String) {
        cancelledIds.add(modelId)
        activeCalls.remove(modelId)?.cancel()
        clearLiveDownload(modelId)
        DownloadForegroundService.finishTask(context, modelId)
        lifecycleScope.launch {
            repository.updateLocalModelDownload(
                id = modelId,
                status = ModelDownloadStatus.NOT_DOWNLOADED,
                progress = 0,
                filePath = "",
                sizeBytes = 0L
            )
        }
    }

    /**
     * Imports any user-supplied .gguf file from phone storage via SAF, validating its GGUF header
     * and checking architecture compatibility against the embedded llama.cpp runtime.
     */
    suspend fun importGgufFile(uri: Uri): Result<LocalModelEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val displayFileName = queryDisplayName(uri) ?: "imported_${System.currentTimeMillis()}.gguf"
            val cleanBase = displayFileName.removeSuffix(".gguf").removeSuffix(".GGUF")
                .replace(Regex("[_-]+"), " ")
                .trim()
                .ifBlank { "Imported Model" }
            val safeFileName = (if (displayFileName.lowercase(Locale.US).endsWith(".gguf")) displayFileName else "$displayFileName.gguf")
                .replace(Regex("[^A-Za-z0-9._-]"), "_")

            val modelId = "imported_${System.currentTimeMillis()}"
            val targetFile = File(modelsDir(), safeFileName)
            val tmpFile = File(modelsDir(), "$safeFileName.part")

            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    input.copyTo(output, bufferSize = 128 * 1024)
                }
            } ?: error("Cannot read selected file.")

            val meta = GgufHeaderInspector.inspectFile(tmpFile).getOrElse { err ->
                tmpFile.delete()
                error("Selected file is not a valid GGUF model: ${err.localizedMessage}")
            }
            if (!meta.isSupportedByEmbeddedRuntime) {
                tmpFile.delete()
                error(
                    "Model architecture '${meta.architecture ?: "unknown"}' is not supported by the embedded llama.cpp engine. Supported families include qwen3, qwen2, lfm2, llama, gemma3, phi3, mistral, smollm3."
                )
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }

            val sizeMb = (targetFile.length() / (1024L * 1024L)).coerceAtLeast(1L)
            val archLabel = meta.architecture ?: "gguf"
            val entity = LocalModelEntity(
                id = modelId,
                displayName = cleanBase.take(36),
                variantTag = "Imported ($archLabel)",
                quantization = "$sizeMb MB",
                runtimeType = LocalRuntimeType.NATIVE_GGUF,
                modelIdentifier = safeFileName,
                localFilePath = targetFile.absolutePath,
                status = ModelDownloadStatus.READY,
                progressPercent = 100,
                fileSizeBytes = targetFile.length(),
                notes = "Imported GGUF · arch=$archLabel"
            )
            repository.upsertLocalModel(entity)
            entity
        }
    }

    suspend fun deleteDownloadedFile(model: LocalModelEntity) = withContext(Dispatchers.IO) {
        if (loadedModelId == model.id || loadedModelPath == model.localFilePath) {
            unloadNow()
        }
        if (model.localFilePath.isNotBlank()) {
            runCatching { File(model.localFilePath).delete() }
        }
        val isBuiltInPreset =
            model.id == LibreSaveDatabase.MODEL_QWEN3_ID || model.id == LibreSaveDatabase.MODEL_LFM25_ID
        if (isBuiltInPreset) {
            repository.updateLocalModelDownload(
                id = model.id,
                status = ModelDownloadStatus.NOT_DOWNLOADED,
                progress = 0,
                filePath = "",
                sizeBytes = 0L
            )
        } else {
            repository.deleteLocalModel(model.id)
        }
    }

    suspend fun generateStreaming(
        model: LocalModelEntity,
        systemPrompt: String,
        history: List<AiChatTurn>,
        userPrompt: String,
        cpuThreads: Int,
        idleUnloadSeconds: Int,
        maxTokens: Int,
        temperature: Float,
        onToken: (String) -> Unit
    ): Pair<String, Double> = withContext(Dispatchers.IO) {
        if (!is64BitDevice()) {
            error("On-device GGUF models require a 64-bit Android device (detected ${primaryAbi()}). Switch to a Cloud AI provider.")
        }
        val file = File(model.localFilePath)
        require(model.localFilePath.isNotBlank() && file.exists() && file.length() > 0L) {
            "${model.displayName} is not downloaded yet. Download it in Settings -> On-Device Models."
        }

        idleUnloadJob?.cancel()

        engineMutex.withLock {
            val ctxId = ensureModelLoadedLocked(model, file, cpuThreads.coerceIn(2, 8))
            _engineState.value = LocalEngineState.Generating(model.displayName)

            val messages = buildList<Map<String, Any>> {
                if (systemPrompt.isNotBlank()) {
                    add(mapOf("role" to "system", "content" to systemPrompt))
                }
                history.takeLast(6).forEach { turn ->
                    add(mapOf("role" to if (turn.role == "user") "user" else "assistant", "content" to turn.content))
                }
                add(mapOf("role" to "user", "content" to userPrompt))
            }

            val formattedPrompt = runCatching {
                llama.getFormattedChat(ctxId, messages, "").firstOrNull().orEmpty()
            }.getOrDefault("").ifBlank {
                buildChatMlFallback(systemPrompt, history, userPrompt)
            }

            val startNanos = System.nanoTime()
            val accumulated = StringBuilder()
            var tokenCount = 0

            activeTokenSink = { token ->
                if (token.isNotEmpty()) {
                    accumulated.append(token)
                    tokenCount++
                    onToken(token)
                }
            }

            try {
                val completionParams = mapOf<String, Any>(
                    "prompt" to formattedPrompt,
                    "n_predict" to maxTokens.coerceIn(256, 2048),
                    "temperature" to temperature.coerceIn(0.05f, 1.2f).toDouble(),
                    "top_k" to 40,
                    "top_p" to 0.9,
                    "min_p" to 0.05,
                    "penalty_repeat" to 1.08,
                    "emit_partial_completion" to true,
                    "stop" to listOf("<|im_end|>", "<|eot_id|>", "</s>", "<|end|>", "<|endoftext|>")
                )

                val result = llama.launchCompletion(ctxId, completionParams)
                val finalText = accumulated.toString().ifBlank {
                    (result?.get("text") as? String).orEmpty()
                }.trim()

                val elapsedSec = ((System.nanoTime() - startNanos) / 1_000_000_000.0).coerceAtLeast(0.05)
                val approxTokens = tokenCount.toDouble().coerceAtLeast(finalText.length / 4.0)
                val tps = approxTokens / elapsedSec

                _engineState.value = LocalEngineState.Loaded(model.id, model.displayName)
                scheduleIdleUnload(idleUnloadSeconds)
                finalText to tps
            } catch (e: CancellationException) {
                runCatching { llama.stopCompletion(ctxId) }
                _engineState.value = LocalEngineState.Loaded(model.id, model.displayName)
                scheduleIdleUnload(idleUnloadSeconds)
                throw e
            } catch (e: Exception) {
                Log.e("LocalModelManager", "Native GGUF completion failed", e)
                releaseLocked()
                throw e
            } finally {
                activeTokenSink = null
            }
        }
    }

    private data class InitAttemptConfig(
        val label: String,
        val useMmap: Boolean,
        val nCtx: Int,
        val nBatch: Int,
        val nThreads: Int
    )

    private fun ensureModelLoadedLocked(model: LocalModelEntity, file: File, threads: Int): Int {
        val currentCtx = activeContextId
        if (currentCtx != null && loadedModelPath == file.absolutePath && loadedThreads == threads) {
            return currentCtx
        }
        releaseLocked()

        // 1. Validate GGUF header & architecture BEFORE touching native code
        val meta = GgufHeaderInspector.inspectFile(file).getOrElse { err ->
            error("${model.displayName} file is corrupted or not a valid GGUF (${err.localizedMessage}). Delete and re-download it.")
        }
        val arch = meta.architecture ?: "unknown"
        if (!meta.isSupportedByEmbeddedRuntime) {
            error(
                "${model.displayName} uses architecture '$arch', which is not supported by the embedded llama.cpp engine. Download Qwen3-1.7B or LFM2.5-1.2B in Settings -> On-Device Models."
            )
        }

        _engineState.value = LocalEngineState.Loading(model.displayName)

        // 2. Compute safe RAM-aware context & batch sizes
        val availMb = availableRamMb()
        val (safeCtx, safeBatch) = when {
            availMb < 1536L -> 1024 to 128
            availMb < 3072L -> 2048 to 256
            else -> 4096 to 512
        }
        val modelCtxCap = meta.contextLength?.coerceAtLeast(512) ?: 4096
        val targetCtx = safeCtx.coerceAtMost(modelCtxCap)

        // 3. Progressive 3-attempt fallback ladder for OEM mmap / low-RAM quirks
        val attempts = listOf(
            InitAttemptConfig("mmap+adaptive", useMmap = true, nCtx = targetCtx, nBatch = safeBatch, nThreads = threads),
            InitAttemptConfig("nommap+2k", useMmap = false, nCtx = targetCtx.coerceAtMost(2048), nBatch = 128, nThreads = threads),
            InitAttemptConfig("safe-1k", useMmap = false, nCtx = targetCtx.coerceAtMost(1024), nBatch = 64, nThreads = 2)
        )

        val uriString = Uri.fromFile(file).toString()
        var lastError: String? = null

        for (attempt in attempts) {
            var pfd: ParcelFileDescriptor? = null
            var detached = false
            try {
                pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val fd = pfd.detachFd()
                detached = true
                pfd = null

                val initParams = mapOf<String, Any>(
                    "model" to uriString,
                    "model_fd" to fd,
                    "use_mmap" to attempt.useMmap,
                    "use_mlock" to false,
                    "n_ctx" to attempt.nCtx,
                    "n_batch" to attempt.nBatch,
                    "n_threads" to attempt.nThreads,
                    "n_gpu_layers" to 0,
                    "embedding" to false,
                    "vocab_only" to false
                )

                val res = llama.startEngine(initParams) { token ->
                    activeTokenSink?.invoke(token)
                }
                val ctxId = (res?.get("contextId") as? Number)?.toInt()
                if (ctxId != null && ctxId >= 0) {
                    activeContextId = ctxId
                    loadedModelId = model.id
                    loadedModelPath = file.absolutePath
                    loadedThreads = threads
                    _engineState.value = LocalEngineState.Loaded(model.id, model.displayName)
                    Log.i(
                        "LocalModelManager",
                        "Loaded native GGUF ${model.displayName} (arch=$arch, attempt=${attempt.label}, ctx=$ctxId, n_ctx=${attempt.nCtx}, availRam=${availMb}MB)"
                    )
                    return ctxId
                }
                lastError = "${attempt.label}: engine returned null context"
            } catch (e: Throwable) {
                lastError = "${attempt.label}: ${e.localizedMessage ?: e.javaClass.simpleName}"
                Log.w("LocalModelManager", "GGUF init attempt '${attempt.label}' failed for ${model.displayName}", e)
            } finally {
                if (!detached) {
                    runCatching { pfd?.close() }
                }
            }
        }

        _engineState.value = LocalEngineState.Standby
        error(
            "Could not initialize ${model.displayName} (arch=$arch, ABI=${primaryAbi()}, free RAM=${availMb}MB). " +
                "Last error: ${lastError ?: "native init returned null"}. Try closing background apps or using the smaller LFM2.5-1.2B preset."
        )
    }

    private fun scheduleIdleUnload(seconds: Int) {
        idleUnloadJob?.cancel()
        idleUnloadJob = lifecycleScope.launch {
            delay(seconds.coerceIn(30, 300) * 1000L)
            unloadNow()
        }
    }

    fun unloadNow() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        lifecycleScope.launch {
            engineMutex.withLock {
                releaseLocked()
            }
        }
    }

    fun closeEngine() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        releaseLocked()
    }

    private fun releaseLocked() {
        val ctxId = activeContextId
        if (ctxId != null) {
            runCatching { llama.releaseContext(ctxId) }
            Log.i("LocalModelManager", "Released native GGUF context (ctx=$ctxId) to save battery/RAM")
        }
        activeContextId = null
        loadedModelId = null
        loadedModelPath = null
        activeTokenSink = null
        _engineState.value = LocalEngineState.Standby
    }

    private data class ResolvedGguf(
        val fileName: String,
        val downloadUrl: String,
        val expectedBytes: Long
    )

    private fun resolveHuggingFaceGguf(model: LocalModelEntity): ResolvedGguf {
        val candidateRepos = when (model.id) {
            LibreSaveDatabase.MODEL_QWEN3_ID -> listOf(
                "mradermacher/Huihui-Qwen3-1.7B-abliterated-v2-GGUF",
                "mradermacher/Qwen3-1.7B-uncensored-GGUF",
                "ElementMerc/qwen3-1.7b-uncensored-GGUF",
                "swittk/Qwen3-1.7B-abliterated-Q4_K_M-GGUF"
            )
            LibreSaveDatabase.MODEL_LFM25_ID -> listOf(
                "zaakirio/LFM2.5-1.2B-Instruct-Uncensored-GGUF",
                "mradermacher/Huihui-LFM2.5-1.2B-Instruct-abliterated-GGUF",
                "mlabonne/Qwen3-0.6B-abliterated-GGUF"
            )
            else -> listOf(model.modelIdentifier)
        }.filter { it.contains("/") }

        var lastError: String? = null
        for (repo in candidateRepos) {
            if (model.id in cancelledIds) throw CancellationException("Download cancelled")
            try {
                setLiveDownload(
                    model.id,
                    ModelDownloadLiveState(
                        modelId = model.id,
                        stage = "Resolving 4-bit GGUF...",
                        indeterminate = true
                    )
                )
                val treeUrl = "https://huggingface.co/api/models/$repo/tree/main"
                val req = Request.Builder()
                    .url(treeUrl)
                    .header("User-Agent", "LibreSave-Android/1.0")
                    .get()
                    .build()
                val call = httpClient.newCall(req)
                activeCalls[model.id] = call
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        lastError = "Repo $repo HTTP ${resp.code}"
                        return@use
                    }
                    val body = resp.body?.string().orEmpty()
                    val arr = JSONArray(body)
                    val ggufEntries = mutableListOf<Pair<String, Long>>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val path = o.optString("path", "")
                        if (path.lowercase(Locale.US).endsWith(".gguf") && !path.contains("mmproj", ignoreCase = true)) {
                            val size = o.optLong("size", o.optJSONObject("lfs")?.optLong("size", 0L) ?: 0L)
                            ggufEntries.add(path to size)
                        }
                    }
                    if (ggufEntries.isEmpty()) {
                        lastError = "No GGUF files in $repo"
                        return@use
                    }
                    val picked = ggufEntries.firstOrNull { it.first.contains("Q4_K_M", ignoreCase = true) }
                        ?: ggufEntries.firstOrNull { it.first.contains("IQ4_XS", ignoreCase = true) }
                        ?: ggufEntries.firstOrNull { it.first.contains("Q4_0", ignoreCase = true) }
                        ?: ggufEntries.firstOrNull { it.first.contains("Q4", ignoreCase = true) }
                        ?: ggufEntries.minBy { it.second }

                    val encodedPath = picked.first.split("/").joinToString("/") { Uri.encode(it) }
                    return ResolvedGguf(
                        fileName = picked.first.substringAfterLast("/"),
                        downloadUrl = "https://huggingface.co/$repo/resolve/main/$encodedPath",
                        expectedBytes = picked.second
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException || model.id in cancelledIds) throw CancellationException("Download cancelled")
                lastError = e.localizedMessage
            }
        }
        error("Could not find a 4-bit GGUF file automatically (${lastError ?: "network error"}). You can also tap Import .gguf File.")
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun buildChatMlFallback(
        systemPrompt: String,
        history: List<AiChatTurn>,
        userPrompt: String
    ): String {
        val sb = StringBuilder()
        if (systemPrompt.isNotBlank()) {
            sb.append("<|im_start|>system\n").append(systemPrompt).append("<|im_end|>\n")
        }
        history.takeLast(4).forEach { turn ->
            val role = if (turn.role == "user") "user" else "assistant"
            sb.append("<|im_start|>").append(role).append("\n").append(turn.content).append("<|im_end|>\n")
        }
        sb.append("<|im_start|>user\n").append(userPrompt).append("<|im_end|>\n")
        sb.append("<|im_start|>assistant\n")
        return sb.toString()
    }
}

