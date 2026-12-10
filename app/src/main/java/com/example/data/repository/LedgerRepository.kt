package com.example.data.repository

import com.example.data.local.LibreSaveDatabase
import com.example.data.model.CategoryEntity
import com.example.data.model.ChatMessageEntity
import com.example.data.model.ClassificationMemoryEntity
import com.example.data.model.IgnoreMatchType
import com.example.data.model.IgnoredAlertRuleEntity
import com.example.data.model.LocalModelEntity
import com.example.data.model.LocalRuntimeType
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.ModelDownloadStatus
import com.example.data.model.RawAlertEntity
import com.example.data.model.SubscriptionCycle
import com.example.data.model.SubscriptionEntity
import com.example.data.model.SubscriptionStatus
import com.example.data.model.TransactionEntity
import com.example.data.model.TxSource
import com.example.data.model.TxType
import com.example.data.prefs.AccentPalette
import com.example.data.prefs.AiProviderType
import com.example.data.prefs.AppSettings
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
    val memoriesFlow: Flow<List<ClassificationMemoryEntity>> = db.classificationMemoryDao().observeAll()
    val ignoredAlertRulesFlow: Flow<List<IgnoredAlertRuleEntity>> = db.ignoredAlertRuleDao().observeAll()
    val alertsFlow: Flow<List<RawAlertEntity>> = db.rawAlertDao().observeRecent()
    val chatMessagesFlow: Flow<List<ChatMessageEntity>> = db.chatMessageDao().observeAll()
    val localModelsFlow: Flow<List<LocalModelEntity>> = db.localModelDao().observeAll()
    val needsReviewFlow: Flow<List<TransactionEntity>> = db.transactionDao().observeNeedsReview()
    val subscriptionsFlow: Flow<List<SubscriptionEntity>> = db.subscriptionDao().observeAll()

    suspend fun ensureSeeded() {
        val existingCats = db.categoryDao().getAllOnce()
        val existingCatIds = existingCats.map { it.id }.toSet()
        val missingCats = LibreSaveDatabase.defaultCategories.filterNot { it.id in existingCatIds }
        if (missingCats.isNotEmpty()) {
            db.categoryDao().upsertAll(missingCats)
        }
        // Migrate existing "transfer" default category from EXPENSE -> NON_EXPENSE so transfers sit cleanly in Non-Expenses
        val transferCat = existingCats.firstOrNull { it.id == "transfer" }
        if (transferCat != null && transferCat.isDefault && transferCat.type != TxType.NON_EXPENSE) {
            db.categoryDao().upsert(transferCat.copy(type = TxType.NON_EXPENSE))
        }

        // Cleanly migrate legacy presets (including orphaned disk files) & recover interrupted downloads
        val existingModels = db.localModelDao().getAllOnce()
        val defaultById = LibreSaveDatabase.defaultLocalModels.associateBy { it.id }
        existingModels.forEach { m ->
            if (m.id in LibreSaveDatabase.legacyLocalModelIds) {
                // Remove incompatible legacy preset row & disk file (user-imported custom_*.gguf rows are untouched)
                if (m.localFilePath.isNotBlank()) {
                    runCatching { File(m.localFilePath).delete() }
                }
                db.localModelDao().deleteById(m.id)
            } else if (m.status == ModelDownloadStatus.DOWNLOADING) {
                db.localModelDao().updateDownloadState(m.id, ModelDownloadStatus.NOT_DOWNLOADED, 0, "", 0L)
            } else if (m.status == ModelDownloadStatus.READY && (m.localFilePath.isBlank() || !File(m.localFilePath).exists())) {
                db.localModelDao().updateDownloadState(m.id, ModelDownloadStatus.NOT_DOWNLOADED, 0, "", 0L)
            } else if (m.id in defaultById && m.status != ModelDownloadStatus.READY) {
                // Keep undownloaded built-in preset URLs/labels in sync with latest app defaults
                db.localModelDao().upsert(defaultById.getValue(m.id))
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

    suspend fun getTransactionById(id: Long): TransactionEntity? = db.transactionDao().getById(id)

    suspend fun findTransactionsMatchingPattern(pattern: String): List<TransactionEntity> {
        val clean = pattern.trim()
        if (clean.length < 2) return emptyList()
        return db.transactionDao().findMatchingPattern(clean)
    }

    suspend fun reinsertTransaction(tx: TransactionEntity): Long = db.transactionDao().upsert(tx)

    suspend fun updateTransaction(tx: TransactionEntity) = db.transactionDao().update(tx)

    suspend fun updateTransactionTypeAndCategory(id: Long, txType: String, categoryId: String): Int =
        db.transactionDao().updateTypeAndCategory(id, txType, categoryId)

    suspend fun deleteTransaction(id: Long) = db.transactionDao().deleteById(id)

    suspend fun deleteTransactionsByIds(ids: List<Long>): Int {
        if (ids.isEmpty()) return 0
        var total = 0
        ids.chunked(400).forEach { chunk ->
            total += db.transactionDao().deleteByIds(chunk)
        }
        return total
    }

    suspend fun deleteAllTransactions() = db.transactionDao().deleteAll()

    suspend fun reinsertTransactions(items: List<TransactionEntity>) {
        items.forEach { db.transactionDao().upsert(it) }
    }

    suspend fun deleteTransactionsMatchingPattern(pattern: String): Int {
        val clean = pattern.trim()
        if (clean.length < 2) return 0
        return db.transactionDao().deleteMatchingPattern(clean)
    }

    suspend fun addCustomCategory(name: String, type: String, colorHex: Long, iconKey: String = "label"): CategoryEntity {
        val slug = name.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_").trim('_')
            .ifEmpty { "cat_${System.currentTimeMillis()}" }
        val entity = CategoryEntity(
            id = slug,
            name = name.trim(),
            iconKey = iconKey,
            colorHex = colorHex,
            type = type,
            isDefault = false
        )
        db.categoryDao().upsert(entity)
        return entity
    }

    suspend fun upsertCategory(category: CategoryEntity) = db.categoryDao().upsert(category)

    suspend fun deleteCustomCategory(id: String) = db.categoryDao().deleteCustom(id)

    suspend fun deleteAllCustomCategories(): Int = db.categoryDao().deleteAllCustom()

    /**
     * Direction-aware, non-over-broad rule matching.
     * Uses ONLY `normalizedInput.contains(rule.normalizedPattern)` with minimum length >= 3,
     * never reverse substring match, and respects optional `directionFilter` ("DEBIT" / "CREDIT").
     */
    suspend fun findMatchingRule(
        merchantOrNarration: String,
        rawDirection: String? = null
    ): MerchantRuleEntity? {
        val rules = db.merchantRuleDao().getAllOnce()
        val matched = matchRuleForInput(merchantOrNarration, rules, rawDirection)
        if (matched != null) {
            runCatching { db.merchantRuleDao().incrementMatchCount(matched.id) }
        }
        return matched
    }

    suspend fun getRuleById(id: Long): MerchantRuleEntity? = db.merchantRuleDao().getById(id)

    suspend fun getRuleByNormalizedPattern(pattern: String): MerchantRuleEntity? =
        db.merchantRuleDao().getByNormalizedPattern(normalizePattern(pattern))

    suspend fun upsertRuleRaw(rule: MerchantRuleEntity): Long = db.merchantRuleDao().upsert(rule)

    suspend fun deleteRuleByNormalizedPattern(pattern: String) =
        db.merchantRuleDao().deleteByNormalizedPattern(normalizePattern(pattern))

    suspend fun saveMerchantRuleAndApply(
        rawPattern: String,
        displayMerchant: String,
        categoryId: String,
        targetTxType: String? = null,
        explanation: String = "",
        createdFrom: String = "AI_CLARIFY",
        directionFilter: String? = null,
        alwaysAsk: Boolean = false,
        applyToExisting: Boolean = true
    ): Int {
        val normalized = normalizePattern(rawPattern)
        if (normalized.length < 2) return 0
        val cleanDisplay = displayMerchant.trim().ifEmpty { rawPattern.trim() }
        val resolvedType = targetTxType?.uppercase(Locale.US)?.takeIf {
            it == TxType.EXPENSE || it == TxType.INCOME || it == TxType.NON_EXPENSE
        }
        val cleanDir = directionFilter?.uppercase(Locale.US)?.takeIf {
            it == "DEBIT" || it == "CREDIT"
        }
        db.merchantRuleDao().upsert(
            MerchantRuleEntity(
                normalizedPattern = normalized,
                displayMerchant = cleanDisplay,
                categoryId = categoryId,
                targetTxType = if (alwaysAsk) null else resolvedType,
                directionFilter = cleanDir,
                alwaysAsk = alwaysAsk,
                explanation = explanation.trim(),
                createdFrom = createdFrom,
                updatedAt = System.currentTimeMillis()
            )
        )
        if (!applyToExisting || alwaysAsk) return 0
        return if (resolvedType != null) {
            db.transactionDao().recategorizeAndRetypeByPattern(
                pattern = rawPattern.trim(),
                displayMerchant = cleanDisplay,
                categoryId = categoryId,
                txType = resolvedType
            )
        } else {
            db.transactionDao().recategorizeByPattern(
                pattern = rawPattern.trim(),
                displayMerchant = cleanDisplay,
                categoryId = categoryId
            )
        }
    }

    suspend fun markContactVariablePurpose(
        rawPattern: String,
        displayMerchant: String,
        explanation: String = "Variable purpose contact — always ask",
        createdFrom: String = "AGENT",
        markExistingNeedsReview: Boolean = false
    ): Int {
        val normalized = normalizePattern(rawPattern)
        if (normalized.length < 2) return 0
        val cleanDisplay = displayMerchant.trim().ifEmpty { rawPattern.trim() }
        db.merchantRuleDao().upsert(
            MerchantRuleEntity(
                normalizedPattern = normalized,
                displayMerchant = cleanDisplay,
                categoryId = "other",
                targetTxType = null,
                directionFilter = null,
                alwaysAsk = true,
                explanation = explanation.trim(),
                createdFrom = createdFrom,
                updatedAt = System.currentTimeMillis()
            )
        )
        return if (markExistingNeedsReview) {
            db.transactionDao().markNeedsReviewByPattern(rawPattern.trim())
        } else {
            0
        }
    }

    suspend fun deleteRule(id: Long) = db.merchantRuleDao().deleteById(id)

    // --- Subscriptions & Free Trials ---

    suspend fun getAllSubscriptionsOnce(): List<SubscriptionEntity> = db.subscriptionDao().getAllOnce()

    suspend fun getSubscriptionById(id: Long): SubscriptionEntity? = db.subscriptionDao().getById(id)

    suspend fun upsertSubscription(sub: SubscriptionEntity): Long = db.subscriptionDao().upsert(sub)

    suspend fun updateSubscription(sub: SubscriptionEntity) = db.subscriptionDao().update(sub)

    suspend fun updateSubscriptionStatus(id: Long, status: String) =
        db.subscriptionDao().updateStatus(id, status)

    suspend fun markSubscriptionNotified(id: Long, cycleMillis: Long) =
        db.subscriptionDao().markNotified(id, cycleMillis)

    suspend fun deleteSubscription(id: Long) = db.subscriptionDao().deleteById(id)

    // --- User Classification Memories (Conversational Learning) ---

    suspend fun addClassificationMemory(text: String, createdFrom: String = "AGENT"): Long {
        val clean = text.trim().take(240)
        if (clean.isBlank()) return -1L
        val existing = db.classificationMemoryDao().getAllOnce()
        if (existing.any { it.memoryText.equals(clean, ignoreCase = true) }) return 0L
        return db.classificationMemoryDao().insert(
            ClassificationMemoryEntity(
                memoryText = clean,
                createdFrom = createdFrom,
                createdAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteClassificationMemory(id: Long) = db.classificationMemoryDao().deleteById(id)

    suspend fun getAllMemoriesOnce(): List<ClassificationMemoryEntity> =
        db.classificationMemoryDao().getAllOnce()

    // --- User Ignored Alert Rules (Anti-Spam / Promo Blocking) ---

    suspend fun addIgnoredAlertRule(
        pattern: String,
        matchType: String = IgnoreMatchType.SENDER,
        reason: String = "Blocked promo / spam"
    ): Long {
        val normalized = normalizePattern(pattern)
        if (normalized.length < 2) return -1L
        return db.ignoredAlertRuleDao().upsert(
            IgnoredAlertRuleEntity(
                normalizedPattern = normalized,
                displayLabel = pattern.trim().take(48),
                matchType = if (matchType.equals(IgnoreMatchType.KEYWORD, ignoreCase = true)) {
                    IgnoreMatchType.KEYWORD
                } else {
                    IgnoreMatchType.SENDER
                },
                reason = reason.trim().take(120),
                createdAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteIgnoredAlertRule(id: Long) = db.ignoredAlertRuleDao().deleteById(id)

    suspend fun getAllIgnoredAlertRulesOnce(): List<IgnoredAlertRuleEntity> =
        db.ignoredAlertRuleDao().getAllOnce()

    suspend fun findMatchingIgnoredRule(origin: String, title: String, body: String): IgnoredAlertRuleEntity? {
        val rules = db.ignoredAlertRuleDao().getAllOnce()
        if (rules.isEmpty()) return null
        val normOrigin = normalizePattern("$origin $title")
        val normBody = normalizePattern("$origin $title $body")
        return rules.firstOrNull { rule ->
            when (rule.matchType) {
                IgnoreMatchType.SENDER -> normOrigin.contains(rule.normalizedPattern)
                else -> normBody.contains(rule.normalizedPattern)
            }
        }
    }

    suspend fun logRawAlert(alert: RawAlertEntity): Long = db.rawAlertDao().insert(alert)

    suspend fun updateAlertStatus(id: Long, status: String, linkedTxId: Long?) =
        db.rawAlertDao().updateStatus(id, status, linkedTxId)

    suspend fun clearAlerts() = db.rawAlertDao().clearAll()

    suspend fun getAllRawAlertsOnce(): List<RawAlertEntity> = db.rawAlertDao().getAllOnce()

    suspend fun reinsertRawAlerts(alerts: List<RawAlertEntity>) {
        if (alerts.isNotEmpty()) db.rawAlertDao().insertAll(alerts)
    }

    suspend fun deleteAllRules() = db.merchantRuleDao().deleteAll()

    suspend fun reinsertRules(rules: List<MerchantRuleEntity>) {
        if (rules.isNotEmpty()) db.merchantRuleDao().upsertAll(rules)
    }

    suspend fun deleteAllMemories() = db.classificationMemoryDao().deleteAll()

    suspend fun reinsertMemories(memories: List<ClassificationMemoryEntity>) {
        if (memories.isNotEmpty()) db.classificationMemoryDao().insertAll(memories)
    }

    suspend fun deleteAllIgnoredAlertRules() = db.ignoredAlertRuleDao().deleteAll()

    suspend fun reinsertIgnoredAlertRules(rules: List<IgnoredAlertRuleEntity>) {
        if (rules.isNotEmpty()) db.ignoredAlertRuleDao().upsertAll(rules)
    }

    suspend fun deleteAllSubscriptions() = db.subscriptionDao().deleteAll()

    suspend fun reinsertSubscriptions(subs: List<SubscriptionEntity>) {
        if (subs.isNotEmpty()) db.subscriptionDao().upsertAll(subs)
    }

    /**
     * Granular or complete start-from-scratch workspace reset.
     * Leaves downloaded on-device GGUF models, cloud AI credentials, and 16-digit account intact.
     */
    suspend fun resetWorkspace(
        clearTransactions: Boolean = false,
        clearAlertLogs: Boolean = false,
        clearMerchantRules: Boolean = false,
        clearMemories: Boolean = false,
        clearIgnoreRules: Boolean = false,
        clearSubscriptions: Boolean = false,
        clearCustomCategories: Boolean = false,
        clearChatHistory: Boolean = false
    ): WorkspaceResetSummary {
        var txCount = 0
        var alertCount = 0
        var ruleCount = 0
        var memoryCount = 0
        var ignoreCount = 0
        var subCount = 0
        var customCatCount = 0
        var chatCount = 0

        if (clearTransactions) {
            txCount = db.transactionDao().getAllOnce().size
            db.transactionDao().deleteAll()
        }
        if (clearAlertLogs) {
            alertCount = db.rawAlertDao().getAllOnce().size
            db.rawAlertDao().clearAll()
        }
        if (clearMerchantRules) {
            ruleCount = db.merchantRuleDao().getAllOnce().size
            db.merchantRuleDao().deleteAll()
        }
        if (clearMemories) {
            memoryCount = db.classificationMemoryDao().getAllOnce().size
            db.classificationMemoryDao().deleteAll()
        }
        if (clearIgnoreRules) {
            ignoreCount = db.ignoredAlertRuleDao().getAllOnce().size
            db.ignoredAlertRuleDao().deleteAll()
        }
        if (clearSubscriptions) {
            subCount = db.subscriptionDao().getAllOnce().size
            db.subscriptionDao().deleteAll()
            settingsRepo.update { it.copy(dismissedSubPatterns = emptySet()) }
        }
        if (clearCustomCategories) {
            customCatCount = db.categoryDao().deleteAllCustom()
        }
        if (clearChatHistory) {
            chatCount = db.chatMessageDao().getAllOnce().size
            db.chatMessageDao().clearAll()
        }
        return WorkspaceResetSummary(
            transactionsCleared = txCount,
            alertsCleared = alertCount,
            rulesCleared = ruleCount,
            memoriesCleared = memoryCount,
            ignoreRulesCleared = ignoreCount,
            subscriptionsCleared = subCount,
            customCategoriesCleared = customCatCount,
            chatMessagesCleared = chatCount
        )
    }

    // --- Agent Chat Messages & Edit/Undo Support ---

    suspend fun addChatMessage(message: ChatMessageEntity): Long = db.chatMessageDao().insert(message)

    suspend fun updateChatActionState(id: Long, applied: Boolean, dismissed: Boolean) =
        db.chatMessageDao().updateActionState(id, applied, dismissed)

    suspend fun updateChatUndoSnapshot(id: Long, undoJson: String?) =
        db.chatMessageDao().updateUndoSnapshot(id, undoJson)

    suspend fun getChatMessagesFromId(minId: Long): List<ChatMessageEntity> =
        db.chatMessageDao().getMessagesFromId(minId)

    suspend fun deleteChatMessagesFromId(minId: Long) =
        db.chatMessageDao().deleteMessagesFromId(minId)

    suspend fun updateChatMessageContent(id: Long, content: String) =
        db.chatMessageDao().updateContent(id, content)

    suspend fun clearChat() = db.chatMessageDao().clearAll()

    suspend fun getAllTransactionsOnce(): List<TransactionEntity> = db.transactionDao().getAllOnce()
    suspend fun getAllCategoriesOnce(): List<CategoryEntity> = db.categoryDao().getAllOnce()
    suspend fun getAllRulesOnce(): List<MerchantRuleEntity> = db.merchantRuleDao().getAllOnce()
    suspend fun getAllLocalModelsOnce(): List<LocalModelEntity> = db.localModelDao().getAllOnce()
    suspend fun getLocalModelById(id: String): LocalModelEntity? = db.localModelDao().getById(id)

    suspend fun upsertLocalModel(model: LocalModelEntity) = db.localModelDao().upsert(model)
    suspend fun deleteLocalModel(id: String) = db.localModelDao().deleteById(id)

    suspend fun updateLocalModelDownloadUrl(id: String, downloadUrl: String) =
        db.localModelDao().updateDownloadUrl(id, downloadUrl)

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
        val memories = db.classificationMemoryDao().getAllOnce()
        val ignoredRules = db.ignoredAlertRuleDao().getAllOnce()
        val subscriptions = db.subscriptionDao().getAllOnce()
        val localModels = db.localModelDao().getAllOnce()

        val root = JSONObject()
        root.put("schemaVersion", 4)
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
            put("showMessageTimestamps", settings.showMessageTimestamps)
            put("showTokenSpeed", settings.showTokenSpeed)
            put("appFontScale", settings.appFontScale.toDouble())
            put("agentFontSizeSp", settings.agentFontSizeSp.toDouble())
            put("notifyDownloads", settings.notifyDownloads)
            put("notifyLiveTransactions", settings.notifyLiveTransactions)
            put("notifyBudgetAndSubs", settings.notifyBudgetAndSubs)
            put("notifyUpdates", settings.notifyUpdates)
            put("notifyReviewDigest", settings.notifyReviewDigest)
            put("autoCaptureNotifications", settings.autoCaptureNotifications)
            put("autoCaptureSms", settings.autoCaptureSms)
            put("watchedPackages", JSONArray(settings.watchedPackages.toList()))
            put("dismissedSubPatterns", JSONArray(settings.dismissedSubPatterns.toList()))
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
                if (r.targetTxType != null) put("targetTxType", r.targetTxType)
                if (r.directionFilter != null) put("directionFilter", r.directionFilter)
                put("alwaysAsk", r.alwaysAsk)
                put("explanation", r.explanation)
                put("createdFrom", r.createdFrom)
                put("matchCount", r.matchCount)
                put("updatedAt", r.updatedAt)
            })
        }
        root.put("merchantRules", rulesArr)

        val memArr = JSONArray()
        memories.forEach { m ->
            memArr.put(JSONObject().apply {
                put("memoryText", m.memoryText)
                put("createdFrom", m.createdFrom)
                put("createdAt", m.createdAt)
            })
        }
        root.put("classificationMemories", memArr)

        val ignArr = JSONArray()
        ignoredRules.forEach { r ->
            ignArr.put(JSONObject().apply {
                put("normalizedPattern", r.normalizedPattern)
                put("displayLabel", r.displayLabel)
                put("matchType", r.matchType)
                put("reason", r.reason)
                put("createdAt", r.createdAt)
            })
        }
        root.put("ignoredAlertRules", ignArr)

        val subsArr = JSONArray()
        subscriptions.forEach { sub ->
            subsArr.put(JSONObject().apply {
                put("name", sub.name)
                put("amountMinor", sub.amountMinor)
                put("billingCycle", sub.billingCycle)
                put("customCycleDays", sub.customCycleDays)
                put("isFreeTrial", sub.isFreeTrial)
                if (sub.trialEndMillis != null) put("trialEndMillis", sub.trialEndMillis)
                put("nextBillingMillis", sub.nextBillingMillis)
                put("remindDaysBefore", sub.remindDaysBefore)
                put("status", sub.status)
                put("categoryId", sub.categoryId)
                put("cancelUrl", sub.cancelUrl)
                put("notes", sub.notes)
                put("autoDetected", sub.autoDetected)
                put("createdAt", sub.createdAt)
            })
        }
        root.put("subscriptions", subsArr)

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
                        targetTxType = o.optString("targetTxType", "").takeIf { it.isNotBlank() },
                        directionFilter = o.optString("directionFilter", "").takeIf { it.isNotBlank() },
                        alwaysAsk = o.optBoolean("alwaysAsk", false),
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

        val memArr = root.optJSONArray("classificationMemories")
        if (memArr != null) {
            val existing = db.classificationMemoryDao().getAllOnce().map { it.memoryText.lowercase(Locale.US) }.toSet()
            val toAdd = mutableListOf<ClassificationMemoryEntity>()
            for (i in 0 until memArr.length()) {
                val o = memArr.getJSONObject(i)
                val txt = o.optString("memoryText", "").trim()
                if (txt.isNotBlank() && txt.lowercase(Locale.US) !in existing) {
                    toAdd.add(
                        ClassificationMemoryEntity(
                            memoryText = txt,
                            createdFrom = o.optString("createdFrom", "BACKUP"),
                            createdAt = o.optLong("createdAt", System.currentTimeMillis())
                        )
                    )
                }
            }
            if (toAdd.isNotEmpty()) db.classificationMemoryDao().insertAll(toAdd)
        }

        val ignArr = root.optJSONArray("ignoredAlertRules")
        if (ignArr != null) {
            val list = mutableListOf<IgnoredAlertRuleEntity>()
            for (i in 0 until ignArr.length()) {
                val o = ignArr.getJSONObject(i)
                val pat = o.optString("normalizedPattern", "").trim()
                if (pat.isNotBlank()) {
                    list.add(
                        IgnoredAlertRuleEntity(
                            normalizedPattern = pat,
                            displayLabel = o.optString("displayLabel", pat),
                            matchType = o.optString("matchType", IgnoreMatchType.SENDER),
                            reason = o.optString("reason", "Restored rule"),
                            createdAt = o.optLong("createdAt", System.currentTimeMillis())
                        )
                    )
                }
            }
            if (list.isNotEmpty()) db.ignoredAlertRuleDao().upsertAll(list)
        }

        val subsArr = root.optJSONArray("subscriptions")
        if (subsArr != null) {
            val existingKeys = db.subscriptionDao().getAllOnce().map {
                "${normalizePattern(it.name)}|${it.amountMinor}|${it.billingCycle}"
            }.toSet()
            val toAdd = mutableListOf<SubscriptionEntity>()
            for (i in 0 until subsArr.length()) {
                val o = subsArr.getJSONObject(i)
                val name = o.optString("name", "").trim()
                if (name.isBlank()) continue
                val amountMinor = o.optLong("amountMinor", 0L)
                val cycle = o.optString("billingCycle", SubscriptionCycle.MONTHLY)
                val key = "${normalizePattern(name)}|$amountMinor|$cycle"
                if (key !in existingKeys) {
                    toAdd.add(
                        SubscriptionEntity(
                            name = name,
                            amountMinor = amountMinor,
                            billingCycle = cycle,
                            customCycleDays = o.optInt("customCycleDays", 30),
                            isFreeTrial = o.optBoolean("isFreeTrial", false),
                            trialEndMillis = if (o.has("trialEndMillis") && !o.isNull("trialEndMillis")) o.optLong("trialEndMillis") else null,
                            nextBillingMillis = o.optLong("nextBillingMillis", System.currentTimeMillis() + 30L * SubscriptionEntity.DAY_MS),
                            remindDaysBefore = o.optInt("remindDaysBefore", 2),
                            status = o.optString("status", SubscriptionStatus.ACTIVE),
                            categoryId = o.optString("categoryId", "subscriptions"),
                            cancelUrl = o.optString("cancelUrl", ""),
                            notes = o.optString("notes", ""),
                            autoDetected = o.optBoolean("autoDetected", false),
                            createdAt = o.optLong("createdAt", System.currentTimeMillis())
                        )
                    )
                }
            }
            if (toAdd.isNotEmpty()) db.subscriptionDao().upsertAll(toAdd)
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
            val dismissedSet = mutableSetOf<String>()
            val dismissedArr = s.optJSONArray("dismissedSubPatterns")
            if (dismissedArr != null) {
                for (i in 0 until dismissedArr.length()) {
                    dismissedSet.add(dismissedArr.getString(i))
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
                    showMessageTimestamps = s.optBoolean("showMessageTimestamps", current.showMessageTimestamps),
                    showTokenSpeed = s.optBoolean("showTokenSpeed", current.showTokenSpeed),
                    appFontScale = s.optDouble("appFontScale", current.appFontScale.toDouble()).toFloat().coerceIn(0.85f, 1.35f),
                    agentFontSizeSp = s.optDouble("agentFontSizeSp", current.agentFontSizeSp.toDouble()).toFloat().coerceIn(14f, 22f),
                    notifyDownloads = s.optBoolean("notifyDownloads", current.notifyDownloads),
                    notifyLiveTransactions = s.optBoolean("notifyLiveTransactions", current.notifyLiveTransactions),
                    notifyBudgetAndSubs = s.optBoolean("notifyBudgetAndSubs", current.notifyBudgetAndSubs),
                    notifyUpdates = s.optBoolean("notifyUpdates", current.notifyUpdates),
                    notifyReviewDigest = s.optBoolean("notifyReviewDigest", current.notifyReviewDigest),
                    autoCaptureNotifications = s.optBoolean("autoCaptureNotifications", current.autoCaptureNotifications),
                    autoCaptureSms = s.optBoolean("autoCaptureSms", current.autoCaptureSms),
                    watchedPackages = if (watchedSet.isNotEmpty()) watchedSet else current.watchedPackages,
                    dismissedSubPatterns = if (dismissedSet.isNotEmpty()) dismissedSet else current.dismissedSubPatterns,
                    activeProvider = AiProviderType.fromStored(s.optString("activeProvider", current.activeProvider.name)),
                    geminiApiKey = s.optString("geminiApiKey", current.geminiApiKey),
                    geminiModelId = s.optString("geminiModelId", current.geminiModelId),
                    groqApiKey = s.optString("groqApiKey", current.groqApiKey),
                    groqModelId = s.optString("groqModelId", current.groqModelId),
                    chatGptAccessToken = s.optString("chatGptAccessToken", current.chatGptAccessToken),
                    chatGptRefreshToken = s.optString("chatGptRefreshToken", current.chatGptRefreshToken),
                    chatGptAccountId = s.optString("chatGptAccountId", current.chatGptAccountId),
                    chatGptAccountLabel = s.optString("chatGptAccountLabel", current.chatGptAccountLabel),
                    chatGptModelId = AppSettings.cleanChatGptModelId(s.optString("chatGptModelId", current.chatGptModelId)),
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

        /**
         * Pure direction-aware rule matcher:
         * - Only matches if `normalizedInput.contains(rule.normalizedPattern)` (never reverse-contains!)
         * - Enforces `rule.normalizedPattern.length >= 3`
         * - Respects `directionFilter` ("DEBIT" / "CREDIT" / null)
         * - Prefers direction-specific match over wildcard, then longest normalizedPattern
         */
        fun matchRuleForInput(
            merchantOrNarration: String,
            rules: List<MerchantRuleEntity>,
            rawDirection: String? = null
        ): MerchantRuleEntity? {
            val normalized = normalizePattern(merchantOrNarration)
            if (normalized.length < 3) return null
            val cleanDir = rawDirection?.uppercase(Locale.US)?.takeIf { it == "DEBIT" || it == "CREDIT" }

            return rules
                .filter { rule ->
                    rule.normalizedPattern.length >= 3 &&
                        normalized.contains(rule.normalizedPattern) &&
                        (rule.directionFilter.isNullOrBlank() ||
                            cleanDir == null ||
                            rule.directionFilter.equals(cleanDir, ignoreCase = true))
                }
                .sortedWith(
                    compareByDescending<MerchantRuleEntity> {
                        cleanDir != null && it.directionFilter.equals(cleanDir, ignoreCase = true)
                    }.thenByDescending { it.normalizedPattern.length }
                )
                .firstOrNull()
        }

        fun filterTransactions(
            all: List<TransactionEntity>,
            filter: TransactionFilter
        ): List<TransactionEntity> {
            val hasCriteria = filter.all ||
                filter.ids != null ||
                !filter.pattern.isNullOrBlank() ||
                !filter.type.isNullOrBlank() ||
                !filter.categoryId.isNullOrBlank() ||
                !filter.source.isNullOrBlank() ||
                filter.needsReview != null ||
                filter.fromDateMillis != null ||
                filter.toDateMillis != null ||
                filter.minAmountMinor != null ||
                filter.maxAmountMinor != null
            if (!hasCriteria) return emptyList()

            val pat = filter.pattern?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
            val normPat = filter.pattern?.let { normalizePattern(it) }?.takeIf { it.length >= 2 }
            val cleanType = filter.type?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }
            val cleanCat = filter.categoryId?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
            val cleanSrc = filter.source?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }

            return all.filter { tx ->
                if (filter.ids != null && tx.id !in filter.ids) return@filter false
                if (pat != null) {
                    val hay = "${tx.merchant} ${tx.rawDescription} ${tx.note}".lowercase(Locale.US)
                    val normHay = normalizePattern(hay)
                    if (!hay.contains(pat) && (normPat == null || !normHay.contains(normPat))) {
                        return@filter false
                    }
                }
                if (cleanType != null && !tx.type.equals(cleanType, ignoreCase = true)) return@filter false
                if (cleanCat != null && !tx.categoryId.equals(cleanCat, ignoreCase = true)) return@filter false
                if (cleanSrc != null && !tx.source.equals(cleanSrc, ignoreCase = true)) return@filter false
                if (filter.needsReview != null && tx.needsReview != filter.needsReview) return@filter false
                if (filter.fromDateMillis != null && tx.timestampMillis < filter.fromDateMillis) return@filter false
                if (filter.toDateMillis != null && tx.timestampMillis > filter.toDateMillis) return@filter false
                if (filter.minAmountMinor != null && tx.amountMinor < filter.minAmountMinor) return@filter false
                if (filter.maxAmountMinor != null && tx.amountMinor > filter.maxAmountMinor) return@filter false
                true
            }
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

data class TransactionFilter(
    val all: Boolean = false,
    val ids: Set<Long>? = null,
    val pattern: String? = null,
    val type: String? = null,
    val categoryId: String? = null,
    val source: String? = null,
    val needsReview: Boolean? = null,
    val fromDateMillis: Long? = null,
    val toDateMillis: Long? = null,
    val minAmountMinor: Long? = null,
    val maxAmountMinor: Long? = null
)

data class WorkspaceResetSummary(
    val transactionsCleared: Int = 0,
    val alertsCleared: Int = 0,
    val rulesCleared: Int = 0,
    val memoriesCleared: Int = 0,
    val ignoreRulesCleared: Int = 0,
    val subscriptionsCleared: Int = 0,
    val customCategoriesCleared: Int = 0,
    val chatMessagesCleared: Int = 0
) {
    fun toDisplayMessage(): String {
        val parts = buildList {
            if (transactionsCleared > 0) add("$transactionsCleared transaction(s)")
            if (alertsCleared > 0) add("$alertsCleared alert log(s)")
            if (rulesCleared > 0) add("$rulesCleared rule(s)")
            if (memoriesCleared > 0) add("$memoriesCleared memory item(s)")
            if (ignoreRulesCleared > 0) add("$ignoreRulesCleared blocked rule(s)")
            if (subscriptionsCleared > 0) add("$subscriptionsCleared subscription(s)")
            if (customCategoriesCleared > 0) add("$customCategoriesCleared custom category(s)")
            if (chatMessagesCleared > 0) add("$chatMessagesCleared chat message(s)")
        }
        return if (parts.isEmpty()) "Selected data was already empty." else "Cleared ${parts.joinToString(", ")}."
    }
}

data class RestoreSummary(
    val transactionsImported: Int,
    val rulesRestored: Int,
    val settingsRestored: Boolean
)

