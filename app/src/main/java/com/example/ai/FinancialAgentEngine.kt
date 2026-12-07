package com.example.ai

import com.example.capture.BankAlertParser
import com.example.data.model.IgnoreMatchType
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

data class ClarificationGroup(
    val patternKey: String,
    val sampleRawDescription: String,
    val sampleMerchant: String,
    val count: Int,
    val totalAmountMinor: Long,
    val txType: String,
    val question: String,
    val suggestedCategories: List<String>,
    val aiGuessedCategory: String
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
        val recentLines = txs.take(40).joinToString("\n") { tx ->
            val sign = when (tx.type) {
                TxType.INCOME -> "+"
                TxType.NON_EXPENSE -> "~"
                else -> "-"
            }
            val reviewFlag = if (tx.needsReview) " [NEEDS_REVIEW]" else ""
            "#${tx.id} | ${fmt.format(Date(tx.timestampMillis))} | $sign$cur${formatMinor(tx.amountMinor)} | type=${tx.type} | ${tx.merchant} | cat=${tx.categoryId} | src=${tx.source}$reviewFlag"
        }.ifBlank { "(Ledger is currently empty)" }

        val expenseCats = categories.filter { it.type == TxType.EXPENSE }.joinToString(", ") { "${it.id}(${it.name})" }
        val incomeCats = categories.filter { it.type == TxType.INCOME }.joinToString(", ") { "${it.id}(${it.name})" }
        val nonExpenseCats = categories.filter { it.type == TxType.NON_EXPENSE }.joinToString(", ") { "${it.id}(${it.name})" }

        val rulesStr = rules.take(25).joinToString("; ") { r ->
            val typeTag = r.targetTxType?.let { "/$it" } ?: ""
            "${r.normalizedPattern}->${r.displayMerchant}[${r.categoryId}$typeTag]"
        }.ifBlank { "None yet" }

        val memoriesStr = memories.take(20).joinToString("\n") { "- ${it.memoryText}" }
            .ifBlank { "(No custom classification memories saved yet)" }

        val ignoredStr = ignoredRules.take(15).joinToString(", ") { "${it.matchType}:${it.displayLabel}" }
            .ifBlank { "None" }

        return """
You are LibreSave's personal financial agent running inside the user's private Android budgeting app.
Be direct, concise, practical, and numerically accurate. Never refuse reasonable personal finance questions.
You help the user understand spending AND improve personal transaction classification (distinguishing real EXPENSE vs INCOME vs NON_EXPENSE such as self-transfers, wallet reloads, credit card payments, loan repayments, and savings, and blocking spam/promo SMS like telecom offers).

CURRENT LEDGER SNAPSHOT:
- Currency: $cur
- Monthly Spending Cap (counts EXPENSE only): $cur${formatMinor(settings.monthlyCapMinor)}
- Real Spending (EXPENSE) This Month: $cur${formatMinor(monthSpent)}
- Remaining Cap: $cur${formatMinor(remainingCap)} ($daysLeft days left -> $cur${formatMinor(dailySafe)}/day safe pace)
- Income This Month: $cur${formatMinor(monthIncome)}
- Non-Expenses / Transfers This Month (excluded from cap): $cur${formatMinor(monthNonExpense)}
- Net Cashflow (Income - Expense): $cur${formatMinor(monthIncome - monthSpent)}
- Expense Breakdown (This Month): $byCategory

CATEGORY IDS:
- EXPENSE: $expenseCats
- INCOME: $incomeCats
- NON_EXPENSE: $nonExpenseCats

LEARNED MERCHANT RULES:
$rulesStr

USER CLASSIFICATION MEMORIES (always respect these personal preferences):
$memoriesStr

IGNORED SPAM / PROMO ALERT RULES:
$ignoredStr

RECENT TRANSACTIONS (newest first; - = EXPENSE, + = INCOME, ~ = NON_EXPENSE):
$recentLines

AGENT ACTIONS PROTOCOL:
When the user asks you to modify the ledger, clarify what a merchant/person/transfer is, save a personal classification rule/preference, block a spam/promo SMS sender (e.g., ZONG 5G promo), or reclassify uncategorized items, include ONE machine-readable action block at the very end of your response using this exact format:
<<<ACTION
{"actionType":"RECATEGORIZE_MERCHANT","summary":"Mark 'Ali Raza' transfers as Non-Expense (Loan Repayment) & remember rule","pattern":"Ali Raza","displayMerchant":"Ali Raza","txType":"NON_EXPENSE","categoryId":"loan_repayment","explanation":"User clarified transfers to Ali Raza are loan repayments"}
>>>

Supported actionType values and required fields:
1. ADD_TRANSACTION: summary, amount (positive number), type ("EXPENSE", "INCOME", or "NON_EXPENSE"), merchant, categoryId, note
2. RECATEGORIZE_MERCHANT: summary, pattern (merchant text to match), displayMerchant (clean name), categoryId, txType (optional: "EXPENSE", "INCOME", or "NON_EXPENSE"), explanation (optional)
3. SET_TRANSACTION_TYPE: summary, transactionId (numeric #id), txType ("EXPENSE", "INCOME", or "NON_EXPENSE"), categoryId
4. SAVE_CLASSIFICATION_MEMORY: summary, memoryText (short durable rule describing how to classify this user's transactions in the future)
5. ADD_IGNORE_RULE: summary, pattern (sender name or promo keyword like "ZONG"), matchType ("SENDER" or "KEYWORD"), reason, deleteMatchingExisting (boolean, true to also delete matching false-positive transactions)
6. RECLASSIFY_UNCATEGORIZED: summary
7. SET_MONTHLY_CAP: summary, monthlyCap (positive number in major currency units)
8. DELETE_TRANSACTION: summary, transactionId (numeric #id from the list above)

Only emit <<<ACTION ... >>> when the user asks to apply a change, clarify/teach a classification rule, block a spam alert, or fix ledger items. For pure questions or advice, reply naturally without an action block.
        """.trimIndent()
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

    suspend fun executeProposedAction(action: ProposedAgentAction): Result<String> = runCatching {
        when (action.actionType) {
            "ADD_TRANSACTION" -> {
                val amount = action.payload.getDouble("amount")
                require(amount > 0.0) { "Amount must be positive." }
                val rawType = action.payload.optString("type", TxType.EXPENSE).uppercase(Locale.US)
                val type = when (rawType) {
                    TxType.INCOME -> TxType.INCOME
                    TxType.NON_EXPENSE -> TxType.NON_EXPENSE
                    else -> TxType.EXPENSE
                }
                val merchant = action.payload.optString("merchant", "Manual Entry")
                val defaultCat = when (type) {
                    TxType.INCOME -> "salary"
                    TxType.NON_EXPENSE -> "transfer"
                    else -> "other"
                }
                val categoryId = action.payload.optString("categoryId", defaultCat).ifBlank { defaultCat }
                val note = action.payload.optString("note", "Added via LibreSave Agent")
                repository.addTransaction(
                    amountMinor = (amount * 100.0).roundToLong(),
                    type = type,
                    merchant = merchant,
                    categoryId = categoryId,
                    note = note,
                    source = TxSource.AGENT
                )
                "Added $merchant ($type) to your ledger."
            }
            "RECATEGORIZE_MERCHANT" -> {
                val pattern = action.payload.getString("pattern")
                val display = action.payload.optString("displayMerchant", pattern)
                val catId = action.payload.getString("categoryId")
                val txType = action.payload.optString("txType", "").uppercase(Locale.US).takeIf {
                    it == TxType.EXPENSE || it == TxType.INCOME || it == TxType.NON_EXPENSE
                }
                val explanation = action.payload.optString("explanation", "Classified via LibreSave Agent")
                val updated = repository.saveMerchantRuleAndApply(
                    rawPattern = pattern,
                    displayMerchant = display,
                    categoryId = catId,
                    targetTxType = txType,
                    explanation = explanation,
                    createdFrom = "AGENT"
                )
                if (explanation.isNotBlank() && explanation != "Classified via LibreSave Agent") {
                    repository.addClassificationMemory(
                        text = "$display ($pattern) -> ${txType ?: "category"} [$catId]: $explanation",
                        createdFrom = "AGENT"
                    )
                }
                "Saved rule for '$display' and updated $updated matching transaction(s)."
            }
            "SET_TRANSACTION_TYPE" -> {
                val txId = action.payload.getLong("transactionId")
                val rawType = action.payload.optString("txType", TxType.NON_EXPENSE).uppercase(Locale.US)
                val type = when (rawType) {
                    TxType.INCOME -> TxType.INCOME
                    TxType.NON_EXPENSE -> TxType.NON_EXPENSE
                    else -> TxType.EXPENSE
                }
                val defaultCat = when (type) {
                    TxType.INCOME -> "salary"
                    TxType.NON_EXPENSE -> "transfer"
                    else -> "other"
                }
                val categoryId = action.payload.optString("categoryId", defaultCat).ifBlank { defaultCat }
                repository.updateTransactionTypeAndCategory(txId, type, categoryId)
                "Updated transaction #$txId to $type ($categoryId)."
            }
            "SAVE_CLASSIFICATION_MEMORY" -> {
                val memoryText = action.payload.getString("memoryText").trim()
                require(memoryText.isNotBlank()) { "Memory text cannot be empty." }
                repository.addClassificationMemory(memoryText, createdFrom = "AGENT")
                "Saved personal classification preference."
            }
            "ADD_IGNORE_RULE" -> {
                val pattern = action.payload.getString("pattern").trim()
                require(pattern.length >= 2) { "Ignore pattern must be at least 2 characters." }
                val matchType = action.payload.optString("matchType", IgnoreMatchType.SENDER)
                val reason = action.payload.optString("reason", "Blocked promo / spam alert")
                val deleteExisting = action.payload.optBoolean("deleteMatchingExisting", false)
                repository.addIgnoredAlertRule(pattern = pattern, matchType = matchType, reason = reason)
                val removed = if (deleteExisting) {
                    repository.deleteTransactionsMatchingPattern(pattern)
                } else 0
                if (removed > 0) {
                    "Blocked future alerts matching '$pattern' and removed $removed false-positive transaction(s)."
                } else {
                    "Blocked future alerts matching '$pattern'."
                }
            }
            "RECLASSIFY_UNCATEGORIZED" -> {
                val count = reclassifyExistingUncategorized()
                "Reclassified $count transaction(s) using learned rules and intelligent classification."
            }
            "SET_MONTHLY_CAP" -> {
                val cap = action.payload.getDouble("monthlyCap")
                require(cap > 0.0) { "Monthly cap must be greater than zero." }
                settingsRepo.update { it.copy(monthlyCapMinor = (cap * 100.0).roundToLong()) }
                "Updated monthly spending cap."
            }
            "DELETE_TRANSACTION" -> {
                val txId = action.payload.getLong("transactionId")
                repository.deleteTransaction(txId)
                "Deleted transaction #$txId."
            }
            else -> error("Unsupported agent action: ${action.actionType}")
        }
    }

    /**
     * Re-runs learned rules, deterministic classifier, and (if configured) user's AI with
     * personal memories across transactions currently marked needsReview or "other".
     */
    suspend fun reclassifyExistingUncategorized(): Int {
        val allTxs = repository.getAllTransactionsOnce()
        val candidates = allTxs.filter { it.needsReview || it.categoryId == "other" }
        if (candidates.isEmpty()) return 0

        var updatedCount = 0
        val stillUncertain = mutableListOf<com.example.data.model.TransactionEntity>()

        for (tx in candidates) {
            val text = "${tx.merchant} ${tx.rawDescription} ${tx.note}"
            val rule = repository.findMatchingRule(text)
            if (rule != null) {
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
     * applies existing learned rules & personal memories, and calls the active LLM (if configured)
     * to classify Expense vs Income vs Non-Expense + categories and craft crisp clarification cards.
     */
    suspend fun classifyStatementRowsWithAi(
        rows: List<StagedTransaction>,
        settings: AppSettings
    ): Pair<List<StagedTransaction>, List<ClarificationGroup>> {
        val categories = repository.getAllCategoriesOnce()
        val catIds = categories.map { it.id }
        val memories = repository.getAllMemoriesOnce()

        // 1. Apply existing learned rules first (including learned targetTxType!)
        val afterRules = rows.map { row ->
            val rule = repository.findMatchingRule("${row.merchant} ${row.rawDescription}")
            if (rule != null) {
                row.copy(
                    merchant = rule.displayMerchant,
                    type = rule.targetTxType ?: row.type,
                    categoryId = rule.categoryId,
                    confidence = 0.98f,
                    needsClarification = false
                )
            } else {
                row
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
- If you are >=85% sure of BOTH the type and category, set "needsQuestion": false and provide "cleanName", "txType", and "categoryId".
- If it is a person name, cryptic IBFT/RAAST/UPI/ACH code, or unclear merchant, set "needsQuestion": true, suggest the best "txType" ("EXPENSE", "INCOME", or "NON_EXPENSE"), write a short friendly question asking what those transactions were for, and provide 3-4 suggested category IDs.

Respond ONLY with a raw JSON array (no markdown fences):
[{"pattern":"...","cleanName":"...","txType":"NON_EXPENSE","categoryId":"transfer","needsQuestion":true,"question":"What were these 3 transfers to Ali Raza for?","suggestedCategories":["transfer","loan_repayment","food","housing"]}]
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
            val needsQ = aiObj?.optBoolean("needsQuestion", true) ?: true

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
                val defaultQuestion = "Found ${items.size} transaction${if (items.size > 1) "s" else ""} matching \"${items.first().merchant}\" totaling $cur${formatMinor(totalMinor)}. Was this spending, income, or a non-expense transfer?"
                val questionText = aiObj?.optString("question", "")?.takeIf { it.isNotBlank() } ?: defaultQuestion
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
                        aiGuessedCategory = aiCat
                    )
                )
            }
        }

        return afterRules to clarificationQuestions
    }

    /**
     * AI Safeguard for non-standard CSV bank statements when deterministic parsing returns 0 rows.
     * Chunks large CSV files safely so any regional or unconventional statement layout can still be extracted.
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

        // Keep top header/metadata lines as context and chunk body lines to fit context windows reliably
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
     * Uses the active LLM (multimodal if scanned PDF images exist, or text extraction otherwise)
     * to extract structured transactions from a bank statement PDF when regex table matching is insufficient.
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
    }
}
