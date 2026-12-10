package com.example.ai

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import com.example.data.local.LibreSaveDatabase
import com.example.data.model.LocalModelEntity
import com.example.data.model.LocalRuntimeType
import com.example.data.model.ModelDownloadStatus
import com.example.data.repository.LedgerRepository
import com.example.notifications.DownloadForegroundService
import com.example.notifications.LibreSaveNotificationCenter
import com.llamatik.core.platform.GenStream
import com.llamatik.core.platform.LlamaBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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
 * Streaming-safe token sanitizer that strips `<think>...</think>` / `<ifm|think>...</ifm|think>` blocks
 * and halts cleanly on model stop markers (`<|im_end|>`, `<|ifm|im_end|>`, `<|endoftext|>`, etc.)
 * without leaking partial tags into the UI or JSON classifier.
 */
internal class StreamingTokenFilter(
    private val onEmit: (String) -> Unit,
    private val onStopDetected: () -> Unit
) {
    private val buffer = StringBuilder()
    private var insideThinkTag: String? = null // "</think>" or "</ifm|think>"
    private var stopped = false

    fun onDelta(delta: String) {
        if (stopped || delta.isEmpty()) return
        buffer.append(delta)
        drain(flushAll = false)
    }

    fun finish() {
        if (stopped) return
        drain(flushAll = true)
    }

    private fun drain(flushAll: Boolean) {
        while (!stopped && buffer.isNotEmpty()) {
            val activeCloseTag = insideThinkTag
            if (activeCloseTag != null) {
                val closeIdx = buffer.indexOf(activeCloseTag)
                if (closeIdx >= 0) {
                    buffer.delete(0, closeIdx + activeCloseTag.length)
                    // Trim leading newlines immediately after </think>
                    while (buffer.isNotEmpty() && (buffer[0] == '\n' || buffer[0] == '\r')) {
                        buffer.deleteCharAt(0)
                    }
                    insideThinkTag = null
                    continue
                }
                if (flushAll) {
                    buffer.clear()
                    insideThinkTag = null
                } else {
                    // Keep only enough tail chars to match a split closing tag
                    val keep = activeCloseTag.length
                    if (buffer.length > keep) {
                        buffer.delete(0, buffer.length - keep)
                    }
                }
                return
            }

            // 1. Check stop tokens first
            var earliestStop = -1
            for (stop in STOP_MARKERS) {
                val idx = buffer.indexOf(stop)
                if (idx >= 0 && (earliestStop < 0 || idx < earliestStop)) {
                    earliestStop = idx
                }
            }
            if (earliestStop >= 0) {
                if (earliestStop > 0) {
                    emitClean(buffer.substring(0, earliestStop))
                }
                buffer.clear()
                stopped = true
                onStopDetected()
                return
            }

            // 2. Check opening think tags
            var earliestThinkIdx = -1
            var earliestCloseTag: String? = null
            var earliestOpenLen = 0
            for ((openTag, closeTag) in THINK_PAIRS) {
                val idx = buffer.indexOf(openTag)
                if (idx >= 0 && (earliestThinkIdx < 0 || idx < earliestThinkIdx)) {
                    earliestThinkIdx = idx
                    earliestCloseTag = closeTag
                    earliestOpenLen = openTag.length
                }
            }
            if (earliestThinkIdx >= 0 && earliestCloseTag != null) {
                if (earliestThinkIdx > 0) {
                    emitClean(buffer.substring(0, earliestThinkIdx))
                }
                buffer.delete(0, earliestThinkIdx + earliestOpenLen)
                insideThinkTag = earliestCloseTag
                continue
            }

            // 3. Emit safe prefix (hold back potential partial tag prefix starting with '<' unless flushing)
            if (flushAll) {
                emitClean(buffer.toString())
                buffer.clear()
                return
            }
            val lastLt = buffer.lastIndexOf('<')
            if (lastLt >= 0 && buffer.length - lastLt < MAX_TAG_LOOKAHEAD) {
                if (lastLt > 0) {
                    emitClean(buffer.substring(0, lastLt))
                    buffer.delete(0, lastLt)
                }
                return
            }
            emitClean(buffer.toString())
            buffer.clear()
        }
    }

    private fun emitClean(chunk: String) {
        if (chunk.isNotEmpty()) {
            onEmit(chunk)
        }
    }

    companion object {
        private const val MAX_TAG_LOOKAHEAD = 18
        private val THINK_PAIRS = listOf(
            "<think>" to "</think>",
            "<ifm|think>" to "</ifm|think>"
        )
        private val STOP_MARKERS = listOf(
            "<|im_end|>",
            "<|ifm|im_end|>",
            "<|endoftext|>",
            "<|eot_id|>",
            "</s>",
            "<|end|>"
        )
    }
}

