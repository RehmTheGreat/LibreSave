package com.example.ai

import com.example.data.prefs.AppSettings
import com.example.data.prefs.AppSettingsRepository
import com.example.data.prefs.RemoteModelOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Dynamically fetches live model catalogs from ChatGPT (Codex/ChatGPT backend),
 * Gemini, Groq, and Custom OpenAI-compatible providers so LibreSave NEVER relies
 * on hardcoded or stale model IDs.
 */
class ModelCatalogFetcher(
    private val settingsRepo: AppSettingsRepository,
    private val chatGptOAuthManager: ChatGptOAuthManager
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    companion object {
        private const val CODEX_CLIENT_VERSION = "0.169.0"
        private const val CODEX_MODELS_URL = "https://chatgpt.com/backend-api/codex/models?client_version=$CODEX_CLIENT_VERSION"
        private const val CHATGPT_MODELS_FALLBACK_URL = "https://chatgpt.com/backend-api/models"
    }

    /**
     * Fetches the live model list available to the signed-in ChatGPT account.
     * Auto-refreshes OAuth token on HTTP 401 and persists the catalog to DataStore.
     */
    suspend fun fetchChatGptModels(): Result<List<RemoteModelOption>> = withContext(Dispatchers.IO) {
        runCatching {
            val s = settingsRepo.getSettingsOnce()
            var accessToken = s.chatGptAccessToken.trim()
            var accountId = s.chatGptAccountId.trim()
            require(accessToken.isNotBlank()) { "Sign in with ChatGPT first." }

            val firstAttempt = queryCodexAndChatGptModels(accessToken, accountId)
            val models = if (firstAttempt.unauthorized && s.chatGptRefreshToken.isNotBlank()) {
                val refreshed = chatGptOAuthManager.refreshAccessToken().getOrThrow()
                accessToken = refreshed.accessToken
                accountId = refreshed.accountId
                queryCodexAndChatGptModels(accessToken, accountId).models
            } else if (firstAttempt.error != null && firstAttempt.models.isEmpty()) {
                error(firstAttempt.error)
            } else {
                firstAttempt.models
            }

            require(models.isNotEmpty()) {
                "No models were returned by ChatGPT for this account. Try refreshing or re-signing in."
            }

            val serialized = AppSettings.serializeModelList(models)
            settingsRepo.update { cur ->
                val validCurrent = cur.chatGptModelId.takeIf { id -> id.isNotBlank() && models.any { it.id == id } }
                val pickedDefault = validCurrent
                    ?: models.firstOrNull { it.isDefault }?.id
                    ?: models.first().id
                cur.copy(
                    cachedChatGptModelsJson = serialized,
                    chatGptModelId = pickedDefault
                )
            }
            models
        }
    }

    private data class CodexFetchOutcome(
        val models: List<RemoteModelOption>,
        val unauthorized: Boolean = false,
        val error: String? = null
    )

    private fun queryCodexAndChatGptModels(accessToken: String, accountId: String): CodexFetchOutcome {
        val urls = listOf(CODEX_MODELS_URL, CHATGPT_MODELS_FALLBACK_URL)
        var saw401 = false
        var lastErr: String? = null

        for (url in urls) {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .header("OpenAI-Beta", "responses=experimental")
                .header("originator", "codex_cli_rs")
                .header("User-Agent", "codex_cli_rs/$CODEX_CLIENT_VERSION")
                .header("Accept", "application/json")
                .get()
            if (accountId.isNotBlank()) {
                reqBuilder.header("chatgpt-account-id", accountId)
            }
            try {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.code == 401) {
                        saw401 = true
                        lastErr = "HTTP 401 (Session expired)"
                        return@use
                    }
                    if (!resp.isSuccessful) {
                        lastErr = "HTTP ${resp.code}"
                        return@use
                    }
                    val body = resp.body?.string().orEmpty()
                    val parsed = parseChatGptModelsPayload(body)
                    if (parsed.isNotEmpty()) {
                        return CodexFetchOutcome(models = parsed)
                    }
                }
            } catch (e: Exception) {
                lastErr = e.localizedMessage
            }
        }
        return CodexFetchOutcome(models = emptyList(), unauthorized = saw401, error = lastErr)
    }

    private fun parseChatGptModelsPayload(body: String): List<RemoteModelOption> {
        if (body.isBlank()) return emptyList()
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        val arr: JSONArray = root.optJSONArray("models")
            ?: root.optJSONArray("data")
            ?: return emptyList()

        val seen = LinkedHashSet<String>()
        val result = mutableListOf<RemoteModelOption>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val visibility = o.optString("visibility", "").lowercase(Locale.US)
            if (visibility == "hide" || visibility == "hidden" || visibility == "none") continue

            val slug = o.optString("slug", "").trim()
                .ifBlank { o.optString("id", "").trim() }
            if (slug.isBlank() || !seen.add(slug)) continue

            val display = o.optString("display_name", "").trim()
                .ifBlank { o.optString("title", "").trim() }
                .ifBlank { slug }
            val desc = o.optString("description", "").trim()
            val isDefault = o.optBoolean("is_default", false) || o.optBoolean("default", false)
            result.add(
                RemoteModelOption(
                    id = slug,
                    displayName = display,
                    description = desc,
                    isDefault = isDefault
                )
            )
        }
        return result
    }

    suspend fun fetchGeminiModels(apiKeyOverride: String? = null): Result<List<RemoteModelOption>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val s = settingsRepo.getSettingsOnce()
                val key = (apiKeyOverride ?: s.geminiApiKey).trim()
                require(key.isNotBlank()) { "Enter your Gemini API key first." }

                val req = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=100")
                    .header("x-goog-api-key", key)
                    .header("Accept", "application/json")
                    .get()
                    .build()

                val models = httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("Gemini models fetch failed (HTTP ${resp.code})")
                    val root = JSONObject(resp.body?.string().orEmpty())
                    val arr = root.optJSONArray("models") ?: JSONArray()
                    val list = mutableListOf<RemoteModelOption>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val methods = o.optJSONArray("supportedGenerationMethods")
                        var supportsGen = false
                        if (methods != null) {
                            for (j in 0 until methods.length()) {
                                if (methods.optString(j) == "generateContent") {
                                    supportsGen = true
                                    break
                                }
                            }
                        }
                        if (!supportsGen) continue
                        val rawName = o.optString("name", "").removePrefix("models/").trim()
                        if (rawName.isBlank() || rawName.contains("embedding", ignoreCase = true)) continue
                        val display = o.optString("displayName", rawName).ifBlank { rawName }
                        val desc = o.optString("description", "").take(90)
                        list.add(RemoteModelOption(id = rawName, displayName = display, description = desc))
                    }
                    list.sortedByDescending { it.id.contains("flash", ignoreCase = true) }
                }

                require(models.isNotEmpty()) { "No generateContent models found for this Gemini key." }
                val serialized = AppSettings.serializeModelList(models)
                settingsRepo.update { cur ->
                    val currentId = cur.geminiModelId.takeIf { id -> id.isNotBlank() && models.any { it.id == id } }
                    val picked = currentId ?: models.first().id
                    cur.copy(
                        geminiApiKey = key,
                        cachedGeminiModelsJson = serialized,
                        geminiModelId = picked
                    )
                }
                models
            }
        }

    suspend fun fetchGroqModels(apiKeyOverride: String? = null): Result<List<RemoteModelOption>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val s = settingsRepo.getSettingsOnce()
                val key = (apiKeyOverride ?: s.groqApiKey).trim()
                require(key.isNotBlank()) { "Enter your Groq API key first." }

                val req = Request.Builder()
                    .url("https://api.groq.com/openai/v1/models")
                    .header("Authorization", "Bearer $key")
                    .header("Accept", "application/json")
                    .get()
                    .build()

                val models = httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("Groq models fetch failed (HTTP ${resp.code})")
                    parseOpenAiModelsPayload(resp.body?.string().orEmpty(), excludeAudio = true)
                }

                require(models.isNotEmpty()) { "No chat models found on Groq." }
                val serialized = AppSettings.serializeModelList(models)
                settingsRepo.update { cur ->
                    val currentId = cur.groqModelId.takeIf { id -> id.isNotBlank() && models.any { it.id == id } }
                    val picked = currentId ?: models.first().id
                    cur.copy(
                        groqApiKey = key,
                        cachedGroqModelsJson = serialized,
                        groqModelId = picked
                    )
                }
                models
            }
        }

    suspend fun fetchCustomModels(
        baseUrlOverride: String? = null,
        apiKeyOverride: String? = null
    ): Result<List<RemoteModelOption>> = withContext(Dispatchers.IO) {
        runCatching {
            val s = settingsRepo.getSettingsOnce()
            val base = (baseUrlOverride ?: s.customBaseUrl).trim().trimEnd('/')
            val key = (apiKeyOverride ?: s.customApiKey).trim()
            require(base.isNotBlank()) { "Enter a Custom Base URL first." }
            val endpoint = if (base.endsWith("/models")) base else "$base/models"

            val reqBuilder = Request.Builder()
                .url(endpoint)
                .header("Accept", "application/json")
                .get()
            if (key.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $key")
            }

            val models = httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) error("Provider models fetch failed (HTTP ${resp.code})")
                parseOpenAiModelsPayload(resp.body?.string().orEmpty(), excludeAudio = false).take(60)
            }

            require(models.isNotEmpty()) { "No models returned by $endpoint" }
            val serialized = AppSettings.serializeModelList(models)
            settingsRepo.update { cur ->
                val currentId = cur.customModelId.takeIf { id -> id.isNotBlank() && models.any { it.id == id } }
                val picked = currentId ?: models.first().id
                cur.copy(
                    customBaseUrl = base,
                    customApiKey = key,
                    cachedCustomModelsJson = serialized,
                    customModelId = picked
                )
            }
            models
        }
    }

    private fun parseOpenAiModelsPayload(body: String, excludeAudio: Boolean): List<RemoteModelOption> {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("data") ?: root.optJSONArray("models") ?: return emptyList()
        val list = mutableListOf<RemoteModelOption>()
        val seen = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "").trim()
            if (id.isBlank() || !seen.add(id)) continue
            val lower = id.lowercase(Locale.US)
            if (excludeAudio && (lower.contains("whisper") || lower.contains("tts") || lower.contains("playai") || lower.contains("guard"))) {
                continue
            }
            val owner = o.optString("owned_by", "")
            list.add(RemoteModelOption(id = id, displayName = id, description = owner))
        }
        return list
    }
}
