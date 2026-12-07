package com.example.data.repository

import com.example.data.local.LibreSaveDatabase
import com.example.data.model.CategoryEntity
import com.example.data.model.ChatMessageEntity
import com.example.data.model.LocalModelEntity
import com.example.data.model.LocalRuntimeType
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.ModelDownloadStatus
import com.example.data.model.RawAlertEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TxSource
import com.example.data.model.TxType
import com.example.data.prefs.AccentPalette
import com.example.data.prefs.AiProviderType
import com.example.data.prefs.AppSettingsRepository
import com.example.data.prefs.ThemeMode
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LedgerRepository(
    private val db: LibreSaveDatabase,
    private val settingsRepo: AppSettingsRepository
) {
    val transactionsFlow: Flow<List<TransactionEntity>> = db.transactionDao().observeAll()
    val categoriesFlow: Flow<List<CategoryEntity>> = db.categoryDao().observeAll()
    val rulesFlow: Flow<List<MerchantRuleEntity>> = db.merchantRuleDao().observeAll()
    val alertsFlow: Flow<List<RawAlertEntity>> = db.rawAlertDao().observeRecent()
    val chatMessagesFlow: Flow<List<ChatMessageEntity>> = db.chatMessageDao().observeAll()
    val localModelsFlow: Flow<List<LocalModelEntity>> = db.localModelDao().observeAll()
    val needsReviewFlow: Flow<List<TransactionEntity>> = db.transactionDao().observeNeedsReview()

    suspend fun ensureSeeded() {
        if (db.categoryDao().getAllOnce().isEmpty()) {
            db.categoryDao().upsertAll(LibreSaveDatabase.defaultCategories)
        }
        // Cleanly migrate v1.0 MediaPipe/localhost presets to v0.1.1 native GGUF presets
        // without touching user's transactions, categories, rules, or custom imported GGUFs.
        val existingModels = db.localModelDao().getAllOnce()
        existingModels.forEach { m ->
            if (m.id in LibreSaveDatabase.legacyLocalModelIds) {
                db.localModelDao().deleteById(m.id)
            } else if (m.status == ModelDownloadStatus.DOWNLOADING) {
                // Recover interrupted downloads across app restarts
                db.localModelDao().updateDownloadState(m.id, ModelDownloadStatus.NOT_DOWNLOADED, 0, "", 0L)
            } else if (m.status == ModelDownloadStatus.READY && (m.localFilePath.isBlank() || !File(m.localFilePath).exists())) {
                db.localModelDao().updateDownloadState(m.id, ModelDownloadStatus.NOT_DOWNLOADED, 0, "", 0L)
            }
        }
        val remainingIds = db.localModelDao().getAllOnce().map { it.id }.toSet()
        val missingDefaults = LibreSaveDatabase.defaultLocalModels.filterNot { it.id in remainingIds }
        if (missingDefaults.isNotEmpty()) {
            db.localModelDao().upsertAll(missingDefaults)
        }
    }

    suspend fun addTransaction(
        amountMinor: Long,
        type: String,
        merchant: String,
        categoryId: String,
        note: String = "",
        rawDescription: String = "",
        timestampMillis: Long = System.currentTimeMillis(),
        source: String = TxSource.MANUAL,
        needsReview: Boolean = false,
        customDedupeHash: String? = null
    ): Long {
        val cleanedMerchant = merchant.trim().ifEmpty { "Unknown" }
        val hash = customDedupeHash ?: buildDedupeHash(
            amountMinor = amountMinor,
            type = type,
            merchant = cleanedMerchant,
            timestampMillis = timestampMillis,
            allowDuplicateManual = source == TxSource.MANUAL || source == TxSource.AGENT
        )
        val entity = TransactionEntity(
            amountMinor = amountMinor,
            type = type,
            merchant = cleanedMerchant,
            rawDescription = rawDescription,
            note = note.trim(),
            categoryId = categoryId,
            timestampMillis = timestampMillis,
            source = source,
            dedupeHash = hash,
            needsReview = needsReview
        )
        return db.transactionDao().insertIgnore(entity)
    }

    suspend fun updateTransaction(tx: TransactionEntity) = db.transactionDao().update(tx)

    suspend fun deleteTransaction(id: Long) = db.transactionDao().deleteById(id)

    suspend fun addCustomCategory(name: String, type: String, colorHex: Long, iconKey: String = "label") {
        val slug = name.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_").trim('_')
            .ifEmpty { "cat_${System.currentTimeMillis()}" }
        db.categoryDao().upsert(
            CategoryEntity(
                id = slug,
                name = name.trim(),
                iconKey = iconKey,
                colorHex = colorHex,
                type = type,
                isDefault = false
            )
        )
    }

    suspend fun findMatchingRule(merchantOrNarration: String): MerchantRuleEntity? {
        val normalized = normalizePattern(merchantOrNarration)
        if (normalized.isBlank()) return null
        val rules = db.merchantRuleDao().getAllOnce()
        return rules.firstOrNull { rule ->
            normalized.contains(rule.normalizedPattern) || rule.normalizedPattern.contains(normalized)
        }
    }

    suspend fun saveMerchantRuleAndApply(
        rawPattern: String,
        displayMerchant: String,
        categoryId: String,
        explanation: String = "",
        createdFrom: String = "AI_CLARIFY"
    ): Int {
        val normalized = normalizePattern(rawPattern)
        if (normalized.isBlank()) return 0
        db.merchantRuleDao().upsert(
            MerchantRuleEntity(
                normalizedPattern = normalized,
                displayMerchant = displayMerchant.trim().ifEmpty { rawPattern.trim() },
                categoryId = categoryId,
                explanation = explanation.trim(),
                createdFrom = createdFrom,
                updatedAt = System.currentTimeMillis()
            )
        )
        return db.transactionDao().recategorizeByPattern(
            pattern = rawPattern.trim(),
            displayMerchant = displayMerchant.trim().ifEmpty { rawPattern.trim() },
            categoryId = categoryId
        )
    }

    suspend fun deleteRule(id: Long) = db.merchantRuleDao().deleteById(id)

    suspend fun logRawAlert(alert: RawAlertEntity): Long = db.rawAlertDao().insert(alert)

    suspend fun updateAlertStatus(id: Long, status: String, linkedTxId: Long?) =
        db.rawAlertDao().updateStatus(id, status, linkedTxId)

    suspend fun clearAlerts() = db.rawAlertDao().clearAll()

    suspend fun addChatMessage(message: ChatMessageEntity): Long = db.chatMessageDao().insert(message)

    suspend fun updateChatActionState(id: Long, applied: Boolean, dismissed: Boolean) =
        db.chatMessageDao().updateActionState(id, applied, dismissed)

    suspend fun clearChat() = db.chatMessageDao().clearAll()

    suspend fun getAllTransactionsOnce(): List<TransactionEntity> = db.transactionDao().getAllOnce()
    suspend fun getAllCategoriesOnce(): List<CategoryEntity> = db.categoryDao().getAllOnce()
    suspend fun getAllRulesOnce(): List<MerchantRuleEntity> = db.merchantRuleDao().getAllOnce()
    suspend fun getAllLocalModelsOnce(): List<LocalModelEntity> = db.localModelDao().getAllOnce()
    suspend fun getLocalModelById(id: String): LocalModelEntity? = db.localModelDao().getById(id)

    suspend fun upsertLocalModel(model: LocalModelEntity) = db.localModelDao().upsert(model)
    suspend fun deleteLocalModel(id: String) = db.localModelDao().deleteById(id)

    suspend fun updateLocalModelDownload(
        id: String,
        status: String,
        progress: Int,
        filePath: String,
        sizeBytes: Long
    ) = db.localModelDao().updateDownloadState(id, status, progress, filePath, sizeBytes)

    suspend fun exportFullBackupJson(): String {
        val settings = settingsRepo.getSettingsOnce()
        val transactions = db.transactionDao().getAllOnce()
        val categories = db.categoryDao().getAllOnce()
        val rules = db.merchantRuleDao().getAllOnce()
        val localModels = db.localModelDao().getAllOnce()

        val root = JSONObject()
        root.put("schemaVersion", 2)
        root.put("app", "LibreSave")
        root.put("exportedAt", System.currentTimeMillis())

        val settingsObj = JSONObject().apply {
            put("themeMode", settings.themeMode.name)
            put("useDynamicColor", settings.useDynamicColor)
            put("amoledBlack", settings.amoledBlack)
            put("accentPalette", settings.accentPalette.name)
            put("compactMode", settings.compactMode)
            put("currencySymbol", settings.currencySymbol)
            put("monthlyCapMinor", settings.monthlyCapMinor)
            put("autoCaptureNotifications", settings.autoCaptureNotifications)
            put("autoCaptureSms", settings.autoCaptureSms)
            put("watchedPackages", JSONArray(settings.watchedPackages.toList()))
            put("activeProvider", settings.activeProvider.name)
            put("geminiApiKey", settings.geminiApiKey)
            put("geminiModelId", settings.geminiModelId)
            put("groqApiKey", settings.groqApiKey)
            put("groqModelId", settings.groqModelId)
            put("chatGptAccessToken", settings.chatGptAccessToken)
            put("chatGptRefreshToken", settings.chatGptRefreshToken)
            put("chatGptAccountId", settings.chatGptAccountId)
            put("chatGptAccountLabel", settings.chatGptAccountLabel)
            put("chatGptModelId", settings.chatGptModelId)
            put("customProviderName", settings.customProviderName)
            put("customBaseUrl", settings.customBaseUrl)
            put("customApiKey", settings.customApiKey)
            put("customModelId", settings.customModelId)
            put("activeLocalModelId", settings.activeLocalModelId)
            put("localCpuThreads", settings.localCpuThreads)
            put("localIdleUnloadSeconds", settings.localIdleUnloadSeconds)
            put("localMaxTokens", settings.localMaxTokens)
            put("localTemperature", settings.localTemperature.toDouble())
        }
        root.put("settings", settingsObj)

        val catsArr = JSONArray()
        categories.forEach { c ->
            catsArr.put(JSONObject().apply {
                put("id", c.id)
                put("name", c.name)
                put("iconKey", c.iconKey)
                put("colorHex", c.colorHex)
                put("type", c.type)
                put("isDefault", c.isDefault)
            })
        }
        root.put("categories", catsArr)

        val rulesArr = JSONArray()
        rules.forEach { r ->
            rulesArr.put(JSONObject().apply {
                put("normalizedPattern", r.normalizedPattern)
                put("displayMerchant", r.displayMerchant)
                put("categoryId", r.categoryId)
                put("explanation", r.explanation)
                put("createdFrom", r.createdFrom)
                put("matchCount", r.matchCount)
                put("updatedAt", r.updatedAt)
            })
        }
        root.put("merchantRules", rulesArr)

        val txArr = JSONArray()
        transactions.forEach { t ->
            txArr.put(JSONObject().apply {
                put("amountMinor", t.amountMinor)
                put("type", t.type)
                put("merchant", t.merchant)
                put("rawDescription", t.rawDescription)
                put("note", t.note)
                put("categoryId", t.categoryId)
                put("timestampMillis", t.timestampMillis)
                put("source", t.source)
                put("dedupeHash", t.dedupeHash)
                put("needsReview", t.needsReview)
            })
        }
        root.put("transactions", txArr)

        val modelsArr = JSONArray()
        localModels.forEach { m ->
            modelsArr.put(JSONObject().apply {
                put("id", m.id)
                put("displayName", m.displayName)
                put("variantTag", m.variantTag)
                put("quantization", m.quantization)
                put("runtimeType", m.runtimeType)
                put("modelIdentifier", m.modelIdentifier)
                put("downloadUrl", m.downloadUrl)
                put("notes", m.notes)
            })
        }
        root.put("localModels", modelsArr)

        return root.toString(2)
    }

    suspend fun importFullBackupJson(jsonText: String): RestoreSummary {
        val root = JSONObject(jsonText)
        var restoredTx = 0
        var restoredRules = 0

        val catsArr = root.optJSONArray("categories")
        if (catsArr != null && catsArr.length() > 0) {
            val cats = mutableListOf<CategoryEntity>()
            for (i in 0 until catsArr.length()) {
                val o = catsArr.getJSONObject(i)
                cats.add(
                    CategoryEntity(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        iconKey = o.optString("iconKey", "label"),
                        colorHex = o.optLong("colorHex", 0xFF64748BL),
                        type = o.optString("type", TxType.EXPENSE),
                        isDefault = o.optBoolean("isDefault", false)
                    )
                )
            }
            db.categoryDao().upsertAll(cats)
        }

        val rulesArr = root.optJSONArray("merchantRules")
        if (rulesArr != null) {
            val rules = mutableListOf<MerchantRuleEntity>()
            for (i in 0 until rulesArr.length()) {
                val o = rulesArr.getJSONObject(i)
                rules.add(
                    MerchantRuleEntity(
                        normalizedPattern = o.getString("normalizedPattern"),
                        displayMerchant = o.getString("displayMerchant"),
                        categoryId = o.getString("categoryId"),
                        explanation = o.optString("explanation", ""),
                        createdFrom = o.optString("createdFrom", "BACKUP"),
                        matchCount = o.optInt("matchCount", 1),
                        updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                    )
                )
            }
            db.merchantRuleDao().upsertAll(rules)
            restoredRules = rules.size
        }

        val txArr = root.optJSONArray("transactions")
        if (txArr != null) {
            val list = mutableListOf<TransactionEntity>()
            for (i in 0 until txArr.length()) {
                val o = txArr.getJSONObject(i)
                list.add(
                    TransactionEntity(
                        amountMinor = o.getLong("amountMinor"),
                        type = o.optString("type", TxType.EXPENSE),
                        merchant = o.getString("merchant"),
                        rawDescription = o.optString("rawDescription", ""),
                        note = o.optString("note", ""),
                        categoryId = o.optString("categoryId", "other"),
                        timestampMillis = o.optLong("timestampMillis", System.currentTimeMillis()),
                        source = o.optString("source", TxSource.MANUAL),
                        dedupeHash = o.getString("dedupeHash"),
                        needsReview = o.optBoolean("needsReview", false)
                    )
                )
            }
            val insertedIds = db.transactionDao().insertAllIgnore(list)
            restoredTx = insertedIds.count { it > 0L }
        }

        val modelsArr = root.optJSONArray("localModels")
        if (modelsArr != null) {
            for (i in 0 until modelsArr.length()) {
                val o = modelsArr.getJSONObject(i)
                val id = o.getString("id")
                if (id in LibreSaveDatabase.legacyLocalModelIds) continue
                val existing = db.localModelDao().getById(id)
                db.localModelDao().upsert(
                    LocalModelEntity(
                        id = id,
                        displayName = o.getString("displayName"),
                        variantTag = o.optString("variantTag", "Uncensored"),
                        quantization = o.optString("quantization", "4-bit Q4_K_M"),
                        runtimeType = LocalRuntimeType.NATIVE_GGUF,
                        modelIdentifier = o.optString("modelIdentifier", ""),
                        downloadUrl = o.optString("downloadUrl", ""),
                        localFilePath = existing?.localFilePath ?: "",
                        status = existing?.status ?: ModelDownloadStatus.NOT_DOWNLOADED,
                        progressPercent = existing?.progressPercent ?: 0,
                        fileSizeBytes = existing?.fileSizeBytes ?: 0L,
                        notes = o.optString("notes", "")
                    )
                )
            }
        }

        val s = root.optJSONObject("settings")
        if (s != null) {
            val watchedSet = mutableSetOf<String>()
            val watchedArr = s.optJSONArray("watchedPackages")
            if (watchedArr != null) {
                for (i in 0 until watchedArr.length()) {
                    watchedSet.add(watchedArr.getString(i))
                }
            }
            settingsRepo.update { current ->
                val restoredLocalId = s.optString("activeLocalModelId", current.activeLocalModelId)
                val safeLocalId = if (restoredLocalId in LibreSaveDatabase.legacyLocalModelIds) {
                    LibreSaveDatabase.MODEL_LFM3_ID
                } else {
                    restoredLocalId
                }
                current.copy(
                    themeMode = runCatching { ThemeMode.valueOf(s.optString("themeMode", current.themeMode.name)) }.getOrDefault(current.themeMode),
                    useDynamicColor = s.optBoolean("useDynamicColor", current.useDynamicColor),
                    amoledBlack = s.optBoolean("amoledBlack", current.amoledBlack),
                    accentPalette = runCatching { AccentPalette.valueOf(s.optString("accentPalette", current.accentPalette.name)) }.getOrDefault(current.accentPalette),
                    compactMode = s.optBoolean("compactMode", current.compactMode),
                    currencySymbol = s.optString("currencySymbol", current.currencySymbol),
                    monthlyCapMinor = s.optLong("monthlyCapMinor", current.monthlyCapMinor),
                    autoCaptureNotifications = s.optBoolean("autoCaptureNotifications", current.autoCaptureNotifications),
                    autoCaptureSms = s.optBoolean("autoCaptureSms", current.autoCaptureSms),
                    watchedPackages = if (watchedSet.isNotEmpty()) watchedSet else current.watchedPackages,
                    activeProvider = AiProviderType.fromStored(s.optString("activeProvider", current.activeProvider.name)),
                    geminiApiKey = s.optString("geminiApiKey", current.geminiApiKey),
                    geminiModelId = s.optString("geminiModelId", current.geminiModelId),
                    groqApiKey = s.optString("groqApiKey", current.groqApiKey),
                    groqModelId = s.optString("groqModelId", current.groqModelId),
                    chatGptAccessToken = s.optString("chatGptAccessToken", current.chatGptAccessToken),
                    chatGptRefreshToken = s.optString("chatGptRefreshToken", current.chatGptRefreshToken),
                    chatGptAccountId = s.optString("chatGptAccountId", current.chatGptAccountId),
                    chatGptAccountLabel = s.optString("chatGptAccountLabel", current.chatGptAccountLabel),
                    chatGptModelId = s.optString("chatGptModelId", current.chatGptModelId).ifBlank { "gpt-6-luna" },
                    customProviderName = s.optString("customProviderName", current.customProviderName),
                    customBaseUrl = s.optString("customBaseUrl", current.customBaseUrl),
                    customApiKey = s.optString("customApiKey", current.customApiKey),
                    customModelId = s.optString("customModelId", current.customModelId),
                    activeLocalModelId = safeLocalId,
                    localCpuThreads = s.optInt("localCpuThreads", current.localCpuThreads).coerceIn(2, 8),
                    localIdleUnloadSeconds = s.optInt("localIdleUnloadSeconds", current.localIdleUnloadSeconds).coerceIn(30, 300),
                    localMaxTokens = s.optInt("localMaxTokens", current.localMaxTokens),
                    localTemperature = s.optDouble("localTemperature", current.localTemperature.toDouble()).toFloat()
                )
            }
        }

        return RestoreSummary(
            transactionsImported = restoredTx,
            rulesRestored = restoredRules,
            settingsRestored = s != null
        )
    }

    suspend fun exportTransactionsCsv(): String {
        val txs = db.transactionDao().getAllOnce()
        val categories = db.categoryDao().getAllOnce().associateBy { it.id }
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val sb = StringBuilder()
        sb.appendLine("Date,Type,Amount,Merchant,Category,Source,Note")
        txs.forEach { tx ->
            val date = fmt.format(Date(tx.timestampMillis))
            val amt = String.format(Locale.US, "%.2f", tx.amountMinor / 100.0)
            val catName = categories[tx.categoryId]?.name ?: tx.categoryId
            sb.appendLine(
                listOf(date, tx.type, amt, tx.merchant, catName, tx.source, tx.note)
                    .joinToString(",") { csvEscape(it) }
            )
        }
        return sb.toString()
    }

    private fun csvEscape(v: String): String {
        val escaped = v.replace("\"", "\"\"")
        return if (escaped.contains(",") || escaped.contains("\"") || escaped.contains("\n")) {
            "\"$escaped\""
        } else {
            escaped
        }
    }

    companion object {
        fun normalizePattern(input: String): String {
            return input.lowercase(Locale.US)
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .replace(Regex("\\b\\d{4,}\\b"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(48)
        }

        fun buildDedupeHash(
            amountMinor: Long,
            type: String,
            merchant: String,
            timestampMillis: Long,
            allowDuplicateManual: Boolean = false
        ): String {
            val raw = if (allowDuplicateManual) {
                "manual|$amountMinor|$type|$merchant|$timestampMillis|${System.nanoTime()}"
            } else {
                val tenMinuteBucket = timestampMillis / (10 * 60 * 1000L)
                val normMerchant = normalizePattern(merchant).take(24)
                "auto|$amountMinor|$type|$normMerchant|$tenMinuteBucket"
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            return digest.joinToString("") { "%02x".format(it) }.take(32)
        }
    }
}

data class RestoreSummary(
    val transactionsImported: Int,
    val rulesRestored: Int,
    val settingsRestored: Boolean
)
