package com.example.ai

import com.example.capture.BankAlertParser
import com.example.data.model.IgnoreMatchType
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.SubscriptionCycle
import com.example.data.model.SubscriptionEntity
import com.example.data.model.SubscriptionStatus
import com.example.data.model.TransactionEntity
import com.example.data.model.TxSource
import com.example.data.model.TxType
import com.example.data.prefs.AppSettings
import com.example.data.prefs.AppSettingsRepository
import com.example.data.repository.LedgerRepository
import com.example.parser.StagedTransaction
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

data class ProposedAgentAction(
    val actionType: String,
    val summary: String,
    val payload: JSONObject
)

data class ActionExecutionResult(
    val summary: String,
    val undoSnapshotJson: String? = null
)

data class ClarificationGroup(
    val patternKey: String,
    val sampleRawDescription: String,
    val sampleMerchant: String,
    val count: Int,
    val totalAmountMinor: Long,
    val txType: String,
    val question: String,
    val suggestedCategories: List<String>,
    val aiGuessedCategory: String,
    val rowTempIds: List<String> = emptyList(),
    val isLikelyPersonTransfer: Boolean = false
)

class FinancialAgentEngine(
    private val repository: LedgerRepository,
    private val settingsRepo: AppSettingsRepository,
    private val router: AiProviderRouter
) {
    suspend fun buildSystemContextPrompt(settings: AppSettings): String {
        val txs = repository.getAllTransactionsOnce()
        val categories = repository.getAllCategoriesOnce()
        val rules = repository.getAllRulesOnce()
        val memories = repository.getAllMemoriesOnce()
        val ignoredRules = repository.getAllIgnoredAlertRulesOnce()
        val subscriptions = repository.getAllSubscriptionsOnce()
        val catNames = categories.associate { it.id to it.name }

        val cal = Calendar.getInstance()
        val curYear = cal.get(Calendar.YEAR)
        val curMonth = cal.get(Calendar.MONTH)

        val monthTxs = txs.filter {
            val c = Calendar.getInstance().apply { timeInMillis = it.timestampMillis }
            c.get(Calendar.YEAR) == curYear && c.get(Calendar.MONTH) == curMonth
        }

        val monthSpent = monthTxs.filter { it.type == TxType.EXPENSE }.sumOf { it.amountMinor }
        val monthIncome = monthTxs.filter { it.type == TxType.INCOME }.sumOf { it.amountMinor }
        val monthNonExpense = monthTxs.filter { it.type == TxType.NON_EXPENSE }.sumOf { it.amountMinor }
        val remainingCap = settings.monthlyCapMinor - monthSpent
        val daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val dayOfMonth = cal.get(Calendar.DAY_OF_MONTH)
        val daysLeft = (daysInMonth - dayOfMonth + 1).coerceAtLeast(1)
        val dailySafe = (remainingCap / daysLeft).coerceAtLeast(0L)
        val cur = settings.currencySymbol

        val byCategory = monthTxs
            .filter { it.type == TxType.EXPENSE }
            .groupBy { it.categoryId }
            .mapValues { (_, list) -> list.sumOf { it.amountMinor } }
            .entries
            .sortedByDescending { it.value }
            .joinToString("; ") { (id, amt) ->
                "${catNames[id] ?: id}: $cur${formatMinor(amt)}"
            }.ifBlank { "No expenses logged this month" }

        val fmt = SimpleDateFormat("MMM dd", Locale.US)

        val needsReviewTxs = txs.filter { it.needsReview }.take(30)
        val needsReviewLines = needsReviewTxs.joinToString("\n") { tx ->
            formatTxLine(tx, fmt, cur)
        }.ifBlank { "None" }

        val recentLines = txs.take(50).joinToString("\n") { tx ->
            formatTxLine(tx, fmt, cur)
        }.ifBlank { "(Ledger is currently empty)" }

        val expenseCats = categories.filter { it.type == TxType.EXPENSE }.joinToString(", ") { "${it.id}(${it.name})" }
        val incomeCats = categories.filter { it.type == TxType.INCOME }.joinToString(", ") { "${it.id}(${it.name})" }
        val nonExpenseCats = categories.filter { it.type == TxType.NON_EXPENSE }.joinToString(", ") { "${it.id}(${it.name})" }

        val rulesStr = rules.take(40).joinToString("\n") { r ->
            val typeTag = r.targetTxType?.let { "/$it" } ?: ""
            val dirTag = r.directionFilter?.let { " dir=$it" } ?: ""
            val askTag = if (r.alwaysAsk) " [ALWAYS_ASK]" else ""
            "#${r.id} pattern=\"${r.normalizedPattern}\" -> \"${r.displayMerchant}\" [${r.categoryId}$typeTag]$dirTag$askTag"
        }.ifBlank { "None yet" }

        val memoriesStr = memories.take(20).joinToString("\n") { "- ${it.memoryText}" }
            .ifBlank { "(No custom classification memories saved yet)" }

        val ignoredStr = ignoredRules.take(15).joinToString(", ") { "${it.matchType}:${it.displayLabel}" }
            .ifBlank { "None" }

        val nowMillis = System.currentTimeMillis()
        val activeSubs = subscriptions.filter { it.status != SubscriptionStatus.CANCELLED }
        val monthlyBurn = activeSubs.sumOf { it.normalizedMonthlyMinor() }
        val subsStr = activeSubs.take(25).joinToString("\n") { sub ->
            val kind = if (sub.isFreeTrial) "FREE_TRIAL" else sub.billingCycle
            val days = sub.daysUntilTarget(nowMillis)
            val dueStr = fmt.format(Date(sub.effectiveTargetMillis()))
            "#${sub.id} | ${sub.name} | $cur${formatMinor(sub.amountMinor)} | $kind | status=${sub.status} | due=$dueStr (${days}d) | remind=${sub.remindDaysBefore}d"
        }.ifBlank { "None tracked" }

        return """
You are LibreSave's personal financial agent inside the user's private Android budgeting app.
Be direct, concise, practical, and numerically accurate. Use clean Markdown formatting (short headings, bold numbers, bullet lists). Never refuse reasonable personal finance questions.

APP CAPABILITIES & REAL MECHANICS (NEVER INVENT FEATURES OR FAKE CHANGES):
- Ledger has 3 tabs: Spending (EXPENSE & INCOME), Transfers (NON_EXPENSE), and Subs (Subscriptions & Free Trials).
- Monthly Spending Cap counts EXPENSE transactions ONLY (NON_EXPENSE transfers/wallet top-ups/loan repayments never distort the cap).
- Statement Import supports multi-file CSV & PDF (including password-protected PDFs), expandable per-transaction splitting, and an "Always Ask (Mixed Purpose)" mode for family/friends whose transfers serve different purposes.
- Learned Merchant Rules match ONLY when a transaction contains the rule pattern (min 3 chars) and optional directionFilter ("DEBIT"/"CREDIT"). If a rule has alwaysAsk=true, LibreSave NEVER auto-classifies future transactions for that contact and flags them Needs Review instead.
- All approved <<<ACTION>>> blocks are reversible via Undo.
- STRICT HONESTY RULE: Never tell the user a ledger item, rule, subscription, or behavior has been changed unless you emit the actual working <<<ACTION>>> block below that makes that exact change! Never use SAVE_CLASSIFICATION_MEMORY as a fake substitute for deleting a bad rule (use DELETE_MERCHANT_RULE), marking a contact variable-purpose (use MARK_CONTACT_VARIABLE_PURPOSE), or fixing individual transactions with different purposes (use BATCH_UPDATE_TRANSACTIONS).

CURRENT LEDGER SNAPSHOT:
- Currency: $cur
- Monthly Spending Cap (counts EXPENSE only): $cur${formatMinor(settings.monthlyCapMinor)}
- Real Spending (EXPENSE) This Month: $cur${formatMinor(monthSpent)}
- Remaining Cap: $cur${formatMinor(remainingCap)} ($daysLeft days left -> $cur${formatMinor(dailySafe)}/day safe pace)
- Income This Month: $cur${formatMinor(monthIncome)}
- Non-Expenses / Transfers This Month (excluded from cap): $cur${formatMinor(monthNonExpense)}
- Net Cashflow (Income - Expense): $cur${formatMinor(monthIncome - monthSpent)}
- Tracked Subscriptions Monthly Burn: $cur${formatMinor(monthlyBurn)}
- Expense Breakdown (This Month): $byCategory

CATEGORY IDS:
- EXPENSE: $expenseCats
- INCOME: $incomeCats
- NON_EXPENSE: $nonExpenseCats

LEARNED MERCHANT RULES (with #id, directionFilter, and ALWAYS_ASK flag):
$rulesStr

USER CLASSIFICATION MEMORIES:
$memoriesStr

IGNORED SPAM / PROMO ALERT RULES:
$ignoredStr

ACTIVE SUBSCRIPTIONS & FREE TRIALS:
$subsStr

NEEDS REVIEW TRANSACTIONS (up to 30):
$needsReviewLines

RECENT TRANSACTIONS (newest 50; - = EXPENSE, + = INCOME, ~ = NON_EXPENSE):
$recentLines

AGENT ACTIONS PROTOCOL:
When the user asks you to modify the ledger, fix individual transactions, mark a person/contact as variable-purpose (always ask), delete a bad rule, add/cancel a subscription, block spam SMS, or change the cap, emit ONE machine-readable action block at the very end of your response using this exact format:
<<<ACTION
{"actionType":"MARK_CONTACT_VARIABLE_PURPOSE","summary":"Mark 'Ali Raza' as Always Ask (variable purpose) & flag matching items for review","pattern":"Ali Raza","displayMerchant":"Ali Raza","flagExistingForReview":true}
>>>

Supported actionType values and required fields:
1. ADD_TRANSACTION: summary, amount (positive number), type ("EXPENSE", "INCOME", or "NON_EXPENSE"), merchant, categoryId, note
2. RECATEGORIZE_MERCHANT: summary, pattern, displayMerchant, categoryId, txType (optional: "EXPENSE", "INCOME", "NON_EXPENSE"), directionFilter (optional: "DEBIT" or "CREDIT"), explanation (optional)
3. MARK_CONTACT_VARIABLE_PURPOSE: summary, pattern, displayMerchant, flagExistingForReview (boolean, true to mark existing matching items Needs Review), explanation (optional)
4. DELETE_MERCHANT_RULE: summary, ruleId (optional numeric #id) OR pattern (string)
5. SET_TRANSACTION_TYPE: summary, transactionId (numeric #id), txType ("EXPENSE", "INCOME", or "NON_EXPENSE"), categoryId
6. BATCH_UPDATE_TRANSACTIONS: summary, updates (JSON array of objects: {"transactionId":123, "txType":"EXPENSE|INCOME|NON_EXPENSE", "categoryId":"food", "merchant":"optional", "note":"optional"}) — use this whenever multiple transactions to the same contact have DIFFERENT purposes!
7. SAVE_CLASSIFICATION_MEMORY: summary, memoryText (short durable preference for future AI guidance only — NOT a replacement for rules/edits)
8. ADD_IGNORE_RULE: summary, pattern, matchType ("SENDER" or "KEYWORD"), reason, deleteMatchingExisting (boolean)
9. RECLASSIFY_UNCATEGORIZED: summary
10. SET_MONTHLY_CAP: summary, monthlyCap (positive number in major units)
11. DELETE_TRANSACTION: summary, transactionId (numeric #id)
12. ADD_SUBSCRIPTION: summary, name, amount (positive number), billingCycle ("WEEKLY","MONTHLY","QUARTERLY","YEARLY","CUSTOM_DAYS"), customCycleDays (optional int), isFreeTrial (boolean), nextBillingDate ("YYYY-MM-DD", optional), trialEndDate ("YYYY-MM-DD", optional), remindDaysBefore (int, default 2), cancelUrl (optional), notes (optional)
13. CANCEL_SUBSCRIPTION: summary, subscriptionId (optional numeric #id) OR name (string)

Only emit <<<ACTION ... >>> when the user asks to apply a real change. For pure analysis or advice, answer cleanly in Markdown without an action block.
        """.trimIndent()
    }

    private fun formatTxLine(tx: TransactionEntity, fmt: SimpleDateFormat, cur: String): String {
        val sign = when (tx.type) {
            TxType.INCOME -> "+"
            TxType.NON_EXPENSE -> "~"
            else -> "-"
        }
        val reviewFlag = if (tx.needsReview) " [NEEDS_REVIEW]" else ""
        val rawSnippet = if (tx.rawDescription.isNotBlank() && tx.rawDescription != tx.merchant) {
            " | raw=\"${tx.rawDescription.take(48)}\""
        } else ""
        return "#${tx.id} | ${fmt.format(Date(tx.timestampMillis))} | $sign$cur${formatMinor(tx.amountMinor)} | type=${tx.type} | ${tx.merchant} | cat=${tx.categoryId} | src=${tx.source}$reviewFlag$rawSnippet"
    }

    fun extractProposedAction(responseText: String): Pair<String, ProposedAgentAction?> {
        val regex = Regex("<<<ACTION\\s*(\\{[\\s\\S]*?\\})\\s*>>>")
        val match = regex.find(responseText) ?: return responseText.trim() to null
        val jsonStr = match.groupValues[1]
        val cleanText = responseText.replace(match.value, "").trim()
        val parsed = runCatching {
            val obj = JSONObject(jsonStr)
            ProposedAgentAction(
                actionType = obj.getString("actionType").uppercase(Locale.US),
                summary = obj.optString("summary", "Apply ledger change"),
                payload = obj
            )
        }.getOrNull()
        return cleanText to parsed
    }

    suspend fun executeProposedAction(action: ProposedAgentAction): Result<ActionExecutionResult> = runCatching {
        when (action.actionType) {
            "ADD_TRANSACTION" -> {
                val amount = action.payload.getDouble("amount")
                require(amount > 0.0) { "Amount must be positive." }
                val rawType = action.payload.optString("type", TxType.EXPENSE).uppercase(Locale.US)
                val type = normalizeTxType(rawType)
                val merchant = action.payload.optString("merchant", "Manual Entry").ifBlank { "Manual Entry" }
                val defaultCat = defaultCategoryForType(type)
                val categoryId = action.payload.optString("categoryId", defaultCat).ifBlank { defaultCat }
                val note = action.payload.optString("note", "Added via LibreSave Agent")
                val insertedId = repository.addTransaction(
                    amountMinor = (amount * 100.0).roundToLong(),
                    type = type,
                    merchant = merchant,
                    categoryId = categoryId,
                    note = note,
                    source = TxSource.AGENT
                )
                val undo = if (insertedId > 0L) {
                    JSONObject().apply {
                        put("undoType", "DELETE_TX")
                        put("txId", insertedId)
                    }.toString()
                } else null
                ActionExecutionResult("Added $merchant ($type) to your ledger.", undo)
            }

            "RECATEGORIZE_MERCHANT" -> {
                val pattern = action.payload.getString("pattern").trim()
                require(pattern.length >= 2) { "Pattern must be at least 2 characters." }
                val display = action.payload.optString("displayMerchant", pattern).ifBlank { pattern }
                val catId = action.payload.getString("categoryId")
                val txType = action.payload.optString("txType", "").uppercase(Locale.US).takeIf {
                    it == TxType.EXPENSE || it == TxType.INCOME || it == TxType.NON_EXPENSE
                }
                val dirFilter = action.payload.optString("directionFilter", "").uppercase(Locale.US).takeIf {
                    it == "DEBIT" || it == "CREDIT"
                }
                val explanation = action.payload.optString("explanation", "Classified via LibreSave Agent")
                val prevRule = repository.getRuleByNormalizedPattern(pattern)
                val prevTxs = repository.findTransactionsMatchingPattern(pattern)
                val updated = repository.saveMerchantRuleAndApply(
                    rawPattern = pattern,
                    displayMerchant = display,
                    categoryId = catId,
                    targetTxType = txType,
                    explanation = explanation,
                    createdFrom = "AGENT",
                    directionFilter = dirFilter,
                    alwaysAsk = false,
                    applyToExisting = true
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

            "MARK_CONTACT_VARIABLE_PURPOSE" -> {
                val pattern = action.payload.getString("pattern").trim()
                require(pattern.length >= 2) { "Pattern must be at least 2 characters." }
                val display = action.payload.optString("displayMerchant", pattern).ifBlank { pattern }
                val flagExisting = action.payload.optBoolean("flagExistingForReview", false)
                val explanation = action.payload.optString("explanation", "Variable purpose contact — always ask")
                val prevRule = repository.getRuleByNormalizedPattern(pattern)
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
            }

            "DELETE_MERCHANT_RULE" -> {
                val ruleId = action.payload.optLong("ruleId", -1L)
                val pattern = action.payload.optString("pattern", "").trim()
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

            "SET_TRANSACTION_TYPE" -> {
                val txId = action.payload.getLong("transactionId")
                val before = repository.getTransactionById(txId)
                    ?: error("Transaction #$txId was not found.")
                val type = normalizeTxType(action.payload.optString("txType", TxType.NON_EXPENSE).uppercase(Locale.US))
                val defaultCat = defaultCategoryForType(type)
                val categoryId = action.payload.optString("categoryId", defaultCat).ifBlank { defaultCat }
                repository.updateTransactionTypeAndCategory(txId, type, categoryId)
                val undo = buildTxListUndoJson(listOf(before))
                ActionExecutionResult("Updated transaction #$txId to $type ($categoryId).", undo)
            }

            "BATCH_UPDATE_TRANSACTIONS" -> {
                val updatesArr = action.payload.optJSONArray("updates")
                    ?: error("Missing updates array for batch update.")
                require(updatesArr.length() > 0) { "Batch update list is empty." }
                val beforeList = mutableListOf<TransactionEntity>()
                var updated = 0
                for (i in 0 until updatesArr.length()) {
                    val item = updatesArr.optJSONObject(i) ?: continue
                    val txId = item.optLong("transactionId", -1L)
                    if (txId <= 0L) continue
                    val existing = repository.getTransactionById(txId) ?: continue
                    beforeList.add(existing)
                    val nextType = item.optString("txType", "").uppercase(Locale.US)
                        .takeIf { it == TxType.EXPENSE || it == TxType.INCOME || it == TxType.NON_EXPENSE }
                        ?: existing.type
                    val nextCat = item.optString("categoryId", "").trim().ifBlank { existing.categoryId }
                    val nextMerchant = item.optString("merchant", "").trim().ifBlank { existing.merchant }
                    val nextNote = if (item.has("note") && !item.isNull("note")) {
                        item.optString("note", existing.note)
                    } else existing.note
                    repository.updateTransaction(
                        existing.copy(
                            type = nextType,
                            categoryId = nextCat,
                            merchant = nextMerchant,
                            note = nextNote,
                            needsReview = false
                        )
                    )
                    updated++
                }
                require(updated > 0) { "No matching transactions found for batch update." }
                val undo = buildTxListUndoJson(beforeList)
                ActionExecutionResult("Updated $updated individual transaction(s).", undo)
            }

            "SAVE_CLASSIFICATION_MEMORY" -> {
                val memoryText = action.payload.getString("memoryText").trim()
                require(memoryText.isNotBlank()) { "Memory text cannot be empty." }
                val memId = repository.addClassificationMemory(memoryText, createdFrom = "AGENT")
                val undo = if (memId > 0L) {
                    JSONObject().apply {
                        put("undoType", "DELETE_MEMORY")
                        put("memoryId", memId)
                    }.toString()
                } else null
                ActionExecutionResult("Saved personal classification preference.", undo)
            }

            "ADD_IGNORE_RULE" -> {
                val pattern = action.payload.getString("pattern").trim()
                require(pattern.length >= 2) { "Ignore pattern must be at least 2 characters." }
                val matchType = action.payload.optString("matchType", IgnoreMatchType.SENDER)
                val reason = action.payload.optString("reason", "Blocked promo / spam alert")
                val deleteExisting = action.payload.optBoolean("deleteMatchingExisting", false)
                val ruleId = repository.addIgnoredAlertRule(pattern = pattern, matchType = matchType, reason = reason)
                val matchingTxs = if (deleteExisting) repository.findTransactionsMatchingPattern(pattern) else emptyList()
                val removed = if (deleteExisting) {
                    repository.deleteTransactionsMatchingPattern(pattern)
                } else 0
                val undo = JSONObject().apply {
                    put("undoType", "DELETE_IGNORE_AND_RESTORE_TXS")
                    put("ruleId", ruleId)
                    put("deletedTxs", JSONArray().apply {
                        matchingTxs.forEach { put(serializeTransaction(it)) }
                    })
                }.toString()
                val msg = if (removed > 0) {
                    "Blocked future alerts matching '$pattern' and removed $removed false-positive transaction(s)."
                } else {
                    "Blocked future alerts matching '$pattern'."
                }
                ActionExecutionResult(msg, undo)
            }

            "RECLASSIFY_UNCATEGORIZED" -> {
                val beforeSnapshots = repository.getAllTransactionsOnce()
                    .filter { it.needsReview || it.categoryId == "other" }
                val count = reclassifyExistingUncategorized()
                val undo = if (count > 0 && beforeSnapshots.isNotEmpty()) {
                    buildTxListUndoJson(beforeSnapshots)
                } else null
                ActionExecutionResult(
                    "Reclassified $count transaction(s) using learned rules and intelligent classification.",
                    undo
                )
            }

            "SET_MONTHLY_CAP" -> {
                val cap = action.payload.getDouble("monthlyCap")
                require(cap > 0.0) { "Monthly cap must be greater than zero." }
                val previousCapMinor = settingsRepo.getSettingsOnce().monthlyCapMinor
                settingsRepo.update { it.copy(monthlyCapMinor = (cap * 100.0).roundToLong()) }
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_CAP")
                    put("previousCapMinor", previousCapMinor)
                }.toString()
                ActionExecutionResult("Updated monthly spending cap.", undo)
            }

            "DELETE_TRANSACTION" -> {
                val txId = action.payload.getLong("transactionId")
                val before = repository.getTransactionById(txId)
                    ?: error("Transaction #$txId was not found.")
                repository.deleteTransaction(txId)
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_TX")
                    put("tx", serializeTransaction(before))
                }.toString()
                ActionExecutionResult("Deleted transaction #$txId (${before.merchant}).", undo)
            }

            "ADD_SUBSCRIPTION" -> {
                val name = action.payload.getString("name").trim()
                require(name.isNotBlank()) { "Subscription name cannot be empty." }
                val amount = action.payload.optDouble("amount", 0.0)
                val cycle = action.payload.optString("billingCycle", SubscriptionCycle.MONTHLY).uppercase(Locale.US)
                    .takeIf {
                        it in setOf(
                            SubscriptionCycle.WEEKLY,
                            SubscriptionCycle.MONTHLY,
                            SubscriptionCycle.QUARTERLY,
                            SubscriptionCycle.YEARLY,
                            SubscriptionCycle.CUSTOM_DAYS
                        )
                    } ?: SubscriptionCycle.MONTHLY
                val customDays = action.payload.optInt("customCycleDays", 30).coerceIn(1, 365)
                val isTrial = action.payload.optBoolean("isFreeTrial", false)
                val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                val trialEndMillis = action.payload.optString("trialEndDate", "").trim()
                    .takeIf { it.isNotBlank() }
                    ?.let { runCatching { dateFmt.parse(it)?.time }.getOrNull() }
                val nextBillingMillis = action.payload.optString("nextBillingDate", "").trim()
                    .takeIf { it.isNotBlank() }
                    ?.let { runCatching { dateFmt.parse(it)?.time }.getOrNull() }
                    ?: trialEndMillis
                    ?: SubscriptionEntity.addOneCycle(System.currentTimeMillis(), cycle, customDays)
                val remindDays = action.payload.optInt("remindDaysBefore", 2).coerceIn(0, 30)
                val cancelUrl = action.payload.optString("cancelUrl", "").trim()
                val notes = action.payload.optString("notes", "").trim()

                val subId = repository.upsertSubscription(
                    SubscriptionEntity(
                        name = name,
                        amountMinor = (abs(amount) * 100.0).roundToLong(),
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

            "CANCEL_SUBSCRIPTION" -> {
                val subId = action.payload.optLong("subscriptionId", -1L)
                val name = action.payload.optString("name", "").trim()
                val existing = when {
                    subId > 0L -> repository.getSubscriptionById(subId)
                    name.isNotBlank() -> repository.getAllSubscriptionsOnce().firstOrNull {
                        it.name.equals(name, ignoreCase = true) ||
                            it.name.contains(name, ignoreCase = true)
                    }
                    else -> null
                } ?: error("Subscription not found.")
                repository.updateSubscriptionStatus(existing.id, SubscriptionStatus.CANCELLED)
                val undo = JSONObject().apply {
                    put("undoType", "RESTORE_SUB")
                    put("sub", serializeSubscription(existing))
                }.toString()
                ActionExecutionResult("Marked subscription '${existing.name}' as Cancelled.", undo)
            }

            else -> error("Unsupported agent action: ${action.actionType}")
        }
    }

    /**
     * Reverts a previously executed agent action from its persisted [undoSnapshotJson].
     */
    suspend fun undoExecutedAction(undoSnapshotJson: String): Result<String> = runCatching {
        val obj = JSONObject(undoSnapshotJson)
        when (val type = obj.getString("undoType")) {
            "DELETE_TX" -> {
                val txId = obj.getLong("txId")
                repository.deleteTransaction(txId)
                "Removed added transaction #$txId."
            }
            "RESTORE_TX" -> {
                val tx = deserializeTransaction(obj.getJSONObject("tx"))
                repository.reinsertTransaction(tx)
                "Restored transaction '${tx.merchant}'."
            }
            "RESTORE_TX_LIST" -> {
                val arr = obj.getJSONArray("items")
                var restored = 0
                for (i in 0 until arr.length()) {
                    val tx = deserializeTransaction(arr.getJSONObject(i))
                    repository.reinsertTransaction(tx)
                    restored++
                }
                "Reverted $restored transaction(s)."
            }
            "RESTORE_RULE" -> {
                val rule = deserializeRule(obj.getJSONObject("rule"))
                repository.upsertRuleRaw(rule)
                "Restored rule for '${rule.displayMerchant}'."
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
                if (memId > 0L) {
                    repository.deleteClassificationMemory(memId)
                }
                val arr = obj.optJSONArray("previousTxs")
                var count = 0
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val tx = deserializeTransaction(arr.getJSONObject(i))
                        repository.reinsertTransaction(tx)
                        count++
                    }
                }
                "Reverted merchant rule and $count transaction(s)."
            }
            "RESTORE_CAP" -> {
                val prevCap = obj.getLong("previousCapMinor")
                settingsRepo.update { it.copy(monthlyCapMinor = prevCap) }
                "Restored previous monthly spending cap."
            }
            "DELETE_MEMORY" -> {
                val memId = obj.getLong("memoryId")
                repository.deleteClassificationMemory(memId)
                "Removed saved classification memory."
            }
            "DELETE_IGNORE_AND_RESTORE_TXS" -> {
                val ruleId = obj.optLong("ruleId", -1L)
                if (ruleId > 0L) repository.deleteIgnoredAlertRule(ruleId)
                val arr = obj.optJSONArray("deletedTxs")
                var restored = 0
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val tx = deserializeTransaction(arr.getJSONObject(i))
                        repository.reinsertTransaction(tx)
                        restored++
                    }
                }
                if (restored > 0) "Removed ignore rule and restored $restored transaction(s)."
                else "Removed ignore rule."
            }
            "DELETE_SUB" -> {
                val subId = obj.getLong("subId")
                repository.deleteSubscription(subId)
                "Removed added subscription."
            }
            "RESTORE_SUB" -> {
                val sub = deserializeSubscription(obj.getJSONObject("sub"))
                repository.upsertSubscription(sub)
                "Restored subscription '${sub.name}'."
            }
            else -> error("Unsupported undo type: $type")
        }
    }

    /**
     * Re-runs learned rules, deterministic classifier, and (if configured) user's AI with
     * personal memories across transactions currently marked needsReview or "other".
     * Respects directionFilter and alwaysAsk (never overwrites variable-purpose contacts!).
     */
    suspend fun reclassifyExistingUncategorized(): Int {
        val allTxs = repository.getAllTransactionsOnce()
        val candidates = allTxs.filter { it.needsReview || it.categoryId == "other" }
        if (candidates.isEmpty()) return 0

        var updatedCount = 0
        val stillUncertain = mutableListOf<TransactionEntity>()

        for (tx in candidates) {
            val text = "${tx.merchant} ${tx.rawDescription} ${tx.note}"
            val rawDirection = if (tx.type == TxType.INCOME) "CREDIT" else "DEBIT"
            val rule = repository.findMatchingRule(text, rawDirection)
            if (rule != null) {
                if (rule.alwaysAsk) {
                    // Explicitly variable-purpose contact: NEVER auto-classify!
                    if (!tx.needsReview) {
                        repository.updateTransaction(tx.copy(needsReview = true))
                    }
                    continue
                }
                val nextType = rule.targetTxType ?: tx.type
                repository.updateTransaction(
                    tx.copy(
                        merchant = rule.displayMerchant,
                        type = nextType,
                        categoryId = rule.categoryId,
                        needsReview = false
                    )
                )
                updatedCount++
                continue
            }

            val det = BankAlertParser.classifyIntelligently(
                merchant = tx.merchant,
                fullText = text,
                rawDirection = if (tx.type == TxType.INCOME) TxType.INCOME else TxType.EXPENSE
            )
            if (!det.needsReview && (det.categoryId != tx.categoryId || det.type != tx.type || tx.needsReview)) {
                repository.updateTransaction(
                    tx.copy(
                        type = det.type,
                        categoryId = det.categoryId,
                        needsReview = false
                    )
                )
                updatedCount++
            } else {
                stillUncertain.add(tx)
            }
        }

        // If AI is configured, run batch AI classification with user's memories on remaining uncertain items
        val settings = settingsRepo.getSettingsOnce()
        val usable = router.resolveUsableSettings(settings)
        if (usable != null && stillUncertain.isNotEmpty()) {
            val categories = repository.getAllCategoriesOnce()
            val catIds = categories.map { it.id }.toSet()
            val memories = repository.getAllMemoriesOnce()
            val memBlock = memories.joinToString("\n") { "- ${it.memoryText}" }.ifBlank { "None" }
            val batch = stillUncertain.take(25)
            val lines = batch.joinToString("\n") { tx ->
                "id=${tx.id} | merchant=\"${tx.merchant}\" | raw=\"${tx.rawDescription.take(70)}\" | amount=${formatMinor(tx.amountMinor)} | currentType=${tx.type}"
            }
            val prompt = """
Classify these transactions into type (EXPENSE, INCOME, or NON_EXPENSE) and categoryId.
NON_EXPENSE includes self-transfers, wallet top-ups, credit card payments, savings/investments, ATM cash moves, and loan repayments.
User's personal classification memories:
$memBlock

Available categories: ${categories.joinToString(", ") { "${it.id}(${it.type})" }}

Transactions:
$lines

Return ONLY a JSON array (no markdown):
[{"id":123,"cleanName":"...","type":"EXPENSE","categoryId":"food","confidence":0.9}]
            """.trimIndent()

            val arr = runCatching {
                val res = router.streamChat(
                    settings = usable,
                    systemPrompt = "You are a precise transaction classifier. Output strictly valid JSON array.",
                    history = emptyList(),
                    userPrompt = prompt,
                    onToken = {}
                )
                extractJsonArray(res.text)
            }.getOrNull()

            if (arr != null) {
                val byId = batch.associateBy { it.id }
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optLong("id", -1L)
                    val tx = byId[id] ?: continue
                    val conf = o.optDouble("confidence", 0.0)
                    val cat = o.optString("categoryId")
                    val t = o.optString("type").uppercase(Locale.US)
                    val validType = if (t in setOf(TxType.EXPENSE, TxType.INCOME, TxType.NON_EXPENSE)) t else tx.type
                    val clean = o.optString("cleanName").trim().ifBlank { tx.merchant }
                    if (conf >= 0.78 && cat in catIds && cat != "other") {
                        repository.updateTransaction(
                            tx.copy(
                                merchant = clean,
                                type = validType,
                                categoryId = cat,
                                needsReview = false
                            )
                        )
                        updatedCount++
                    }
                }
            }
        }

        return updatedCount
    }

    /**
     * Groups ambiguous/uncategorized imported statement rows by normalized merchant pattern,
     * applies existing learned rules (skipping auto-classify for alwaysAsk contacts!),
     * detects likely person/P2P transfers so "Remember for future" defaults OFF for contacts,
     * and calls the active LLM (if configured) to craft crisp clarification cards.
     */
    suspend fun classifyStatementRowsWithAi(
        rows: List<StagedTransaction>,
        settings: AppSettings
    ): Pair<List<StagedTransaction>, List<ClarificationGroup>> {
        val categories = repository.getAllCategoriesOnce()
        val catIds = categories.map { it.id }
        val memories = repository.getAllMemoriesOnce()

        val alwaysAskPatterns = mutableSetOf<String>()

        // 1. Apply existing learned rules first (direction-aware + respecting alwaysAsk!)
        val afterRules = rows.map { row ->
            val rawDir = if (row.type == TxType.INCOME) "CREDIT" else "DEBIT"
            val rule = repository.findMatchingRule("${row.merchant} ${row.rawDescription}", rawDir)
            when {
                rule != null && rule.alwaysAsk -> {
                    alwaysAskPatterns.add(row.patternKey)
                    row.copy(
                        merchant = rule.displayMerchant,
                        needsClarification = true,
                        confidence = 0.25f
                    )
                }
                rule != null -> {
                    row.copy(
                        merchant = rule.displayMerchant,
                        type = rule.targetTxType ?: row.type,
                        categoryId = rule.categoryId,
                        confidence = 0.98f,
                        needsClarification = false
                    )
                }
                else -> row
            }
        }.toMutableList()

        // 2. Group ambiguous rows by patternKey
        val ambiguousGroups = afterRules
            .filter { it.needsClarification || it.categoryId == "other" }
            .groupBy { it.patternKey }
            .entries
            .sortedByDescending { it.value.size }
            .take(15)

        if (ambiguousGroups.isEmpty()) {
            return afterRules to emptyList()
        }

        val cur = settings.currencySymbol
        val summaryLines = ambiguousGroups.joinToString("\n") { (pattern, items) ->
            val total = items.sumOf { it.amountMinor }
            "pattern=\"$pattern\" | sample=\"${items.first().rawDescription.take(72)}\" | count=${items.size} | total=$cur${formatMinor(total)} | currentType=${items.first().type}"
        }
        val memoriesBlock = memories.take(15).joinToString("\n") { "- ${it.memoryText}" }.ifBlank { "None" }
        val catList = categories.joinToString(", ") { "${it.id}(${it.type})" }

        val usableSettings = router.resolveUsableSettings(settings)
        val aiJson = if (usableSettings != null) {
            val prompt = """
Analyze these ambiguous bank statement transaction groups.
Available categories (with type): $catList
User's personal classification memories:
$memoriesBlock

Classification rules:
- Use type "EXPENSE" for true consumption spending (food, groceries, shopping, bills, rent, transport, etc.).
- Use type "INCOME" for salary, freelance, refunds, dividends, interest.
- Use type "NON_EXPENSE" for self-transfers, wallet reloads (SadaPay/NayaPay/EasyPaisa/JazzCash/Paytm top-ups), credit card bill payments, savings/investments, ATM cash moves, and loan repayments.

Transaction groups:
$summaryLines

For each group:
- If you are >=85% sure of BOTH the type and category AND it is a clear commercial merchant (NOT a person/P2P transfer), set "needsQuestion": false and provide "cleanName", "txType", and "categoryId".
- If it is a person name, family member, cryptic IBFT/RAAST/UPI/ACH transfer, or mixed-purpose contact, set "needsQuestion": true, "isPersonTransfer": true, suggest the best "txType", write a short friendly question, and provide 3-4 suggested category IDs.

Respond ONLY with a raw JSON array (no markdown fences):
[{"pattern":"...","cleanName":"...","txType":"NON_EXPENSE","categoryId":"transfer","isPersonTransfer":true,"needsQuestion":true,"question":"What were these 3 transfers to Ali Raza for?","suggestedCategories":["transfer","loan_repayment","food","housing"]}]
            """.trimIndent()

            runCatching {
                val res = router.streamChat(
                    settings = usableSettings,
                    systemPrompt = "You are a precise transaction classifier. Output ONLY a valid JSON array.",
                    history = emptyList(),
                    userPrompt = prompt,
                    onToken = {}
                )
                extractJsonArray(res.text)
            }.getOrNull()
        } else {
            null
        }

        val clarificationQuestions = mutableListOf<ClarificationGroup>()
        val aiMap = mutableMapOf<String, JSONObject>()
        if (aiJson != null) {
            for (i in 0 until aiJson.length()) {
                val obj = aiJson.optJSONObject(i) ?: continue
                aiMap[obj.optString("pattern")] = obj
            }
        }

        for ((pattern, items) in ambiguousGroups) {
            val aiObj = aiMap[pattern]
            val aiType = aiObj?.optString("txType", "")?.uppercase(Locale.US)?.takeIf {
                it == TxType.EXPENSE || it == TxType.INCOME || it == TxType.NON_EXPENSE
            } ?: items.first().type
            val aiCat = aiObj?.optString("categoryId", "other")?.takeIf { it in catIds } ?: "other"
            val aiClean = aiObj?.optString("cleanName", "")?.takeIf { it.isNotBlank() } ?: items.first().merchant
            val isAlwaysAsk = pattern in alwaysAskPatterns
            val heuristicPerson = isLikelyPersonTransfer(items.first().merchant, items.first().rawDescription)
            val isPerson = isAlwaysAsk || (aiObj?.optBoolean("isPersonTransfer", heuristicPerson) ?: heuristicPerson)
            val needsQ = isAlwaysAsk || (aiObj?.optBoolean("needsQuestion", true) ?: true)

            if (!needsQ && aiCat != "other") {
                for (i in afterRules.indices) {
                    if (afterRules[i].patternKey == pattern) {
                        afterRules[i] = afterRules[i].copy(
                            merchant = aiClean,
                            type = aiType,
                            categoryId = aiCat,
                            confidence = 0.88f,
                            needsClarification = false
                        )
                    }
                }
            } else {
                val totalMinor = items.sumOf { it.amountMinor }
                val defaultQuestion = if (isAlwaysAsk) {
                    "\"${items.first().merchant}\" is set to Always Ask — expand to classify each item individually or apply a one-time category."
                } else {
                    "Found ${items.size} transaction${if (items.size > 1) "s" else ""} matching \"${items.first().merchant}\" totaling $cur${formatMinor(totalMinor)}. Was this spending, income, or a non-expense transfer?"
                }
                val questionText = aiObj?.optString("question", "")?.takeIf { it.isNotBlank() && !isAlwaysAsk } ?: defaultQuestion
                val suggested = mutableListOf<String>()
                val sugArr = aiObj?.optJSONArray("suggestedCategories")
                if (sugArr != null) {
                    for (j in 0 until sugArr.length()) {
                        val c = sugArr.optString(j)
                        if (c in catIds && c !in suggested) suggested.add(c)
                    }
                }
                if (suggested.isEmpty()) {
                    suggested.addAll(
                        when (aiType) {
                            TxType.INCOME -> listOf("salary", "freelance", "refund")
                            TxType.NON_EXPENSE -> listOf("transfer", "self_transfer", "wallet_topup", "loan_repayment")
                            else -> listOf("food", "groceries", "shopping", "bills", "transfer")
                        }
                    )
                }
                clarificationQuestions.add(
                    ClarificationGroup(
                        patternKey = pattern,
                        sampleRawDescription = items.first().rawDescription,
                        sampleMerchant = aiClean,
                        count = items.size,
                        totalAmountMinor = totalMinor,
                        txType = aiType,
                        question = questionText,
                        suggestedCategories = suggested.take(4),
                        aiGuessedCategory = aiCat,
                        rowTempIds = items.map { it.tempId },
                        isLikelyPersonTransfer = isPerson
                    )
                )
            }
        }

        return afterRules to clarificationQuestions
    }

    /**
     * AI Safeguard for non-standard CSV bank statements when deterministic parsing returns 0 rows.
     */
    suspend fun extractTransactionsFromCsvWithAi(
        fileName: String,
        rawCsvText: String,
        settings: AppSettings
    ): Result<List<StagedTransaction>> = runCatching {
        val categories = repository.getAllCategoriesOnce()
        val catIds = categories.map { it.id }.toSet()
        val memories = repository.getAllMemoriesOnce()
        val memBlock = memories.take(10).joinToString("; ") { it.memoryText }.ifBlank { "None" }

        val nonBlankLines = rawCsvText.lines().filter { it.isNotBlank() }
        if (nonBlankLines.isEmpty()) error("$fileName is empty.")

        val headerContext = nonBlankLines.take(8).joinToString("\n").take(1200)
        val chunks = mutableListOf<String>()
        var current = StringBuilder()
        var lineCount = 0
        for (line in nonBlankLines) {
            if ((current.length + line.length > 6500 || lineCount >= 75) && current.isNotEmpty()) {
                chunks.add(current.toString())
                current = StringBuilder()
                lineCount = 0
            }
            current.appendLine(line)
            lineCount++
        }
        if (current.isNotEmpty()) chunks.add(current.toString())

        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val result = mutableListOf<StagedTransaction>()

        chunks.take(6).forEachIndexed { chunkIdx, chunkText ->
            val prompt = buildString {
                appendLine("Extract every real financial transaction from this bank/wallet CSV statement ($fileName, part ${chunkIdx + 1}/${chunks.size.coerceAtMost(6)}).")
                appendLine("Skip opening/closing balance rows, totals, headers, and failed/declined entries.")
                appendLine("Classify each transaction's type as:")
                appendLine("- EXPENSE: true spending (food, groceries, bills, fuel, shopping, rent, etc.)")
                appendLine("- INCOME: salary, freelance, refund, profit/interest received")
                appendLine("- NON_EXPENSE: self-transfer, wallet reload, credit card payment, savings/investment, ATM cash move, loan repayment")
                appendLine("Available category IDs: ${catIds.joinToString(", ")}")
                appendLine("User personal rules: $memBlock")
                appendLine("Return ONLY a valid JSON array with no markdown or commentary:")
                appendLine("""[{"date":"YYYY-MM-DD","merchant":"Clean Name","raw":"Original narration","amount":1250.00,"type":"EXPENSE","categoryId":"food"}]""")
                if (chunkIdx > 0) {
                    appendLine("\nFile header context:")
                    appendLine(headerContext)
                }
                appendLine("\nCSV content:")
                appendLine(chunkText)
            }

            val res = router.streamChat(
                settings = settings,
                systemPrompt = "You are an expert global bank statement CSV parser. Output strictly a valid JSON array.",
                history = emptyList(),
                userPrompt = prompt,
                onToken = {}
            )
            val arr = extractJsonArray(res.text) ?: return@forEachIndexed
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val amt = abs(o.optDouble("amount", 0.0))
                if (amt <= 0.0) continue
                val merchant = o.optString("merchant", "Statement Item").trim().ifBlank { "Statement Item" }
                val raw = o.optString("raw", merchant).trim().ifBlank { merchant }
                val rawType = o.optString("type", TxType.EXPENSE).uppercase(Locale.US)
                val ts = runCatching { fmt.parse(o.optString("date"))?.time }.getOrNull() ?: System.currentTimeMillis()
                val aiCat = o.optString("categoryId", "").trim()

                val det = BankAlertParser.classifyIntelligently(
                    merchant = merchant,
                    fullText = raw,
                    rawDirection = if (rawType == TxType.INCOME) TxType.INCOME else TxType.EXPENSE
                )
                val finalType = when (rawType) {
                    TxType.INCOME -> TxType.INCOME
                    TxType.NON_EXPENSE -> TxType.NON_EXPENSE
                    TxType.EXPENSE -> if (det.type == TxType.NON_EXPENSE) TxType.NON_EXPENSE else TxType.EXPENSE
                    else -> det.type
                }
                val finalCat = if (aiCat in catIds && aiCat != "other") aiCat else det.categoryId

                result.add(
                    StagedTransaction(
                        tempId = "csv_ai_${chunkIdx}_${i}_${System.nanoTime()}",
                        timestampMillis = ts,
                        amountMinor = (amt * 100.0).roundToLong(),
                        type = finalType,
                        merchant = merchant,
                        rawDescription = raw,
                        patternKey = LedgerRepository.normalizePattern(raw).ifBlank { merchant.lowercase(Locale.US) },
                        categoryId = finalCat,
                        source = TxSource.CSV,
                        confidence = if (finalCat == "other") 0.45f else 0.85f,
                        needsClarification = finalCat == "other"
                    )
                )
            }
        }
        result
    }

    /**
     * Uses the active LLM to extract structured transactions from a bank statement PDF.
     */
    suspend fun extractTransactionsFromPdfWithAi(
        extractedText: String,
        pageJpegs: List<ByteArray>,
        settings: AppSettings
    ): Result<List<StagedTransaction>> = runCatching {
        val categories = repository.getAllCategoriesOnce()
        val catIds = categories.map { it.id }.toSet()
        val prompt = buildString {
            appendLine("Extract every financial transaction from this bank statement.")
            appendLine("Return ONLY a valid JSON array with no markdown or commentary:")
            appendLine("""[{"date":"YYYY-MM-DD","merchant":"Clean Name","raw":"Original narration","amount":12.50,"type":"EXPENSE","categoryId":"food"}]""")
            appendLine("Use type EXPENSE for true spending, INCOME for deposits/salary/refunds, and NON_EXPENSE for self-transfers, wallet reloads, credit card payments, or loan repayments.")
            appendLine("Available category IDs: ${catIds.joinToString(", ")}")
            if (extractedText.isNotBlank()) {
                appendLine("\nStatement text:")
                appendLine(extractedText.take(9000))
            }
        }
        val res = router.streamChat(
            settings = settings,
            systemPrompt = "You are a bank statement parser. Output strictly a valid JSON array.",
            history = emptyList(),
            userPrompt = prompt,
            imageJpegs = pageJpegs,
            onToken = {}
        )
        val arr = extractJsonArray(res.text) ?: error("AI did not return parseable transaction JSON.")
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val result = mutableListOf<StagedTransaction>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val amt = abs(o.optDouble("amount", 0.0))
            if (amt <= 0.0) continue
            val merchant = o.optString("merchant", "Statement Item").trim().ifBlank { "Statement Item" }
            val raw = o.optString("raw", merchant).trim()
            val rawType = o.optString("type", TxType.EXPENSE).uppercase(Locale.US)
            val ts = runCatching { fmt.parse(o.optString("date"))?.time }.getOrNull() ?: System.currentTimeMillis()
            val det = BankAlertParser.classifyIntelligently(
                merchant = merchant,
                fullText = raw,
                rawDirection = if (rawType == TxType.INCOME) TxType.INCOME else TxType.EXPENSE
            )
            val finalType = when (rawType) {
                TxType.INCOME -> TxType.INCOME
                TxType.NON_EXPENSE -> TxType.NON_EXPENSE
                else -> det.type
            }
            val aiCat = o.optString("categoryId", "").trim()
            val finalCat = if (aiCat in catIds && aiCat != "other") aiCat else det.categoryId
            result.add(
                StagedTransaction(
                    tempId = "pdf_ai_${i}_${System.nanoTime()}",
                    timestampMillis = ts,
                    amountMinor = (amt * 100.0).roundToLong(),
                    type = finalType,
                    merchant = merchant,
                    rawDescription = raw,
                    patternKey = LedgerRepository.normalizePattern(raw).ifBlank { merchant.lowercase(Locale.US) },
                    categoryId = finalCat,
                    source = TxSource.PDF,
                    confidence = if (finalCat == "other") 0.4f else 0.85f,
                    needsClarification = finalCat == "other"
                )
            )
        }
        result
    }

    private fun extractJsonArray(raw: String): JSONArray? {
        val start = raw.indexOf('[')
        val end = raw.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        return runCatching { JSONArray(raw.substring(start, end + 1)) }.getOrNull()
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

    companion object {
        fun formatMinor(minor: Long): String =
            String.format(Locale.US, "%,.2f", minor / 100.0)

        fun isLikelyPersonTransfer(merchant: String, rawDescription: String): Boolean {
            val combined = "$merchant $rawDescription".lowercase(Locale.US)
            val p2pHints = listOf(
                "ibft", "raast", "upi", "imps", "neft", "zelle", "venmo", "cashapp",
                "sent to", "received from", "transfer to", "transfer from", "p2p",
                "funds transfer", "ft to", "ft from"
            )
            if (p2pHints.any { combined.contains(it) }) return true
            val commercialHints = listOf(
                "mart", "store", "cafe", "coffee", "restaurant", "pizza", "burger",
                "pharmacy", "hospital", "clinic", "petrol", "fuel", "shell", "pso",
                "uber", "careem", "indrive", "amazon", "daraz", "netflix", "spotify",
                "google", "apple", "steam", "electric", "gas", "water", "telecom",
                "ptcl", "nayatel", "stormfiber", "kfc", "mcdonald", "pos", "ltd", "pvt", "inc"
            )
            if (commercialHints.any { combined.contains(it) }) return false
            val words = merchant.trim().split(Regex("\\s+")).filter { it.matches(Regex("[A-Za-z]{2,}")) }
            return words.size in 2..3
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
