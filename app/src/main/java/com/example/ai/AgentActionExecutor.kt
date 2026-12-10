package com.example.ai

import com.example.data.model.CategoryEntity
import com.example.data.model.ClassificationMemoryEntity
import com.example.data.model.IgnoreMatchType
import com.example.data.model.IgnoredAlertRuleEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.RawAlertEntity
import com.example.data.model.SubscriptionCycle
import com.example.data.model.SubscriptionEntity
import com.example.data.model.SubscriptionStatus
import com.example.data.model.TransactionEntity
import com.example.data.model.TxSource
import com.example.data.model.TxType
import com.example.data.prefs.AppSettingsRepository
import com.example.data.repository.LedgerRepository
import com.example.data.repository.TransactionFilter
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import com.example.data.MoneyMath
import java.util.Locale

/**
 * Polymorphic action executor & full-fidelity Undo engine for the LibreSave Financial Agent.
 *
 * Supports 6 sharp, multi-purpose power-tools (`TRANSACTIONS`, `RULES`, `SUBSCRIPTIONS`,
 * `CATEGORIES`, `SETTINGS`, `WORKSPACE_RESET`), compound `BATCH` execution, and 100%
 * backwards compatibility with all legacy single-purpose action names.
 */
internal class AgentActionExecutor(
    private val repository: LedgerRepository,
    private val settingsRepo: AppSettingsRepository,
    private val onReclassifyUncategorized: suspend () -> Int
) {

    suspend fun execute(action: ProposedAgentAction): Result<ActionExecutionResult> = runCatching {
        val type = action.actionType.trim().uppercase(Locale.US)
        when (type) {
            "BATCH" -> executeBatch(action.payload)
            "TRANSACTIONS" -> executeTransactionsTool(action.payload)
            "RULES" -> executeRulesTool(action.payload)
            "SUBSCRIPTIONS" -> executeSubscriptionsTool(action.payload)
            "CATEGORIES" -> executeCategoriesTool(action.payload)
            "SETTINGS" -> executeSettingsTool(action.payload)
            "WORKSPACE_RESET" -> executeWorkspaceResetTool(action.payload)

            // --- Legacy single-purpose aliases (kept for persisted chat history & model tolerance) ---
            "ADD_TRANSACTION" -> executeTransactionsTool(
                JSONObject(action.payload.toString()).apply { put("op", "ADD") }
            )
            "DELETE_TRANSACTION" -> executeTransactionsTool(
                JSONObject().apply {
                    put("op", "DELETE")
                    put("transactionId", action.payload.getLong("transactionId"))
                }
            )
            "SET_TRANSACTION_TYPE" -> {
                val txId = action.payload.getLong("transactionId")
                val txType = normalizeTxType(action.payload.optString("txType", TxType.NON_EXPENSE).uppercase(Locale.US))
                val catId = action.payload.optString("categoryId", defaultCategoryForType(txType))
                    .ifBlank { defaultCategoryForType(txType) }
                executeTransactionsTool(
                    JSONObject().apply {
                        put("op", "UPDATE")
                        put("updates", JSONArray().put(JSONObject().apply {
                            put("id", txId)
                            put("type", txType)
                            put("categoryId", catId)
                        }))
                    }
                )
            }
            "BATCH_UPDATE_TRANSACTIONS" -> executeTransactionsTool(
                JSONObject(action.payload.toString()).apply { put("op", "UPDATE") }
            )
            "RECLASSIFY_UNCATEGORIZED" -> executeTransactionsTool(
                JSONObject().apply { put("op", "RECLASSIFY") }
            )
            "RECATEGORIZE_MERCHANT" -> executeRulesTool(
                JSONObject(action.payload.toString()).apply {
                    put("target", "MERCHANT")
                    put("op", "UPSERT")
                    put("alwaysAsk", false)
                    put("applyToExisting", true)
                }
            )
            "MARK_CONTACT_VARIABLE_PURPOSE" -> executeRulesTool(
                JSONObject(action.payload.toString()).apply {
                    put("target", "MERCHANT")
                    put("op", "UPSERT")
                    put("alwaysAsk", true)
                }
            )
            "DELETE_MERCHANT_RULE" -> executeRulesTool(
                JSONObject(action.payload.toString()).apply {
                    put("target", "MERCHANT")
                    put("op", "DELETE")
                }
            )
            "SAVE_CLASSIFICATION_MEMORY" -> executeRulesTool(
                JSONObject(action.payload.toString()).apply {
                    put("target", "MEMORY")
                    put("op", "UPSERT")
                }
            )
            "ADD_IGNORE_RULE" -> executeRulesTool(
                JSONObject(action.payload.toString()).apply {
                    put("target", "IGNORE")
                    put("op", "UPSERT")
                }
            )
            "SET_MONTHLY_CAP" -> executeSettingsTool(action.payload)
            "ADD_SUBSCRIPTION" -> executeSubscriptionsTool(
                JSONObject(action.payload.toString()).apply { put("op", "ADD") }
            )
            "CANCEL_SUBSCRIPTION" -> executeSubscriptionsTool(
                JSONObject(action.payload.toString()).apply {
                    put("op", "SET_STATUS")
                    put("status", SubscriptionStatus.CANCELLED)
                }
            )
            else -> error("Unsupported agent action: ${action.actionType}")
        }
    }

    // --- 0. Compound Multi-Step BATCH ---

    private suspend fun executeBatch(payload: JSONObject): ActionExecutionResult = repository.runInTransaction {
        val actionsArr = payload.optJSONArray("actions")
            ?: error("BATCH action requires an 'actions' array.")
        require(actionsArr.length() > 0) { "BATCH action list is empty." }

        val summaries = mutableListOf<String>()
        val undoSteps = JSONArray()
        for (i in 0 until actionsArr.length()) {
            val subObj = actionsArr.optJSONObject(i) ?: continue
            val subType = subObj.optString("actionType", "").trim()
            if (subType.isBlank() || subType.equals("BATCH", ignoreCase = true)) continue
            val subRes = execute(
                ProposedAgentAction(
                    actionType = subType.uppercase(Locale.US),
                    summary = subObj.optString("summary", subType),
                    payload = subObj.optJSONObject("payload") ?: subObj
                )
            ).getOrThrow()
            summaries.add(subRes.summary)
            if (!subRes.undoSnapshotJson.isNullOrBlank()) {
                undoSteps.put(JSONObject(subRes.undoSnapshotJson))
            }
        }
        require(summaries.isNotEmpty()) { "No valid sub-actions found in BATCH." }
        val compositeUndo = if (undoSteps.length() > 0) {
            JSONObject().apply {
                put("undoType", "COMPOSITE")
                put("steps", undoSteps)
            }.toString()
        } else null
        ActionExecutionResult(
            summary = summaries.joinToString(" "),
            undoSnapshotJson = compositeUndo
        )
    }

    // --- 1. TRANSACTIONS Power Tool ---

    private suspend fun executeTransactionsTool(payload: JSONObject): ActionExecutionResult {
        val op = payload.optString("op", "UPDATE").trim().uppercase(Locale.US)
        return when (op) {
            "ADD" -> executeTransactionsAdd(payload)
            "UPDATE" -> executeTransactionsUpdate(payload)
            "DELETE" -> executeTransactionsDelete(payload)
            "RECLASSIFY" -> {
                val beforeSnapshots = repository.getAllTransactionsOnce()
                    .filter { it.needsReview || it.categoryId == "other" }
                val count = onReclassifyUncategorized()
                val undo = if (count > 0 && beforeSnapshots.isNotEmpty()) {
                    buildTxListUndoJson(beforeSnapshots)
                } else null
                ActionExecutionResult(
                    "Reclassified $count transaction(s) using learned rules and intelligent classification.",
                    undo
                )
            }
            else -> error("Unsupported TRANSACTIONS op: $op")
        }
    }

    private suspend fun executeTransactionsAdd(payload: JSONObject): ActionExecutionResult = repository.runInTransaction {
        val itemsArr = payload.optJSONArray("items")
        val itemsToInsert = if (itemsArr != null && itemsArr.length() > 0) {
            (0 until itemsArr.length()).mapNotNull { itemsArr.optJSONObject(it) }
        } else {
            listOf(payload)
        }
        require(itemsToInsert.isNotEmpty()) { "No transaction items provided to add." }

        val insertedIds = mutableListOf<Long>()
        var lastMerchant = ""
        var lastType = TxType.EXPENSE
        for (item in itemsToInsert) {
            val amountMinor = MoneyMath.parseJsonAmountToMinor(item, "amount", allowZero = false)
                ?: error("Transaction amount must be between 0.01 and 1,000,000,000.00.")
            val rawType = item.optString("type", item.optString("txType", TxType.EXPENSE)).uppercase(Locale.US)
            val type = normalizeTxType(rawType)
            val merchant = item.optString("merchant", "Manual Entry").trim().ifBlank { "Manual Entry" }
            val defaultCat = defaultCategoryForType(type)
            val categoryId = item.optString("categoryId", defaultCat).trim().ifBlank { defaultCat }
            val note = item.optString("note", "Added via LibreSave Agent")
            val rawDate = item.optString("date", "").trim()
            val ts = if (rawDate.isNotBlank()) {
                parseIsoDateNoon(rawDate) ?: error("Invalid calendar date: '$rawDate'.")
            } else {
                System.currentTimeMillis()
            }
            val id = repository.addTransaction(
                amountMinor = amountMinor,
                type = type,
                merchant = merchant,
                categoryId = categoryId,
                note = note,
                timestampMillis = ts,
                source = TxSource.AGENT
            )
            if (id > 0L) {
                insertedIds.add(id)
                lastMerchant = merchant
                lastType = type
            }
        }
        require(insertedIds.isNotEmpty()) { "Could not insert transaction(s)." }
        val undo = JSONObject().apply {
            put("undoType", "DELETE_TX_IDS")
            put("ids", JSONArray(insertedIds))
        }.toString()
        val summary = if (insertedIds.size == 1) {
            "Added $lastMerchant ($lastType) to your ledger."
        } else {
            "Added ${insertedIds.size} transactions to your ledger."
        }
        ActionExecutionResult(summary, undo)
    }

    private suspend fun executeTransactionsUpdate(payload: JSONObject): ActionExecutionResult = repository.runInTransaction {
        // Mode A: explicit per-row updates array
        val updatesArr = payload.optJSONArray("updates")
        if (updatesArr != null && updatesArr.length() > 0) {
            val beforeList = mutableListOf<TransactionEntity>()
            var updated = 0
            for (i in 0 until updatesArr.length()) {
                val item = updatesArr.optJSONObject(i) ?: continue
                val txId = item.optLong("id", item.optLong("transactionId", -1L))
                if (txId <= 0L) continue
                val existing = repository.getTransactionById(txId) ?: continue
                beforeList.add(existing)
                repository.updateTransaction(applyPatchToTransaction(existing, item), auditSource = "AGENT")
                updated++
            }
            require(updated > 0) { "No matching transactions found for update." }
            return@runInTransaction ActionExecutionResult(
                summary = "Updated $updated transaction(s).",
                undoSnapshotJson = buildTxListUndoJson(beforeList)
            )
        }

        // Mode B: filter-based bulk update across the full database
        val setObj = payload.optJSONObject("set") ?: payload
        val filter = parseTransactionFilter(payload.optJSONObject("filter") ?: payload)
        val all = repository.getAllTransactionsOnce()
        val matched = LedgerRepository.filterTransactions(all, filter)
        require(matched.isNotEmpty()) { "No transactions matched the filter to update." }

        matched.forEach { existing ->
            repository.updateTransaction(applyPatchToTransaction(existing, setObj), auditSource = "AGENT")
        }
        val undo = if (matched.size <= MAX_UNDO_TX_SNAPSHOT) buildTxListUndoJson(matched) else null
        ActionExecutionResult(
            summary = "Updated ${matched.size} matching transaction(s).",
            undoSnapshotJson = undo
        )
    }

    private suspend fun executeTransactionsDelete(payload: JSONObject): ActionExecutionResult = repository.runInTransaction {
        val filterObj = payload.optJSONObject("filter") ?: payload
        val filter = parseTransactionFilter(filterObj)
        val all = repository.getAllTransactionsOnce()
        val matched = LedgerRepository.filterTransactions(all, filter)
        require(matched.isNotEmpty()) { "No matching transactions found to delete." }

        val deletedCount = if (filter.all && matched.size == all.size) {
            repository.deleteAllTransactions(auditSource = "AGENT")
            matched.size
        } else {
            repository.deleteTransactionsByIds(matched.map { it.id }, auditSource = "AGENT")
        }

        val undo = if (matched.size <= MAX_UNDO_TX_SNAPSHOT) buildTxListUndoJson(matched) else null
        val summary = if (deletedCount == 1) {
            "Deleted transaction #${matched.first().id} (${matched.first().merchant})."
        } else {
            "Deleted $deletedCount transaction(s) from your ledger."
        }
        ActionExecutionResult(summary, undo)
    }

    private fun applyPatchToTransaction(existing: TransactionEntity, patch: JSONObject): TransactionEntity {
        val rawType = patch.optString("type", patch.optString("txType", "")).trim().uppercase(Locale.US)
        val nextType = rawType.takeIf { it == TxType.EXPENSE || it == TxType.INCOME || it == TxType.NON_EXPENSE }
            ?: existing.type
        val nextCat = patch.optString("categoryId", "").trim().ifBlank { existing.categoryId }
        val nextMerchant = patch.optString("merchant", "").trim().ifBlank { existing.merchant }
        val nextNote = if (patch.has("note") && !patch.isNull("note")) {
            patch.optString("note", existing.note)
        } else existing.note
        val nextAmount = if (patch.has("amount") && !patch.isNull("amount")) {
            MoneyMath.parseJsonAmountToMinor(patch, "amount", allowZero = false)
                ?: error("Updated transaction amount must be between 0.01 and 1,000,000,000.00.")
        } else existing.amountMinor
        val nextTs = if (patch.has("date") && !patch.isNull("date")) {
            val rawDate = patch.optString("date", "").trim()
            if (rawDate.isNotBlank()) {
                parseIsoDateNoon(rawDate) ?: error("Invalid calendar date: '$rawDate'.")
            } else existing.timestampMillis
        } else existing.timestampMillis
        val nextNeedsReview = if (patch.has("needsReview") && !patch.isNull("needsReview")) {
            patch.optBoolean("needsReview", false)
        } else false

        return existing.copy(
            amountMinor = nextAmount,
            type = nextType,
            merchant = nextMerchant,
            categoryId = nextCat,
            note = nextNote,
            timestampMillis = nextTs,
            needsReview = nextNeedsReview
        )
    }

    // --- 2. RULES Power Tool (MERCHANT / MEMORY / IGNORE) ---

    private suspend fun executeRulesTool(payload: JSONObject): ActionExecutionResult {
        val target = payload.optString("target", "MERCHANT").trim().uppercase(Locale.US)
        val op = payload.optString("op", "UPSERT").trim().uppercase(Locale.US)
        return when (target) {
            "MERCHANT" -> executeMerchantRuleOp(op, payload)
            "MEMORY" -> executeMemoryOp(op, payload)
            "IGNORE" -> executeIgnoreRuleOp(op, payload)
            else -> error("Unsupported RULES target: $target")
        }
    }

    private suspend fun executeMerchantRuleOp(op: String, payload: JSONObject): ActionExecutionResult {
        return when (op) {
            "UPSERT" -> {
                val pattern = payload.getString("pattern").trim()
                require(pattern.length >= 2) { "Pattern must be at least 2 characters." }
                val display = payload.optString("displayMerchant", pattern).trim().ifBlank { pattern }
                val alwaysAsk = payload.optBoolean("alwaysAsk", false)
                val prevRule = repository.getRuleByNormalizedPattern(pattern)

                if (alwaysAsk) {
                    val flagExisting = payload.optBoolean("flagExistingForReview", false)
                    val explanation = payload.optString("explanation", "Variable purpose contact — always ask")
                    val prevTxs = if (flagExisting) repository.findTransactionsMatchingPattern(pattern) else emptyList()
                    val flagged = repository.markContactVariablePurpose(
                        rawPattern = pattern,
                        displayMerchant = display,
                        explanation = explanation,
                        createdFrom = "AGENT",
                        markExistingNeedsReview = flagExisting
                    )
                    val undo = buildRuleAndTxsUndoJson(
                        previousRule = prevRule,
                        createdRulePattern = LedgerRepository.normalizePattern(pattern),
                        previousTxs = prevTxs,
                        createdMemoryId = null
                    )
                    val extra = if (flagExisting && flagged > 0) " and flagged $flagged existing item(s) for review" else ""
                    ActionExecutionResult("Marked '$display' as Always Ask (variable purpose)$extra.", undo)
                } else {
                    val catId = payload.optString("categoryId", "other").trim().ifBlank { "other" }
                    val txType = payload.optString("txType", payload.optString("type", "")).trim().uppercase(Locale.US)
                        .takeIf { it == TxType.EXPENSE || it == TxType.INCOME || it == TxType.NON_EXPENSE }
                    val dirFilter = payload.optString("directionFilter", "").trim().uppercase(Locale.US)
                        .takeIf { it == "DEBIT" || it == "CREDIT" }
                    val applyExisting = payload.optBoolean("applyToExisting", true)
                    val explanation = payload.optString("explanation", "Classified via LibreSave Agent")
                    val prevTxs = if (applyExisting) repository.findTransactionsMatchingPattern(pattern) else emptyList()
                    val updated = repository.saveMerchantRuleAndApply(
                        rawPattern = pattern,
                        displayMerchant = display,
                        categoryId = catId,
                        targetTxType = txType,
                        explanation = explanation,
                        createdFrom = "AGENT",
                        directionFilter = dirFilter,
                        alwaysAsk = false,
                        applyToExisting = applyExisting
                    )
                    var memoryId: Long? = null
                    if (explanation.isNotBlank() && explanation != "Classified via LibreSave Agent") {
                        val insertedMem = repository.addClassificationMemory(
                            text = "$display ($pattern) -> ${txType ?: "category"} [$catId]: $explanation",
                            createdFrom = "AGENT"
                        )
                        if (insertedMem > 0L) memoryId = insertedMem
                    }
                    val undo = buildRuleAndTxsUndoJson(
                        previousRule = prevRule,
                        createdRulePattern = LedgerRepository.normalizePattern(pattern),
                        previousTxs = prevTxs,
                        createdMemoryId = memoryId
                    )
                    ActionExecutionResult("Saved rule for '$display' and updated $updated matching transaction(s).", undo)
                }
            }
            "DELETE" -> {
                val ruleId = payload.optLong("id", payload.optLong("ruleId", -1L))
                val pattern = payload.optString("pattern", "").trim()
                val targetRule = when {
                    ruleId > 0L -> repository.getRuleById(ruleId)
                    pattern.isNotBlank() -> repository.getRuleByNormalizedPattern(pattern)
                        ?: repository.getAllRulesOnce().firstOrNull {
                            it.displayMerchant.equals(pattern, ignoreCase = true) ||
                                it.normalizedPattern.contains(LedgerRepository.normalizePattern(pattern))
                        }
                    else -> null
                } ?: error("No matching merchant rule found to delete.")
                repository.deleteRule(targetRule.id)
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_RULE")
                    put("rule", serializeRule(targetRule))
                }.toString()
                ActionExecutionResult("Deleted merchant rule for '${targetRule.displayMerchant}'.", undo)
            }
            "CLEAR_ALL" -> {
                val all = repository.getAllRulesOnce()
                require(all.isNotEmpty()) { "Merchant rules list is already empty." }
                repository.deleteAllRules()
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_RULES_LIST")
                    put("items", JSONArray().apply { all.forEach { put(serializeRule(it)) } })
                }.toString()
                ActionExecutionResult("Cleared ${all.size} learned merchant rule(s).", undo)
            }
            else -> error("Unsupported RULES/MERCHANT op: $op")
        }
    }

    private suspend fun executeMemoryOp(op: String, payload: JSONObject): ActionExecutionResult {
        return when (op) {
            "UPSERT" -> {
                val itemsArr = payload.optJSONArray("items")
                val texts = if (itemsArr != null && itemsArr.length() > 0) {
                    (0 until itemsArr.length()).mapNotNull { itemsArr.optString(it, "").trim().takeIf { s -> s.isNotBlank() } }
                } else {
                    listOfNotNull(payload.optString("text", payload.optString("memoryText", "")).trim().takeIf { it.isNotBlank() })
                }
                require(texts.isNotEmpty()) { "Memory text cannot be empty." }
                val insertedIds = mutableListOf<Long>()
                texts.forEach { t ->
                    val id = repository.addClassificationMemory(t, createdFrom = "AGENT")
                    if (id > 0L) insertedIds.add(id)
                }
                val undo = if (insertedIds.isNotEmpty()) {
                    JSONObject().apply {
                        put("undoType", "DELETE_MEMORY_IDS")
                        put("ids", JSONArray(insertedIds))
                    }.toString()
                } else null
                ActionExecutionResult("Saved ${insertedIds.size.coerceAtLeast(1)} classification preference(s).", undo)
            }
            "DELETE" -> {
                val memId = payload.optLong("id", payload.optLong("memoryId", -1L))
                val query = payload.optString("text", payload.optString("pattern", "")).trim()
                val all = repository.getAllMemoriesOnce()
                val target = when {
                    memId > 0L -> all.firstOrNull { it.id == memId }
                    query.isNotBlank() -> all.firstOrNull { it.memoryText.contains(query, ignoreCase = true) }
                    else -> null
                } ?: error("No matching classification memory found.")
                repository.deleteClassificationMemory(target.id)
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_MEMORIES_LIST")
                    put("items", JSONArray().put(serializeMemory(target)))
                }.toString()
                ActionExecutionResult("Deleted classification memory.", undo)
            }
            "CLEAR_ALL" -> {
                val all = repository.getAllMemoriesOnce()
                require(all.isNotEmpty()) { "Classification memories are already empty." }
                repository.deleteAllMemories()
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_MEMORIES_LIST")
                    put("items", JSONArray().apply { all.forEach { put(serializeMemory(it)) } })
                }.toString()
                ActionExecutionResult("Cleared ${all.size} classification memory item(s).", undo)
            }
            else -> error("Unsupported RULES/MEMORY op: $op")
        }
    }

    private suspend fun executeIgnoreRuleOp(op: String, payload: JSONObject): ActionExecutionResult {
        return when (op) {
            "UPSERT" -> {
                val pattern = payload.getString("pattern").trim()
                require(pattern.length >= 2) { "Ignore pattern must be at least 2 characters." }
                val matchType = payload.optString("matchType", IgnoreMatchType.SENDER)
                val reason = payload.optString("reason", "Blocked promo / spam alert")
                val deleteExisting = payload.optBoolean("deleteMatchingExisting", false)
                val ruleId = repository.addIgnoredAlertRule(pattern = pattern, matchType = matchType, reason = reason)
                val matchingTxs = if (deleteExisting) repository.findTransactionsMatchingPattern(pattern) else emptyList()
                val removed = if (deleteExisting) repository.deleteTransactionsMatchingPattern(pattern) else 0
                val undo = JSONObject().apply {
                    put("undoType", "DELETE_IGNORE_AND_RESTORE_TXS")
                    put("ruleId", ruleId)
                    put("deletedTxs", JSONArray().apply { matchingTxs.forEach { put(serializeTransaction(it)) } })
                }.toString()
                val msg = if (removed > 0) {
                    "Blocked future alerts matching '$pattern' and removed $removed false-positive transaction(s)."
                } else {
                    "Blocked future alerts matching '$pattern'."
                }
                ActionExecutionResult(msg, undo)
            }
            "DELETE" -> {
                val id = payload.optLong("id", payload.optLong("ruleId", -1L))
                val pattern = payload.optString("pattern", "").trim()
                val all = repository.getAllIgnoredAlertRulesOnce()
                val target = when {
                    id > 0L -> all.firstOrNull { it.id == id }
                    pattern.isNotBlank() -> all.firstOrNull {
                        it.displayLabel.equals(pattern, ignoreCase = true) ||
                            it.normalizedPattern.contains(LedgerRepository.normalizePattern(pattern))
                    }
                    else -> null
                } ?: error("No matching blocked alert rule found.")
                repository.deleteIgnoredAlertRule(target.id)
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_IGNORE_LIST")
                    put("items", JSONArray().put(serializeIgnoreRule(target)))
                }.toString()
                ActionExecutionResult("Unblocked alert rule '${target.displayLabel}'.", undo)
            }
            "CLEAR_ALL" -> {
                val all = repository.getAllIgnoredAlertRulesOnce()
                require(all.isNotEmpty()) { "Blocked alert rules list is already empty." }
                repository.deleteAllIgnoredAlertRules()
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_IGNORE_LIST")
                    put("items", JSONArray().apply { all.forEach { put(serializeIgnoreRule(it)) } })
                }.toString()
                ActionExecutionResult("Cleared ${all.size} blocked alert rule(s).", undo)
            }
            else -> error("Unsupported RULES/IGNORE op: $op")
        }
    }

    // --- 3. SUBSCRIPTIONS Power Tool ---

    private suspend fun executeSubscriptionsTool(payload: JSONObject): ActionExecutionResult {
        val op = payload.optString("op", "ADD").trim().uppercase(Locale.US)
        return when (op) {
            "ADD" -> {
                val name = payload.getString("name").trim()
                require(name.isNotBlank()) { "Subscription name cannot be empty." }
                val isTrial = payload.optBoolean("isFreeTrial", false)
                val amountMinor = if (payload.has("amount") && !payload.isNull("amount")) {
                    MoneyMath.parseJsonAmountToMinor(payload, "amount", allowZero = isTrial)
                        ?: error("Subscription amount must be between ${if (isTrial) "0.00" else "0.01"} and 1,000,000,000.00.")
                } else if (isTrial) {
                    0L
                } else {
                    error("Paid subscription requires a positive amount.")
                }
                val cycle = normalizeSubCycle(payload.optString("billingCycle", SubscriptionCycle.MONTHLY))
                val customDays = payload.optInt("customCycleDays", 30).coerceIn(1, 365)
                val rawTrialDate = payload.optString("trialEndDate", "").trim()
                val trialEndMillis = if (rawTrialDate.isNotBlank()) {
                    parseIsoDateNoon(rawTrialDate) ?: error("Invalid trialEndDate: '$rawTrialDate'.")
                } else null
                val rawNextDate = payload.optString("nextBillingDate", "").trim()
                val nextBillingMillis = if (rawNextDate.isNotBlank()) {
                    parseIsoDateNoon(rawNextDate) ?: error("Invalid nextBillingDate: '$rawNextDate'.")
                } else {
                    trialEndMillis ?: SubscriptionEntity.addOneCycle(System.currentTimeMillis(), cycle, customDays)
                }
                val remindDays = payload.optInt("remindDaysBefore", 2).coerceIn(0, 30)
                val cancelUrl = payload.optString("cancelUrl", "").trim()
                val notes = payload.optString("notes", "").trim()

                val subId = repository.upsertSubscription(
                    SubscriptionEntity(
                        name = name,
                        amountMinor = amountMinor,
                        billingCycle = cycle,
                        customCycleDays = customDays,
                        isFreeTrial = isTrial,
                        trialEndMillis = if (isTrial) (trialEndMillis ?: nextBillingMillis) else null,
                        nextBillingMillis = nextBillingMillis,
                        remindDaysBefore = remindDays,
                        status = SubscriptionStatus.ACTIVE,
                        categoryId = "subscriptions",
                        cancelUrl = cancelUrl,
                        notes = notes
                    )
                )
                val undo = JSONObject().apply {
                    put("undoType", "DELETE_SUB")
                    put("subId", subId)
                }.toString()
                ActionExecutionResult(
                    "Added ${if (isTrial) "free trial" else "subscription"} '$name' with ${remindDays}d advance reminder.",
                    undo
                )
            }
            "UPDATE" -> {
                val existing = findSubscription(payload) ?: error("Subscription not found to update.")
                val nextCycle = if (payload.has("billingCycle")) {
                    normalizeSubCycle(payload.optString("billingCycle", existing.billingCycle))
                } else existing.billingCycle
                val nextCustomDays = if (payload.has("customCycleDays")) {
                    payload.optInt("customCycleDays", existing.customCycleDays).coerceIn(1, 365)
                } else existing.customCycleDays
                val nextTrial = if (payload.has("isFreeTrial")) payload.optBoolean("isFreeTrial") else existing.isFreeTrial
                val nextAmount = if (payload.has("amount") && !payload.isNull("amount")) {
                    MoneyMath.parseJsonAmountToMinor(payload, "amount", allowZero = nextTrial)
                        ?: error("Subscription amount must be between ${if (nextTrial) "0.00" else "0.01"} and 1,000,000,000.00.")
                } else existing.amountMinor
                val nextTrialEnd = if (payload.has("trialEndDate")) {
                    val raw = payload.optString("trialEndDate", "").trim()
                    if (raw.isNotBlank()) parseIsoDateNoon(raw) ?: error("Invalid trialEndDate: '$raw'.") else null
                } else existing.trialEndMillis
                val nextBill = if (payload.has("nextBillingDate")) {
                    val raw = payload.optString("nextBillingDate", "").trim()
                    if (raw.isNotBlank()) parseIsoDateNoon(raw) ?: error("Invalid nextBillingDate: '$raw'.") else existing.nextBillingMillis
                } else existing.nextBillingMillis
                val nextStatus = if (payload.has("status")) {
                    normalizeSubStatus(payload.optString("status", existing.status))
                } else existing.status

                val updated = existing.copy(
                    name = payload.optString("newName", existing.name).trim().ifBlank { existing.name },
                    amountMinor = nextAmount,
                    billingCycle = nextCycle,
                    customCycleDays = nextCustomDays,
                    isFreeTrial = nextTrial,
                    trialEndMillis = if (nextTrial) (nextTrialEnd ?: nextBill) else null,
                    nextBillingMillis = nextBill,
                    remindDaysBefore = if (payload.has("remindDaysBefore")) {
                        payload.optInt("remindDaysBefore", existing.remindDaysBefore).coerceIn(0, 30)
                    } else existing.remindDaysBefore,
                    status = nextStatus,
                    cancelUrl = if (payload.has("cancelUrl")) payload.optString("cancelUrl", "").trim() else existing.cancelUrl,
                    notes = if (payload.has("notes")) payload.optString("notes", "").trim() else existing.notes
                )
                repository.updateSubscription(updated)
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_SUB")
                    put("sub", serializeSubscription(existing))
                }.toString()
                ActionExecutionResult("Updated subscription '${updated.name}'.", undo)
            }
            "SET_STATUS" -> {
                val existing = findSubscription(payload) ?: error("Subscription not found.")
                val status = normalizeSubStatus(payload.optString("status", SubscriptionStatus.CANCELLED))
                repository.updateSubscriptionStatus(existing.id, status)
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_SUB")
                    put("sub", serializeSubscription(existing))
                }.toString()
                ActionExecutionResult("Updated '${existing.name}' status to $status.", undo)
            }
            "DELETE" -> {
                val existing = findSubscription(payload) ?: error("Subscription not found to delete.")
                repository.deleteSubscription(existing.id)
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_SUB")
                    put("sub", serializeSubscription(existing))
                }.toString()
                ActionExecutionResult("Deleted subscription '${existing.name}'.", undo)
            }
            "CLEAR_ALL" -> {
                val all = repository.getAllSubscriptionsOnce()
                require(all.isNotEmpty()) { "No tracked subscriptions to clear." }
                repository.deleteAllSubscriptions()
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_SUBS_LIST")
                    put("items", JSONArray().apply { all.forEach { put(serializeSubscription(it)) } })
                }.toString()
                ActionExecutionResult("Cleared ${all.size} tracked subscription(s).", undo)
            }
            else -> error("Unsupported SUBSCRIPTIONS op: $op")
        }
    }

    private suspend fun findSubscription(payload: JSONObject): SubscriptionEntity? {
        val subId = payload.optLong("id", payload.optLong("subscriptionId", -1L))
        val name = payload.optString("name", "").trim()
        return when {
            subId > 0L -> repository.getSubscriptionById(subId)
            name.isNotBlank() -> repository.getAllSubscriptionsOnce().firstOrNull {
                it.name.equals(name, ignoreCase = true) || it.name.contains(name, ignoreCase = true)
            }
            else -> null
        }
    }

    // --- 4. CATEGORIES Power Tool ---

    private suspend fun executeCategoriesTool(payload: JSONObject): ActionExecutionResult {
        val op = payload.optString("op", "ADD").trim().uppercase(Locale.US)
        return when (op) {
            "ADD" -> {
                val name = payload.getString("name").trim()
                require(name.isNotBlank()) { "Category name cannot be empty." }
                val type = normalizeTxType(payload.optString("type", TxType.EXPENSE).uppercase(Locale.US))
                val colorHex = payload.optLong("colorHex", 0xFF38BDF8L)
                val iconKey = payload.optString("iconKey", "label").ifBlank { "label" }
                val created = repository.addCustomCategory(name = name, type = type, colorHex = colorHex, iconKey = iconKey)
                val undo = JSONObject().apply {
                    put("undoType", "DELETE_CUSTOM_CATEGORY")
                    put("categoryId", created.id)
                }.toString()
                ActionExecutionResult("Added custom $type category '${created.name}' (${created.id}).", undo)
            }
            "DELETE" -> {
                val id = payload.optString("id", payload.optString("categoryId", "")).trim()
                val name = payload.optString("name", "").trim()
                val customCats = repository.getAllCategoriesOnce().filter { !it.isDefault }
                val target = when {
                    id.isNotBlank() -> customCats.firstOrNull { it.id.equals(id, ignoreCase = true) }
                    name.isNotBlank() -> customCats.firstOrNull { it.name.equals(name, ignoreCase = true) }
                    else -> null
                } ?: error("Custom category not found (built-in categories cannot be deleted).")
                repository.deleteCustomCategory(target.id)
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_CATEGORIES_LIST")
                    put("items", JSONArray().put(serializeCategory(target)))
                }.toString()
                ActionExecutionResult("Deleted custom category '${target.name}'.", undo)
            }
            "CLEAR_CUSTOM" -> {
                val customCats = repository.getAllCategoriesOnce().filter { !it.isDefault }
                require(customCats.isNotEmpty()) { "There are no custom categories to clear." }
                repository.deleteAllCustomCategories()
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_CATEGORIES_LIST")
                    put("items", JSONArray().apply { customCats.forEach { put(serializeCategory(it)) } })
                }.toString()
                ActionExecutionResult("Cleared ${customCats.size} custom category(s).", undo)
            }
            else -> error("Unsupported CATEGORIES op: $op")
        }
    }

    // --- 5. SETTINGS Power Tool ---

    private suspend fun executeSettingsTool(payload: JSONObject): ActionExecutionResult {
        var newCapMinor: Long? = null
        var newCurrencySymbol: String? = null
        var newAutoSms: Boolean? = null
        var newAutoNotifs: Boolean? = null
        val changes = mutableListOf<String>()

        if (payload.has("monthlyCap") && !payload.isNull("monthlyCap")) {
            val capMinor = MoneyMath.parseJsonAmountToMinor(payload, "monthlyCap", allowZero = false)
                ?: error("Monthly cap must be between 0.01 and 1,000,000,000.00.")
            newCapMinor = capMinor
        }
        if (payload.has("currencySymbol") && !payload.isNull("currencySymbol")) {
            val sym = payload.optString("currencySymbol", "").trim().take(4)
            if (sym.isNotBlank()) {
                newCurrencySymbol = sym
                changes.add("currency -> $sym")
            }
        }
        if (payload.has("autoCaptureSms") && !payload.isNull("autoCaptureSms")) {
            val v = payload.optBoolean("autoCaptureSms")
            newAutoSms = v
            changes.add("SMS capture -> ${if (v) "on" else "off"}")
        }
        if (payload.has("autoCaptureNotifications") && !payload.isNull("autoCaptureNotifications")) {
            val v = payload.optBoolean("autoCaptureNotifications")
            newAutoNotifs = v
            changes.add("notification capture -> ${if (v) "on" else "off"}")
        }
        require(newCapMinor != null || changes.isNotEmpty()) { "No recognized settings fields were provided." }

        lateinit var before: com.example.data.prefs.AppSettings
        var finalSymbol = "$"
        settingsRepo.update { current ->
            before = current
            finalSymbol = newCurrencySymbol ?: current.currencySymbol
            current.copy(
                monthlyCapMinor = newCapMinor ?: current.monthlyCapMinor,
                currencySymbol = finalSymbol,
                autoCaptureSms = newAutoSms ?: current.autoCaptureSms,
                autoCaptureNotifications = newAutoNotifs ?: current.autoCaptureNotifications
            )
        }
        if (newCapMinor != null) {
            changes.add(0, "monthly cap -> $finalSymbol${FinancialAgentEngine.formatMinor(newCapMinor)}")
        }

        val undo = JSONObject().apply {
            put("undoType", "RESTORE_SETTINGS")
            put("monthlyCapMinor", before.monthlyCapMinor)
            put("currencySymbol", before.currencySymbol)
            put("autoCaptureSms", before.autoCaptureSms)
            put("autoCaptureNotifications", before.autoCaptureNotifications)
        }.toString()
        return ActionExecutionResult("Updated settings (${changes.joinToString(", ")}).", undo)
    }

    // --- 6. WORKSPACE_RESET Power Tool ---

    private suspend fun executeWorkspaceResetTool(payload: JSONObject): ActionExecutionResult {
        val scope = payload.optString("scope", "CUSTOM").trim().uppercase(Locale.US)
        val defaultTx = scope == "LEDGER_AND_LOGS" || scope == "FULL_FRESH_START"
        val defaultAlerts = scope == "LEDGER_AND_LOGS" || scope == "FULL_FRESH_START"
        val defaultEverythingElse = scope == "FULL_FRESH_START"

        val clearTx = if (payload.has("transactions")) payload.optBoolean("transactions") else defaultTx
        val clearAlerts = if (payload.has("alertLogs")) payload.optBoolean("alertLogs") else defaultAlerts
        val clearRules = if (payload.has("merchantRules")) payload.optBoolean("merchantRules") else defaultEverythingElse
        val clearMemories = if (payload.has("memories")) payload.optBoolean("memories") else defaultEverythingElse
        val clearIgnore = if (payload.has("ignoreRules")) payload.optBoolean("ignoreRules") else defaultEverythingElse
        val clearSubs = if (payload.has("subscriptions")) payload.optBoolean("subscriptions") else defaultEverythingElse
        val clearCustomCats = if (payload.has("customCategories")) payload.optBoolean("customCategories") else defaultEverythingElse
        val clearChat = payload.optBoolean("chatHistory", false)

        require(
            clearTx || clearAlerts || clearRules || clearMemories || clearIgnore ||
                clearSubs || clearCustomCats || clearChat
        ) { "Select at least one data section to reset." }

        // Snapshot everything being cleared so 1-tap Undo works even after a full wipe!
        val snapTxs = if (clearTx) repository.getAllTransactionsOnce() else emptyList()
        val snapAlerts = if (clearAlerts) repository.getAllRawAlertsOnce().take(500) else emptyList()
        val snapRules = if (clearRules) repository.getAllRulesOnce() else emptyList()
        val snapMemories = if (clearMemories) repository.getAllMemoriesOnce() else emptyList()
        val snapIgnore = if (clearIgnore) repository.getAllIgnoredAlertRulesOnce() else emptyList()
        val snapSubs = if (clearSubs) repository.getAllSubscriptionsOnce() else emptyList()
        val snapCustomCats = if (clearCustomCats) repository.getAllCategoriesOnce().filter { !it.isDefault } else emptyList()

        val summary = repository.resetWorkspace(
            clearTransactions = clearTx,
            clearAlertLogs = clearAlerts,
            clearMerchantRules = clearRules,
            clearMemories = clearMemories,
            clearIgnoreRules = clearIgnore,
            clearSubscriptions = clearSubs,
            clearCustomCategories = clearCustomCats,
            clearChatHistory = clearChat
        )

        val undo = if (!clearChat && snapTxs.size <= MAX_UNDO_TX_SNAPSHOT) {
            JSONObject().apply {
                put("undoType", "RESTORE_WORKSPACE")
                if (snapTxs.isNotEmpty()) put("transactions", JSONArray().apply { snapTxs.forEach { put(serializeTransaction(it)) } })
                if (snapAlerts.isNotEmpty()) put("alerts", JSONArray().apply { snapAlerts.forEach { put(serializeRawAlert(it)) } })
                if (snapRules.isNotEmpty()) put("rules", JSONArray().apply { snapRules.forEach { put(serializeRule(it)) } })
                if (snapMemories.isNotEmpty()) put("memories", JSONArray().apply { snapMemories.forEach { put(serializeMemory(it)) } })
                if (snapIgnore.isNotEmpty()) put("ignoreRules", JSONArray().apply { snapIgnore.forEach { put(serializeIgnoreRule(it)) } })
                if (snapSubs.isNotEmpty()) put("subscriptions", JSONArray().apply { snapSubs.forEach { put(serializeSubscription(it)) } })
                if (snapCustomCats.isNotEmpty()) put("customCategories", JSONArray().apply { snapCustomCats.forEach { put(serializeCategory(it)) } })
            }.toString()
        } else null

        return ActionExecutionResult(summary.toDisplayMessage(), undo)
    }

    // --- Full Undo Engine ---

    suspend fun undo(undoSnapshotJson: String): Result<String> = runCatching {
        val obj = JSONObject(undoSnapshotJson)
        repository.runInTransaction {
            undoObject(obj)
        }
    }

    private suspend fun undoObject(obj: JSONObject): String {
        return when (val type = obj.getString("undoType")) {
            "COMPOSITE" -> {
                val steps = obj.getJSONArray("steps")
                val messages = mutableListOf<String>()
                for (i in steps.length() - 1 downTo 0) {
                    val step = steps.optJSONObject(i) ?: continue
                    messages.add(undoObject(step))
                }
                messages.joinToString(" ")
            }
            "DELETE_TX" -> {
                val txId = obj.getLong("txId")
                repository.deleteTransaction(txId)
                "Removed added transaction #$txId."
            }
            "DELETE_TX_IDS" -> {
                val arr = obj.getJSONArray("ids")
                val ids = (0 until arr.length()).map { arr.getLong(it) }
                val removed = repository.deleteTransactionsByIds(ids)
                "Removed $removed added transaction(s)."
            }
            "RESTORE_TX" -> {
                val tx = deserializeTransaction(obj.getJSONObject("tx"))
                repository.reinsertTransaction(tx)
                "Restored transaction '${tx.merchant}'."
            }
            "RESTORE_TX_LIST" -> {
                val arr = obj.getJSONArray("items")
                val items = (0 until arr.length()).map { deserializeTransaction(arr.getJSONObject(it)) }
                repository.reinsertTransactions(items)
                "Restored ${items.size} transaction(s)."
            }
            "RESTORE_RULE" -> {
                val rule = deserializeRule(obj.getJSONObject("rule"))
                repository.upsertRuleRaw(rule)
                "Restored rule for '${rule.displayMerchant}'."
            }
            "RESTORE_RULES_LIST" -> {
                val arr = obj.getJSONArray("items")
                val rules = (0 until arr.length()).map { deserializeRule(arr.getJSONObject(it)) }
                repository.reinsertRules(rules)
                "Restored ${rules.size} merchant rule(s)."
            }
            "RESTORE_RULE_AND_TXS" -> {
                val createdPattern = obj.optString("createdRulePattern", "")
                if (obj.has("previousRule") && !obj.isNull("previousRule")) {
                    val prev = deserializeRule(obj.getJSONObject("previousRule"))
                    repository.upsertRuleRaw(prev)
                } else if (createdPattern.isNotBlank()) {
                    repository.deleteRuleByNormalizedPattern(createdPattern)
                }
                val memId = obj.optLong("createdMemoryId", -1L)
                if (memId > 0L) repository.deleteClassificationMemory(memId)
                val arr = obj.optJSONArray("previousTxs")
                var count = 0
                if (arr != null) {
                    val items = (0 until arr.length()).map { deserializeTransaction(arr.getJSONObject(it)) }
                    repository.reinsertTransactions(items)
                    count = items.size
                }
                "Reverted merchant rule and $count transaction(s)."
            }
            "RESTORE_CAP" -> {
                val prevCap = obj.getLong("previousCapMinor")
                settingsRepo.update { it.copy(monthlyCapMinor = prevCap) }
                "Restored previous monthly spending cap."
            }
            "RESTORE_SETTINGS" -> {
                settingsRepo.update { current ->
                    current.copy(
                        monthlyCapMinor = obj.optLong("monthlyCapMinor", current.monthlyCapMinor),
                        currencySymbol = obj.optString("currencySymbol", current.currencySymbol),
                        autoCaptureSms = obj.optBoolean("autoCaptureSms", current.autoCaptureSms),
                        autoCaptureNotifications = obj.optBoolean("autoCaptureNotifications", current.autoCaptureNotifications)
                    )
                }
                "Restored previous budget & capture settings."
            }
            "DELETE_MEMORY" -> {
                repository.deleteClassificationMemory(obj.getLong("memoryId"))
                "Removed saved classification memory."
            }
            "DELETE_MEMORY_IDS" -> {
                val arr = obj.getJSONArray("ids")
                for (i in 0 until arr.length()) {
                    repository.deleteClassificationMemory(arr.getLong(i))
                }
                "Removed ${arr.length()} saved classification preference(s)."
            }
            "RESTORE_MEMORIES_LIST" -> {
                val arr = obj.getJSONArray("items")
                val list = (0 until arr.length()).map { deserializeMemory(arr.getJSONObject(it)) }
                repository.reinsertMemories(list)
                "Restored ${list.size} classification memory item(s)."
            }
            "DELETE_IGNORE_AND_RESTORE_TXS" -> {
                val ruleId = obj.optLong("ruleId", -1L)
                if (ruleId > 0L) repository.deleteIgnoredAlertRule(ruleId)
                val arr = obj.optJSONArray("deletedTxs")
                var restored = 0
                if (arr != null) {
                    val items = (0 until arr.length()).map { deserializeTransaction(arr.getJSONObject(it)) }
                    repository.reinsertTransactions(items)
                    restored = items.size
                }
                if (restored > 0) "Removed ignore rule and restored $restored transaction(s)."
                else "Removed ignore rule."
            }
            "RESTORE_IGNORE_LIST" -> {
                val arr = obj.getJSONArray("items")
                val list = (0 until arr.length()).map { deserializeIgnoreRule(arr.getJSONObject(it)) }
                repository.reinsertIgnoredAlertRules(list)
                "Restored ${list.size} blocked alert rule(s)."
            }
            "DELETE_SUB" -> {
                repository.deleteSubscription(obj.getLong("subId"))
                "Removed added subscription."
            }
            "RESTORE_SUB" -> {
                val sub = deserializeSubscription(obj.getJSONObject("sub"))
                repository.upsertSubscription(sub)
                "Restored subscription '${sub.name}'."
            }
            "RESTORE_SUBS_LIST" -> {
                val arr = obj.getJSONArray("items")
                val list = (0 until arr.length()).map { deserializeSubscription(arr.getJSONObject(it)) }
                repository.reinsertSubscriptions(list)
                "Restored ${list.size} subscription(s)."
            }
            "DELETE_CUSTOM_CATEGORY" -> {
                repository.deleteCustomCategory(obj.getString("categoryId"))
                "Removed custom category."
            }
            "RESTORE_CATEGORIES_LIST" -> {
                val arr = obj.getJSONArray("items")
                for (i in 0 until arr.length()) {
                    repository.upsertCategory(deserializeCategory(arr.getJSONObject(i)))
                }
                "Restored ${arr.length()} custom category(s)."
            }
            "RESTORE_WORKSPACE" -> {
                val parts = mutableListOf<String>()
                obj.optJSONArray("customCategories")?.let { arr ->
                    for (i in 0 until arr.length()) repository.upsertCategory(deserializeCategory(arr.getJSONObject(i)))
                    if (arr.length() > 0) parts.add("${arr.length()} custom category(s)")
                }
                obj.optJSONArray("rules")?.let { arr ->
                    val list = (0 until arr.length()).map { deserializeRule(arr.getJSONObject(it)) }
                    repository.reinsertRules(list)
                    if (list.isNotEmpty()) parts.add("${list.size} rule(s)")
                }
                obj.optJSONArray("memories")?.let { arr ->
                    val list = (0 until arr.length()).map { deserializeMemory(arr.getJSONObject(it)) }
                    repository.reinsertMemories(list)
                    if (list.isNotEmpty()) parts.add("${list.size} memory item(s)")
                }
                obj.optJSONArray("ignoreRules")?.let { arr ->
                    val list = (0 until arr.length()).map { deserializeIgnoreRule(arr.getJSONObject(it)) }
                    repository.reinsertIgnoredAlertRules(list)
                    if (list.isNotEmpty()) parts.add("${list.size} blocked rule(s)")
                }
                obj.optJSONArray("subscriptions")?.let { arr ->
                    val list = (0 until arr.length()).map { deserializeSubscription(arr.getJSONObject(it)) }
                    repository.reinsertSubscriptions(list)
                    if (list.isNotEmpty()) parts.add("${list.size} subscription(s)")
                }
                obj.optJSONArray("transactions")?.let { arr ->
                    val list = (0 until arr.length()).map { deserializeTransaction(arr.getJSONObject(it)) }
                    repository.reinsertTransactions(list)
                    if (list.isNotEmpty()) parts.add("${list.size} transaction(s)")
                }
                obj.optJSONArray("alerts")?.let { arr ->
                    val list = (0 until arr.length()).map { deserializeRawAlert(arr.getJSONObject(it)) }
                    repository.reinsertRawAlerts(list)
                    if (list.isNotEmpty()) parts.add("${list.size} alert log(s)")
                }
                if (parts.isEmpty()) "Workspace state restored." else "Restored ${parts.joinToString(", ")}."
            }
            else -> error("Unsupported undo type: $type")
        }
    }

    companion object {
        private const val MAX_UNDO_TX_SNAPSHOT = 2000

        fun parseTransactionFilter(obj: JSONObject): TransactionFilter {
            val ids = mutableSetOf<Long>()
            obj.optJSONArray("ids")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val v = arr.optLong(i, -1L)
                    if (v > 0L) ids.add(v)
                }
            }
            val singleId = obj.optLong("transactionId", obj.optLong("id", -1L))
            if (singleId > 0L) ids.add(singleId)

            val fromMillis = parseIsoDateStart(obj.optString("fromDate", ""))
            val toMillis = parseIsoDateEnd(obj.optString("toDate", ""))
            val minMinor = MoneyMath.parseJsonAmountToMinor(obj, "minAmount", allowZero = true)
            val maxMinor = MoneyMath.parseJsonAmountToMinor(obj, "maxAmount", allowZero = true)
            val needsReview = if (obj.has("needsReview") && !obj.isNull("needsReview")) {
                obj.optBoolean("needsReview")
            } else null

            return TransactionFilter(
                all = obj.optBoolean("all", false),
                ids = ids.takeIf { it.isNotEmpty() },
                pattern = obj.optString("pattern", "").trim().takeIf { it.isNotEmpty() },
                type = obj.optString("type", obj.optString("txType", "")).trim().takeIf { it.isNotEmpty() },
                categoryId = obj.optString("categoryId", "").trim().takeIf { it.isNotEmpty() },
                source = obj.optString("source", "").trim().takeIf { it.isNotEmpty() },
                needsReview = needsReview,
                fromDateMillis = fromMillis,
                toDateMillis = toMillis,
                minAmountMinor = minMinor,
                maxAmountMinor = maxMinor
            )
        }

        fun isDestructiveActionJson(proposedActionJson: String?): Boolean {
            if (proposedActionJson.isNullOrBlank()) return false
            return runCatching {
                val root = JSONObject(proposedActionJson)
                isDestructiveActionObj(root.optString("actionType", ""), root.optJSONObject("payload") ?: root)
            }.getOrDefault(false)
        }

        private fun isDestructiveActionObj(actionType: String, payload: JSONObject): Boolean {
            val type = actionType.uppercase(Locale.US)
            return when (type) {
                "WORKSPACE_RESET", "DELETE_TRANSACTION", "DELETE_MERCHANT_RULE" -> true
                "TRANSACTIONS" -> payload.optString("op", "").equals("DELETE", ignoreCase = true)
                "RULES", "SUBSCRIPTIONS", "CATEGORIES" -> {
                    val op = payload.optString("op", "").uppercase(Locale.US)
                    op == "DELETE" || op == "CLEAR_ALL" || op == "CLEAR_CUSTOM"
                }
                "BATCH" -> {
                    val arr = payload.optJSONArray("actions") ?: return false
                    (0 until arr.length()).any { idx ->
                        val sub = arr.optJSONObject(idx) ?: return@any false
                        isDestructiveActionObj(sub.optString("actionType", ""), sub.optJSONObject("payload") ?: sub)
                    }
                }
                else -> false
            }
        }

        private fun normalizeTxType(raw: String): String = when (raw) {
            TxType.INCOME -> TxType.INCOME
            TxType.NON_EXPENSE -> TxType.NON_EXPENSE
            else -> TxType.EXPENSE
        }

        private fun defaultCategoryForType(type: String): String = when (type) {
            TxType.INCOME -> "salary"
            TxType.NON_EXPENSE -> "transfer"
            else -> "other"
        }

        private fun normalizeSubCycle(raw: String): String {
            val upper = raw.trim().uppercase(Locale.US)
            return if (upper in setOf(
                    SubscriptionCycle.WEEKLY,
                    SubscriptionCycle.MONTHLY,
                    SubscriptionCycle.QUARTERLY,
                    SubscriptionCycle.YEARLY,
                    SubscriptionCycle.CUSTOM_DAYS
                )
            ) upper else SubscriptionCycle.MONTHLY
        }

        private fun normalizeSubStatus(raw: String): String {
            val upper = raw.trim().uppercase(Locale.US)
            return if (upper in setOf(
                    SubscriptionStatus.ACTIVE,
                    SubscriptionStatus.PAUSED,
                    SubscriptionStatus.CANCELLED
                )
            ) upper else SubscriptionStatus.ACTIVE
        }

        private fun parseIsoDateParts(raw: String): Triple<Int, Int, Int>? {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return null
            val match = Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})(?:[T\\s].*)?$").find(trimmed) ?: return null
            val y = match.groupValues[1].toIntOrNull()?.takeIf { it in 1900..2200 } ?: return null
            val m = match.groupValues[2].toIntOrNull()?.takeIf { it in 1..12 } ?: return null
            val d = match.groupValues[3].toIntOrNull()?.takeIf { it in 1..31 } ?: return null
            // Strict non-lenient calendar check (rejects impossible dates like 2026-02-31)
            val valid = runCatching {
                Calendar.getInstance().apply {
                    isLenient = false
                    clear()
                    set(y, m - 1, d, 12, 0, 0)
                    timeInMillis // forces strict validation
                }
            }.isSuccess
            return if (valid) Triple(y, m - 1, d) else null
        }

        fun parseIsoDateStart(raw: String): Long? {
            val (y, m, d) = parseIsoDateParts(raw) ?: return null
            return Calendar.getInstance().apply {
                isLenient = false
                clear()
                set(y, m, d, 0, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }

        fun parseIsoDateEnd(raw: String): Long? {
            val (y, m, d) = parseIsoDateParts(raw) ?: return null
            return Calendar.getInstance().apply {
                isLenient = false
                clear()
                set(y, m, d, 23, 59, 59)
                set(Calendar.MILLISECOND, 999)
            }.timeInMillis
        }

        fun parseIsoDateNoon(raw: String): Long? {
            val (y, m, d) = parseIsoDateParts(raw) ?: return null
            return Calendar.getInstance().apply {
                isLenient = false
                clear()
                set(y, m, d, 12, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }

        fun serializeTransaction(tx: TransactionEntity): JSONObject = JSONObject().apply {
            put("id", tx.id)
            put("amountMinor", tx.amountMinor)
            put("type", tx.type)
            put("merchant", tx.merchant)
            put("rawDescription", tx.rawDescription)
            put("note", tx.note)
            put("categoryId", tx.categoryId)
            put("timestampMillis", tx.timestampMillis)
            put("source", tx.source)
            put("dedupeHash", tx.dedupeHash)
            put("needsReview", tx.needsReview)
        }

        fun deserializeTransaction(o: JSONObject): TransactionEntity = TransactionEntity(
            id = o.optLong("id", 0L),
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

        fun serializeRule(r: MerchantRuleEntity): JSONObject = JSONObject().apply {
            put("id", r.id)
            put("normalizedPattern", r.normalizedPattern)
            put("displayMerchant", r.displayMerchant)
            put("categoryId", r.categoryId)
            if (r.targetTxType != null) put("targetTxType", r.targetTxType) else put("targetTxType", JSONObject.NULL)
            if (r.directionFilter != null) put("directionFilter", r.directionFilter) else put("directionFilter", JSONObject.NULL)
            put("alwaysAsk", r.alwaysAsk)
            put("explanation", r.explanation)
            put("createdFrom", r.createdFrom)
            put("matchCount", r.matchCount)
            put("updatedAt", r.updatedAt)
        }

        fun deserializeRule(o: JSONObject): MerchantRuleEntity = MerchantRuleEntity(
            id = o.optLong("id", 0L),
            normalizedPattern = o.getString("normalizedPattern"),
            displayMerchant = o.getString("displayMerchant"),
            categoryId = o.getString("categoryId"),
            targetTxType = if (o.isNull("targetTxType")) null else o.optString("targetTxType").takeIf { it.isNotBlank() },
            directionFilter = if (o.isNull("directionFilter")) null else o.optString("directionFilter").takeIf { it.isNotBlank() },
            alwaysAsk = o.optBoolean("alwaysAsk", false),
            explanation = o.optString("explanation", ""),
            createdFrom = o.optString("createdFrom", "AGENT"),
            matchCount = o.optInt("matchCount", 1),
            updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
        )

        fun serializeMemory(m: ClassificationMemoryEntity): JSONObject = JSONObject().apply {
            put("id", m.id)
            put("memoryText", m.memoryText)
            put("createdFrom", m.createdFrom)
            put("createdAt", m.createdAt)
        }

        fun deserializeMemory(o: JSONObject): ClassificationMemoryEntity = ClassificationMemoryEntity(
            id = o.optLong("id", 0L),
            memoryText = o.getString("memoryText"),
            createdFrom = o.optString("createdFrom", "AGENT"),
            createdAt = o.optLong("createdAt", System.currentTimeMillis())
        )

        fun serializeIgnoreRule(r: IgnoredAlertRuleEntity): JSONObject = JSONObject().apply {
            put("id", r.id)
            put("normalizedPattern", r.normalizedPattern)
            put("displayLabel", r.displayLabel)
            put("matchType", r.matchType)
            put("reason", r.reason)
            put("createdAt", r.createdAt)
        }

        fun deserializeIgnoreRule(o: JSONObject): IgnoredAlertRuleEntity = IgnoredAlertRuleEntity(
            id = o.optLong("id", 0L),
            normalizedPattern = o.getString("normalizedPattern"),
            displayLabel = o.getString("displayLabel"),
            matchType = o.optString("matchType", IgnoreMatchType.SENDER),
            reason = o.optString("reason", "Blocked alert"),
            createdAt = o.optLong("createdAt", System.currentTimeMillis())
        )

        fun serializeSubscription(sub: SubscriptionEntity): JSONObject = JSONObject().apply {
            put("id", sub.id)
            put("name", sub.name)
            put("amountMinor", sub.amountMinor)
            put("billingCycle", sub.billingCycle)
            put("customCycleDays", sub.customCycleDays)
            put("isFreeTrial", sub.isFreeTrial)
            if (sub.trialEndMillis != null) put("trialEndMillis", sub.trialEndMillis) else put("trialEndMillis", JSONObject.NULL)
            put("nextBillingMillis", sub.nextBillingMillis)
            put("remindDaysBefore", sub.remindDaysBefore)
            put("status", sub.status)
            put("categoryId", sub.categoryId)
            put("cancelUrl", sub.cancelUrl)
            put("notes", sub.notes)
            put("autoDetected", sub.autoDetected)
            put("lastNotifiedCycleMillis", sub.lastNotifiedCycleMillis)
            put("createdAt", sub.createdAt)
        }

        fun deserializeSubscription(o: JSONObject): SubscriptionEntity = SubscriptionEntity(
            id = o.optLong("id", 0L),
            name = o.getString("name"),
            amountMinor = o.getLong("amountMinor"),
            billingCycle = o.optString("billingCycle", SubscriptionCycle.MONTHLY),
            customCycleDays = o.optInt("customCycleDays", 30),
            isFreeTrial = o.optBoolean("isFreeTrial", false),
            trialEndMillis = if (o.isNull("trialEndMillis")) null else o.optLong("trialEndMillis"),
            nextBillingMillis = o.getLong("nextBillingMillis"),
            remindDaysBefore = o.optInt("remindDaysBefore", 2),
            status = o.optString("status", SubscriptionStatus.ACTIVE),
            categoryId = o.optString("categoryId", "subscriptions"),
            cancelUrl = o.optString("cancelUrl", ""),
            notes = o.optString("notes", ""),
            autoDetected = o.optBoolean("autoDetected", false),
            lastNotifiedCycleMillis = o.optLong("lastNotifiedCycleMillis", 0L),
            createdAt = o.optLong("createdAt", System.currentTimeMillis())
        )

        fun serializeCategory(cat: CategoryEntity): JSONObject = JSONObject().apply {
            put("id", cat.id)
            put("name", cat.name)
            put("iconKey", cat.iconKey)
            put("colorHex", cat.colorHex)
            put("type", cat.type)
            put("isDefault", cat.isDefault)
        }

        fun deserializeCategory(o: JSONObject): CategoryEntity = CategoryEntity(
            id = o.getString("id"),
            name = o.getString("name"),
            iconKey = o.optString("iconKey", "label"),
            colorHex = o.optLong("colorHex", 0xFF38BDF8L),
            type = o.optString("type", TxType.EXPENSE),
            isDefault = o.optBoolean("isDefault", false)
        )

        fun serializeRawAlert(a: RawAlertEntity): JSONObject = JSONObject().apply {
            put("id", a.id)
            put("sourceType", a.sourceType)
            put("sourceOrigin", a.sourceOrigin)
            put("title", a.title)
            put("body", a.body)
            put("receivedAt", a.receivedAt)
            put("status", a.status)
            if (a.linkedTransactionId != null) put("linkedTransactionId", a.linkedTransactionId) else put("linkedTransactionId", JSONObject.NULL)
        }

        fun deserializeRawAlert(o: JSONObject): RawAlertEntity = RawAlertEntity(
            id = o.optLong("id", 0L),
            sourceType = o.optString("sourceType", "SMS"),
            sourceOrigin = o.optString("sourceOrigin", ""),
            title = o.optString("title", ""),
            body = o.optString("body", ""),
            receivedAt = o.optLong("receivedAt", System.currentTimeMillis()),
            status = o.optString("status", "IMPORTED"),
            linkedTransactionId = if (o.isNull("linkedTransactionId")) null else o.optLong("linkedTransactionId")
        )

        fun buildTxListUndoJson(items: List<TransactionEntity>): String = JSONObject().apply {
            put("undoType", "RESTORE_TX_LIST")
            put("items", JSONArray().apply { items.forEach { put(serializeTransaction(it)) } })
        }.toString()

        fun buildRuleAndTxsUndoJson(
            previousRule: MerchantRuleEntity?,
            createdRulePattern: String,
            previousTxs: List<TransactionEntity>,
            createdMemoryId: Long?
        ): String = JSONObject().apply {
            put("undoType", "RESTORE_RULE_AND_TXS")
            if (previousRule != null) put("previousRule", serializeRule(previousRule)) else put("previousRule", JSONObject.NULL)
            put("createdRulePattern", createdRulePattern)
            if (createdMemoryId != null && createdMemoryId > 0L) put("createdMemoryId", createdMemoryId)
            put("previousTxs", JSONArray().apply { previousTxs.forEach { put(serializeTransaction(it)) } })
        }.toString()
    }
}
