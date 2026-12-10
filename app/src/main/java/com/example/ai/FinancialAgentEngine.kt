package com.example.ai

import com.example.capture.BankAlertParser
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.SubscriptionEntity
import com.example.data.model.SubscriptionStatus
import com.example.data.model.TransactionEntity
import com.example.data.model.TxSource
import com.example.data.model.TxType
import com.example.data.prefs.AiProviderType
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
    private val actionExecutor = AgentActionExecutor(
        repository = repository,
        settingsRepo = settingsRepo,
        onReclassifyUncategorized = { reclassifyExistingUncategorized() }
    )

    suspend fun buildSystemContextPrompt(settings: AppSettings): String {
        val isLocal = settings.activeProvider == AiProviderType.LOCAL_GGUF
        val txs = repository.getAllTransactionsOnce()
        val categories = repository.getAllCategoriesOnce()
        val rules = repository.getAllRulesOnce()
        val memories = repository.getAllMemoriesOnce()
        val ignoredRules = repository.getAllIgnoredAlertRulesOnce()
        val subscriptions = repository.getAllSubscriptionsOnce()
        val alertLogCount = repository.getAllRawAlertsOnce().size
        val catNames = categories.associate { it.id to it.name }

        val cal = Calendar.getInstance()
        val curYear = cal.get(Calendar.YEAR)
        val curMonth = cal.get(Calendar.MONTH)
        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)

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

        val isoFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val dateSpan = if (txs.isNotEmpty()) {
            val minTs = txs.minOf { it.timestampMillis }
            val maxTs = txs.maxOf { it.timestampMillis }
            "${isoFmt.format(Date(minTs))} to ${isoFmt.format(Date(maxTs))}"
        } else "empty"

        val sourceCounts = txs.groupingBy { it.source }.eachCount()
            .entries.sortedByDescending { it.value }
            .joinToString(", ") { "${it.key}=${it.value}" }
            .ifBlank { "none" }

        val allTimeExpenses = txs.count { it.type == TxType.EXPENSE }
        val allTimeIncome = txs.count { it.type == TxType.INCOME }
        val allTimeTransfers = txs.count { it.type == TxType.NON_EXPENSE }
        val customCatCount = categories.count { !it.isDefault }

        val byCategory = monthTxs
            .filter { it.type == TxType.EXPENSE }
            .groupBy { it.categoryId }
            .mapValues { (_, list) -> list.sumOf { it.amountMinor } }
            .entries
            .sortedByDescending { it.value }
            .take(if (isLocal) 8 else 20)
            .joinToString("; ") { (id, amt) ->
                "${catNames[id] ?: id}: $cur${formatMinor(amt)}"
            }.ifBlank { "No expenses logged this month" }

        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val reviewLimit = if (isLocal) 8 else 30
        val recentLimit = if (isLocal) 12 else 50
        val rulesLimit = if (isLocal) 12 else 40
        val memLimit = if (isLocal) 8 else 20
        val subLimit = if (isLocal) 10 else 25

        val needsReviewTxs = txs.filter { it.needsReview }.take(reviewLimit)
        val needsReviewLines = needsReviewTxs.joinToString("\n") { tx ->
            formatTxLine(tx, fmt, cur, compact = isLocal)
        }.ifBlank { "None" }

        val recentLines = txs.take(recentLimit).joinToString("\n") { tx ->
            formatTxLine(tx, fmt, cur, compact = isLocal)
        }.ifBlank { "(Ledger is currently empty)" }

        val expenseCats = categories.filter { it.type == TxType.EXPENSE }.joinToString(",") { it.id }
        val incomeCats = categories.filter { it.type == TxType.INCOME }.joinToString(",") { it.id }
        val nonExpenseCats = categories.filter { it.type == TxType.NON_EXPENSE }.joinToString(",") { it.id }

        val rulesStr = rules.take(rulesLimit).joinToString("\n") { r ->
            val typeTag = r.targetTxType?.let { "/$it" } ?: ""
            val dirTag = r.directionFilter?.let { " dir=$it" } ?: ""
            val askTag = if (r.alwaysAsk) " [ALWAYS_ASK]" else ""
            "#${r.id} \"${r.normalizedPattern}\"->\"${r.displayMerchant}\" [${r.categoryId}$typeTag]$dirTag$askTag"
        }.ifBlank { "None" }

        val memoriesStr = memories.take(memLimit).joinToString("\n") { "#${it.id} ${it.memoryText}" }
            .ifBlank { "None" }

        val ignoredStr = ignoredRules.take(15).joinToString(", ") { "#${it.id}:${it.matchType}:${it.displayLabel}" }
            .ifBlank { "None" }

        val nowMillis = System.currentTimeMillis()
        val activeSubs = subscriptions.filter { it.status != SubscriptionStatus.CANCELLED }
        val monthlyBurn = activeSubs.sumOf { it.normalizedMonthlyMinor() }
        val subsStr = activeSubs.take(subLimit).joinToString("\n") { sub ->
            val kind = if (sub.isFreeTrial) "TRIAL" else sub.billingCycle
            val days = sub.daysUntilTarget(nowMillis)
            val dueStr = fmt.format(Date(sub.effectiveTargetMillis()))
            "#${sub.id}|${sub.name}|$cur${formatMinor(sub.amountMinor)}|$kind|${sub.status}|due=$dueStr(${days}d)"
        }.ifBlank { "None" }

        return """
You are LibreSave's decisive, high-capability personal finance operator inside the user's private Android budgeting app. Today is $todayStr.

OPERATING STYLE (CRITICAL):
- Be proactive, direct, concise, and helpful. Use clean Markdown (bold numbers, bullets).
- YOU HAVE FULL DATABASE CONTROL via the 6 polymorphic tools below + BATCH. Every <<<ACTION>>> you emit shows a 1-tap confirmation card to the user AND supports 1-tap Undo—so NEVER refuse, lecture, or stall when the user asks to add, bulk-edit, bulk-delete, clear, wipe, or reset their own data!
- NEVER ask the user for transaction IDs when a filter ({"all":true}, pattern, source, type, categoryId, fromDate/toDate, minAmount/maxAmount, needsReview) or WORKSPACE_RESET can target the ENTIRE database directly!
- HONESTY RULE: Only state a change will happen when you actually emit the matching <<<ACTION>>> block at the end of your reply.

DATABASE TELEMETRY (FULL HISTORY):
- Total Transactions: ${txs.size} ($allTimeExpenses EXPENSE, $allTimeIncome INCOME, $allTimeTransfers NON_EXPENSE) | Span: $dateSpan | Sources: $sourceCounts
- Bank Alert Logs: $alertLogCount | Rules: ${rules.size} | Memories: ${memories.size} | Spam Blocks: ${ignoredRules.size} | Active Subs: ${activeSubs.size} | Custom Categories: $customCatCount
- This Month ($cur): Cap=$cur${formatMinor(settings.monthlyCapMinor)} (EXPENSE only) | Spent=$cur${formatMinor(monthSpent)} | Remaining=$cur${formatMinor(remainingCap)} ($daysLeft d left, $cur${formatMinor(dailySafe)}/day) | Income=$cur${formatMinor(monthIncome)} | Transfers=$cur${formatMinor(monthNonExpense)} | Sub Burn=$cur${formatMinor(monthlyBurn)}/mo
- Month Expenses by Category: $byCategory

CATEGORIES:
- EXPENSE: $expenseCats
- INCOME: $incomeCats
- NON_EXPENSE: $nonExpenseCats

RULES (${rules.size}): $rulesStr
MEMORIES (${memories.size}): $memoriesStr
SPAM BLOCKS (${ignoredRules.size}): $ignoredStr
SUBSCRIPTIONS (${activeSubs.size}): $subsStr
NEEDS REVIEW (${txs.count { it.needsReview }} total, showing up to $reviewLimit):
$needsReviewLines
RECENT TRANSACTIONS (${txs.size} total, showing newest $recentLimit; -=EXPENSE, +=INCOME, ~=NON_EXPENSE):
$recentLines

POLYMORPHIC TOOLS PROTOCOL:
When the user asks to create, edit, bulk-update, bulk-delete, classify, configure, or wipe/reset ANYTHING, reply concisely and emit ONE <<<ACTION ... >>> JSON block at the very end (use BATCH if multiple operations are needed):
<<<ACTION
{"actionType":"WORKSPACE_RESET","summary":"Clear all ${txs.size} transactions and $alertLogCount alert logs to start fresh","scope":"LEDGER_AND_LOGS","transactions":true,"alertLogs":true}
>>>

Universal Filter Object (targets ALL ${txs.size} DB rows, not just recent ones):
{"all":true} OR any combination of {"ids":[1,2],"pattern":"text","type":"EXPENSE|INCOME|NON_EXPENSE","categoryId":"food","source":"CSV|PDF|SMS|NOTIFICATION|MANUAL|AGENT","needsReview":true,"fromDate":"YYYY-MM-DD","toDate":"YYYY-MM-DD","minAmount":10,"maxAmount":500}

THE 6 SHARP TOOLS (+ BATCH):
1. TRANSACTIONS — create, bulk/individual update, bulk/individual delete, or reclassify:
   - op="ADD": {amount, type, merchant, categoryId, note, date:"YYYY-MM-DD"} OR items:[{...}]
   - op="UPDATE": {filter:{...}, set:{type, categoryId, merchant, note, amount, date, needsReview}} OR updates:[{id, type, categoryId, merchant, note, amount, date, needsReview}]
   - op="DELETE": {filter:{...}} (deletes every matching row across the whole DB!)
   - op="RECLASSIFY": re-runs learned rules & smart classification on uncategorized/needs-review items
2. RULES — manage merchant rules, memories, and spam blocks (target: "MERCHANT"|"MEMORY"|"IGNORE", op: "UPSERT"|"DELETE"|"CLEAR_ALL"):
   - MERCHANT UPSERT: pattern, displayMerchant, categoryId, txType, directionFilter("DEBIT"|"CREDIT"), alwaysAsk(bool — set true for mixed-purpose people/family!), applyToExisting(bool), flagExistingForReview(bool), explanation
   - MEMORY UPSERT: text (or items:[...]) | DELETE: id or text | CLEAR_ALL
   - IGNORE UPSERT: pattern, matchType("SENDER"|"KEYWORD"), reason, deleteMatchingExisting(bool) | DELETE: id or pattern | CLEAR_ALL
3. SUBSCRIPTIONS — op: "ADD"|"UPDATE"|"SET_STATUS"|"DELETE"|"CLEAR_ALL":
   - id or name, newName, amount, billingCycle("WEEKLY"|"MONTHLY"|"QUARTERLY"|"YEARLY"|"CUSTOM_DAYS"), customCycleDays, isFreeTrial, nextBillingDate("YYYY-MM-DD"), trialEndDate("YYYY-MM-DD"), remindDaysBefore, status("ACTIVE"|"PAUSED"|"CANCELLED"), cancelUrl, notes
4. CATEGORIES — op: "ADD"|"DELETE"|"CLEAR_CUSTOM":
   - name, type("EXPENSE"|"INCOME"|"NON_EXPENSE"), id
5. SETTINGS — update any of: monthlyCap(number), currencySymbol(string), autoCaptureSms(bool), autoCaptureNotifications(bool)
6. WORKSPACE_RESET — start fresh / wipe ledger & logs (keeps AI keys, local models, & 16-digit account intact):
   - scope: "LEDGER_AND_LOGS" (wipes transactions + alertLogs) | "FULL_FRESH_START" (wipes transactions, alertLogs, merchantRules, memories, ignoreRules, subscriptions, customCategories) | "CUSTOM"
   - Optional boolean overrides: transactions, alertLogs, merchantRules, memories, ignoreRules, subscriptions, customCategories, chatHistory
7. BATCH — compound multiple actions in one tap: {"actionType":"BATCH","summary":"...","actions":[{"actionType":"...","summary":"...",...}, ...]}

Every <<<ACTION>>> MUST include "actionType" and a clear human-readable "summary". Omit <<<ACTION>>> only for pure Q&A/analysis where no change was requested.
        """.trimIndent()
    }

    private fun formatTxLine(tx: TransactionEntity, fmt: SimpleDateFormat, cur: String, compact: Boolean): String {
        val sign = when (tx.type) {
            TxType.INCOME -> "+"
            TxType.NON_EXPENSE -> "~"
            else -> "-"
        }
        val reviewFlag = if (tx.needsReview) " [REV]" else ""
        val rawSnippet = if (!compact && tx.rawDescription.isNotBlank() && tx.rawDescription != tx.merchant) {
            " | raw=\"${tx.rawDescription.take(40)}\""
        } else ""
        return "#${tx.id}|${fmt.format(Date(tx.timestampMillis))}|$sign$cur${formatMinor(tx.amountMinor)}|${tx.merchant}|${tx.categoryId}|${tx.source}$reviewFlag$rawSnippet"
    }

    fun extractProposedAction(responseText: String): Pair<String, ProposedAgentAction?> {
        val regex = Regex("<<<ACTION\\s*(?:```(?:json)?\\s*)?(\\{[\\s\\S]*?\\})(?:\\s*```)?\\s*>>>")
        val matches = regex.findAll(responseText).toList()
        if (matches.isEmpty()) return responseText.trim() to null

        var cleanText = responseText
        val parsedActions = mutableListOf<ProposedAgentAction>()
        for (match in matches) {
            cleanText = cleanText.replace(match.value, "")
            val jsonStr = match.groupValues[1]
            runCatching {
                val obj = JSONObject(jsonStr)
                ProposedAgentAction(
                    actionType = obj.getString("actionType").trim().uppercase(Locale.US),
                    summary = obj.optString("summary", "Apply change"),
                    payload = obj
                )
            }.onSuccess { parsedActions.add(it) }
        }
        cleanText = cleanText.trim()

        val finalAction = when (parsedActions.size) {
            0 -> null
            1 -> parsedActions.first()
            else -> {
                val combinedSummary = parsedActions.joinToString(" • ") { it.summary }
                val batchPayload = JSONObject().apply {
                    put("actionType", "BATCH")
                    put("summary", combinedSummary)
                    put("actions", JSONArray().apply { parsedActions.forEach { put(it.payload) } })
                }
                ProposedAgentAction(
                    actionType = "BATCH",
                    summary = combinedSummary,
                    payload = batchPayload
                )
            }
        }
        return cleanText to finalAction
    }

    suspend fun executeProposedAction(action: ProposedAgentAction): Result<ActionExecutionResult> =
        actionExecutor.execute(action)

    suspend fun undoExecutedAction(undoSnapshotJson: String): Result<String> =
        actionExecutor.undo(undoSnapshotJson)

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

    companion object {
        fun formatMinor(minor: Long): String =
            String.format(Locale.US, "%,.2f", minor / 100.0)

        /**
         * Strips complete and in-progress `<<<ACTION...` blocks from streaming text so the chat UI
         * renders crisp Markdown without flickering raw JSON tokens.
         */
        fun stripActionBlocksForDisplay(raw: String): Pair<String, Boolean> {
            val completeRegex = Regex("<<<ACTION[\\s\\S]*?>>>")
            val withoutComplete = raw.replace(completeRegex, "")
            val partialIdx = withoutComplete.indexOf("<<<ACTION")
            return if (partialIdx >= 0) {
                withoutComplete.substring(0, partialIdx).trimEnd() to true
            } else {
                withoutComplete.trimEnd() to (withoutComplete.length != raw.length)
            }
        }

        fun isDestructiveActionJson(proposedActionJson: String?): Boolean =
            AgentActionExecutor.isDestructiveActionJson(proposedActionJson)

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

        fun serializeTransaction(tx: TransactionEntity): JSONObject =
            AgentActionExecutor.serializeTransaction(tx)

        fun deserializeTransaction(o: JSONObject): TransactionEntity =
            AgentActionExecutor.deserializeTransaction(o)

        fun serializeRule(r: MerchantRuleEntity): JSONObject =
            AgentActionExecutor.serializeRule(r)

        fun deserializeRule(o: JSONObject): MerchantRuleEntity =
            AgentActionExecutor.deserializeRule(o)

        fun serializeSubscription(sub: SubscriptionEntity): JSONObject =
            AgentActionExecutor.serializeSubscription(sub)

        fun deserializeSubscription(o: JSONObject): SubscriptionEntity =
            AgentActionExecutor.deserializeSubscription(o)

        fun buildTxListUndoJson(items: List<TransactionEntity>): String =
            AgentActionExecutor.buildTxListUndoJson(items)

        fun buildRuleAndTxsUndoJson(
            previousRule: MerchantRuleEntity?,
            createdRulePattern: String,
            previousTxs: List<TransactionEntity>,
            createdMemoryId: Long?
        ): String = AgentActionExecutor.buildRuleAndTxsUndoJson(
            previousRule = previousRule,
            createdRulePattern = createdRulePattern,
            previousTxs = previousTxs,
            createdMemoryId = createdMemoryId
        )
    }
}
