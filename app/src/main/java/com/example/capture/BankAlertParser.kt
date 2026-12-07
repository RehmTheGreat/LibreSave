package com.example.capture

import com.example.data.model.TxType
import java.util.Locale
import kotlin.math.roundToLong

data class ParsedBankAlert(
    val amountMinor: Long,
    val type: String,
    val merchant: String,
    val suggestedCategoryId: String,
    val confidence: Float
)

object BankAlertParser {

    private val otpOrSpamRegex = Regex(
        "\\b(otp|one[- ]time|verification code|verify your|2fa|passcode|login code|promo|discount code|win up to|offer expires)\\b",
        RegexOption.IGNORE_CASE
    )

    private val debitKeywords = listOf(
        "debited", "spent", "paid", "charged", "purchase", "withdrawn", "withdrawal",
        "sent to", "transferred to", "payment of", "deducted", "used for", "pos ",
        "upi/", "card ending", "txn of", "transaction of", "billed", "autopay"
    )

    private val creditKeywords = listOf(
        "credited", "received", "deposited", "refund", "cashback", "salary",
        "reversed", "payout", "incoming transfer", "money added", "transferred from"
    )

    // Matches currency symbol/code followed by amount OR amount followed by currency code
    private val amountRegexList = listOf(
        Regex("""(?:USD|EUR|GBP|INR|PKR|AED|CAD|AUD|SGD|RS\.?|INR\.?|PKR\.?|\$|€|£|₹)\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)""", RegexOption.IGNORE_CASE),
        Regex("""([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)\s*(?:USD|EUR|GBP|INR|PKR|AED|CAD|AUD|RS\.?)""", RegexOption.IGNORE_CASE)
    )

    private val merchantPatterns = listOf(
        Regex("""\b(?:at|to|towards|merchant|from|via)\s+([A-Za-z0-9&'*.\/\- ]{2,42}?)(?:\s+(?:on|using|via|with|for|ref|avl|bal|card|a\/c|acct)\b|[.,;|\n]|$)""", RegexOption.IGNORE_CASE),
        Regex("""UPI\/[0-9]+\/([A-Za-z0-9._\- ]{2,36})""", RegexOption.IGNORE_CASE),
        Regex("""POS\s+([A-Za-z0-9&'*. \-]{2,36})""", RegexOption.IGNORE_CASE)
    )

    fun parse(title: String, body: String, origin: String = ""): ParsedBankAlert? {
        val combined = "$title $body".trim()
        if (combined.length < 10) return null
        if (otpOrSpamRegex.containsMatchIn(combined) && !combined.contains("debited", ignoreCase = true) && !combined.contains("spent", ignoreCase = true)) {
            return null
        }

        val lower = combined.lowercase(Locale.US)
        val hasCredit = creditKeywords.any { lower.contains(it) }
        val hasDebit = debitKeywords.any { lower.contains(it) }
        if (!hasCredit && !hasDebit) return null

        val amountDouble = extractAmount(combined) ?: return null
        if (amountDouble <= 0.0 || amountDouble > 100_000_000.0) return null

        val type = when {
            hasCredit && !hasDebit -> TxType.INCOME
            hasDebit && !hasCredit -> TxType.EXPENSE
            // When both appear (e.g. "card debited, merchant credited"), prefer debit if debit appears earlier
            else -> {
                val firstDebit = debitKeywords.mapNotNull { k -> lower.indexOf(k).takeIf { it >= 0 } }.minOrNull() ?: Int.MAX_VALUE
                val firstCredit = creditKeywords.mapNotNull { k -> lower.indexOf(k).takeIf { it >= 0 } }.minOrNull() ?: Int.MAX_VALUE
                if (firstCredit < firstDebit) TxType.INCOME else TxType.EXPENSE
            }
        }

        val merchant = extractMerchant(title, body, origin)
        val category = inferHeuristicCategory(merchant, combined, type)
        val confidence = if (merchant != "Bank Alert" && category != "other") 0.88f else 0.58f

        return ParsedBankAlert(
            amountMinor = (amountDouble * 100.0).roundToLong(),
            type = type,
            merchant = merchant,
            suggestedCategoryId = category,
            confidence = confidence
        )
    }

