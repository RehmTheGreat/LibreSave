package com.example.ai

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.data.model.LocalModelEntity
import com.example.data.model.ModelDownloadStatus
import com.example.data.repository.LedgerRepository
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * High-speed on-device LLM manager for uncensored/abliterated/heretic 4-bit models
 * (LFM3-1.7B Heretic, K2 Horizon 0.9B Abliterated, or user-imported bundles).
 *
 * Uses MediaPipe LLM Inference GPU delegate (OpenCL/OpenGL ES) for peak mobile tok/s
 * with automatic fallback to XNNPACK ARM64 CPU if GPU delegation is unavailable on device.
 */
class LocalModelManager(
    private val context: Context,
    private val repository: LedgerRepository
) {
    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private var activeInference: LlmInference? = null
    private var loadedModelPath: String? = null
    private var loadedUseGpu: Boolean? = null

    private fun modelsDir(): File = File(context.filesDir, "local_models").apply { mkdirs() }

    suspend fun downloadModelFromUrl(
        model: LocalModelEntity,
        url: String
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = url.trim()
            require(cleanUrl.startsWith("https://") || cleanUrl.startsWith("http://")) {
                "Enter a valid http(s) direct download URL (e.g. HuggingFace resolve URL)."
            }
            val safeFileName = model.modelIdentifier.ifBlank { "${model.id}.task" }
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val targetFile = File(modelsDir(), safeFileName)
            val tmpFile = File(modelsDir(), "$safeFileName.part")

            repository.upsertLocalModel(model.copy(downloadUrl = cleanUrl))
            repository.updateLocalModelDownload(
                id = model.id,
                status = ModelDownloadStatus.DOWNLOADING,
                progress = 1,
                filePath = "",
                sizeBytes = 0L
            )

            try {
                val req = Request.Builder().url(cleanUrl).get().build()
                downloadClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("Download failed (HTTP ${resp.code})")
                    val body = resp.body ?: error("Empty download body")
                    val totalBytes = body.contentLength()
                    var downloaded = 0L
                    var lastReportedPct = 1

                    body.byteStream().use { input ->
                        FileOutputStream(tmpFile).use { output ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read == -1) break
                                output.write(buf, 0, read)
                                downloaded += read
                                if (totalBytes > 0L) {
                                    val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(1, 99)
                                    if (pct - lastReportedPct >= 3) {
                                        lastReportedPct = pct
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
                    }

                    if (targetFile.exists()) targetFile.delete()
                    tmpFile.renameTo(targetFile)

                    repository.updateLocalModelDownload(
                        id = model.id,
                        status = ModelDownloadStatus.READY,
                        progress = 100,
                        filePath = targetFile.absolutePath,
                        sizeBytes = targetFile.length()
                    )
                    targetFile
                }
            } catch (e: Exception) {
                tmpFile.delete()
                repository.updateLocalModelDownload(
                    id = model.id,
                    status = ModelDownloadStatus.ERROR,
                    progress = 0,
                    filePath = "",
                    sizeBytes = 0L
                )
                throw e
            }
        }
    }

    suspend fun importLocalModelFile(
        model: LocalModelEntity,
        uri: Uri
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val safeFileName = model.modelIdentifier.ifBlank { "${model.id}.task" }
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val targetFile = File(modelsDir(), safeFileName)
            repository.updateLocalModelDownload(
                id = model.id,
                status = ModelDownloadStatus.DOWNLOADING,
                progress = 10,
                filePath = "",
                sizeBytes = 0L
            )
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            } ?: error("Cannot read selected model file.")

            repository.updateLocalModelDownload(
                id = model.id,
                status = ModelDownloadStatus.READY,
                progress = 100,
                filePath = targetFile.absolutePath,
                sizeBytes = targetFile.length()
            )
            targetFile
        }
    }

    suspend fun deleteDownloadedFile(model: LocalModelEntity) = withContext(Dispatchers.IO) {
        if (loadedModelPath == model.localFilePath) {
            closeEngine()
        }
        if (model.localFilePath.isNotBlank()) {
            runCatching { File(model.localFilePath).delete() }
        }
        repository.updateLocalModelDownload(
            id = model.id,
            status = ModelDownloadStatus.NOT_DOWNLOADED,
            progress = 0,
            filePath = "",
            sizeBytes = 0L
        )
    }

    suspend fun generateStreaming(
        modelPath: String,
        prompt: String,
        preferGpu: Boolean,
        maxTokens: Int,
        temperature: Float,
        onToken: (String) -> Unit
    ): Pair<String, Double> = withContext(Dispatchers.IO) {
        val file = File(modelPath)
        require(file.exists() && file.length() > 0L) {
            "On-device model file not found. Download or import the 4-bit .task bundle in Settings -> AI & Local Models."
        }

        val engine = getOrInitEngine(modelPath, preferGpu, maxTokens.coerceIn(256, 2048))
        val sessionOptions = LlmInferenceSession.LlmInferenceSessionOptions.builder()
            .setTemperature(temperature.coerceIn(0.05f, 1.2f))
            .setTopK(40)
            .build()

        val startNanos = System.nanoTime()
        var chunkCount = 0
        val full = StringBuilder()

        val session = LlmInferenceSession.createFromOptions(engine, sessionOptions)
        try {
            val resultText = suspendCancellableCoroutine<String> { cont ->
                session.addQueryChunk(prompt)
                session.generateResponseAsync { partialResult, done ->
                    if (!partialResult.isNullOrEmpty()) {
                        full.append(partialResult)
                        chunkCount++
                        onToken(partialResult)
                    }
                    if (done && cont.isActive) {
                        cont.resume(full.toString())
                    }
                }
                cont.invokeOnCancellation {
                    runCatching { session.cancelGenerateResponseAsync() }
                }
            }
            val elapsedSec = ((System.nanoTime() - startNanos) / 1_000_000_000.0).coerceAtLeast(0.05)
            val approxTokens = (resultText.length / 4.0).coerceAtLeast(chunkCount.toDouble())
            resultText to (approxTokens / elapsedSec)
        } catch (e: Exception) {
            Log.e("LocalModelManager", "On-device MediaPipe inference failed", e)
            throw e
        } finally {
            runCatching { session.close() }
        }
    }

    private fun getOrInitEngine(modelPath: String, preferGpu: Boolean, maxTokens: Int): LlmInference {
        val existing = activeInference
        if (existing != null && loadedModelPath == modelPath && loadedUseGpu == preferGpu) {
            return existing
        }
        closeEngine()

        // Try GPU delegate first for optimal mobile tok/s, fall back cleanly to XNNPACK CPU if unsupported
        val backendOrder = if (preferGpu) {
            listOf(LlmInference.Backend.GPU, LlmInference.Backend.CPU)
        } else {
            listOf(LlmInference.Backend.CPU)
        }

        var lastError: Exception? = null
        for (backend in backendOrder) {
            try {
                val options = LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(modelPath)
                    .setMaxTokens(maxTokens)
                    .setPreferredBackend(backend)
                    .build()
                val created = LlmInference.createFromOptions(context, options)
                activeInference = created
                loadedModelPath = modelPath
                loadedUseGpu = preferGpu
                Log.i("LocalModelManager", "Loaded MediaPipe LLM on backend=$backend")
                return created
            } catch (e: Exception) {
                lastError = e
                Log.w("LocalModelManager", "Backend $backend failed; trying fallback", e)
            }
        }
        throw lastError ?: IllegalStateException("Unable to initialize MediaPipe LLM inference engine.")
    }

    fun closeEngine() {
        runCatching { activeInference?.close() }
        activeInference = null
        loadedModelPath = null
        loadedUseGpu = null
    }
}
