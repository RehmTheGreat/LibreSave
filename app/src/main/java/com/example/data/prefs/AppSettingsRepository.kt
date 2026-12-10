package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.local.LibreSaveDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "libresave_settings")

enum class ThemeMode { SYSTEM, DARK, LIGHT }
enum class AccentPalette { SAGE, SLATE, AMBER, CORAL }

data class RemoteModelOption(
    val id: String,
    val displayName: String = id,
    val description: String = "",
    val isDefault: Boolean = false
)

enum class AiProviderType(val displayName: String) {
    GEMINI_BYOK("Gemini"),
    GROQ_BYOK("Groq"),
    CHATGPT_OAUTH("ChatGPT"),
    CUSTOM_OPENAI("Custom Provider"),
    LOCAL_GGUF("On-Device");

    companion object {
        fun fromStored(value: String?): AiProviderType {
            if (value == null) return GEMINI_BYOK
            return when (value) {
                "LOCAL_MEDIAPIPE", "LOCAL_LLAMA_SERVER" -> LOCAL_GGUF
                else -> runCatching { valueOf(value) }.getOrDefault(GEMINI_BYOK)
            }
        }
    }
}

data class AppSettings(
    // UI & Budgeting
    val themeMode: ThemeMode = ThemeMode.DARK,
    val useDynamicColor: Boolean = true,
    val amoledBlack: Boolean = false,
    val accentPalette: AccentPalette = AccentPalette.SAGE,
    val compactMode: Boolean = false,
    val currencySymbol: String = detectDefaultCurrencySymbol(),
    val monthlyCapMinor: Long = 200_000L,

    // Agent Chat Display & Typography Customization
    val showMessageTimestamps: Boolean = false,
    val showTokenSpeed: Boolean = false,
    val appFontScale: Float = 1.0f,
    val agentFontSizeSp: Float = 16f,

    // Unified Notification Channel Toggles
    val notifyDownloads: Boolean = true,
    val notifyLiveTransactions: Boolean = true,
    val notifyBudgetAndSubs: Boolean = true,
    val notifyUpdates: Boolean = true,
    val notifyReviewDigest: Boolean = false,
    val lastCap80AlertMonth: String = "",
    val lastCap100AlertMonth: String = "",

    // Automatic Bank Capture
    val autoCaptureNotifications: Boolean = true,
    val autoCaptureSms: Boolean = true,
    val watchedPackages: Set<String> = emptySet(),

    // AI Model Picker & BYOK / Codex Credentials (NO hardcoded ChatGPT model list)
    val activeProvider: AiProviderType = AiProviderType.GEMINI_BYOK,
    val geminiApiKey: String = "",
    val geminiModelId: String = "",
    val groqApiKey: String = "",
    val groqModelId: String = "",
    val chatGptAccessToken: String = "",
    val chatGptRefreshToken: String = "",
    val chatGptAccountId: String = "",
    val chatGptAccountLabel: String = "",
    val chatGptModelId: String = "",
    val customProviderName: String = "Custom OpenAI",
    val customBaseUrl: String = "https://openrouter.ai/api/v1",
    val customApiKey: String = "",
    val customModelId: String = "",

    // Dynamically fetched live model catalogs (serialized JSON arrays)
    val cachedChatGptModelsJson: String = "[]",
    val cachedGeminiModelsJson: String = "[]",
    val cachedGroqModelsJson: String = "[]",
    val cachedCustomModelsJson: String = "[]",

    // On-device Native GGUF Inference
    val activeLocalModelId: String = LibreSaveDatabase.MODEL_LFM3_ID,
    val localCpuThreads: Int = defaultCpuThreads(),
    val localIdleUnloadSeconds: Int = 90,
    val localMaxTokens: Int = 1024,
    val localTemperature: Float = 0.25f,

    // 16-Digit Account Backup (auto-connected to libresave.rehmthegreat.me)
    val serverBaseUrl: String = DEFAULT_SERVER_URL,
    val accountNumber16: String = "",
    val lastServerSyncMillis: Long = 0L,
    val autoBackupEnabled: Boolean = false,
    val lastBackupError: String = "",

    // Subscriptions auto-detection dismissals
    val dismissedSubPatterns: Set<String> = emptySet(),

    // In-App GitHub Release Auto-Updater
    val autoCheckUpdates: Boolean = true,
    val lastUpdateCheckMillis: Long = 0L,
    val latestKnownVersion: String = "",
    val latestReleaseUrl: String = "",
    val latestReleaseApkUrl: String = "",
    val latestReleaseNotes: String = ""
) {
    val cachedChatGptModels: List<RemoteModelOption>
        get() = parseModelList(cachedChatGptModelsJson)

    val cachedGeminiModels: List<RemoteModelOption>
        get() = parseModelList(cachedGeminiModelsJson)

    val cachedGroqModels: List<RemoteModelOption>
        get() = parseModelList(cachedGroqModelsJson)

    val cachedCustomModels: List<RemoteModelOption>
        get() = parseModelList(cachedCustomModelsJson)

    companion object {
        const val DEFAULT_SERVER_URL = "https://libresave.rehmthegreat.me"

        fun defaultCpuThreads(): Int =
            (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 6)

        fun detectDefaultCurrencySymbol(locale: java.util.Locale = java.util.Locale.getDefault()): String {
            val code = runCatching { java.util.Currency.getInstance(locale).currencyCode }.getOrNull()
            return when (code) {
                "PKR" -> "Rs"
                "INR" -> "₹"
                "EUR" -> "€"
                "GBP" -> "£"
                "JPY", "CNY" -> "¥"
                "AED" -> "AED"
                "SAR" -> "SAR"
                else -> "$"
            }
        }

        private val legacyStaleChatGptIds = setOf(
            "gpt-4o-mini",
            "gpt-5.4-mini",
            "gpt-5.4"
        )

        fun cleanChatGptModelId(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            return if (trimmed in legacyStaleChatGptIds) "" else trimmed
        }

        fun serializeModelList(models: List<RemoteModelOption>): String {
            val arr = JSONArray()
            models.forEach { m ->
                arr.put(JSONObject().apply {
                    put("id", m.id)
                    put("displayName", m.displayName)
                    put("description", m.description)
                    put("isDefault", m.isDefault)
                })
            }
            return arr.toString()
        }

        fun parseModelList(json: String): List<RemoteModelOption> {
            if (json.isBlank() || json == "[]") return emptyList()
            return runCatching {
                val arr = JSONArray(json)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("id", "").trim()
                        if (id.isNotBlank()) {
                            add(
                                RemoteModelOption(
                                    id = id,
                                    displayName = o.optString("displayName", id).ifBlank { id },
                                    description = o.optString("description", ""),
                                    isDefault = o.optBoolean("isDefault", false)
                                )
                            )
                        }
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}

class AppSettingsRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val AMOLED_BLACK = booleanPreferencesKey("amoled_black")
        val ACCENT_PALETTE = stringPreferencesKey("accent_palette")
        val COMPACT_MODE = booleanPreferencesKey("compact_mode")
        val CURRENCY_SYMBOL = stringPreferencesKey("currency_symbol")
        val MONTHLY_CAP_MINOR = longPreferencesKey("monthly_cap_minor")

        val SHOW_MESSAGE_TIMESTAMPS = booleanPreferencesKey("show_message_timestamps")
        val SHOW_TOKEN_SPEED = booleanPreferencesKey("show_token_speed")
        val APP_FONT_SCALE = floatPreferencesKey("app_font_scale")
        val AGENT_FONT_SIZE_SP = floatPreferencesKey("agent_font_size_sp")

        val NOTIFY_DOWNLOADS = booleanPreferencesKey("notify_downloads")
        val NOTIFY_LIVE_TX = booleanPreferencesKey("notify_live_tx")
        val NOTIFY_BUDGET_SUBS = booleanPreferencesKey("notify_budget_subs")
        val NOTIFY_UPDATES = booleanPreferencesKey("notify_updates")
        val NOTIFY_REVIEW_DIGEST = booleanPreferencesKey("notify_review_digest")
        val LAST_CAP_80_MONTH = stringPreferencesKey("last_cap_80_month")
        val LAST_CAP_100_MONTH = stringPreferencesKey("last_cap_100_month")

        val AUTO_CAPTURE_NOTIF = booleanPreferencesKey("auto_capture_notif")
        val AUTO_CAPTURE_SMS = booleanPreferencesKey("auto_capture_sms")
        val WATCHED_PACKAGES = stringSetPreferencesKey("watched_packages")

        val ACTIVE_PROVIDER = stringPreferencesKey("active_provider")
        val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
        val GEMINI_MODEL_ID = stringPreferencesKey("gemini_model_id")
        val GROQ_API_KEY = stringPreferencesKey("groq_api_key")
        val GROQ_MODEL_ID = stringPreferencesKey("groq_model_id")
        val CHATGPT_ACCESS_TOKEN = stringPreferencesKey("chatgpt_access_token")
        val CHATGPT_REFRESH_TOKEN = stringPreferencesKey("chatgpt_refresh_token")
        val CHATGPT_ACCOUNT_ID = stringPreferencesKey("chatgpt_account_id")
        val CHATGPT_ACCOUNT_LABEL = stringPreferencesKey("chatgpt_account_label")
        val CHATGPT_MODEL_ID = stringPreferencesKey("chatgpt_model_id")
        val CUSTOM_PROVIDER_NAME = stringPreferencesKey("custom_provider_name")
        val CUSTOM_BASE_URL = stringPreferencesKey("custom_base_url")
        val CUSTOM_API_KEY = stringPreferencesKey("custom_api_key")
        val CUSTOM_MODEL_ID = stringPreferencesKey("custom_model_id")

        val CACHED_CHATGPT_MODELS = stringPreferencesKey("cached_chatgpt_models")
        val CACHED_GEMINI_MODELS = stringPreferencesKey("cached_gemini_models")
        val CACHED_GROQ_MODELS = stringPreferencesKey("cached_groq_models")
        val CACHED_CUSTOM_MODELS = stringPreferencesKey("cached_custom_models")

        val ACTIVE_LOCAL_MODEL_ID = stringPreferencesKey("active_local_model_id")
        val LOCAL_CPU_THREADS = intPreferencesKey("local_cpu_threads")
        val LOCAL_IDLE_UNLOAD_SEC = intPreferencesKey("local_idle_unload_sec")
        val LOCAL_MAX_TOKENS = intPreferencesKey("local_max_tokens")
        val LOCAL_TEMPERATURE = floatPreferencesKey("local_temperature")

        val ACCOUNT_NUMBER_16 = stringPreferencesKey("account_number_16")
        val LAST_SERVER_SYNC = longPreferencesKey("last_server_sync")
        val AUTO_BACKUP_ENABLED = booleanPreferencesKey("auto_backup_enabled")
        val LAST_BACKUP_ERROR = stringPreferencesKey("last_backup_error")

        val DISMISSED_SUB_PATTERNS = stringSetPreferencesKey("dismissed_sub_patterns")

        val AUTO_CHECK_UPDATES = booleanPreferencesKey("auto_check_updates")
        val LAST_UPDATE_CHECK = longPreferencesKey("last_update_check")
        val LATEST_KNOWN_VERSION = stringPreferencesKey("latest_known_version")
        val LATEST_RELEASE_URL = stringPreferencesKey("latest_release_url")
        val LATEST_RELEASE_APK_URL = stringPreferencesKey("latest_release_apk_url")
        val LATEST_RELEASE_NOTES = stringPreferencesKey("latest_release_notes")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        fromPreferences(prefs)
    }

    private fun fromPreferences(prefs: Preferences): AppSettings {
        val storedLocalId = prefs[Keys.ACTIVE_LOCAL_MODEL_ID]
        val cleanLocalId = if (storedLocalId.isNullOrBlank() || storedLocalId in LibreSaveDatabase.legacyLocalModelIds) {
            LibreSaveDatabase.MODEL_LFM3_ID
        } else {
            storedLocalId
        }
        val cleanChatGptModel = AppSettings.cleanChatGptModelId(prefs[Keys.CHATGPT_MODEL_ID])

        return AppSettings(
            themeMode = prefs[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.DARK,
            useDynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: true,
            amoledBlack = prefs[Keys.AMOLED_BLACK] ?: false,
            accentPalette = prefs[Keys.ACCENT_PALETTE]?.let { runCatching { AccentPalette.valueOf(it) }.getOrNull() } ?: AccentPalette.SAGE,
            compactMode = prefs[Keys.COMPACT_MODE] ?: false,
            currencySymbol = prefs[Keys.CURRENCY_SYMBOL] ?: AppSettings.detectDefaultCurrencySymbol(),
            monthlyCapMinor = prefs[Keys.MONTHLY_CAP_MINOR] ?: 200_000L,

            showMessageTimestamps = prefs[Keys.SHOW_MESSAGE_TIMESTAMPS] ?: false,
            showTokenSpeed = prefs[Keys.SHOW_TOKEN_SPEED] ?: false,
            appFontScale = (prefs[Keys.APP_FONT_SCALE] ?: 1.0f).coerceIn(0.85f, 1.35f),
            agentFontSizeSp = (prefs[Keys.AGENT_FONT_SIZE_SP] ?: 16f).coerceIn(14f, 22f),

            notifyDownloads = prefs[Keys.NOTIFY_DOWNLOADS] ?: true,
            notifyLiveTransactions = prefs[Keys.NOTIFY_LIVE_TX] ?: true,
            notifyBudgetAndSubs = prefs[Keys.NOTIFY_BUDGET_SUBS] ?: true,
            notifyUpdates = prefs[Keys.NOTIFY_UPDATES] ?: true,
            notifyReviewDigest = prefs[Keys.NOTIFY_REVIEW_DIGEST] ?: false,
            lastCap80AlertMonth = prefs[Keys.LAST_CAP_80_MONTH] ?: "",
            lastCap100AlertMonth = prefs[Keys.LAST_CAP_100_MONTH] ?: "",

            autoCaptureNotifications = prefs[Keys.AUTO_CAPTURE_NOTIF] ?: true,
            autoCaptureSms = prefs[Keys.AUTO_CAPTURE_SMS] ?: true,
            watchedPackages = prefs[Keys.WATCHED_PACKAGES] ?: emptySet(),

            activeProvider = AiProviderType.fromStored(prefs[Keys.ACTIVE_PROVIDER]),
            geminiApiKey = prefs[Keys.GEMINI_API_KEY] ?: "",
            geminiModelId = prefs[Keys.GEMINI_MODEL_ID] ?: "",
            groqApiKey = prefs[Keys.GROQ_API_KEY] ?: "",
            groqModelId = prefs[Keys.GROQ_MODEL_ID] ?: "",
            chatGptAccessToken = prefs[Keys.CHATGPT_ACCESS_TOKEN] ?: "",
            chatGptRefreshToken = prefs[Keys.CHATGPT_REFRESH_TOKEN] ?: "",
            chatGptAccountId = prefs[Keys.CHATGPT_ACCOUNT_ID] ?: "",
            chatGptAccountLabel = prefs[Keys.CHATGPT_ACCOUNT_LABEL] ?: "",
            chatGptModelId = cleanChatGptModel,
            customProviderName = prefs[Keys.CUSTOM_PROVIDER_NAME] ?: "Custom OpenAI",
            customBaseUrl = prefs[Keys.CUSTOM_BASE_URL] ?: "https://openrouter.ai/api/v1",
            customApiKey = prefs[Keys.CUSTOM_API_KEY] ?: "",
            customModelId = prefs[Keys.CUSTOM_MODEL_ID] ?: "",

            cachedChatGptModelsJson = prefs[Keys.CACHED_CHATGPT_MODELS] ?: "[]",
            cachedGeminiModelsJson = prefs[Keys.CACHED_GEMINI_MODELS] ?: "[]",
            cachedGroqModelsJson = prefs[Keys.CACHED_GROQ_MODELS] ?: "[]",
            cachedCustomModelsJson = prefs[Keys.CACHED_CUSTOM_MODELS] ?: "[]",

            activeLocalModelId = cleanLocalId,
            localCpuThreads = (prefs[Keys.LOCAL_CPU_THREADS] ?: AppSettings.defaultCpuThreads()).coerceIn(2, 8),
            localIdleUnloadSeconds = (prefs[Keys.LOCAL_IDLE_UNLOAD_SEC] ?: 90).coerceIn(30, 300),
            localMaxTokens = prefs[Keys.LOCAL_MAX_TOKENS] ?: 1024,
            localTemperature = prefs[Keys.LOCAL_TEMPERATURE] ?: 0.25f,

            serverBaseUrl = AppSettings.DEFAULT_SERVER_URL,
            accountNumber16 = prefs[Keys.ACCOUNT_NUMBER_16] ?: "",
            lastServerSyncMillis = prefs[Keys.LAST_SERVER_SYNC] ?: 0L,
            autoBackupEnabled = prefs[Keys.AUTO_BACKUP_ENABLED] ?: false,
            lastBackupError = prefs[Keys.LAST_BACKUP_ERROR] ?: "",

            dismissedSubPatterns = prefs[Keys.DISMISSED_SUB_PATTERNS] ?: emptySet(),

            autoCheckUpdates = prefs[Keys.AUTO_CHECK_UPDATES] ?: true,
            lastUpdateCheckMillis = prefs[Keys.LAST_UPDATE_CHECK] ?: 0L,
            latestKnownVersion = prefs[Keys.LATEST_KNOWN_VERSION] ?: "",
            latestReleaseUrl = prefs[Keys.LATEST_RELEASE_URL] ?: "",
            latestReleaseApkUrl = prefs[Keys.LATEST_RELEASE_APK_URL] ?: "",
            latestReleaseNotes = prefs[Keys.LATEST_RELEASE_NOTES] ?: ""
        )
    }

    private fun writeToPreferences(prefs: MutablePreferences, s: AppSettings) {
        prefs[Keys.THEME_MODE] = s.themeMode.name
        prefs[Keys.DYNAMIC_COLOR] = s.useDynamicColor
        prefs[Keys.AMOLED_BLACK] = s.amoledBlack
        prefs[Keys.ACCENT_PALETTE] = s.accentPalette.name
        prefs[Keys.COMPACT_MODE] = s.compactMode
        prefs[Keys.CURRENCY_SYMBOL] = s.currencySymbol
        prefs[Keys.MONTHLY_CAP_MINOR] = s.monthlyCapMinor

        prefs[Keys.SHOW_MESSAGE_TIMESTAMPS] = s.showMessageTimestamps
        prefs[Keys.SHOW_TOKEN_SPEED] = s.showTokenSpeed
        prefs[Keys.APP_FONT_SCALE] = s.appFontScale.coerceIn(0.85f, 1.35f)
        prefs[Keys.AGENT_FONT_SIZE_SP] = s.agentFontSizeSp.coerceIn(14f, 22f)

        prefs[Keys.NOTIFY_DOWNLOADS] = s.notifyDownloads
        prefs[Keys.NOTIFY_LIVE_TX] = s.notifyLiveTransactions
        prefs[Keys.NOTIFY_BUDGET_SUBS] = s.notifyBudgetAndSubs
        prefs[Keys.NOTIFY_UPDATES] = s.notifyUpdates
        prefs[Keys.NOTIFY_REVIEW_DIGEST] = s.notifyReviewDigest
        prefs[Keys.LAST_CAP_80_MONTH] = s.lastCap80AlertMonth
        prefs[Keys.LAST_CAP_100_MONTH] = s.lastCap100AlertMonth

        prefs[Keys.AUTO_CAPTURE_NOTIF] = s.autoCaptureNotifications
        prefs[Keys.AUTO_CAPTURE_SMS] = s.autoCaptureSms
        prefs[Keys.WATCHED_PACKAGES] = s.watchedPackages

        prefs[Keys.ACTIVE_PROVIDER] = s.activeProvider.name
        prefs[Keys.GEMINI_API_KEY] = s.geminiApiKey
        prefs[Keys.GEMINI_MODEL_ID] = s.geminiModelId
        prefs[Keys.GROQ_API_KEY] = s.groqApiKey
        prefs[Keys.GROQ_MODEL_ID] = s.groqModelId
        prefs[Keys.CHATGPT_ACCESS_TOKEN] = s.chatGptAccessToken
        prefs[Keys.CHATGPT_REFRESH_TOKEN] = s.chatGptRefreshToken
        prefs[Keys.CHATGPT_ACCOUNT_ID] = s.chatGptAccountId
        prefs[Keys.CHATGPT_ACCOUNT_LABEL] = s.chatGptAccountLabel
        prefs[Keys.CHATGPT_MODEL_ID] = s.chatGptModelId
        prefs[Keys.CUSTOM_PROVIDER_NAME] = s.customProviderName
        prefs[Keys.CUSTOM_BASE_URL] = s.customBaseUrl
        prefs[Keys.CUSTOM_API_KEY] = s.customApiKey
        prefs[Keys.CUSTOM_MODEL_ID] = s.customModelId

        prefs[Keys.CACHED_CHATGPT_MODELS] = s.cachedChatGptModelsJson
        prefs[Keys.CACHED_GEMINI_MODELS] = s.cachedGeminiModelsJson
        prefs[Keys.CACHED_GROQ_MODELS] = s.cachedGroqModelsJson
        prefs[Keys.CACHED_CUSTOM_MODELS] = s.cachedCustomModelsJson

        prefs[Keys.ACTIVE_LOCAL_MODEL_ID] = s.activeLocalModelId
        prefs[Keys.LOCAL_CPU_THREADS] = s.localCpuThreads
        prefs[Keys.LOCAL_IDLE_UNLOAD_SEC] = s.localIdleUnloadSeconds
        prefs[Keys.LOCAL_MAX_TOKENS] = s.localMaxTokens
        prefs[Keys.LOCAL_TEMPERATURE] = s.localTemperature

        prefs[Keys.ACCOUNT_NUMBER_16] = s.accountNumber16
        prefs[Keys.LAST_SERVER_SYNC] = s.lastServerSyncMillis
        prefs[Keys.AUTO_BACKUP_ENABLED] = s.autoBackupEnabled
        prefs[Keys.LAST_BACKUP_ERROR] = s.lastBackupError

        prefs[Keys.DISMISSED_SUB_PATTERNS] = s.dismissedSubPatterns

        prefs[Keys.AUTO_CHECK_UPDATES] = s.autoCheckUpdates
        prefs[Keys.LAST_UPDATE_CHECK] = s.lastUpdateCheckMillis
        prefs[Keys.LATEST_KNOWN_VERSION] = s.latestKnownVersion
        prefs[Keys.LATEST_RELEASE_URL] = s.latestReleaseUrl
        prefs[Keys.LATEST_RELEASE_APK_URL] = s.latestReleaseApkUrl
        prefs[Keys.LATEST_RELEASE_NOTES] = s.latestReleaseNotes
    }

    suspend fun getSettingsOnce(): AppSettings = settingsFlow.first()

    /**
     * Atomically reads current preferences and writes the transformed state inside a single
     * DataStore transaction so concurrent callers never lose updates.
     */
    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { prefs ->
            val current = fromPreferences(prefs)
            val updated = transform(current)
            writeToPreferences(prefs, updated)
        }
    }

    suspend fun saveAll(s: AppSettings) {
        context.dataStore.edit { prefs ->
            writeToPreferences(prefs, s)
        }
    }
}