/**
 * Embedded native Android GGUF inference engine powered by Llamatik 2.6.0 (upstream Dec 2026 llama.cpp)
 * with native `lfm3` (LFM3-1.7B) & `k2-horizon` (K2 Horizon 0.9B) support, dynamic ARMv8.2/v8.6/v9.2
 * SIMD CPU backend dispatch, Flash Attention, adaptive RAM context scaling, and automatic idle unload.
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

    @Volatile
    private var modelLoaded: Boolean = false
    @Volatile
    private var loadedModelId: String? = null
    @Volatile
    private var loadedModelPath: String? = null
    @Volatile
    private var loadedModelArch: String? = null
    @Volatile
    private var loadedThreads: Int = 4
    @Volatile
    private var loadedRequestedThreads: Int = 4
    @Volatile
    private var loadedContextLength: Int = 2048
    @Volatile
    private var loadedUseMmap: Boolean = true
    @Volatile
    private var loadedFlashAttn: Boolean = true
    @Volatile
    private var loadedBatchSize: Int = 256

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
                    "Model architecture '${meta.architecture ?: "unknown"}' is not supported by the embedded llama.cpp engine."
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
            model.id == LibreSaveDatabase.MODEL_LFM3_ID || model.id == LibreSaveDatabase.MODEL_K2_ID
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
            val safeThreads = cpuThreads.coerceIn(2, 8)
            ensureModelLoadedLocked(model, file, safeThreads)
            _engineState.value = LocalEngineState.Generating(model.displayName)

            val clampedTemp = temperature.coerceIn(0.05f, 1.2f)
            val clampedMaxTokens = maxTokens.coerceIn(256, 2048)

            // Apply runtime sampling parameters while preserving loaded context/mmap/flashAttention settings
            LlamaBridge.updateGenerateParams(
                temperature = clampedTemp,
                maxTokens = clampedMaxTokens,
                topP = 0.9f,
                topK = 40,
                repeatPenalty = 1.08f,
                contextLength = loadedContextLength,
                numThreads = loadedThreads,
                useMmap = loadedUseMmap,
                flashAttention = loadedFlashAttn,
                batchSize = loadedBatchSize,
                gpuLayers = 0
            )
            // Fresh KV cache for every turn so Agent chat and Import classification never bleed into each other
            runCatching { LlamaBridge.sessionReset() }

            val messages = buildList<Pair<String, String>> {
                if (systemPrompt.isNotBlank()) {
                    add("system" to systemPrompt)
                }
                history.takeLast(6).forEach { turn ->
                    add((if (turn.role == "user") "user" else "assistant") to turn.content)
                }
                add("user" to userPrompt)
            }

            val formattedPrompt = buildFastNativePrompt(
                arch = loadedModelArch,
                messages = messages,
                applyNativeTemplate = { msgs ->
                    runCatching { LlamaBridge.applyChatTemplate(msgs, addAssistantPrefix = true) }.getOrNull()
                }
            )

            val startNanos = System.nanoTime()
            val accumulated = StringBuilder()
            var tokenCount = 0

            try {
                runNativeStreamCancellable(
                    prompt = formattedPrompt,
                    onRawDelta = { rawDelta ->
                        tokenCount++
                        rawDelta
                    },
                    onCleanDelta = { clean ->
                        accumulated.append(clean)
                        onToken(clean)
                    }
                )

                val finalText = accumulated.toString().trim()
                val elapsedSec = ((System.nanoTime() - startNanos) / 1_000_000_000.0).coerceAtLeast(0.05)
                val approxTokens = tokenCount.toDouble().coerceAtLeast(finalText.length / 4.0)
                val tps = approxTokens / elapsedSec

                _engineState.value = LocalEngineState.Loaded(model.id, model.displayName)
                scheduleIdleUnload(idleUnloadSeconds)
                finalText to tps
            } catch (e: CancellationException) {
                runCatching { LlamaBridge.nativeCancelGenerate() }
                _engineState.value = LocalEngineState.Loaded(model.id, model.displayName)
                scheduleIdleUnload(idleUnloadSeconds)
                throw e
            } catch (e: Exception) {
                Log.e("LocalModelManager", "Native GGUF completion failed", e)
                releaseLocked()
                throw e
            }
        }
    }

    private suspend fun runNativeStreamCancellable(
        prompt: String,
        onRawDelta: (String) -> String,
        onCleanDelta: (String) -> Unit
    ) = suspendCancellableCoroutine<Unit> { cont ->
        val completed = AtomicBoolean(false)
        val filter = StreamingTokenFilter(
            onEmit = onCleanDelta,
            onStopDetected = {
                runCatching { LlamaBridge.nativeCancelGenerate() }
            }
        )

        cont.invokeOnCancellation {
            completed.set(true)
            runCatching { LlamaBridge.nativeCancelGenerate() }
        }

        val callback = object : GenStream {
            override fun onDelta(text: String) {
                if (!completed.get() && text.isNotEmpty()) {
                    filter.onDelta(onRawDelta(text))
                }
            }

            override fun onComplete() {
                filter.finish()
                if (completed.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(Unit)
                }
            }

            override fun onError(message: String) {
                filter.finish()
                if (completed.compareAndSet(false, true) && cont.isActive) {
                    cont.resumeWithException(IllegalStateException(message.ifBlank { "Native generation error" }))
                }
            }
        }

        // Run native blocking stream on a dedicated worker thread so coroutine cancellation interrupts promptly
        val worker = Thread({
            try {
                LlamaBridge.generateStream(prompt, callback)
                // Safeguard in case native side returns without invoking onComplete/onError
                filter.finish()
                if (completed.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(Unit)
                }
            } catch (t: Throwable) {
                if (completed.compareAndSet(false, true) && cont.isActive) {
                    cont.resumeWithException(t)
                }
            }
        }, "LibreSave-LlamaGen")
        worker.isDaemon = true
        worker.start()
    }

    private data class InitAttemptConfig(
        val label: String,
        val useMmap: Boolean,
        val flashAttention: Boolean,
        val nCtx: Int,
        val nBatch: Int,
        val nThreads: Int
    )

    private fun ensureModelLoadedLocked(model: LocalModelEntity, file: File, threads: Int) {
        if (modelLoaded && loadedModelPath == file.absolutePath && loadedRequestedThreads == threads) {
            return
        }
        releaseLocked()

        // 1. Validate GGUF header & architecture BEFORE touching native code
        val meta = GgufHeaderInspector.inspectFile(file).getOrElse { err ->
            error("${model.displayName} file is corrupted or not a valid GGUF (${err.localizedMessage}). Delete and re-download it.")
        }
        val arch = meta.architecture ?: "unknown"
        if (!meta.isSupportedByEmbeddedRuntime) {
            error(
                "${model.displayName} uses architecture '$arch', which is not supported by the embedded llama.cpp engine. Download LFM3-1.7B or K2 Horizon 0.9B in Settings -> On-Device Models."
            )
        }

        _engineState.value = LocalEngineState.Loading(model.displayName)

        // 2. Compute fast RAM-aware context & batch sizes (Flash Attention halves KV memory)
        val availMb = availableRamMb()
        val (safeCtx, safeBatch) = when {
            availMb < 1536L -> 2048 to 256
            availMb < 3072L -> 3072 to 512
            else -> 4096 to 512
        }
        val modelCtxCap = meta.contextLength?.coerceAtLeast(512) ?: 4096
        val targetCtx = safeCtx.coerceAtMost(modelCtxCap)

        // 3. Progressive 3-attempt fallback ladder for OEM mmap / flash-attn / low-RAM quirks
        val attempts = listOf(
            InitAttemptConfig("mmap+fa+adaptive", useMmap = true, flashAttention = true, nCtx = targetCtx, nBatch = safeBatch, nThreads = threads),
            InitAttemptConfig("nommap+fa+2k", useMmap = false, flashAttention = true, nCtx = targetCtx.coerceAtMost(2048), nBatch = 256, nThreads = threads),
            InitAttemptConfig("safe-1k", useMmap = false, flashAttention = false, nCtx = targetCtx.coerceAtMost(1024), nBatch = 64, nThreads = 2)
        )

        var lastError: String? = null

        for (attempt in attempts) {
            try {
                LlamaBridge.updateGenerateParams(
                    temperature = 0.25f,
                    maxTokens = 1024,
                    topP = 0.9f,
                    topK = 40,
                    repeatPenalty = 1.08f,
                    contextLength = attempt.nCtx,
                    numThreads = attempt.nThreads,
                    useMmap = attempt.useMmap,
                    flashAttention = attempt.flashAttention,
                    batchSize = attempt.nBatch,
                    gpuLayers = 0
                )

                val ok = LlamaBridge.initGenerateModel(file.absolutePath)
                if (ok) {
                    modelLoaded = true
                    loadedModelId = model.id
                    loadedModelPath = file.absolutePath
                    loadedModelArch = arch.lowercase(Locale.US)
                    loadedThreads = attempt.nThreads
                    loadedRequestedThreads = threads
                    loadedContextLength = attempt.nCtx
                    loadedUseMmap = attempt.useMmap
                    loadedFlashAttn = attempt.flashAttention
                    loadedBatchSize = attempt.nBatch
                    _engineState.value = LocalEngineState.Loaded(model.id, model.displayName)
                    Log.i(
                        "LocalModelManager",
                        "Loaded native GGUF ${model.displayName} via Llamatik 2.6.0 (arch=$arch, attempt=${attempt.label}, n_ctx=${attempt.nCtx}, batch=${attempt.nBatch}, threads=${attempt.nThreads}, fa=${attempt.flashAttention}, availRam=${availMb}MB)"
                    )
                    return
                }
                runCatching { LlamaBridge.shutdown() }
                lastError = "${attempt.label}: initGenerateModel returned false"
            } catch (e: Throwable) {
                runCatching { LlamaBridge.shutdown() }
                lastError = "${attempt.label}: ${e.localizedMessage ?: e.javaClass.simpleName}"
                Log.w("LocalModelManager", "GGUF init attempt '${attempt.label}' failed for ${model.displayName}", e)
            }
        }

        _engineState.value = LocalEngineState.Standby
        error(
            "Could not initialize ${model.displayName} (arch=$arch, ABI=${primaryAbi()}, free RAM=${availMb}MB). " +
                "Last error: ${lastError ?: "native init returned false"}. Try closing background apps or using the lighter K2 Horizon 0.9B preset."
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
        if (modelLoaded) {
            runCatching { LlamaBridge.nativeCancelGenerate() }
            runCatching { LlamaBridge.shutdown() }
            Log.i("LocalModelManager", "Released native GGUF engine to save battery/RAM")
        }
        modelLoaded = false
        loadedModelId = null
        loadedModelPath = null
        loadedModelArch = null
        _engineState.value = LocalEngineState.Standby
    }

    private data class ResolvedGguf(
        val fileName: String,
        val downloadUrl: String,
        val expectedBytes: Long
    )

    private fun resolveHuggingFaceGguf(model: LocalModelEntity): ResolvedGguf {
        val candidateRepos = when (model.id) {
            LibreSaveDatabase.MODEL_LFM3_ID -> listOf(
                "AtomicChat/LFM3-1.7B-Uncensored-GGUF",
                "LiquidAI/LFM3-1.7B-GGUF"
            )
            LibreSaveDatabase.MODEL_K2_ID -> listOf(
                "mradermacher/K2-Horizon-0.9B-heretic-i1-GGUF",
                "mradermacher/K2-Horizon-0.9B-GGUF"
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
                        if (path.lowercase(Locale.US).endsWith(".gguf") &&
                            !path.contains("mmproj", ignoreCase = true) &&
                            !path.contains("imatrix", ignoreCase = true)
                        ) {
                            val size = o.optLong("size", o.optJSONObject("lfs")?.optLong("size", 0L) ?: 0L)
                            ggufEntries.add(path to size)
                        }
                    }
                    if (ggufEntries.isEmpty()) {
                        lastError = "No GGUF files in $repo"
                        return@use
                    }
                    val picked = ggufEntries.firstOrNull { it.first.contains("Q4_K_M", ignoreCase = true) }
                        ?: ggufEntries.firstOrNull { it.first.contains("IQ4_NL", ignoreCase = true) }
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
        // Fallback to direct verified URL stored on the model preset if HF Tree API is rate-limited
        if (model.downloadUrl.startsWith("https://") && model.downloadUrl.endsWith(".gguf")) {
            return ResolvedGguf(
                fileName = model.downloadUrl.substringAfterLast("/"),
                downloadUrl = model.downloadUrl,
                expectedBytes = 0L
            )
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

    companion object {
        /**
         * Formats chat history using the GGUF's embedded Jinja template first, then closes any empty
         * `<think>` or `<ifm|think>` prefill tag so mobile responses start immediately at full speed.
         */
        internal fun buildFastNativePrompt(
            arch: String?,
            messages: List<Pair<String, String>>,
            applyNativeTemplate: (List<Pair<String, String>>) -> String?
        ): String {
            val nativeFormatted = applyNativeTemplate(messages)?.takeIf { it.isNotBlank() }
            val rawPrompt = nativeFormatted ?: buildArchitectureFallbackPrompt(arch, messages)
            val trimmedEnd = rawPrompt.trimEnd()
            return when {
                trimmedEnd.endsWith("<ifm|think>") -> "$trimmedEnd\n</ifm|think>\n"
                trimmedEnd.endsWith("<think>") -> "$trimmedEnd</think>\n"
                else -> rawPrompt
            }
        }

        internal fun buildArchitectureFallbackPrompt(
            arch: String?,
            messages: List<Pair<String, String>>
        ): String {
            val cleanArch = arch?.trim()?.lowercase(Locale.US).orEmpty()
            val sb = StringBuilder()
            if (cleanArch == "k2-horizon" || cleanArch == "k2_horizon") {
                messages.forEach { (role, content) ->
                    sb.append("<|ifm|im_start|>").append(role).append("\n")
                        .append(content).append("<|ifm|im_end|>")
                }
                sb.append("<|ifm|im_start|>assistant\n<ifm|think>\n")
                return sb.toString()
            }
            messages.forEach { (role, content) ->
                sb.append("<|im_start|>").append(role).append("\n")
                if (role == "assistant" && cleanArch == "lfm3") {
                    sb.append("<think></think>")
                }
                sb.append(content).append("<|im_end|>\n")
            }
            sb.append("<|im_start|>assistant\n")
            if (cleanArch == "lfm3") {
                sb.append("<think></think>")
            }
            return sb.toString()
        }
    }
}
