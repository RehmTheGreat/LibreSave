package com.example.ai

import android.util.Base64
import com.example.data.prefs.AiProviderType
import com.example.data.prefs.AppSettings
import com.example.data.repository.LedgerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class AiChatTurn(
    val role: String, // "user" or "assistant"
    val content: String
)

data class AiResponseResult(
    val text: String,
    val modelLabel: String,
    val tokensPerSec: Double?
)

/**
 * 100% BYOK + On-Device Multi-Provider LLM Router:
 * - Gemini API (BYOK, default gemini-3.5-flash-lite, supports multimodal PDF page images)
 * - Groq API (BYOK, default qwen3.8-27b, OpenAI-compatible SSE streaming)
 * - Sign in with ChatGPT (OpenAI OAuth 2.0 Bearer token + auto-refresh)
 * - Custom OpenAI-Compatible Provider (any base URL, key, model ID)
 * - On-Device MediaPipe GPU/CPU (LFM3-1.7B Heretic / K2 Horizon 0.9B Abliterated .task bundles)
 * - On-Device Localhost llama.cpp Server (raw 4-bit GGUF uncensored models at peak KleidiAI/Vulkan tok/s)
 */
class AiProviderRouter(
    private val repository: LedgerRepository,
    private val localModelManager: LocalModelManager,
    private val chatGptOAuthManager: ChatGptOAuthManager
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun activeModelBadge(settings: AppSettings): String = when (settings.activeProvider) {
        AiProviderType.GEMINI_BYOK -> "Gemini · ${settings.geminiModelId}"
        AiProviderType.GROQ_BYOK -> "Groq · ${settings.groqModelId}"
        AiProviderType.CHATGPT_OAUTH -> "ChatGPT · ${settings.chatGptModelId}"
        AiProviderType.CUSTOM_OPENAI -> "${settings.customProviderName} · ${settings.customModelId}"
        AiProviderType.LOCAL_MEDIAPIPE -> "On-Device · MediaPipe"
        AiProviderType.LOCAL_LLAMA_SERVER -> "Local GGUF · ${settings.activeLocalModelId.take(18)}"
    }

    suspend fun streamChat(
        settings: AppSettings,
        systemPrompt: String,
        history: List<AiChatTurn>,
        userPrompt: String,
        imageJpegs: List<ByteArray> = emptyList(),
        onToken: (String) -> Unit
    ): AiResponseResult = withContext(Dispatchers.IO) {
        when (settings.activeProvider) {
            AiProviderType.GEMINI_BYOK -> streamGeminiByok(
                apiKey = settings.geminiApiKey,
                modelId = settings.geminiModelId,
                systemPrompt = systemPrompt,
                history = history,
                userPrompt = userPrompt,
                imageJpegs = imageJpegs,
                onToken = onToken
            )
            AiProviderType.GROQ_BYOK -> {
                require(settings.groqApiKey.isNotBlank()) {
                    "Groq API key is missing. Add your Groq key in Settings -> AI Providers."
                }
                streamOpenAiCompatible(
                    baseUrl = "https://api.groq.com/openai/v1",
                    apiKey = settings.groqApiKey,
                    modelId = settings.groqModelId,
                    providerLabel = "Groq · ${settings.groqModelId}",
                    systemPrompt = systemPrompt,
                    history = history,
                    userPrompt = userPrompt,
                    imageJpegs = emptyList(),
                    onToken = onToken
                )
            }
            AiProviderType.CHATGPT_OAUTH -> streamChatGptOAuth(
                settings = settings,
                systemPrompt = systemPrompt,
                history = history,
                userPrompt = userPrompt,
                imageJpegs = imageJpegs,
                onToken = onToken
            )
            AiProviderType.CUSTOM_OPENAI -> {
                require(settings.customBaseUrl.isNotBlank() && settings.customModelId.isNotBlank()) {
                    "Configure your Custom Provider Base URL and Model ID in Settings -> AI Providers."
                }
                streamOpenAiCompatible(
                    baseUrl = settings.customBaseUrl,
                    apiKey = settings.customApiKey,
                    modelId = settings.customModelId,
                    providerLabel = "${settings.customProviderName} · ${settings.customModelId}",
                    systemPrompt = systemPrompt,
                    history = history,
                    userPrompt = userPrompt,
                    imageJpegs = imageJpegs,
                    onToken = onToken
                )
            }
            AiProviderType.LOCAL_MEDIAPIPE -> {
                val model = repository.getLocalModelById(settings.activeLocalModelId)
                    ?: error("Select a downloaded MediaPipe .task model in Settings -> On-Device Models.")
                val combinedPrompt = buildLocalSinglePrompt(systemPrompt, history, userPrompt)
                val (text, tps) = localModelManager.generateStreaming(
                    modelPath = model.localFilePath,
                    prompt = combinedPrompt,
                    preferGpu = settings.localPreferGpu,
                    maxTokens = settings.localMaxTokens,
                    temperature = settings.localTemperature,
                    onToken = onToken
                )
                AiResponseResult(
                    text = text,
                    modelLabel = "${model.displayName} (On-Device)",
                    tokensPerSec = tps
                )
            }
            AiProviderType.LOCAL_LLAMA_SERVER -> {
                val model = repository.getLocalModelById(settings.activeLocalModelId)
                val modelSlug = model?.modelIdentifier?.ifBlank { "local-model" } ?: "local-model"
                val label = model?.displayName ?: "Local GGUF"
                streamOpenAiCompatible(
                    baseUrl = settings.localServerUrl.ifBlank { "http://127.0.0.1:8080/v1" },
                    apiKey = "",
                    modelId = modelSlug,
                    providerLabel = "$label (llama.cpp)",
                    systemPrompt = systemPrompt,
                    history = history,
                    userPrompt = userPrompt,
                    imageJpegs = emptyList(),
                    onToken = onToken
                )
            }
        }
    }

    private suspend fun streamChatGptOAuth(
        settings: AppSettings,
        systemPrompt: String,
        history: List<AiChatTurn>,
        userPrompt: String,
        imageJpegs: List<ByteArray>,
        onToken: (String) -> Unit
    ): AiResponseResult {
        var token = settings.chatGptAccessToken
        require(token.isNotBlank()) {
            "Not signed in with ChatGPT yet. Connect your ChatGPT account in Settings -> AI Providers."
        }
        return try {
            streamOpenAiCompatible(
                baseUrl = "https://api.openai.com/v1",
                apiKey = token,
                modelId = settings.chatGptModelId.ifBlank { "gpt-4o-mini" },
                providerLabel = "ChatGPT · ${settings.chatGptModelId.ifBlank { "gpt-4o-mini" }}",
                systemPrompt = systemPrompt,
                history = history,
                userPrompt = userPrompt,
                imageJpegs = imageJpegs,
                onToken = onToken
            )
        } catch (e: Exception) {
            if (e.message?.contains("HTTP 401") == true && settings.chatGptRefreshToken.isNotBlank()) {
                token = chatGptOAuthManager.refreshAccessToken().getOrThrow()
                streamOpenAiCompatible(
                    baseUrl = "https://api.openai.com/v1",
                    apiKey = token,
                    modelId = settings.chatGptModelId.ifBlank { "gpt-4o-mini" },
                    providerLabel = "ChatGPT · ${settings.chatGptModelId.ifBlank { "gpt-4o-mini" }}",
                    systemPrompt = systemPrompt,
                    history = history,
                    userPrompt = userPrompt,
                    imageJpegs = imageJpegs,
                    onToken = onToken
                )
            } else {
                throw e
            }
        }
    }

    private fun streamGeminiByok(
        apiKey: String,
        modelId: String,
        systemPrompt: String,
        history: List<AiChatTurn>,
        userPrompt: String,
        imageJpegs: List<ByteArray>,
        onToken: (String) -> Unit
    ): AiResponseResult {
        val cleanKey = apiKey.trim()
        require(cleanKey.isNotBlank()) {
            "Gemini API key is missing. Add your own Gemini API key in Settings -> AI Providers."
        }
        val cleanModel = modelId.trim().ifBlank { "gemini-3.5-flash-lite" }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$cleanModel:streamGenerateContent?alt=sse"

        val contents = JSONArray()
        history.takeLast(12).forEach { turn ->
            contents.put(JSONObject().apply {
                put("role", if (turn.role == "user") "user" else "model")
                put("parts", JSONArray().put(JSONObject().put("text", turn.content)))
            })
        }

        val userParts = JSONArray()
        imageJpegs.forEach { bytes ->
            userParts.put(JSONObject().put("inlineData", JSONObject().apply {
                put("mimeType", "image/jpeg")
                put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
            }))
        }
        userParts.put(JSONObject().put("text", userPrompt))
        contents.put(JSONObject().apply {
            put("role", "user")
            put("parts", userParts)
        })

        val payload = JSONObject().apply {
            if (systemPrompt.isNotBlank()) {
                put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            }
            put("contents", contents)
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.3)
                put("maxOutputTokens", 2048)
            })
        }

        val req = Request.Builder()
            .url(url)
            .header("x-goog-api-key", cleanKey)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        val startNanos = System.nanoTime()
        val acc = StringBuilder()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty().take(300)
                error("Gemini API error (HTTP ${resp.code}): $errBody")
            }
            val stream = resp.body?.byteStream() ?: error("Empty Gemini response stream.")
            BufferedReader(InputStreamReader(stream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val trimmed = line!!.trim()
                    if (!trimmed.startsWith("data:")) continue
                    val dataStr = trimmed.removePrefix("data:").trim()
                    if (dataStr.isBlank() || dataStr == "[DONE]") continue
                    runCatching {
                        val obj = JSONObject(dataStr)
                        val candidates = obj.optJSONArray("candidates") ?: return@runCatching
                        if (candidates.length() == 0) return@runCatching
                        val parts = candidates.getJSONObject(0)
                            .optJSONObject("content")
                            ?.optJSONArray("parts") ?: return@runCatching
                        for (i in 0 until parts.length()) {
                            val delta = parts.getJSONObject(i).optString("text", "")
                            if (delta.isNotEmpty()) {
                                acc.append(delta)
                                onToken(delta)
                            }
                        }
                    }
                }
            }
        }

        val text = acc.toString().trim()
        require(text.isNotEmpty()) { "Gemini returned an empty response." }
        val elapsedSec = ((System.nanoTime() - startNanos) / 1_000_000_000.0).coerceAtLeast(0.05)
        return AiResponseResult(
            text = text,
            modelLabel = "Gemini · $cleanModel",
            tokensPerSec = (text.length / 4.0) / elapsedSec
        )
    }

    private fun streamOpenAiCompatible(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        providerLabel: String,
        systemPrompt: String,
        history: List<AiChatTurn>,
        userPrompt: String,
        imageJpegs: List<ByteArray>,
        onToken: (String) -> Unit
    ): AiResponseResult {
        val normalizedBase = baseUrl.trim().trimEnd('/')
        val endpoint = if (normalizedBase.endsWith("/chat/completions")) {
            normalizedBase
        } else {
            "$normalizedBase/chat/completions"
        }

        val messages = JSONArray()
        if (systemPrompt.isNotBlank()) {
            messages.put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
        }
        history.takeLast(12).forEach { turn ->
            messages.put(JSONObject().apply {
                put("role", if (turn.role == "user") "user" else "assistant")
                put("content", turn.content)
            })
        }

        if (imageJpegs.isNotEmpty()) {
            val contentArr = JSONArray()
            contentArr.put(JSONObject().apply {
                put("type", "text")
                put("text", userPrompt)
            })
            imageJpegs.forEach { jpeg ->
                val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
                contentArr.put(JSONObject().apply {
                    put("type", "image_url")
                    put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
                })
            }
            messages.put(JSONObject().apply {
                put("role", "user")
                put("content", contentArr)
            })
        } else {
            messages.put(JSONObject().apply {
                put("role", "user")
                put("content", userPrompt)
            })
        }

        val bodyObj = JSONObject().apply {
            put("model", modelId.trim())
            put("messages", messages)
            put("temperature", 0.3)
            put("stream", true)
        }

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(bodyObj.toString().toRequestBody(jsonMediaType))
        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        }

        val startNanos = System.nanoTime()
        val acc = StringBuilder()

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty().take(320)
                error("$providerLabel error (HTTP ${resp.code}): $errBody")
            }
            val stream = resp.body?.byteStream() ?: error("Empty response stream from $providerLabel.")
            BufferedReader(InputStreamReader(stream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val trimmed = line!!.trim()
                    if (trimmed.isEmpty()) continue
                    if (trimmed == "data: [DONE]" || trimmed == "data:[DONE]") break
                    if (trimmed.startsWith("data:")) {
                        val jsonPart = trimmed.removePrefix("data:").trim()
                        runCatching {
                            val obj = JSONObject(jsonPart)
                            val choices = obj.optJSONArray("choices") ?: return@runCatching
                            if (choices.length() == 0) return@runCatching
                            val choice = choices.getJSONObject(0)
                            val delta = choice.optJSONObject("delta")?.optString("content", "")
                                ?: choice.optJSONObject("message")?.optString("content", "")
                                ?: ""
                            if (delta.isNotEmpty()) {
                                acc.append(delta)
                                onToken(delta)
                            }
                        }
                    } else if (trimmed.startsWith("{")) {
                        // Graceful handling if a local server returns non-streamed JSON
                        runCatching {
                            val obj = JSONObject(trimmed)
                            val msg = obj.optJSONArray("choices")
                                ?.optJSONObject(0)
                                ?.optJSONObject("message")
                                ?.optString("content", "")
                                .orEmpty()
                            if (msg.isNotEmpty()) {
                                acc.append(msg)
                                onToken(msg)
                            }
                        }
                    }
                }
            }
        }

        val text = acc.toString().trim()
        require(text.isNotEmpty()) { "$providerLabel returned an empty response." }
        val elapsedSec = ((System.nanoTime() - startNanos) / 1_000_000_000.0).coerceAtLeast(0.05)
        return AiResponseResult(
            text = text,
            modelLabel = providerLabel,
            tokensPerSec = (text.length / 4.0) / elapsedSec
        )
    }

    private fun buildLocalSinglePrompt(
        systemPrompt: String,
        history: List<AiChatTurn>,
        userPrompt: String
    ): String {
        val sb = StringBuilder()
        sb.appendLine("<|system|>")
        sb.appendLine(systemPrompt)
        history.takeLast(4).forEach { turn ->
            sb.appendLine(if (turn.role == "user") "<|user|>" else "<|assistant|>")
            sb.appendLine(turn.content)
        }
        sb.appendLine("<|user|>")
        sb.appendLine(userPrompt)
        sb.appendLine("<|assistant|>")
        return sb.toString()
    }
}
