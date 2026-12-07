package com.example.ai

import com.example.capture.BankAlertParser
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
    val actionType: String, // ADD_TRANSACTION, RECATEGORIZE_MERCHANT, SET_MONTHLY_CAP, DELETE_TRANSACTION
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
        val recentLines = txs.take(35).joinToString("\n") { tx ->
            val sign = if (tx.type == TxType.INCOME) "+" else "-"
            val reviewFlag = if (tx.needsReview) " [NEEDS_REVIEW]" else ""
            "#${tx.id} | ${fmt.format(Date(tx.timestampMillis))} | $sign$cur${formatMinor(tx.amountMinor)} | ${tx.merchant} | cat=${tx.categoryId} | src=${tx.source}$reviewFlag"
        }.ifBlank { "(Ledger is currently empty)" }

        val categoryListStr = categories.joinToString(", ") { "${it.id}(${it.name})" }
        val rulesStr = rules.take(15).joinToString("; ") { "${it.normalizedPattern}->${it.displayMerchant}[${it.categoryId}]" }
            .ifBlank { "None yet" }

        return """
You are LibreSave's personal financial agent running inside the user's private Android budgeting app.
Be direct, concise, practical, and numerically accurate. Never refuse reasonable personal finance questions.

CURRENT LEDGER SNAPSHOT:
- Currency: $cur
- Monthly Spending Cap: $cur${formatMinor(settings.monthlyCapMinor)}
- Spent This Month: $cur${formatMinor(monthSpent)}
- Remaining Cap: $cur${formatMinor(remainingCap)} ($daysLeft days left -> $cur${formatMinor(dailySafe)}/day safe pace)
- Income This Month: $cur${formatMinor(monthIncome)}
- Net Cashflow This Month: $cur${formatMinor(monthIncome - monthSpent)}
- Category Breakdown (This Month): $byCategory
- Available Category IDs: $categoryListStr
- Learned Merchant Rules: $rulesStr

RECENT TRANSACTIONS (newest first):
$recentLines

AGENT ACTIONS PROTOCOL:
When the user asks you to MODIFY the ledger (add a transaction, recategorize a merchant, change the monthly spending cap, or delete a transaction), include ONE machine-readable action block at the very end of your response using this exact format:
<<<ACTION
{"actionType":"ADD_TRANSACTION","summary":"Add $14.50 expense at Chipotle (Food & Dining)","amount":14.50,"type":"EXPENSE","merchant":"Chipotle","categoryId":"food","note":"Lunch"}
>>>
Supported actionType values and required fields:
1. ADD_TRANSACTION: summary, amount (positive number), type ("EXPENSE" or "INCOME"), merchant, categoryId (from Available Category IDs), note
2. RECATEGORIZE_MERCHANT: summary, pattern (merchant text to match), displayMerchant (clean name), categoryId (from Available Category IDs)
3. SET_MONTHLY_CAP: summary, monthlyCap (positive number in major currency units)
4. DELETE_TRANSACTION: summary, transactionId (numeric #id from the list above)

Only emit <<<ACTION ... >>> when the user explicitly asks to make a change or classify/fix something. For advice or questions, reply naturally without an action block.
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
                val type = action.payload.optString("type", TxType.EXPENSE).uppercase(Locale.US)
                val merchant = action.payload.optString("merchant", "Manual Entry")
                val categoryId = action.payload.optString("categoryId", "other")
                val note = action.payload.optString("note", "Added via LibreSave Agent")
                repository.addTransaction(
                    amountMinor = (amount * 100.0).roundToLong(),
                    type = if (type == TxType.INCOME) TxType.INCOME else TxType.EXPENSE,
                    merchant = merchant,
                    categoryId = categoryId,
                    note = note,
                    source = TxSource.AGENT
                )
                "Added $merchant to your ledger."
            }
            "RECATEGORIZE_MERCHANT" -> {
                val pattern = action.payload.getString("pattern")
                val display = action.payload.optString("displayMerchant", pattern)
                val catId = action.payload.getString("categoryId")
                val updated = repository.saveMerchantRuleAndApply(
                    rawPattern = pattern,
                    displayMerchant = display,
                    categoryId = catId,
                    explanation = "Classified by LibreSave Agent",
                    createdFrom = "AGENT"
                )
                "Saved rule for '$display' and updated $updated matching transaction(s)."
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
     * Groups ambiguous/uncategorized imported statement rows by normalized merchant pattern,
     * applies existing learned rules first, and calls the active LLM to classify obvious entries
     * and craft sharp clarification questions for cryptic ones (e.g., UPI transfers, ACH codes).
     */
    suspend fun classifyStatementRowsWithAi(
        rows: List<StagedTransaction>,
        settings: AppSettings
    ): Pair<List<StagedTransaction>, List<ClarificationGroup>> {
        val categories = repository.getAllCategoriesOnce()
        val catIds = categories.map { it.id }

        // 1. Apply existing learned rules first
        val afterRules = rows.map { row ->
            val rule = repository.findMatchingRule("${row.merchant} ${row.rawDescription}")
            if (rule != null) {
                row.copy(
                    merchant = rule.displayMerchant,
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
            .take(12)

        if (ambiguousGroups.isEmpty()) {
            return afterRules to emptyList()
        }

        val cur = settings.currencySymbol
        val summaryLines = ambiguousGroups.joinToString("\n") { (pattern, items) ->
            val total = items.sumOf { it.amountMinor }
            "pattern=\"$pattern\" | sample=\"${items.first().rawDescription.take(64)}\" | count=${items.size} | total=$cur${formatMinor(total)} | type=${items.first().type}"
        }

        val prompt = """
