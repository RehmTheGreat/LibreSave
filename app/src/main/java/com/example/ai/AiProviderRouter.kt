package com.example.ai

import android.util.Base64
import com.example.data.model.LocalModelEntity
import com.example.data.model.ModelDownloadStatus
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
import java.io.File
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
 * 100% BYOK + Codex OAuth + Native On-Device Multi-Provider LLM Router.
 * Dynamically resolves live model IDs via ModelCatalogFetcher with zero hardcoded stale model IDs.
 */
class AiProviderRouter(
    private val repository: LedgerRepository,
    private val localModelManager: LocalModelManager,
    private val chatGptOAuthManager: ChatGptOAuthManager,
    private val modelCatalogFetcher: ModelCatalogFetcher
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun activeModelBadge(settings: AppSettings, localModelName: String? = null): String = when (settings.activeProvider) {
        AiProviderType.GEMINI_BYOK -> "Gemini · ${settings.geminiModelId.ifBlank { "Fetch model" }}"
        AiProviderType.GROQ_BYOK -> "Groq · ${settings.groqModelId.ifBlank { "Fetch model" }}"
        AiProviderType.CHATGPT_OAUTH -> "ChatGPT · ${settings.chatGptModelId.ifBlank { "Fetch model" }}"
        AiProviderType.CUSTOM_OPENAI -> "${settings.customProviderName} · ${settings.customModelId.ifBlank { "Select model" }}"
        AiProviderType.LOCAL_GGUF -> "Local · ${localModelName ?: "On-Device"}"
    }

    /**
     * Checks whether the user has at least one usable AI provider configured (cloud key, ChatGPT OAuth,
     * or a downloaded on-device GGUF model), returning an effective AppSettings pointing to a ready provider.
     */
    suspend fun resolveUsableSettings(settings: AppSettings): AppSettings? {
        val localModels = repository.getAllLocalModelsOnce()
        if (isProviderReady(settings.activeProvider, settings, localModels)) return settings
        // Fall back to any other configured provider
        val readyLocal = localModels.firstOrNull { isLocalModelReady(it) }
        return when {
            settings.chatGptAccessToken.isNotBlank() -> settings.copy(activeProvider = AiProviderType.CHATGPT_OAUTH)
            settings.geminiApiKey.isNotBlank() -> settings.copy(activeProvider = AiProviderType.GEMINI_BYOK)
            settings.groqApiKey.isNotBlank() -> settings.copy(activeProvider = AiProviderType.GROQ_BYOK)
            settings.customBaseUrl.isNotBlank() && settings.customModelId.isNotBlank() ->
                settings.copy(activeProvider = AiProviderType.CUSTOM_OPENAI)
            readyLocal != null -> settings.copy(
                activeProvider = AiProviderType.LOCAL_GGUF,
                activeLocalModelId = readyLocal.id
            )
            else -> null
        }
    }

    fun isProviderReady(
        provider: AiProviderType,
        settings: AppSettings,
        localModels: List<LocalModelEntity>
    ): Boolean = when (provider) {
        AiProviderType.CHATGPT_OAUTH -> settings.chatGptAccessToken.isNotBlank()
        AiProviderType.GEMINI_BYOK -> settings.geminiApiKey.isNotBlank()
        AiProviderType.GROQ_BYOK -> settings.groqApiKey.isNotBlank()
        AiProviderType.CUSTOM_OPENAI -> settings.customBaseUrl.isNotBlank() && settings.customModelId.isNotBlank()
        AiProviderType.LOCAL_GGUF -> localModels.any { it.id == settings.activeLocalModelId && isLocalModelReady(it) }
    }

    private fun isLocalModelReady(model: LocalModelEntity): Boolean =
        model.status == ModelDownloadStatus.READY &&
            model.localFilePath.isNotBlank() &&
            File(model.localFilePath).exists()

    suspend fun streamChat(
        settings: AppSettings,
        systemPrompt: String,
        history: List<AiChatTurn>,
        userPrompt: String,
        imageJpegs: List<ByteArray> = emptyList(),
        onToken: (String) -> Unit
    ): AiResponseResult = withContext(Dispatchers.IO) {
        when (settings.activeProvider) {
            AiProviderType.GEMINI_BYOK -> {
                val resolvedModel = settings.geminiModelId.trim().ifBlank {
                    modelCatalogFetcher.fetchGeminiModels(settings.geminiApiKey)
                        .getOrNull()?.firstOrNull()?.id
                        ?: error("Fetch or enter a Gemini model ID in Settings -> Cloud AI & ChatGPT.")
                }
                streamGeminiByok(
                    apiKey = settings.geminiApiKey,
                    modelId = resolvedModel,
                    systemPrompt = systemPrompt,
                    history = history,
                    userPrompt = userPrompt,
                    imageJpegs = imageJpegs,
                    onToken = onToken
                )
            }
            AiProviderType.GROQ_BYOK -> {
                require(settings.groqApiKey.isNotBlank()) {
                    "Add your Groq API key in Settings -> Cloud AI & ChatGPT."
                }
                val resolvedModel = settings.groqModelId.trim().ifBlank {
                    modelCatalogFetcher.fetchGroqModels(settings.groqApiKey)
                        .getOrNull()?.firstOrNull()?.id
                        ?: error("Fetch or enter a Groq model ID in Settings -> Cloud AI & ChatGPT.")
                }
                streamOpenAiCompatible(
                    baseUrl = "https://api.groq.com/openai/v1",
                    apiKey = settings.groqApiKey,
                    modelId = resolvedModel,
                    providerLabel = "Groq · $resolvedModel",
                    systemPrompt = systemPrompt,
                    history = history,
                    userPrompt = userPrompt,
                    imageJpegs = emptyList(),
                    onToken = onToken
                )
            }
            AiProviderType.CHATGPT_OAUTH -> streamChatGptCodex(
                settings = settings,
                systemPrompt = systemPrompt,
                history = history,
                userPrompt = userPrompt,
                imageJpegs = imageJpegs,
                onToken = onToken
            )
            AiProviderType.CUSTOM_OPENAI -> {
                require(settings.customBaseUrl.isNotBlank()) {
                    "Configure your Custom Provider in Settings -> Cloud AI & ChatGPT."
                }
                val resolvedModel = settings.customModelId.trim().ifBlank {
                    modelCatalogFetcher.fetchCustomModels(settings.customBaseUrl, settings.customApiKey)
                        .getOrNull()?.firstOrNull()?.id
                        ?: error("Fetch or enter a Custom Provider model ID in Settings -> Cloud AI & ChatGPT.")
                }
                streamOpenAiCompatible(
                    baseUrl = settings.customBaseUrl,
                    apiKey = settings.customApiKey,
                    modelId = resolvedModel,
                    providerLabel = "${settings.customProviderName} · $resolvedModel",
                    systemPrompt = systemPrompt,
                    history = history,
                    userPrompt = userPrompt,
                    imageJpegs = imageJpegs,
                    onToken = onToken
                )
            }
            AiProviderType.LOCAL_GGUF -> {
                val model = repository.getLocalModelById(settings.activeLocalModelId)
                    ?: error("Download an on-device model in Settings -> On-Device Models first.")
                val (text, tps) = localModelManager.generateStreaming(
                    model = model,
                    systemPrompt = systemPrompt,
                    history = history,
                    userPrompt = userPrompt,
                    cpuThreads = settings.localCpuThreads,
                    idleUnloadSeconds = settings.localIdleUnloadSeconds,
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
        }
    }

    private suspend fun streamChatGptCodex(
        settings: AppSettings,
        systemPrompt: String,
        history: List<AiChatTurn>,
        userPrompt: String,
        imageJpegs: List<ByteArray>,
        onToken: (String) -> Unit
    ): AiResponseResult {
        var token = settings.chatGptAccessToken
        var accountId = settings.chatGptAccountId
        require(token.isNotBlank()) {
            "Sign in with ChatGPT in Settings -> Cloud AI & ChatGPT."
        }
        var modelId = settings.chatGptModelId.trim()
        if (modelId.isBlank()) {
            val fetched = modelCatalogFetcher.fetchChatGptModels().getOrElse { err ->
                error("Could not fetch live ChatGPT models (${err.localizedMessage}). Tap Refresh Models in Settings -> Cloud AI & ChatGPT.")
            }
            modelId = fetched.firstOrNull { it.isDefault }?.id ?: fetched.first().id
        }

        if (chatGptOAuthManager.isAccessTokenExpiringSoon(token, bufferSeconds = 60L) &&
            settings.chatGptRefreshToken.isNotBlank()
        ) {
            chatGptOAuthManager.refreshAccessToken().onSuccess { refreshed ->
                token = refreshed.accessToken
                accountId = refreshed.accountId
            }
        }

        return try {
            executeCodexResponsesStream(
                accessToken = token,
                accountId = accountId,
                modelId = modelId,
                systemPrompt = systemPrompt,
                history = history,
                userPrompt = userPrompt,
                imageJpegs = imageJpegs,
                onToken = onToken
            )
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            val isAuthExpired = msg.contains("HTTP 401") ||
                (msg.contains("HTTP 403") && (
                    msg.contains("token", ignoreCase = true) ||
                        msg.contains("expired", ignoreCase = true) ||
                        msg.contains("unauthorized", ignoreCase = true) ||
                        msg.contains("invalid_token", ignoreCase = true)
                    ))
            if (isAuthExpired && settings.chatGptRefreshToken.isNotBlank()) {
                val refreshed = chatGptOAuthManager.refreshAccessToken().getOrThrow()
                token = refreshed.accessToken
                accountId = refreshed.accountId
                executeCodexResponsesStream(
                    accessToken = token,
                    accountId = accountId,
                    modelId = modelId,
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

    private fun executeCodexResponsesStream(
        accessToken: String,
        accountId: String,
        modelId: String,
        systemPrompt: String,
        history: List<AiChatTurn>,
        userPrompt: String,
        imageJpegs: List<ByteArray>,
        onToken: (String) -> Unit
    ): AiResponseResult {
        val inputItems = JSONArray()
        history.takeLast(10).forEach { turn ->
            val isUser = turn.role == "user"
            val contentType = if (isUser) "input_text" else "output_text"
            inputItems.put(JSONObject().apply {
                put("type", "message")
                put("role", if (isUser) "user" else "assistant")
                put("content", JSONArray().put(JSONObject().apply {
                    put("type", contentType)
                    put("text", turn.content)
                }))
            })
        }

        val currentContent = JSONArray()
        currentContent.put(JSONObject().apply {
            put("type", "input_text")
            put("text", userPrompt)
        })
        imageJpegs.forEach { jpeg ->
            val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
            currentContent.put(JSONObject().apply {
                put("type", "input_image")
                put("image_url", "data:image/jpeg;base64,$b64")
            })
        }
        inputItems.put(JSONObject().apply {
            put("type", "message")
            put("role", "user")
            put("content", currentContent)
        })

        val payload = JSONObject().apply {
            put("model", modelId)
            put("instructions", systemPrompt.ifBlank { "You are LibreSave's concise personal finance assistant." })
            put("input", inputItems)
            put("stream", true)
            put("store", false)
        }

        val reqBuilder = Request.Builder()
            .url("https://chatgpt.com/backend-api/codex/responses")
            .header("Authorization", "Bearer ${accessToken.trim()}")
            .header("OpenAI-Beta", "responses=experimental")
            .header("originator", "codex_cli_rs")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(payload.toString().toRequestBody(jsonMediaType))

        if (accountId.isNotBlank()) {
            reqBuilder.header("chatgpt-account-id", accountId.trim())
        }

        val startNanos = System.nanoTime()
        val acc = StringBuilder()

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty().take(320)
                error("ChatGPT ($modelId) error (HTTP ${resp.code}): $errBody")
            }
            val stream = resp.body?.byteStream() ?: error("Empty response stream from ChatGPT.")
            BufferedReader(InputStreamReader(stream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val trimmed = line!!.trim()
                    if (trimmed.isEmpty() || !trimmed.startsWith("data:")) continue
                    val dataStr = trimmed.removePrefix("data:").trim()
                    if (dataStr.isBlank() || dataStr == "[DONE]") continue
                    runCatching {
                        val obj = JSONObject(dataStr)
                        val eventType = obj.optString("type", "")
                        when (eventType) {
                            "response.output_text.delta", "chunk" -> {
                                val delta = obj.optString("delta", "")
                                if (delta.isNotEmpty()) {
                                    acc.append(delta)
                                    onToken(delta)
                                }
                            }
                            "response.output_text.done" -> {
                                if (acc.isEmpty()) {
                                    val fullText = obj.optString("text", "")
                                    if (fullText.isNotEmpty()) {
                                        acc.append(fullText)
                                        onToken(fullText)
                                    }
                                }
                            }
                            "error", "response.failed" -> {
                                val msg = obj.optJSONObject("error")?.optString("message")
                                    ?: obj.optString("message", "ChatGPT returned an error.")
                                error(msg)
                            }
                            else -> {
                                val fallbackDelta = obj.optString("delta", "")
                                if (fallbackDelta.isNotEmpty()) {
                                    acc.append(fallbackDelta)
                                    onToken(fallbackDelta)
                                }
                            }
                        }
                    }.onFailure { err ->
                        if (err is IllegalStateException) throw err
                    }
                }
            }
        }

        val text = acc.toString().trim()
        require(text.isNotEmpty()) { "ChatGPT returned an empty response." }
        val elapsedSec = ((System.nanoTime() - startNanos) / 1_000_000_000.0).coerceAtLeast(0.05)
        return AiResponseResult(
            text = text,
            modelLabel = "ChatGPT · $modelId",
            tokensPerSec = (text.length / 4.0) / elapsedSec
        )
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
            "Add your Gemini API key in Settings -> Cloud AI & ChatGPT."
        }
        val cleanModel = modelId.trim()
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
                put("maxOutputTokens", 4096)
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
}
