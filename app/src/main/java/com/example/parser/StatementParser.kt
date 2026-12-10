package com.example.parser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.example.capture.BankAlertParser
import com.example.data.model.TxSource
import com.example.data.model.TxType
import com.example.data.repository.LedgerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.zip.Inflater
import com.example.data.MoneyMath
import kotlin.math.abs

data class StagedTransaction(
    val tempId: String,
    val timestampMillis: Long,
    val amountMinor: Long,
    val type: String, // EXPENSE, INCOME, NON_EXPENSE
    val merchant: String,
    val rawDescription: String,
    val patternKey: String,
    val categoryId: String,
    val source: String,
    val confidence: Float,
    val needsClarification: Boolean
)

data class CsvParseOutcome(
    val fileName: String,
    val rawText: String,
    val rows: List<StagedTransaction>,
    val diagnostic: String
)

data class PdfExtractionResult(
    val fileName: String,
    val extractedText: String,
    val renderedPageJpegs: List<ByteArray>,
    val heuristicRows: List<StagedTransaction>
)

sealed interface PdfExtractOutcome {
    data class Success(val result: PdfExtractionResult) : PdfExtractOutcome
    data class NeedsPassword(
        val fileName: String,
        val wrongPassword: Boolean = false,
        val apiSupported: Boolean = Build.VERSION.SDK_INT >= 35
    ) : PdfExtractOutcome
}

/**
 * Universal multi-dialect deterministic statement parser supporting Pakistani, Indian, MENA,
 * US, UK, EU, and global banks & mobile wallets:
 * - Auto-detects UTF-8 BOM and delimiters (comma, semicolon, tab, pipe)
 * - Scans up to 40 preamble metadata rows to locate the true header row
 * - Uses strict word/token matching (never matches "cr" inside "description" or "dr" inside "address"!)
 * - Supports US/UK, Indian/Pakistani lakh/crore, and European (1.234,56) numbers + accounting parens + DR/CR tags
 * - Infers DD/MM vs MM/DD across the whole statement and parses 30+ date/time formats + Excel serials
 * - Falls back to headerless column profiling when a bank omits headers
 * - Returns raw text alongside diagnostics so failed CSVs can seamlessly invoke the AI Safeguard
 */
object StatementParser {

    private data class ColumnMap(
        val headerRowIndex: Int, // -1 if headerless
        val dateIdx: Int,
        val descIndices: List<Int>,
        val debitIdx: Int,
        val creditIdx: Int,
        val amountIdx: Int,
        val typeIdx: Int,
        val statusIdx: Int
    )

    private data class ParsedMoney(
        val signedMinor: Long,
        val explicitDirection: String? // "DEBIT", "CREDIT", or null
    )

    private val skipSummaryRowRegex = Regex(
        """\b(opening\s+balance|closing\s+balance|brought\s+forward|carried\s+forward|statement\s+summary|available\s+balance|end\s+of\s+statement)\b|^\s*(b/f|c/f|total|grand\s+total|sub-?total|page\s+\d+)\b""",
        RegexOption.IGNORE_CASE
    )

    private val skipStatusRegex = Regex(
        """\b(failed|declined|cancelled|canceled|rejected|void|reverted|unsuccessful|pending)\b""",
        RegexOption.IGNORE_CASE
    )

    private val dateHeaderExact = setOf(
        "date", "txn date", "transaction date", "trans date", "posting date", "post date",
        "value date", "val date", "booking date", "book date", "settlement date", "dated",
        "date time", "date & time", "date/time", "datetime", "timestamp", "time", "created",
        "created at", "started date", "completed date", "entry date", "activity date", "trans. date"
    )

    private val descHeaderExact = setOf(
        "description", "desc", "narration", "narrations", "particulars", "particular",
        "details", "transaction details", "txn details", "trans details", "memo", "remarks",
        "remark", "merchant", "merchant name", "payee", "beneficiary", "counterparty",
        "name", "title", "narrative", "trans desc", "transaction description", "comments",
        "comment", "note", "notes", "to/from", "sender/receiver", "party", "party name",
        "recipient", "counter party", "summary", "activity", "transaction particulars"
    )

    private val debitHeaderExact = setOf(
        "debit", "debits", "debit amount", "debit amt", "withdrawal", "withdrawals",
        "withdrawal amt", "withdrawal amount", "withdraw", "outflow", "money out",
        "paid out", "dr", "dr.", "dr amount", "dr amt", "spent", "expense", "payments",
        "payment", "charges", "amount debited", "debit value", "out", "paid"
    )

    private val creditHeaderExact = setOf(
        "credit", "credits", "credit amount", "credit amt", "deposit", "deposits",
        "deposit amt", "deposit amount", "inflow", "money in", "paid in", "cr", "cr.",
        "cr amount", "cr amt", "received", "income", "amount credited", "credit value", "in"
    )

    private val amountHeaderExact = setOf(
        "amount", "amt", "txn amount", "transaction amount", "trans amount", "value",
        "net amount", "total", "total amount", "billing amount", "billed amount", "sum",
        "amount signed", "signed amount", "transaction value", "tx amount", "price"
    )

    private val balanceHeaderKeywords = listOf(
        "balance", "bal", "running bal", "closing bal", "opening bal", "available bal", "avail bal"
    )

    private val typeHeaderExact = setOf(
        "type", "dr/cr", "cr/dr", "dr / cr", "cr / dr", "d/c", "c/d", "dc",
        "direction", "transaction type", "txn type", "trans type", "indicator",
        "polarity", "flow", "debit/credit", "credit/debit", "entry type"
    )