    private fun extractAmount(text: String): Double? {
        for (regex in amountRegexList) {
            val match = regex.find(text)
            if (match != null) {
                val numeric = match.groupValues[1].replace(",", "")
                val parsed = numeric.toDoubleOrNull()
                if (parsed != null && parsed > 0.0) return parsed
            }
        }
        return null
    }

    private fun extractMerchant(title: String, body: String, origin: String): String {
        for (pattern in merchantPatterns) {
            val match = pattern.find(body) ?: pattern.find(title)
            if (match != null) {
                val candidate = match.groupValues[1]
                    .replace(Regex("\\s+"), " ")
                    .trim(' ', '.', '-', '*', ':', '/')
                if (candidate.length >= 2 && !candidate.all { it.isDigit() }) {
                    return candidate.take(40)
                }
            }
        }
        val cleanTitle = title.trim()
        if (cleanTitle.length in 3..36 && !cleanTitle.contains("alert", ignoreCase = true) && !cleanTitle.contains("transaction", ignoreCase = true)) {
            return cleanTitle
        }
        val cleanOrigin = origin.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        return if (cleanOrigin.isNotBlank()) "$cleanOrigin Alert" else "Bank Alert"
    }

    fun inferHeuristicCategory(merchant: String, fullText: String, type: String): String {
        val text = "$merchant $fullText".lowercase(Locale.US)
        if (type == TxType.INCOME) {
            return when {
                listOf("salary", "payroll", "direct deposit", "employer").any { text.contains(it) } -> "salary"
                listOf("refund", "reversal", "cashback", "rebate").any { text.contains(it) } -> "refund"
                else -> "freelance"
            }
        }
        return when {
            listOf("starbucks", "coffee", "cafe", "mcdonald", "burger", "pizza", "ubereats", "doordash", "grubhub", "zomato", "swiggy", "foodpanda", "restaurant", "diner", "bakery", "chipotle", "kfc").any { text.contains(it) } -> "food"
            listOf("walmart", "costco", "aldi", "trader joe", "whole foods", "kroger", "safeway", "supermarket", "grocery", "mart", "fresh", "carrefour", "lidl").any { text.contains(it) } -> "groceries"
            listOf("uber", "lyft", "careem", "indrive", "shell", "chevron", "exxon", "fuel", "petrol", "gas station", "metro", "transit", "parking", "airline", "train").any { text.contains(it) } -> "transport"
            listOf("electric", "water", "internet", "comcast", "verizon", "at&t", "t-mobile", "utility", "bill", "telecom", "fiber", "insurance").any { text.contains(it) } -> "bills"
            listOf("rent", "landlord", "mortgage", "apartment", "hoa").any { text.contains(it) } -> "housing"
            listOf("netflix", "spotify", "youtube", "icloud", "apple.com/bill", "google play", "openai", "claude", "github", "proton", "mullvad", "subscription", "prime").any { text.contains(it) } -> "subscriptions"
            listOf("amazon", "amzn", "target", "best buy", "ikea", "nike", "zara", "daraz", "aliexpress", "ebay", "etsy", "store", "shop").any { text.contains(it) } -> "shopping"
            listOf("pharmacy", "cvs", "walgreens", "clinic", "hospital", "doctor", "dental", "medical", "gym", "fitness").any { text.contains(it) } -> "health"
            listOf("cinema", "movie", "steam", "playstation", "xbox", "nintendo", "concert", "ticket", "bowling").any { text.contains(it) } -> "entertainment"
            listOf("transfer", "zelle", "venmo", "cashapp", "wise", "ibft", "raast", "upi", "ach ").any { text.contains(it) } -> "transfer"
            else -> "other"
        }
    }
}
