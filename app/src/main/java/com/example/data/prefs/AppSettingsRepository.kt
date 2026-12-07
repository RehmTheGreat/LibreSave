package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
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

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "libresave_settings")

enum class ThemeMode { SYSTEM, DARK, LIGHT }
enum class AccentPalette { SAGE, SLATE, AMBER, CORAL }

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
    val currencySymbol: String = "$",
    val monthlyCapMinor: Long = 200_000L, // $2,000.00 default

    // Automatic Bank Capture
    val autoCaptureNotifications: Boolean = true,
    val autoCaptureSms: Boolean = true,
    val watchedPackages: Set<String> = emptySet(),

    // AI Model Picker & BYOK / Codex Credentials
    val activeProvider: AiProviderType = AiProviderType.GEMINI_BYOK,
    val geminiApiKey: String = "",
    val geminiModelId: String = "gemini-3.5-flash-lite",
    val groqApiKey: String = "",
    val groqModelId: String = "qwen3.8-27b",
    val chatGptAccessToken: String = "",
    val chatGptRefreshToken: String = "",
    val chatGptAccountId: String = "",
    val chatGptAccountLabel: String = "",
    val chatGptModelId: String = "gpt-6-luna",
    val customProviderName: String = "Custom OpenAI",
    val customBaseUrl: String = "https://openrouter.ai/api/v1",
    val customApiKey: String = "",
    val customModelId: String = "qwen/qwen3-32b",

    // On-device Native GGUF Inference
    val activeLocalModelId: String = LibreSaveDatabase.MODEL_LFM3_ID,
    val localCpuThreads: Int = 4,
    val localIdleUnloadSeconds: Int = 90,
    val localMaxTokens: Int = 1024,
    val localTemperature: Float = 0.25f,

    // 16-Digit Account Backup (auto-connected to libresave.rehmthegreat.me)
    val serverBaseUrl: String = DEFAULT_SERVER_URL,
    val accountNumber16: String = "",
    val lastServerSyncMillis: Long = 0L,
    val autoBackupEnabled: Boolean = false
) {
    companion object {
        const val DEFAULT_SERVER_URL = "https://libresave.rehmthegreat.me"
        val CHATGPT_MODELS = listOf(
            "gpt-6-luna" to "Free & Paid",
            "gpt-5.4-mini" to "Plus / Pro",
            "gpt-5.4" to "Plus / Pro",
            "o3" to "Plus / Pro"
        )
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

        val ACTIVE_LOCAL_MODEL_ID = stringPreferencesKey("active_local_model_id")
        val LOCAL_CPU_THREADS = intPreferencesKey("local_cpu_threads")
        val LOCAL_IDLE_UNLOAD_SEC = intPreferencesKey("local_idle_unload_sec")
        val LOCAL_MAX_TOKENS = intPreferencesKey("local_max_tokens")
        val LOCAL_TEMPERATURE = floatPreferencesKey("local_temperature")

        val ACCOUNT_NUMBER_16 = stringPreferencesKey("account_number_16")
        val LAST_SERVER_SYNC = longPreferencesKey("last_server_sync")
        val AUTO_BACKUP_ENABLED = booleanPreferencesKey("auto_backup_enabled")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val storedLocalId = prefs[Keys.ACTIVE_LOCAL_MODEL_ID]
        val cleanLocalId = if (storedLocalId.isNullOrBlank() || storedLocalId in LibreSaveDatabase.legacyLocalModelIds) {
            LibreSaveDatabase.MODEL_LFM3_ID
        } else {
            storedLocalId
        }
        val storedChatGptModel = prefs[Keys.CHATGPT_MODEL_ID]
        val cleanChatGptModel = if (storedChatGptModel.isNullOrBlank() || storedChatGptModel == "gpt-4o-mini") {
            "gpt-6-luna"
        } else {
            storedChatGptModel
        }

        AppSettings(
            themeMode = prefs[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.DARK,
            useDynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: true,
            amoledBlack = prefs[Keys.AMOLED_BLACK] ?: false,
            accentPalette = prefs[Keys.ACCENT_PALETTE]?.let { runCatching { AccentPalette.valueOf(it) }.getOrNull() } ?: AccentPalette.SAGE,
            compactMode = prefs[Keys.COMPACT_MODE] ?: false,
            currencySymbol = prefs[Keys.CURRENCY_SYMBOL] ?: "$",
            monthlyCapMinor = prefs[Keys.MONTHLY_CAP_MINOR] ?: 200_000L,

            autoCaptureNotifications = prefs[Keys.AUTO_CAPTURE_NOTIF] ?: true,
            autoCaptureSms = prefs[Keys.AUTO_CAPTURE_SMS] ?: true,
            watchedPackages = prefs[Keys.WATCHED_PACKAGES] ?: emptySet(),

            activeProvider = AiProviderType.fromStored(prefs[Keys.ACTIVE_PROVIDER]),
            geminiApiKey = prefs[Keys.GEMINI_API_KEY] ?: "",
            geminiModelId = prefs[Keys.GEMINI_MODEL_ID] ?: "gemini-3.5-flash-lite",
            groqApiKey = prefs[Keys.GROQ_API_KEY] ?: "",
            groqModelId = prefs[Keys.GROQ_MODEL_ID] ?: "qwen3.8-27b",
            chatGptAccessToken = prefs[Keys.CHATGPT_ACCESS_TOKEN] ?: "",
            chatGptRefreshToken = prefs[Keys.CHATGPT_REFRESH_TOKEN] ?: "",
            chatGptAccountId = prefs[Keys.CHATGPT_ACCOUNT_ID] ?: "",
            chatGptAccountLabel = prefs[Keys.CHATGPT_ACCOUNT_LABEL] ?: "",
            chatGptModelId = cleanChatGptModel,
            customProviderName = prefs[Keys.CUSTOM_PROVIDER_NAME] ?: "Custom OpenAI",
            customBaseUrl = prefs[Keys.CUSTOM_BASE_URL] ?: "https://openrouter.ai/api/v1",
            customApiKey = prefs[Keys.CUSTOM_API_KEY] ?: "",
            customModelId = prefs[Keys.CUSTOM_MODEL_ID] ?: "qwen/qwen3-32b",

            activeLocalModelId = cleanLocalId,
            localCpuThreads = (prefs[Keys.LOCAL_CPU_THREADS] ?: 4).coerceIn(2, 8),
            localIdleUnloadSeconds = (prefs[Keys.LOCAL_IDLE_UNLOAD_SEC] ?: 90).coerceIn(30, 300),
            localMaxTokens = prefs[Keys.LOCAL_MAX_TOKENS] ?: 1024,
            localTemperature = prefs[Keys.LOCAL_TEMPERATURE] ?: 0.25f,

            serverBaseUrl = AppSettings.DEFAULT_SERVER_URL,
            accountNumber16 = prefs[Keys.ACCOUNT_NUMBER_16] ?: "",
            lastServerSyncMillis = prefs[Keys.LAST_SERVER_SYNC] ?: 0L,
            autoBackupEnabled = prefs[Keys.AUTO_BACKUP_ENABLED] ?: false
        )
    }

    suspend fun getSettingsOnce(): AppSettings = settingsFlow.first()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        val current = getSettingsOnce()
        val updated = transform(current)
        saveAll(updated)
    }

    suspend fun saveAll(s: AppSettings) {
        context.dataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = s.themeMode.name
            prefs[Keys.DYNAMIC_COLOR] = s.useDynamicColor
            prefs[Keys.AMOLED_BLACK] = s.amoledBlack
            prefs[Keys.ACCENT_PALETTE] = s.accentPalette.name
            prefs[Keys.COMPACT_MODE] = s.compactMode
            prefs[Keys.CURRENCY_SYMBOL] = s.currencySymbol
            prefs[Keys.MONTHLY_CAP_MINOR] = s.monthlyCapMinor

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

            prefs[Keys.ACTIVE_LOCAL_MODEL_ID] = s.activeLocalModelId
            prefs[Keys.LOCAL_CPU_THREADS] = s.localCpuThreads
            prefs[Keys.LOCAL_IDLE_UNLOAD_SEC] = s.localIdleUnloadSeconds
            prefs[Keys.LOCAL_MAX_TOKENS] = s.localMaxTokens
            prefs[Keys.LOCAL_TEMPERATURE] = s.localTemperature

            prefs[Keys.ACCOUNT_NUMBER_16] = s.accountNumber16
            prefs[Keys.LAST_SERVER_SYNC] = s.lastServerSyncMillis
            prefs[Keys.AUTO_BACKUP_ENABLED] = s.autoBackupEnabled
        }
    }
}