    private val statusHeaderExact = setOf("status", "state", "txn status", "transaction status")

    private val numericDateRegex = Regex("""^(\d{1,2})[/.\-](\d{1,2})[/.\-](\d{2,4})""")

    suspend fun parseCsvUriDetailed(context: Context, uri: Uri): Result<CsvParseOutcome> =
        withContext(Dispatchers.IO) {
            runCatching {
                val fileName = queryDisplayName(context, uri) ?: "statement.csv"
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("Unable to read $fileName.")
                val rows = parseCsvText(text)
                val diag = if (rows.isEmpty()) {
                    "No transactions matched deterministically in $fileName"
                } else {
                    "Parsed ${rows.size} row(s) deterministically from $fileName"
                }
                CsvParseOutcome(
                    fileName = fileName,
                    rawText = text,
                    rows = rows,
                    diagnostic = diag
                )
            }
        }

    suspend fun parseCsvUri(context: Context, uri: Uri): Result<List<StagedTransaction>> =
        parseCsvUriDetailed(context, uri).map { it.rows }

    fun parseCsvText(rawCsvText: String): List<StagedTransaction> {
        val cleanedInput = rawCsvText
            .removePrefix("\uFEFF")
            .replace("\u0000", "")
            .trim()
        if (cleanedInput.isBlank()) return emptyList()

        val delimiter = detectDelimiter(cleanedInput)
        val allRows = parseDelimitedRows(cleanedInput, delimiter)
            .map { row -> row.map { it.trim() } }
            .filter { row -> row.any { it.isNotBlank() } }

        if (allRows.size < 2) return emptyList()

        val colMap = locateHeaderAndColumns(allRows)
            ?: inferHeaderlessColumns(allRows)
            ?: return emptyList()

        val dataRows = if (colMap.headerRowIndex >= 0) {
            allRows.drop(colMap.headerRowIndex + 1)
        } else {
            allRows
        }
        if (dataRows.isEmpty()) return emptyList()

        // Infer DD/MM vs MM/DD preference across all date values in this file
        val preferDayFirst = inferDayFirstOrder(dataRows, colMap.dateIdx)
        // If single amount column contains negative debits, positive rows are credits/income
        val fileUsesSignedNegatives = colMap.amountIdx >= 0 && dataRows.any { row ->
            parseSmartMoney(row.getOrNull(colMap.amountIdx).orEmpty()).signedMinor < 0L
        }

        val staged = mutableListOf<StagedTransaction>()
        dataRows.forEachIndexed { idx, cols ->
            val joinedRow = cols.joinToString(" ").trim()
            if (joinedRow.isBlank() || skipSummaryRowRegex.containsMatchIn(joinedRow)) {
                return@forEachIndexed
            }

            // Skip failed/cancelled/declined rows if a status column exists
            if (colMap.statusIdx >= 0) {
                val st = cols.getOrNull(colMap.statusIdx).orEmpty()
                if (skipStatusRegex.containsMatchIn(st)) return@forEachIndexed
            }

            val rawDate = cols.getOrNull(colMap.dateIdx).orEmpty().trim()
            // Skip repeated mid-table headers (common in multi-page exported bank CSVs)
            if (isLikelyHeaderCell(rawDate)) return@forEachIndexed

            val rawDescParts = colMap.descIndices
                .mapNotNull { i -> cols.getOrNull(i)?.trim()?.takeIf { it.isNotBlank() } }
                .distinct()
            val rawDesc = rawDescParts.joinToString(" · ").ifBlank {
                cols.filterIndexed { i, v ->
                    i != colMap.dateIdx && i != colMap.debitIdx && i != colMap.creditIdx &&
                        i != colMap.amountIdx && i != colMap.typeIdx && i != colMap.statusIdx &&
                        v.isNotBlank() && !isPureMoneyString(v)
                }.joinToString(" · ")
            }.trim()

            var amountMinor = 0L
            var rawDirection = TxType.EXPENSE

            if (colMap.debitIdx >= 0 || colMap.creditIdx >= 0) {
                val debitRaw = if (colMap.debitIdx >= 0) cols.getOrNull(colMap.debitIdx).orEmpty() else ""
                val creditRaw = if (colMap.creditIdx >= 0) cols.getOrNull(colMap.creditIdx).orEmpty() else ""
                val debitMinor = abs(parseSmartMoney(debitRaw).signedMinor)
                val creditMinor = abs(parseSmartMoney(creditRaw).signedMinor)
                when {
                    debitMinor > 0L && creditMinor == 0L -> {
                        amountMinor = debitMinor
                        rawDirection = TxType.EXPENSE
                    }
                    creditMinor > 0L && debitMinor == 0L -> {
                        amountMinor = creditMinor
                        rawDirection = TxType.INCOME
                    }
                    debitMinor > 0L -> {
                        amountMinor = debitMinor
                        rawDirection = TxType.EXPENSE
                    }
                }
            }

            if (amountMinor <= 0L && colMap.amountIdx >= 0) {
                val rawAmt = cols.getOrNull(colMap.amountIdx).orEmpty().trim()
                val parsedMoney = parseSmartMoney(rawAmt)
                val magMinor = abs(parsedMoney.signedMinor)
                if (magMinor > 0L) {
                    amountMinor = magMinor
                    val explicitTypeCell = cols.getOrNull(colMap.typeIdx).orEmpty().lowercase(Locale.US).trim()
                    rawDirection = resolveDirection(
                        explicitTypeCell = explicitTypeCell,
                        parsedMoney = parsedMoney,
                        rawAmt = rawAmt,
                        rawDesc = rawDesc,
                        fileUsesSignedNegatives = fileUsesSignedNegatives
                    )
                }
            }

            if (!MoneyMath.isValidTxAmountMinor(amountMinor)) return@forEachIndexed
            val finalDesc = rawDesc.ifBlank { "Bank Transaction" }
            val parsedDate = parseDateResult(rawDate, preferDayFirst)
            val cleanMerchant = cleanMerchantLabel(finalDesc)
            val decision = BankAlertParser.classifyIntelligently(cleanMerchant, finalDesc, rawDirection)
            val cryptic = parsedDate.fallbackUsed || decision.needsReview || decision.categoryId == "other" || isCrypticDescription(finalDesc)

            staged.add(
                StagedTransaction(
                    tempId = "csv_${idx}_${System.nanoTime()}",
                    timestampMillis = parsedDate.millis,
                    amountMinor = amountMinor,
                    type = decision.type,
                    merchant = cleanMerchant,
                    rawDescription = finalDesc,
                    patternKey = LedgerRepository.normalizePattern(finalDesc).ifBlank { cleanMerchant.lowercase(Locale.US) },
                    categoryId = decision.categoryId,
                    source = TxSource.CSV,
                    confidence = if (cryptic) minOf(decision.confidence, 0.45f) else decision.confidence,
                    needsClarification = cryptic
                )
            )
        }
        return staged
    }