Analyze these ambiguous bank statement transaction groups.
Available category IDs: ${catIds.joinToString(", ")}

Transaction groups:
$summaryLines

For each group:
- If you are >=85% sure what the merchant is, set "needsQuestion": false and provide "cleanName" and "categoryId".
- If it is a person name, UPI/IBFT/ACH code, generic POS ID, or unclear merchant, set "needsQuestion": true and write a short, friendly question asking the user what those transactions actually were for, plus 3 suggested category IDs.

Respond ONLY with a raw JSON array (no markdown fences):
[{"pattern":"...","cleanName":"...","categoryId":"other","needsQuestion":true,"question":"What were these 3 transfers to Rahul for?","suggestedCategories":["transfer","food","housing"]}]
        """.trimIndent()

        val aiJson = runCatching {
            val res = router.streamChat(
                settings = settings,
                systemPrompt = "You are a precise transaction classifier. Output ONLY valid JSON array.",
                history = emptyList(),
                userPrompt = prompt,
                onToken = {}
            )
            extractJsonArray(res.text)
        }.getOrNull()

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
            val aiCat = aiObj?.optString("categoryId", "other")?.takeIf { it in catIds } ?: "other"
            val aiClean = aiObj?.optString("cleanName", "")?.takeIf { it.isNotBlank() } ?: items.first().merchant
            val needsQ = aiObj?.optBoolean("needsQuestion", true) ?: true

            if (!needsQ && aiCat != "other") {
                for (i in afterRules.indices) {
                    if (afterRules[i].patternKey == pattern) {
                        afterRules[i] = afterRules[i].copy(
                            merchant = aiClean,
                            categoryId = aiCat,
                            confidence = 0.88f,
                            needsClarification = false
                        )
                    }
                }
            } else {
                val totalMinor = items.sumOf { it.amountMinor }
                val defaultQuestion = "Found ${items.size} transaction${if (items.size > 1) "s" else ""} matching \"${items.first().merchant}\" totaling $cur${formatMinor(totalMinor)}. What is this spending/income actually for?"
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
                        if (items.first().type == TxType.INCOME) listOf("salary", "freelance", "refund")
                        else listOf("food", "groceries", "shopping", "bills", "transfer")
                    )
                }
                clarificationQuestions.add(
                    ClarificationGroup(
                        patternKey = pattern,
                        sampleRawDescription = items.first().rawDescription,
                        sampleMerchant = aiClean,
                        count = items.size,
                        totalAmountMinor = totalMinor,
                        txType = items.first().type,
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
     * Uses the active LLM (multimodal if scanned PDF images exist, or text extraction otherwise)
     * to extract structured transactions from a bank statement PDF when regex table matching is insufficient.
     */
    suspend fun extractTransactionsFromPdfWithAi(
        extractedText: String,
        pageJpegs: List<ByteArray>,
        settings: AppSettings
    ): Result<List<StagedTransaction>> = runCatching {
        val prompt = buildString {
            appendLine("Extract every financial transaction from this bank statement.")
            appendLine("Return ONLY a valid JSON array with no markdown or commentary:")
            appendLine("""[{"date":"YYYY-MM-DD","merchant":"Clean Name","raw":"Original narration","amount":12.50,"type":"EXPENSE"}]""")
            appendLine("Use type EXPENSE for debits/withdrawals and INCOME for credits/deposits.")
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
            val type = if (o.optString("type").equals("INCOME", ignoreCase = true)) TxType.INCOME else TxType.EXPENSE
            val ts = runCatching { fmt.parse(o.optString("date"))?.time }.getOrNull() ?: System.currentTimeMillis()
            val cat = BankAlertParser.inferHeuristicCategory(merchant, raw, type)
            result.add(
                StagedTransaction(
                    tempId = "pdf_ai_${i}_${System.nanoTime()}",
                    timestampMillis = ts,
                    amountMinor = (amt * 100.0).roundToLong(),
                    type = type,
                    merchant = merchant,
                    rawDescription = raw,
                    patternKey = LedgerRepository.normalizePattern(raw).ifBlank { merchant.lowercase(Locale.US) },
                    categoryId = cat,
                    source = TxSource.PDF,
                    confidence = if (cat == "other") 0.4f else 0.85f,
                    needsClarification = cat == "other"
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
