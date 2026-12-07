package com.example.parser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.example.capture.BankAlertParser
import com.example.data.model.TxSource
import com.example.data.model.TxType
import com.example.data.repository.LedgerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.roundToLong

data class StagedTransaction(
    val tempId: String,
    val timestampMillis: Long,
    val amountMinor: Long,
    val type: String,
    val merchant: String,
    val rawDescription: String,
    val patternKey: String,
    val categoryId: String,
    val source: String,
    val confidence: Float,
    val needsClarification: Boolean
)

data class PdfExtractionResult(
    val extractedText: String,
    val renderedPageJpegs: List<ByteArray>,
    val heuristicRows: List<StagedTransaction>
)

object StatementParser {

    private val dateFormats = listOf(
        "yyyy-MM-dd",
        "yyyy/MM/dd",
        "MM/dd/yyyy",
        "dd/MM/yyyy",
        "dd-MM-yyyy",
        "MM-dd-yyyy",
        "dd MMM yyyy",
        "MMM dd, yyyy",
        "dd-MMM-yyyy",
        "dd-MMM-yy",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd HH:mm"
    ).map { SimpleDateFormat(it, Locale.US).apply { isLenient = true } }

    suspend fun parseCsvUri(context: Context, uri: Uri): Result<List<StagedTransaction>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("Unable to read CSV file.")
                parseCsvText(text)
            }
        }

    fun parseCsvText(csvText: String): List<StagedTransaction> {
        val rows = parseCsvRows(csvText).filter { row -> row.any { it.isNotBlank() } }
        if (rows.size < 2) return emptyList()

        val header = rows.first().map { it.lowercase(Locale.US).trim() }
        val dateIdx = header.indexOfFirst { it.contains("date") || it.contains("time") }.coerceAtLeast(0)
        val descIdx = header.indexOfFirst {
            it.contains("desc") || it.contains("narr") || it.contains("merchant") ||
                it.contains("detail") || it.contains("memo") || it.contains("particular") || it.contains("payee")
        }.let { if (it >= 0) it else (1.coerceAtMost(header.lastIndex)) }

        val debitIdx = header.indexOfFirst { it.contains("debit") || it.contains("withdraw") || it.contains("outflow") || it.contains("dr") }
        val creditIdx = header.indexOfFirst { it.contains("credit") || it.contains("deposit") || it.contains("inflow") || it.contains("cr") }
        val amountIdx = header.indexOfFirst { it.contains("amount") || it.contains("value") || it.contains("sum") }
        val typeIdx = header.indexOfFirst { it == "type" || it.contains("dr/cr") || it.contains("direction") }

        val staged = mutableListOf<StagedTransaction>()
        rows.drop(1).forEachIndexed { idx, cols ->
            if (cols.size <= descIdx) return@forEachIndexed
            val rawDate = cols.getOrNull(dateIdx).orEmpty().trim()
            val rawDesc = cols.getOrNull(descIdx).orEmpty().trim()
            if (rawDesc.isBlank()) return@forEachIndexed

            var amountMinor = 0L
            var type = TxType.EXPENSE

            if (debitIdx >= 0 || creditIdx >= 0) {
                val debitVal = parseMoney(cols.getOrNull(debitIdx).orEmpty())
                val creditVal = parseMoney(cols.getOrNull(creditIdx).orEmpty())
                when {
                    debitVal > 0.0 -> {
                        amountMinor = (debitVal * 100.0).roundToLong()
                        type = TxType.EXPENSE
                    }
                    creditVal > 0.0 -> {
                        amountMinor = (creditVal * 100.0).roundToLong()
                        type = TxType.INCOME
                    }
                }
            } else if (amountIdx >= 0) {
                val rawAmt = cols.getOrNull(amountIdx).orEmpty().trim()
                val signed = parseSignedMoney(rawAmt)
                if (signed != 0.0) {
                    amountMinor = (abs(signed) * 100.0).roundToLong()
                    val explicitType = cols.getOrNull(typeIdx).orEmpty().lowercase(Locale.US)
                    type = when {
                        explicitType.contains("cr") || explicitType.contains("in") || explicitType.contains("deposit") -> TxType.INCOME
                        explicitType.contains("dr") || explicitType.contains("ex") || explicitType.contains("debit") -> TxType.EXPENSE
                        signed > 0.0 && rawAmt.startsWith("+") -> TxType.INCOME
                        signed < 0.0 -> TxType.EXPENSE
                        else -> if (rawDesc.contains("salary", ignoreCase = true) || rawDesc.contains("refund", ignoreCase = true) || rawDesc.contains("deposit", ignoreCase = true)) TxType.INCOME else TxType.EXPENSE
                    }
                }
            }

            if (amountMinor <= 0L) return@forEachIndexed
            val ts = parseDateMillis(rawDate)
            val cleanMerchant = cleanMerchantLabel(rawDesc)
            val heuristicCat = BankAlertParser.inferHeuristicCategory(cleanMerchant, rawDesc, type)
            val cryptic = heuristicCat == "other" || isCrypticDescription(rawDesc)

            staged.add(
                StagedTransaction(
                    tempId = "csv_${idx}_${System.nanoTime()}",
                    timestampMillis = ts,
                    amountMinor = amountMinor,
                    type = type,
                    merchant = cleanMerchant,
                    rawDescription = rawDesc,
                    patternKey = LedgerRepository.normalizePattern(rawDesc).ifBlank { cleanMerchant.lowercase(Locale.US) },
                    categoryId = heuristicCat,
                    source = TxSource.CSV,
                    confidence = if (cryptic) 0.35f else 0.85f,
                    needsClarification = cryptic
                )
            )
        }
        return staged
    }

    /**
     * Zero-bloat PDF bank statement extractor:
     * 1) Pure-Kotlin PDF stream inflater extracts embedded text directly (works with all LLMs).
     * 2) Renders up to 4 pages with Android's built-in PdfRenderer as compact JPEG bitmaps
     *    for multimodal AI fallback on scanned PDFs.
     */
    suspend fun extractPdfUri(context: Context, uri: Uri): Result<PdfExtractionResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("Unable to open PDF file.")
                val extractedText = extractTextFromPdfBytes(rawBytes)
                val heuristicRows = parseStatementLinesFromText(extractedText)

                val pageImages = mutableListOf<ByteArray>()
                if (heuristicRows.isEmpty() || extractedText.length < 80) {
                    context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        PdfRenderer(pfd).use { renderer ->
                            val maxPages = renderer.pageCount.coerceAtMost(4)
                            for (i in 0 until maxPages) {
                                renderer.openPage(i).use { page ->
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
                }

                PdfExtractionResult(
                    extractedText = extractedText,
                    renderedPageJpegs = pageImages,
                    heuristicRows = heuristicRows
                )
            }
        }

    fun parseStatementLinesFromText(text: String): List<StagedTransaction> {
        if (text.isBlank()) return emptyList()
        val lineRegex = Regex(
            """(\d{4}[-/]\d{2}[-/]\d{2}|\d{1,2}[-/]\d{1,2}[-/]\d{2,4}|\d{1,2}\s+[A-Za-z]{3}\s+\d{2,4})\s+(.{3,80}?)\s+([+-]?(?:\$|€|£|₹|Rs\.?\s?)?[0-9]{1,3}(?:,[0-9]{2,3})*\.[0-9]{2}|[+-]?[0-9]+\.[0-9]{2})(?:\s+(CR|DR|Credit|Debit))?""",
            RegexOption.IGNORE_CASE
        )
        val result = mutableListOf<StagedTransaction>()
        text.lines().forEachIndexed { idx, line ->
            val m = lineRegex.find(line.trim()) ?: return@forEachIndexed
            val dateStr = m.groupValues[1]
            val desc = m.groupValues[2].trim()
            val amtStr = m.groupValues[3]
            val flag = m.groupValues[4].lowercase(Locale.US)
            val signed = parseSignedMoney(amtStr)
            if (signed == 0.0) return@forEachIndexed
            val type = when {
                flag.contains("cr") -> TxType.INCOME
                flag.contains("dr") -> TxType.EXPENSE
                signed > 0.0 && amtStr.trim().startsWith("+") -> TxType.INCOME
                else -> if (desc.contains("salary", ignoreCase = true) || desc.contains("deposit", ignoreCase = true) || desc.contains("credit", ignoreCase = true)) TxType.INCOME else TxType.EXPENSE
            }
            val cleanMerchant = cleanMerchantLabel(desc)
            val heuristicCat = BankAlertParser.inferHeuristicCategory(cleanMerchant, desc, type)
            val cryptic = heuristicCat == "other" || isCrypticDescription(desc)
            result.add(
                StagedTransaction(
                    tempId = "pdf_${idx}_${System.nanoTime()}",
                    timestampMillis = parseDateMillis(dateStr),
                    amountMinor = (abs(signed) * 100.0).roundToLong(),
                    type = type,
                    merchant = cleanMerchant,
                    rawDescription = desc,
                    patternKey = LedgerRepository.normalizePattern(desc).ifBlank { cleanMerchant.lowercase(Locale.US) },
                    categoryId = heuristicCat,
                    source = TxSource.PDF,
                    confidence = if (cryptic) 0.35f else 0.80f,
                    needsClarification = cryptic
                )
            )
        }
        return result
    }

    private fun extractTextFromPdfBytes(bytes: ByteArray): String {
        val rawLatin = String(bytes, Charsets.ISO_8859_1)
        val out = StringBuilder()

        // 1. Extract literal text operators from uncompressed PDF streams & inflated FlateDecode streams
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
        // Matches (text) Tj and [(text) -20 (text2)] TJ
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

    private fun parseCsvRows(input: String): List<List<String>> {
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
                c == ',' -> {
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

    private fun parseMoney(raw: String): Double = abs(parseSignedMoney(raw))

    private fun parseSignedMoney(raw: String): Double {
        val cleaned = raw.trim()
            .replace("(", "-")
            .replace(")", "")
            .replace(Regex("[^0-9.\\-+]"), "")
        return cleaned.toDoubleOrNull() ?: 0.0
    }

    private fun parseDateMillis(raw: String): Long {
        val clean = raw.trim()
        if (clean.isBlank()) return System.currentTimeMillis()
        for (fmt in dateFormats) {
            val parsed = runCatching { fmt.parse(clean)?.time }.getOrNull()
            if (parsed != null) return parsed
        }
        return System.currentTimeMillis()
    }

    private fun cleanMerchantLabel(raw: String): String {
        return raw.replace(Regex("\\b(POS|PURCHASE|DEBIT|CREDIT|CARD\\s*\\*?\\d{4}|TXN|REF\\s*#?\\w+)\\b", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '-', '*', '/', ':')
            .take(42)
            .ifBlank { raw.take(36) }
    }

    private fun isCrypticDescription(raw: String): Boolean {
        val digitCount = raw.count { it.isDigit() }
        val lower = raw.lowercase(Locale.US)
        return digitCount >= 5 ||
            lower.contains("upi/") ||
            lower.contains("ibft") ||
            lower.contains("ach ") ||
            lower.contains("sq *") ||
            lower.contains("paypal *") ||
            lower.contains("pos ") ||
            raw.length < 4
    }
}