    private fun resolveDirection(
        explicitTypeCell: String,
        parsedMoney: ParsedMoney,
        rawAmt: String,
        rawDesc: String,
        fileUsesSignedNegatives: Boolean = false
    ): String {
        val tokens = explicitTypeCell.split(Regex("[^a-z]+")).filter { it.isNotBlank() }.toSet()
        return when {
            "cr" in tokens || "c" in tokens || "credit" in tokens || "deposit" in tokens || "inflow" in tokens || "in" in tokens || "income" in tokens -> TxType.INCOME
            "dr" in tokens || "d" in tokens || "debit" in tokens || "withdrawal" in tokens || "outflow" in tokens || "out" in tokens || "expense" in tokens -> TxType.EXPENSE
            parsedMoney.explicitDirection == "CREDIT" -> TxType.INCOME
            parsedMoney.explicitDirection == "DEBIT" -> TxType.EXPENSE
            parsedMoney.signedMinor < 0L -> TxType.EXPENSE
            rawAmt.trim().startsWith("+") -> TxType.INCOME
            fileUsesSignedNegatives && parsedMoney.signedMinor > 0L -> TxType.INCOME
            parsedMoney.signedMinor > 0L && explicitTypeCell.isBlank() -> {
                val lowerDesc = rawDesc.lowercase(Locale.US)
                if (listOf("salary", "payroll", "refund", "cashback", "deposit", "received from", "credit ", "cr ", "payout", "upwork", "fiverr").any { lowerDesc.contains(it) }) {
                    TxType.INCOME
                } else {
                    TxType.EXPENSE
                }
            }
            else -> TxType.EXPENSE
        }
    }

    private fun detectDelimiter(text: String): Char {
        val sampleLines = text.lines().filter { it.isNotBlank() }.take(35)
        val candidates = listOf(',', ';', '\t', '|')
        var bestDelim = ','
        var bestScore = -1
        for (d in candidates) {
            val counts = sampleLines.map { countUnquotedOccurrences(it, d) }.filter { it > 0 }
            if (counts.isEmpty()) continue
            val modeCount = counts.groupingBy { it }.eachCount().maxByOrNull { it.value }
            val freq = modeCount?.value ?: 0
            val cols = modeCount?.key ?: 0
            // Prefer delimiters that appear consistently with >= 2 separators per row
            val score = freq * 10 + cols.coerceAtMost(12)
            if (score > bestScore && cols >= 2) {
                bestScore = score
                bestDelim = d
            }
        }
        return bestDelim
    }

    private fun countUnquotedOccurrences(line: String, delim: Char): Int {
        var inQuotes = false
        var count = 0
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                !inQuotes && ch == delim -> count++
            }
        }
        return count
    }

    private fun normalizeHeaderCell(cell: String): String {
        return cell.lowercase(Locale.US)
            .replace(Regex("\\([^)]*\\)"), " ") // strip "(PKR)", "(INR)", "(USD)"
            .replace(Regex("[^a-z0-9/&.\\s-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun headerTokens(norm: String): Set<String> =
        norm.split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }.toSet()

    private fun isBalanceColumn(norm: String): Boolean =
        balanceHeaderKeywords.any { norm == it || norm.contains(it) }

    private fun isDateHeader(norm: String): Boolean {
        if (norm.isBlank()) return false
        if (norm in dateHeaderExact) return true
        val t = headerTokens(norm)
        return "date" in t || "datetime" in t || "timestamp" in t || "dated" in t
    }

    private fun isDescHeader(norm: String): Boolean {
        if (norm.isBlank() || isBalanceColumn(norm) || isDateHeader(norm)) return false
        if (norm in descHeaderExact) return true
        val t = headerTokens(norm)
        return listOf("description", "narration", "particulars", "particular", "details", "memo", "remarks", "merchant", "payee", "beneficiary", "counterparty", "narrative").any { it in t }
    }

    private fun isDebitHeader(norm: String): Boolean {
        if (norm.isBlank() || isBalanceColumn(norm) || isDescHeader(norm)) return false
        if (norm in debitHeaderExact) return true
        val t = headerTokens(norm)
        if ("credit" in t || "cr" in t) return false // avoid "debit/credit" type column
        return listOf("debit", "debits", "withdrawal", "withdrawals", "withdraw", "outflow", "dr", "spent", "debited").any { it in t } ||
            norm.contains("money out") || norm.contains("paid out")
    }

    private fun isCreditHeader(norm: String): Boolean {
        if (norm.isBlank() || isBalanceColumn(norm) || isDescHeader(norm)) return false
        if (norm in creditHeaderExact) return true
        val t = headerTokens(norm)
        if ("debit" in t || "dr" in t) return false // avoid "debit/credit" type column
        return listOf("credit", "credits", "deposit", "deposits", "inflow", "cr", "credited").any { it in t } ||
            norm.contains("money in") || norm.contains("paid in")
    }

    private fun isAmountHeader(norm: String): Boolean {
        if (norm.isBlank() || isBalanceColumn(norm) || isDateHeader(norm) || isDescHeader(norm) || isDebitHeader(norm) || isCreditHeader(norm)) return false
        if (norm in amountHeaderExact) return true
        val t = headerTokens(norm)
        return ("amount" in t || "amt" in t || "betrag" in t || "montant" in t || "importe" in t) && "balance" !in t
    }

    private fun isTypeHeader(norm: String): Boolean {
        if (norm.isBlank()) return false
        if (norm in typeHeaderExact) return true
        val t = headerTokens(norm)
        return ("type" in t && "account" !in t) ||
            ("dr" in t && "cr" in t) ||
            ("debit" in t && "credit" in t) ||
            "direction" in t
    }

    private fun isStatusHeader(norm: String): Boolean = norm in statusHeaderExact

    private fun isLikelyHeaderCell(cell: String): Boolean {
        val norm = normalizeHeaderCell(cell)
        return norm in dateHeaderExact || norm == "date" || norm == "transaction date"
    }

    private fun locateHeaderAndColumns(rows: List<List<String>>): ColumnMap? {
        val scanLimit = rows.size.coerceAtMost(40)
        var bestMap: ColumnMap? = null
        var bestScore = 0

        for (r in 0 until scanLimit) {
            val row = rows[r]
            if (row.size < 2) continue
            val norms = row.map { normalizeHeaderCell(it) }

            val dateIdx = norms.indexOfFirst { isDateHeader(it) }
            val debitIdx = norms.indexOfFirst { isDebitHeader(it) }
            val creditIdx = norms.indexOfFirst { isCreditHeader(it) }
            val amountIdx = norms.indexOfFirst { isAmountHeader(it) }
            val typeIdx = norms.indexOfFirst { isTypeHeader(it) }
            val statusIdx = norms.indexOfFirst { isStatusHeader(it) }

            val descIndices = norms.indices.filter { i ->
                i != dateIdx && i != debitIdx && i != creditIdx && i != amountIdx && i != typeIdx && i != statusIdx &&
                    isDescHeader(norms[i])
            }

            val hasMoneyCol = debitIdx >= 0 || creditIdx >= 0 || amountIdx >= 0
            if (!hasMoneyCol) continue

            var score = 0
            if (dateIdx >= 0) score += 4
            if (descIndices.isNotEmpty()) score += 4
            if (debitIdx >= 0 && creditIdx >= 0) score += 6
            else if (debitIdx >= 0 || creditIdx >= 0) score += 4
            if (amountIdx >= 0) score += 4
            if (typeIdx >= 0) score += 2
            // Bonus if row directly below looks like real data (has numeric money value)
            val nextRow = rows.getOrNull(r + 1)
            if (nextRow != null && nextRow.any { abs(parseSmartMoney(it).signedMinor) > 0L }) {
                score += 2
            }

            if (score > bestScore && score >= 6) {
                bestScore = score
                bestMap = ColumnMap(
                    headerRowIndex = r,
                    dateIdx = dateIdx.coerceAtLeast(0),
                    descIndices = descIndices,
                    debitIdx = debitIdx,
                    creditIdx = creditIdx,
                    amountIdx = amountIdx,
                    typeIdx = typeIdx,
                    statusIdx = statusIdx
                )
            }
        }
        return bestMap
    }

    /**
     * Headerless CSV fallback: profiles columns across rows to find date, narration, amount/debit/credit, and DR/CR columns.
     */
    private fun inferHeaderlessColumns(rows: List<List<String>>): ColumnMap? {
        val sample = rows.take(40).filter { it.size >= 3 }
        if (sample.size < 2) return null
        val maxCols = sample.maxOf { it.size }

        var dateIdx = -1
        var bestDateHits = 0
        var typeIdx = -1
        val moneyCols = mutableListOf<Pair<Int, Int>>()
        var descIdx = -1
        var bestDescScore = 0.0

        for (c in 0 until maxCols) {
            val vals = sample.mapNotNull { it.getOrNull(c)?.takeIf { s -> s.isNotBlank() } }
            if (vals.isEmpty()) continue

            val dateHits = vals.count { looksLikeDate(it) }
            if (dateHits > bestDateHits && dateHits >= (vals.size * 0.5).toInt().coerceAtLeast(1)) {
                bestDateHits = dateHits
                dateIdx = c
                continue
            }

            val typeHits = vals.count {
                val l = it.lowercase(Locale.US).trim()
                l in setOf("dr", "cr", "debit", "credit", "d", "c", "in", "out")
            }
            if (typeIdx < 0 && typeHits >= (vals.size * 0.5).toInt().coerceAtLeast(2)) {
                typeIdx = c
                continue
            }

            val moneyHits = vals.count { isPureMoneyString(it) }
            if (moneyHits >= (vals.size * 0.4).toInt().coerceAtLeast(1)) {
                moneyCols.add(c to moneyHits)
                continue
            }

            val avgLen = vals.map { it.length }.average()
            val alphaRatio = vals.count { s -> s.any { it.isLetter() } }.toDouble() / vals.size
            val descScore = avgLen * alphaRatio
            if (descScore > bestDescScore && alphaRatio > 0.5) {
                bestDescScore = descScore
                descIdx = c
            }
        }

        if (moneyCols.isEmpty()) return null
        // If 3+ money columns (Debit, Credit, Balance), assume first two are Debit/Credit and last is Balance
        return when {
            moneyCols.size >= 3 -> ColumnMap(
                headerRowIndex = -1,
                dateIdx = dateIdx.coerceAtLeast(0),
                descIndices = if (descIdx >= 0) listOf(descIdx) else emptyList(),
                debitIdx = moneyCols[0].first,
                creditIdx = moneyCols[1].first,
                amountIdx = -1,
                typeIdx = typeIdx,
                statusIdx = -1
            )
            moneyCols.size == 2 -> {
                // Could be (Debit, Credit) OR (Amount, Balance). Check mutual exclusivity!
                val c0 = moneyCols[0].first
                val c1 = moneyCols[1].first
                val mutuallyExclusive = sample.count { r ->
                    val a = abs(parseSmartMoney(r.getOrNull(c0).orEmpty()).signedMinor) > 0L
                    val b = abs(parseSmartMoney(r.getOrNull(c1).orEmpty()).signedMinor) > 0L
                    a xor b
                }
                if (mutuallyExclusive >= (sample.size * 0.6).toInt()) {
                    ColumnMap(-1, dateIdx.coerceAtLeast(0), if (descIdx >= 0) listOf(descIdx) else emptyList(), c0, c1, -1, typeIdx, -1)
                } else {
                    ColumnMap(-1, dateIdx.coerceAtLeast(0), if (descIdx >= 0) listOf(descIdx) else emptyList(), -1, -1, c0, typeIdx, -1)
                }
            }
            else -> ColumnMap(
                headerRowIndex = -1,
                dateIdx = dateIdx.coerceAtLeast(0),
                descIndices = if (descIdx >= 0) listOf(descIdx) else emptyList(),
                debitIdx = -1,
                creditIdx = -1,
                amountIdx = moneyCols[0].first,
                typeIdx = typeIdx,
                statusIdx = -1
            )
        }
    }

    private fun looksLikeDate(raw: String): Boolean {
        val s = raw.trim()
        if (s.length !in 6..32) return false
        return s.matches(Regex("""^\d{1,4}[/.\-]\d{1,2}[/.\-]\d{2,4}.*""")) ||
            s.matches(Regex("""^\d{1,2}[\s\-/][A-Za-z]{3,9}[\s\-/,]+\d{2,4}.*""")) ||
            s.matches(Regex("""^[A-Za-z]{3,9}\s+\d{1,2},?\s+\d{2,4}.*"""))
    }

    private fun isPureMoneyString(raw: String): Boolean {
        val s = raw.trim()
        if (s.isBlank() || s == "-" || s == "--" || s.equals("n/a", ignoreCase = true)) return false
        val stripped = s
            .replace(Regex("""(?i)\b(USD|EUR|GBP|INR|PKR|AED|SAR|CAD|AUD|SGD|TRY|NGN|RS\.?|DR\.?|CR\.?)\b"""), "")
            .replace(Regex("""[$€£₹¥(),\s+\-]"""), "")
        return stripped.matches(Regex("""^\d+(?:[.,]\d{1,4})?$""")) && stripped.any { it.isDigit() }
    }

    private fun inferDayFirstOrder(dataRows: List<List<String>>, dateIdx: Int): Boolean {
        var firstGt12 = 0
        var secondGt12 = 0
        for (row in dataRows.take(100)) {
            val raw = row.getOrNull(dateIdx).orEmpty().trim()
            val m = numericDateRegex.find(raw) ?: continue
            val a = m.groupValues[1].toIntOrNull() ?: continue
            val b = m.groupValues[2].toIntOrNull() ?: continue
            if (a > 12 && b <= 12) firstGt12++
            if (b > 12 && a <= 12) secondGt12++
        }
        return when {
            firstGt12 > secondGt12 -> true
            secondGt12 > firstGt12 -> false
            else -> true // Default DD/MM for global/PK/IN/UK/EU statements
        }
    }

    private fun parseSmartMoney(raw: String): ParsedMoney {
        val trimmed = raw.trim()
        if (trimmed.isBlank() || trimmed == "-" || trimmed == "--" || trimmed.equals("nil", ignoreCase = true)) {
            return ParsedMoney(0L, null)
        }

        val upper = trimmed.uppercase(Locale.US)
        val explicitDir = when {
            Regex("""(^|[^A-Z])CR\.?($|[^A-Z])""").containsMatchIn(upper) -> "CREDIT"
            Regex("""(^|[^A-Z])DR\.?($|[^A-Z])""").containsMatchIn(upper) -> "DEBIT"
            else -> null
        }

        val isParenNeg = trimmed.startsWith("(") && trimmed.endsWith(")")
        val isTrailingMinus = trimmed.endsWith("-") && !trimmed.startsWith("-")

        var numStr = trimmed
            .replace(Regex("""(?i)\b(USD|EUR|GBP|INR|PKR|AED|SAR|CAD|AUD|SGD|TRY|NGN|RS\.?|DR\.?|CR\.?)\b"""), "")
            .replace(Regex("""[$€£₹¥()\s]"""), "")
            .trimEnd('-')

        val isLeadingMinus = numStr.startsWith("-")
        numStr = numStr.removePrefix("-").removePrefix("+")

        // Keep only digits, dots, commas
        numStr = numStr.replace(Regex("""[^0-9.,]"""), "")
        if (numStr.isBlank()) return ParsedMoney(0L, explicitDir)

        val normalizedNumber = normalizeDecimalSeparators(numStr)
        val magMinor = MoneyMath.parseMajorToMinor(normalizedNumber, allowZero = true) ?: return ParsedMoney(0L, explicitDir)
        val negative = isParenNeg || isLeadingMinus || isTrailingMinus
        return ParsedMoney(if (negative) -magMinor else magMinor, explicitDir)
    }

    /**
     * Handles US/UK/PK/IN ("1,25,000.50", "1,234.56") AND European ("1.234,56", "45,90").
     */
    private fun normalizeDecimalSeparators(s: String): String {
        val lastDot = s.lastIndexOf('.')
        val lastComma = s.lastIndexOf(',')
        return when {
            lastDot >= 0 && lastComma >= 0 -> {
                if (lastComma > lastDot) {
                    // European: 1.234,56 -> 1234.56
                    s.replace(".", "").replace(",", ".")
                } else {
                    // Standard/Indian: 1,25,000.50 -> 125000.50
                    s.replace(",", "")
                }
            }
            lastComma >= 0 -> {
                val afterComma = s.length - lastComma - 1
                // Single comma with 1-2 digits after it (e.g. "45,90") is European decimal; 3 digits is thousands
                if (s.count { it == ',' } == 1 && afterComma in 1..2) {
                    s.replace(",", ".")
                } else {
                    s.replace(",", "")
                }
            }
            else -> s
        }
    }

    private data class ParsedDate(val millis: Long, val fallbackUsed: Boolean)

    private fun parseDateResult(raw: String, preferDayFirst: Boolean): ParsedDate {
        val clean = raw.trim()
            .replace(Regex("""(\d+)(st|nd|rd|th)\b""", RegexOption.IGNORE_CASE), "$1")
            .replace("T", " ")
            .replace("Z", "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (clean.isBlank()) return ParsedDate(System.currentTimeMillis(), fallbackUsed = true)

        // Excel serial date (e.g. 45678)
        clean.toDoubleOrNull()?.let { serial ->
            if (serial in 35000.0..60000.0) {
                val cal = Calendar.getInstance().apply {
                    set(1899, Calendar.DECEMBER, 30, 12, 0, 0)
                    add(Calendar.DAY_OF_YEAR, serial.toInt())
                }
                return ParsedDate(cal.timeInMillis, fallbackUsed = false)
            }
        }

        val patterns = buildList {
            add("yyyy-MM-dd HH:mm:ss")
            add("yyyy-MM-dd HH:mm")
            add("yyyy-MM-dd")
            add("yyyy/MM/dd HH:mm:ss")
            add("yyyy/MM/dd")
            add("dd-MMM-yyyy HH:mm:ss")
            add("dd-MMM-yyyy")
            add("dd-MMM-yy")
            add("dd MMM yyyy HH:mm:ss")
            add("dd MMM yyyy HH:mm")
            add("dd MMM yyyy")
            add("dd MMM yy")
            add("dd/MMM/yyyy")
            add("dd/MMM/yy")
            add("MMM dd, yyyy")
            add("MMM dd yyyy")
            add("MMMM dd, yyyy")
            add("dd MMMM yyyy")
            if (preferDayFirst) {
                add("dd/MM/yyyy HH:mm:ss")
                add("dd/MM/yyyy HH:mm")
                add("dd/MM/yyyy hh:mm a")
                add("dd/MM/yyyy")
                add("dd-MM-yyyy HH:mm:ss")
                add("dd-MM-yyyy HH:mm")
                add("dd-MM-yyyy")
                add("dd.MM.yyyy HH:mm")
                add("dd.MM.yyyy")
                add("dd/MM/yy")
                add("dd-MM-yy")
                add("MM/dd/yyyy")
                add("MM-dd-yyyy")
                add("MM/dd/yy")
            } else {
                add("MM/dd/yyyy HH:mm:ss")
                add("MM/dd/yyyy HH:mm")
                add("MM/dd/yyyy hh:mm a")
                add("MM/dd/yyyy")
                add("MM-dd-yyyy")
                add("MM/dd/yy")
                add("dd/MM/yyyy")
                add("dd-MM-yyyy")
                add("dd.MM.yyyy")
                add("dd/MM/yy")
            }
        }

        for (pat in patterns) {
            val fmt = SimpleDateFormat(pat, Locale.US).apply { isLenient = false }
            val parsed = runCatching { fmt.parse(clean)?.time }.getOrNull()
            if (parsed != null) return ParsedDate(parsed, fallbackUsed = false)
        }
        // Strict date-only pass stripping trailing time if present (still non-lenient so Feb 31 is rejected)
        val dateOnly = clean.substringBefore(" ")
        for (pat in listOf("yyyy-MM-dd", if (preferDayFirst) "dd/MM/yyyy" else "MM/dd/yyyy", "dd-MM-yyyy", "dd-MMM-yyyy", "dd/MM/yy")) {
            val fmt = SimpleDateFormat(pat, Locale.US).apply { isLenient = false }
            val parsed = runCatching { fmt.parse(dateOnly)?.time }.getOrNull()
            if (parsed != null) return ParsedDate(parsed, fallbackUsed = false)
        }
        return ParsedDate(System.currentTimeMillis(), fallbackUsed = true)
    }

    /**
     * Zero-bloat PDF bank statement extractor:
     * 1) Pure-Kotlin PDF stream inflater extracts embedded text directly.
     * 2) Renders up to 4 pages with Android's built-in PdfRenderer as compact JPEG bitmaps
     *    for multimodal AI fallback on scanned PDFs.
     */
    suspend fun extractPdfUri(context: Context, uri: Uri): Result<PdfExtractionResult> =
        extractPdfUriWithOutcome(context, uri, password = null).mapCatching { outcome ->
            when (outcome) {
                is PdfExtractOutcome.Success -> outcome.result
                is PdfExtractOutcome.NeedsPassword ->
                    error("${outcome.fileName} is password-protected.")
            }
        }

    suspend fun extractPdfUriWithOutcome(
        context: Context,
        uri: Uri,
        password: String? = null
    ): Result<PdfExtractOutcome> =
        withContext(Dispatchers.IO) {
            runCatching {
                val fileName = queryDisplayName(context, uri) ?: "statement.pdf"
                val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("Unable to open $fileName.")
                val rawLatin = String(rawBytes, Charsets.ISO_8859_1)
                val looksEncrypted = rawLatin.contains("/Encrypt")

                val extractedText = if (looksEncrypted) "" else extractTextFromPdfBytes(rawBytes)
                val heuristicRows = if (looksEncrypted) emptyList() else parseStatementLinesFromText(extractedText)

                val pageImages = mutableListOf<ByteArray>()
                if (looksEncrypted || heuristicRows.isEmpty() || extractedText.length < 80) {
                    val renderOutcome = renderPdfPages(context, uri, password)
                    when (renderOutcome) {
                        is PdfRenderResult.Pages -> pageImages.addAll(renderOutcome.jpegs)
                        is PdfRenderResult.PasswordRequired -> {
                            return@runCatching PdfExtractOutcome.NeedsPassword(
                                fileName = fileName,
                                wrongPassword = !password.isNullOrEmpty(),
                                apiSupported = Build.VERSION.SDK_INT >= 35
                            )
                        }
                    }
                }

                PdfExtractOutcome.Success(
                    PdfExtractionResult(
                        fileName = fileName,
                        extractedText = extractedText,
                        renderedPageJpegs = pageImages,
                        heuristicRows = heuristicRows
                    )
                )
            }
        }

    private sealed interface PdfRenderResult {
        data class Pages(val jpegs: List<ByteArray>) : PdfRenderResult
        data object PasswordRequired : PdfRenderResult
    }

    private fun renderPdfPages(context: Context, uri: Uri, password: String?): PdfRenderResult {
        val pageImages = mutableListOf<ByteArray>()
        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val renderer = if (Build.VERSION.SDK_INT >= 35 && !password.isNullOrEmpty()) {
                    val params = LoadParams.Builder().setPassword(password).build()
                    PdfRenderer(pfd, params)
                } else {
                    PdfRenderer(pfd)
                }
                renderer.use { r ->
                    val maxPages = r.pageCount.coerceAtMost(4)
                    for (i in 0 until maxPages) {
                        r.openPage(i).use { page ->
                            val targetW = 1024
                            val scale = targetW.toFloat() / page.width.coerceAtLeast(1)
                            val targetH = (page.height * scale).toInt().coerceIn(300, 1800)
                            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                            val canvas = Canvas(bmp)
                            canvas.drawColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val out = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, 78, out)
                            bmp.recycle()
                            pageImages.add(out.toByteArray())
                        }
                    }
                }
            }
        } catch (_: SecurityException) {
            return PdfRenderResult.PasswordRequired
        }
        return PdfRenderResult.Pages(pageImages)
    }

    fun parseStatementLinesFromText(text: String): List<StagedTransaction> {
        if (text.isBlank()) return emptyList()
        val lineRegex = Regex(
            """(\d{4}[-/]\d{2}[-/]\d{2}|\d{1,2}[-/.]\d{1,2}[-/.]\d{2,4}|\d{1,2}[\s\-][A-Za-z]{3}[\s\-]\d{2,4})\s+(.{3,90}?)\s+([+-]?(?:\$|€|£|₹|Rs\.?\s?|PKR\s?|INR\s?)?[0-9]{1,3}(?:,[0-9]{2,3})*\.[0-9]{2}|[+-]?[0-9]+\.[0-9]{2})(?:\s+(CR|DR|Credit|Debit))?""",
            RegexOption.IGNORE_CASE
        )
        val result = mutableListOf<StagedTransaction>()
        text.lines().forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (skipSummaryRowRegex.containsMatchIn(trimmed)) return@forEachIndexed
            val m = lineRegex.find(trimmed) ?: return@forEachIndexed
            val dateStr = m.groupValues[1]
            val desc = m.groupValues[2].trim()
            val amtStr = m.groupValues[3]
            val flag = m.groupValues[4].lowercase(Locale.US)
            val parsed = parseSmartMoney(amtStr)
            val magMinor = abs(parsed.signedMinor)
            if (!MoneyMath.isValidTxAmountMinor(magMinor)) return@forEachIndexed
            val rawDir = when {
                flag.contains("cr") -> TxType.INCOME
                flag.contains("dr") -> TxType.EXPENSE
                parsed.signedMinor > 0L && amtStr.trim().startsWith("+") -> TxType.INCOME
                else -> if (desc.contains("salary", ignoreCase = true) || desc.contains("deposit", ignoreCase = true) || desc.contains("credit", ignoreCase = true)) TxType.INCOME else TxType.EXPENSE
            }
            val cleanMerchant = cleanMerchantLabel(desc)
            val decision = BankAlertParser.classifyIntelligently(cleanMerchant, desc, rawDir)
            val parsedDate = parseDateResult(dateStr, preferDayFirst = true)
            val cryptic = parsedDate.fallbackUsed || decision.needsReview || decision.categoryId == "other" || isCrypticDescription(desc)
            result.add(
                StagedTransaction(
                    tempId = "pdf_${idx}_${System.nanoTime()}",
                    timestampMillis = parsedDate.millis,
                    amountMinor = magMinor,
                    type = decision.type,
                    merchant = cleanMerchant,
                    rawDescription = desc,
                    patternKey = LedgerRepository.normalizePattern(desc).ifBlank { cleanMerchant.lowercase(Locale.US) },
                    categoryId = decision.categoryId,
                    source = TxSource.PDF,
                    confidence = if (cryptic) minOf(decision.confidence, 0.45f) else decision.confidence,
                    needsClarification = cryptic
                )
            )
        }
        return result
    }

    private fun extractTextFromPdfBytes(bytes: ByteArray): String {
        val rawLatin = String(bytes, Charsets.ISO_8859_1)
        val out = StringBuilder()
        var cursor = 0
        while (cursor < bytes.size) {
            val streamIdx = rawLatin.indexOf("stream", cursor)
            if (streamIdx < 0) break
            var dataStart = streamIdx + 6
            if (dataStart < bytes.size && bytes[dataStart] == '\r'.code.toByte()) dataStart++
            if (dataStart < bytes.size && bytes[dataStart] == '\n'.code.toByte()) dataStart++
            val endIdx = rawLatin.indexOf("endstream", dataStart)
            if (endIdx < 0) break
            val streamBytes = bytes.copyOfRange(dataStart, endIdx)
            val decoded = tryInflate(streamBytes) ?: streamBytes
            val chunkText = extractPdfTextOperators(String(decoded, Charsets.ISO_8859_1))
            if (chunkText.isNotBlank()) {
                out.appendLine(chunkText)
            }
            cursor = endIdx + 9
        }
        return out.toString().trim()
    }

    private fun tryInflate(data: ByteArray): ByteArray? {
        return runCatching {
            val inflater = Inflater()
            inflater.setInput(data)
            val baos = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    baos.write(buf, 0, count)
                }
            }
            inflater.end()
            baos.toByteArray().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun extractPdfTextOperators(stream: String): String {
        val sb = StringBuilder()
        val parenRegex = Regex("""\(([^()\\]*(?:\\.[^()\\]*)*)\)""")
        val lines = stream.split(Regex("\\b(?:TD|Td|T\\*|ET)\\b"))
        for (segment in lines) {
            if (!segment.contains("Tj") && !segment.contains("TJ")) continue
            val matches = parenRegex.findAll(segment).map { unescapePdfLiteral(it.groupValues[1]) }.joinToString("")
            val clean = matches.replace(Regex("[^\\x20-\\x7E]"), " ").replace(Regex("\\s+"), " ").trim()
            if (clean.isNotBlank()) sb.appendLine(clean)
        }
        return sb.toString()
    }

    private fun unescapePdfLiteral(s: String): String =
        s.replace("\\(", "(").replace("\\)", ")").replace("\\\\", "\\").replace("\\n", " ")

    private fun parseDelimitedRows(input: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val currentField = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < input.length) {
            val c = input[i]
            when {
                inQuotes -> {
                    if (c == '"') {
                        if (i + 1 < input.length && input[i + 1] == '"') {
                            currentField.append('"')
                            i++
                        } else {
                            inQuotes = false
                        }
                    } else {
                        currentField.append(c)
                    }
                }
                c == '"' -> inQuotes = true
                c == delimiter -> {
                    currentRow.add(currentField.toString())
                    currentField.clear()
                }
                c == '\n' || c == '\r' -> {
                    if (c == '\r' && i + 1 < input.length && input[i + 1] == '\n') i++
                    currentRow.add(currentField.toString())
                    currentField.clear()
                    rows.add(currentRow.toList())
                    currentRow.clear()
                }
                else -> currentField.append(c)
            }
            i++
        }
        if (currentField.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(currentField.toString())
            rows.add(currentRow.toList())
        }
        return rows
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun cleanMerchantLabel(raw: String): String {
        return raw.replace(Regex("\\b(POS|PURCHASE|DEBIT|CREDIT|CARD\\s*\\*?\\d{4}|TXN|TRX|REF\\s*#?\\w+|TID\\s*#?\\w+)\\b", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '-', '*', '/', ':')
            .take(44)
            .ifBlank { raw.take(36) }
    }

    private fun isCrypticDescription(raw: String): Boolean {
        val digitCount = raw.count { it.isDigit() }
        val lower = raw.lowercase(Locale.US)
        return digitCount >= 6 ||
            lower.contains("upi/") ||
            lower.contains("ibft") ||
            lower.contains("raast") ||
            lower.contains("ach ") ||
            lower.contains("sq *") ||
            lower.contains("paypal *") ||
            lower.contains("pos ") ||
            raw.length < 4
    }
}
