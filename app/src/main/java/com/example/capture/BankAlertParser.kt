package com.example.capture

import com.example.data.model.TxType
import java.util.Locale
import kotlin.math.roundToLong

data class ParsedBankAlert(
    val amountMinor: Long,
    val type: String, // EXPENSE, INCOME, NON_EXPENSE
    val merchant: String,
    val suggestedCategoryId: String,
    val confidence: Float,
    val needsReview: Boolean = false
)

data class ClassificationDecision(
    val type: String, // EXPENSE, INCOME, NON_EXPENSE
    val categoryId: String,
    val confidence: Float,
    val needsReview: Boolean
)

object BankAlertParser {

    // Telecom carriers & marketing senders that frequently blast promo "Rs 100 cashback / 5G" SMS
    private val blockedTelecomOrPromoSenders = listOf(
        "zong", "ufone", "telenor", "warid", "ptcl", "onic", "sco", "nayatel", "stormfiber",
        "jio", "bsnl", "vi-", "vodafone", "idea", "etisalat", "ooredoo",
        "mobilink", "jazzworld", "myzong", "myufone", "mytelenor",
        "promo", "offers", "deals", "marketing", "alerts-promo"
    )

    // Verified wallet/bank origins that override generic telecom names (e.g. JazzCash != Jazz, EasyPaisa != Telenor)
    private val knownFinancialSenders = listOf(
        // Pakistani Banks & Wallets
        "meezan", "mbl", "hbl", "ubl", "mcb", "alfalah", "bafl", "allied", "abl", "faysal", "fbl",
        "askari", "akbl", "habibmetro", "hmb", "bankislami", "bipl", "soneri", "jsbank", "jsbl",
        "silkbank", "summit", "albaraka", "bop", "nbp", "scb", "stanchart", "citi", "dubaiislami",
        "sadapay", "nayapay", "jazzcash", "easypaisa", "upaisa", "zindigi", "raast", "1link",
        "paymax", "simsim", "tag", "keenu", "paypro", "konnect",
        // Indian Banks & Wallets / UPI
        "hdfc", "icici", "sbi", "axis", "kotak", "indusind", "yesbank", "idfc", "pnb", "bob",
        "canara", "unionbank", "federal", "rbl", "paytm", "phonepe", "gpay", "bhim", "cred",
        "amazonpay", "mobikwik", "freecharge", "airtelbank", "jiopay", "slice", "jupiter", "fi",
        // Global / International Banks & Wallets
        "chase", "bofa", "bankofamerica", "wellsfargo", "amex", "capitalone", "discover", "usbank",
        "barclays", "hsbc", "lloyds", "natwest", "santander", "halifax", "monzo", "starling", "revolut",
        "wise", "n26", "bunq", "ing", "deutsche", "commerzbank", "bnp", "unicredit", "bbva",
        "paypal", "venmo", "cashapp", "zelle", "applepay", "stripe", "chime", "sofi", "mercury",
        "enbd", "emiratesnbd", "adcb", "fab", "mashreq", "dib", "alrajhi", "snb", "stc pay", "stcpay",
        "commbank", "anz", "westpac", "nab", "rbc", "td", "scotiabank", "bmo", "dbs", "ocbc", "uob",
        "bank", "wallet", "card", "visa", "mastercard"
    )

    private val otpOrAuthRegex = Regex(
        """\b(otp|one[- ]?time(?:\s+pass\w*)?|verification\s+code|verify\s+your|2fa|passcode|login\s+code|security\s+code|auth\s+code|m-?pin|do\s+not\s+share\s+(?:this|your)?\s*(?:code|otp|pin))\b""",
        RegexOption.IGNORE_CASE
    )

    // Blocks telecom 5G/4G bundles, promo offers, marketing emails/SMS, loan spam, URLs
    private val promoOrTelecomRegex = Regex(
        """(\b(5g|4g|3g|lte)\b|\b\d+\s*(?:gb|mb|mins?|minutes|on-?net|off-?net)\b|dial\s*\*|\*\d{2,5}#|\b(subscribe|unsubscribe|unsub|bundle|data\s+offer|internet\s+offer|weekly\s+offer|monthly\s+offer|daily\s+offer|super\s+card|sim\s+lagao|free\s+data|free\s+mins|free\s+balance|bonus\s+balance|promo\s*code|promotion|promotional|discount\s+code|use\s+code|coupon|voucher|win\s+up\s+to|chance\s+to\s+win|lucky\s+draw|congratulations|offer\s+expires|limited\s+time|flash\s+sale|flat\s+\d+%\s*off|up\s+to\s+\d+%\s*off|get\s+up\s+to|avail\s+now|claim\s+now|click\s+here|tap\s+here|pre-?approved|instant\s+loan|apply\s+now|exclusive\s+offer|cashback\s+up\s+to|earn\s+up\s+to|refer\s*&\s*earn|recharge\s+now|validity\s+\d+\s*(?:day|hr|hour)|my\s+zong|jazz\s+world|zong\s+5g|telenor\s+app)\b|https?://|bit\.ly/|tinyurl\.com|wa\.me/)""",
        RegexOption.IGNORE_CASE
    )

    // Declined, failed, balance inquiry, or bill reminder (NOT an actual money movement)
    private val nonTransactionAlertRegex = Regex(
        """\b(declined|failed|unsuccessful|insufficient\s+(?:funds?|balance)|could\s+not\s+be\s+processed|not\s+completed|rejected|balance\s+inquiry|e-?statement\s+(?:is\s+)?ready|statement\s+generated|bill\s+(?:has\s+been\s+)?generated|due\s+date\s+is|minimum\s+payment\s+due|payment\s+reminder|upcoming\s+bill|auto-?debit\s+failed)\b""",
        RegexOption.IGNORE_CASE
    )

    // Proof that the message is an actual executed banking/wallet transaction (not a promo blast)
    private val bankTransactionEvidenceRegex = Regex(
        """(\b(a/c|acct|account|iban|card\s*(?:no|#|ending|xx|\*\*)|ending\s+(?:in\s+)?\d{3,4}|tid|trx\s*id|txn\s*id|utr|rrn|stan|ref\s*(?:no|#|:)?\s*[a-z0-9]{4,}|avl\.?\s*bal|avail\.?\s*bal|available\s+balance|current\s+balance|new\s+balance|remaining\s+balance|rem\.?\s*bal|bal\s*[:=]|ibft|raast|upi|imps|neft|rtgs|pos\s+|atm\s+|visa|mastercard|unionpay|paypak|direct\s+deposit|wire\s+transfer|debited\s+from|credited\s+to|withdrawn\s+from|paid\s+to|sent\s+to|transferred\s+(?:to|from)|received\s+from|purchase\s+of|spent\s+at|charged\s+at)\b|(?:xx|\*{2,4})\d{3,4})""",
        RegexOption.IGNORE_CASE
    )

    // Promotional phrasing right before an amount (e.g. "get Rs 100", "win Rs 100", "worth Rs 100")
    private val promoBeforeAmountRegex = Regex(
        """\b(get|win|earn|save|free|bonus|worth|up\s+to|only|just|flat|extra|starting\s+at|discount\s+of|cashback\s+of|off\s+of)\s*$""",
        RegexOption.IGNORE_CASE
    )

    private val debitKeywords = listOf(
        "debited", "spent", "paid", "charged", "purchase", "withdrawn", "withdrawal",
        "sent to", "transferred to", "payment of", "payment to", "deducted", "used for",
        "used at", "pos ", "txn of", "transaction of", "billed", "autopay", "sent ",
        "paid rs", "paid pkr", "paid inr", "paid $", "debited by", "debited with"
    )

    private val creditKeywords = listOf(
        "credited", "received from", "received rs", "received pkr", "received inr", "received $",
        "deposited", "refund", "salary", "reversed", "reversal", "payout",
        "incoming transfer", "money added", "transferred from", "credited to", "credited with",
        "credited by", "direct deposit", "cashback credited"
    )

    // Matches currency symbol/code followed by amount OR amount followed by currency code
    private val amountRegexList = listOf(
        Regex("""(?:USD|EUR|GBP|INR|PKR|AED|SAR|CAD|AUD|SGD|TRY|NGN|RS\.?|INR\.?|PKR\.?|\$|€|£|₹)\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,4})?|[0-9]+(?:\.[0-9]{1,4})?)(?![0-9])""", RegexOption.IGNORE_CASE),
        Regex("""([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,4})?|[0-9]+(?:\.[0-9]{1,4})?)(?![0-9])\s*(?:USD|EUR|GBP|INR|PKR|AED|SAR|CAD|AUD|SGD|RS\.?|RUPEES)""", RegexOption.IGNORE_CASE)
    )

    private val merchantPatterns = listOf(
        Regex("""\b(?:at|to|towards|merchant|from|payee)\s+([A-Za-z0-9&'*.\/\- ]{2,44}?)(?:\s+(?:on|using|via|with|for|ref|tid|trx|txn|utr|avl|avail|bal|card|a\/c|acct|iban|ending|has|was|is)\b|[.,;|\n]|$)""", RegexOption.IGNORE_CASE),
        Regex("""UPI\/[0-9A-Za-z]+\/([A-Za-z0-9._\- ]{2,36})""", RegexOption.IGNORE_CASE),
        Regex("""(?:IBFT|RAAST)\s+(?:to|from)?\s*([A-Za-z0-9._\- ]{2,36})(?:\s+(?:on|ref|tid|a\/c|iban|bal)\b|[.,;|\n]|$)""", RegexOption.IGNORE_CASE),
        Regex("""POS\s+(?:purchase\s+at\s+)?([A-Za-z0-9&'*. \-]{2,36})""", RegexOption.IGNORE_CASE)
    )

    fun parse(title: String, body: String, origin: String = ""): ParsedBankAlert? {
        val combined = "$title $body".trim()
        if (combined.length < 10) return null

        val lowerOrigin = "$origin $title".lowercase(Locale.US)
        val lower = combined.lowercase(Locale.US)

        val isKnownBankOrWalletSender = knownFinancialSenders.any { lowerOrigin.contains(it) }
        val isBlockedTelecomSender = !isKnownBankOrWalletSender &&
            blockedTelecomOrPromoSenders.any { blocked ->
                lowerOrigin.contains(blocked) &&
                    !(blocked == "jazz" && lowerOrigin.contains("jazzcash")) &&
                    !(blocked == "telenor" && lowerOrigin.contains("easypaisa")) &&
                    !(blocked == "ufone" && lowerOrigin.contains("upaisa"))
            }

        // 1. Block OTPs, verification codes, declined/failed/reminder alerts
        if (otpOrAuthRegex.containsMatchIn(combined)) return null
        if (nonTransactionAlertRegex.containsMatchIn(combined)) return null

        // 2. Block telecom/5G/data/promo blasts (fixes ZONG 5G +Rs 100 false positives!)
        if (isBlockedTelecomSender) return null
        val hasPromoCue = promoOrTelecomRegex.containsMatchIn(combined)
        val hasStrongDebitProof = (lower.contains("debited") || lower.contains("charged") || lower.contains("withdrawn")) &&
            bankTransactionEvidenceRegex.containsMatchIn(combined)
        if (hasPromoCue && !hasStrongDebitProof) return null

        // 3. Require genuine banking/wallet transaction proof unless sender is a verified bank/wallet
        val hasBankEvidence = isKnownBankOrWalletSender || bankTransactionEvidenceRegex.containsMatchIn(combined)
        if (!hasBankEvidence) return null

        val hasCredit = creditKeywords.any { lower.contains(it) }
        val hasDebit = debitKeywords.any { lower.contains(it) }
        if (!hasCredit && !hasDebit) return null

        // 4. Extract transaction amount (ignoring balance amounts & promotional "get Rs 100" snippets)
        val amountMinor = extractTransactionAmountMinor(combined) ?: return null
        if (!com.example.data.MoneyMath.isValidTxAmountMinor(amountMinor)) return null

        val rawDirection = when {
            hasCredit && !hasDebit -> TxType.INCOME
            hasDebit && !hasCredit -> TxType.EXPENSE
            else -> {
                val firstDebit = debitKeywords.mapNotNull { k -> lower.indexOf(k).takeIf { it >= 0 } }.minOrNull() ?: Int.MAX_VALUE
                val firstCredit = creditKeywords.mapNotNull { k -> lower.indexOf(k).takeIf { it >= 0 } }.minOrNull() ?: Int.MAX_VALUE
                if (firstCredit < firstDebit) TxType.INCOME else TxType.EXPENSE
            }
        }

        val merchant = extractMerchant(title, body, origin)
        val decision = classifyIntelligently(
            merchant = merchant,
            fullText = combined,
            rawDirection = rawDirection
        )

        return ParsedBankAlert(
            amountMinor = amountMinor,
            type = decision.type,
            merchant = merchant,
            suggestedCategoryId = decision.categoryId,
            confidence = decision.confidence,
            needsReview = decision.needsReview
        )
    }

    private fun extractTransactionAmountMinor(text: String): Long? {
        for (regex in amountRegexList) {
            val matches = regex.findAll(text).toList()
            for (match in matches) {
                val startIdx = match.range.first
                val prefix = text.substring((startIdx - 32).coerceAtLeast(0), startIdx).lowercase(Locale.US)
                // Skip available/remaining/current balance figures!
                if (prefix.contains("bal") || prefix.contains("balance") || prefix.contains("limit")) {
                    continue
                }
                // Skip promotional offers like "get Rs 100", "win Rs 100", "free Rs 100"
                if (promoBeforeAmountRegex.containsMatchIn(prefix)) {
                    continue
                }
                val numeric = match.groupValues[1].replace(",", "")
                val parsedMinor = com.example.data.MoneyMath.parseMajorToMinor(numeric, allowZero = false)
                if (parsedMinor != null) return parsedMinor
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
                    return candidate.take(42)
                }
            }
        }
        val cleanTitle = title.trim()
        if (cleanTitle.length in 3..36 &&
            !cleanTitle.contains("alert", ignoreCase = true) &&
            !cleanTitle.contains("transaction", ignoreCase = true) &&
            !cleanTitle.all { it.isDigit() || it == '+' || it == '-' }
        ) {
            return cleanTitle
        }
        val cleanOrigin = origin.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        return if (cleanOrigin.isNotBlank()) "$cleanOrigin Alert" else "Bank Alert"
    }

    /**
     * Multi-tier intelligent classifier distinguishing:
     * 1) Real Expense (with granular Pakistani, Indian, and global merchant categories)
     * 2) Real Income (Salary, Side Income, Refund/Cashback)
     * 3) Non-Expense (Self-transfer, Wallet Top-up, Credit Card Bill Payment, Savings/Investment,
     *    ATM Cash Move, Loan/Split Repayment, Person-to-Person transfer)
     */
    fun classifyIntelligently(
        merchant: String,
        fullText: String,
        rawDirection: String
    ): ClassificationDecision {
        val text = "$merchant $fullText".lowercase(Locale.US)

        // --- A. Check high-confidence NON-EXPENSE patterns first (never pollute Spending Cap!) ---

        // 1. Self-transfers & own-account moves
        if (listOf(
                "self transfer", "own account", "own a/c", "between accounts", "internal transfer",
                "my account", "transfer to self", "funds transfer self", "account transfer",
                "transfer from checking", "transfer to checking", "transfer to savings",
                "transfer from savings", "vault transfer", "pocket transfer"
            ).any { text.contains(it) }
        ) {
            return ClassificationDecision(TxType.NON_EXPENSE, "self_transfer", 0.94f, false)
        }

        // 2. Credit card bill payments / settlements (already counted when individual purchases occurred)
        if (listOf(
                "credit card payment", "credit card bill", "cc payment", "cc bill", "card bill payment",
                "card payment thank", "visa bill pay", "mastercard bill", "amex payment",
                "autopay credit card", "cred club", "cred pay", "card settlement"
            ).any { text.contains(it) }
        ) {
            return ClassificationDecision(TxType.NON_EXPENSE, "card_payment", 0.93f, false)
        }

        // 3. Savings, mutual funds, investments, brokerage, crypto deposits
        if (listOf(
                "mutual fund", "al meezan", "meezan investments", "nit fund", "hbl asset", "ubl fund",
                "psx", "cdc ", "nccpl", "sarwa", "vanguard", "fidelity", "charles schwab", "robinhood",
                "interactive brokers", "ibkr", "zerodha", "groww", "upstox", "kuvera", "coin by zerodha",
                "sip ", "systematic investment", "fixed deposit", "term deposit", "savings pot",
                "national savings", "behbood", "binance", "coinbase", "kraken", "okx", "bybit",
                "investment", "brokerage", "treasury", "committee"
            ).any { text.contains(it) }
        ) {
            return ClassificationDecision(TxType.NON_EXPENSE, "savings_invest", 0.90f, false)
        }

        // 4. ATM Cash Withdrawals (moving digital money -> physical cash wallet)
        if (listOf(
                "atm withdrawal", "atm cash", "cash withdrawal", "cash withdrawn", "atm wdl",
                "atm debit", "atm/cash", "1link atm", "cash dispense"
            ).any { text.contains(it) }
        ) {
            return ClassificationDecision(TxType.NON_EXPENSE, "atm_cash", 0.90f, false)
        }

        // 5. Wallet Top-Ups (Bank -> SadaPay / NayaPay / JazzCash / EasyPaisa / Revolut / Wise / Paytm)
        val hasWalletTopupPhrase = listOf(
            "wallet top", "top-up", "top up", "topup", "load money", "money added to wallet",
            "add money", "wallet load", "apple cash", "revolut top"
        ).any { text.contains(it) }
        val isBankToWalletTransfer = rawDirection == TxType.EXPENSE &&
            listOf("ibft", "raast", "transfer", "sent to", "fund transfer", "ft ").any { text.contains(it) } &&
            listOf("sadapay", "nayapay", "jazzcash", "easypaisa", "upaisa", "zindigi", "revolut", "wise", "paytm wallet").any { text.contains(it) }
        if (hasWalletTopupPhrase || isBankToWalletTransfer) {
            return ClassificationDecision(TxType.NON_EXPENSE, "wallet_topup", 0.88f, false)
        }

        // 6. Loan / Split Repayments & Reimbursements
        if (listOf(
                "loan repayment", "loan repay", "emi ", "splitwise", "settled up", "reimbursement",
                "reimbursed", "returning money", "paid back", "debt repay"
            ).any { text.contains(it) }
        ) {
            return ClassificationDecision(TxType.NON_EXPENSE, "loan_repayment", 0.86f, false)
        }

        // --- B. Real INCOME Classification ---
        if (rawDirection == TxType.INCOME) {
            val cat = when {
                listOf("salary", "payroll", "direct deposit", "employer", "wages", "monthly pay", "paycheck", "stipend", "bonus credit").any { text.contains(it) } -> "salary"
                listOf("refund", "reversal", "reversed", "cashback", "rebate", "chargeback", "return credit", "cancelled order").any { text.contains(it) } -> "refund"
                listOf("upwork", "fiverr", "deel", "payoneer", "wise", "remitly", "western union", "freelance", "client", "invoice", "dividend", "profit credit", "interest credit", "royalty").any { text.contains(it) } -> "freelance"
                else -> "freelance"
            }
            val confident = cat == "salary" || cat == "refund" ||
                listOf("upwork", "fiverr", "deel", "payoneer", "freelance", "dividend", "profit").any { text.contains(it) }
            return ClassificationDecision(TxType.INCOME, cat, if (confident) 0.88f else 0.65f, !confident)
        }

        // --- C. Real EXPENSE Granular Merchant Classification (PK + IN + MENA + Global) ---
        val expenseCat = matchExpenseCategory(text)
        if (expenseCat != null) {
            return ClassificationDecision(TxType.EXPENSE, expenseCat, 0.90f, false)
        }

        // --- D. Generic P2P / Bank Transfers (IBFT / Raast / UPI / Zelle / Venmo / ACH) ---
        // Route ambiguous person-to-person transfers to NON_EXPENSE (needsReview = true) so they don't
        // silently inflate spending until user clarifies via Agent or Ledger (e.g., "Ali is rent -> Housing").
        if (listOf(
                "ibft", "raast", "funds transfer", "fund transfer", "ft to", "ft/", "p2p",
                "zelle", "venmo", "cashapp", "interac", "e-transfer", "imps/", "neft/", "rtgs/",
                "upi/", "bank transfer", "wire transfer", "ach transfer", "sent to"
            ).any { text.contains(it) }
        ) {
            return ClassificationDecision(TxType.NON_EXPENSE, "transfer", 0.55f, true)
        }

        // Fallback: Expense -> Uncategorized (needsReview = true)
        return ClassificationDecision(TxType.EXPENSE, "other", 0.35f, true)
    }

    fun inferHeuristicCategory(merchant: String, fullText: String, type: String): String {
        val decision = classifyIntelligently(merchant, fullText, type)
        return decision.categoryId
    }

    private fun matchExpenseCategory(text: String): String? = when {
        // Food & Dining
        listOf(
            "starbucks", "coffee", "cafe", "gloria jeans", "second cup", "tim hortons", "coffee planet",
            "cb&tl", "costa coffee", "dunkin", "chai", "tea", "mcdonald", "burger", "pizza", "domino",
            "papa john", "kfc", "hardee", "subway", "optp", "cheezious", "howdy", "kababjees", "ranchers",
            "broadway pizza", "california pizza", "nandos", "chilli", "taco bell", "wendy", "chipotle",
            "shake shack", "five guys", "ubereats", "uber eats", "doordash", "grubhub", "deliveroo",
            "just eat", "talabat", "careem food", "zomato", "swiggy", "foodpanda", "restaurant",
            "diner", "bakery", "tehzeeb", "layers", "baskin", "ice cream", "biryani", "shawarma",
            "grill", "kitchen", "eatery", "bistro", "canteen", "dhaba", "nihari", "tikka", "karahi",
            "bbq", "roast", "pastry", "sweet", "halwa", "sweets", "panera", "chick-fil-a"
        ).any { text.contains(it) } -> "food"

        // Groceries & Supermarkets
        listOf(
            "imtiaz", "alfatah", "al-fatah", "naheed", "chase up", "chaseup", "carrefour", "metro cash",
            "hyperstar", "pandamart", "krave mart", "kravemart", "bazaar", "jalal sons", "csd", "esajee",
            "rainbow cash", "bin hashim", "springs store", "save mart", "savemart", "utility store",
            "dmart", "d-mart", "blinkit", "zepto", "instamart", "bigbasket", "reliance fresh", "spencer",
            "walmart", "costco", "aldi", "lidl", "trader joe", "whole foods", "kroger", "safeway",
            "publix", "wegmans", "target grocery", "tesco", "sainsbury", "asda", "waitrose", "morrisons",
            "lulu hyper", "spinneys", "choithrams", "supermarket", "hypermarket", "grocery", "groceries",
            "mart ", "fresh market", "dairy", "meat shop", "vegetable", "fruit"
        ).any { text.contains(it) } -> "groceries"

        // Transport, Fuel & Travel
        listOf(
            "uber", "lyft", "careem", "indrive", "in-drive", "yango", "bykea", "ola ", "rapido", "bolt",
            "grab", "didi", "taxi", "cab ", "rickshaw", "pso ", "pakistan state oil", "shell", "total parco",
            "attock", "hascol", "caltex", "byco", "chevron", "exxon", "mobil ", "bp ", "arco", "texaco",
            "hpcl", "bpcl", "indianoil", "indian oil", "enoc", "adnoc", "eppco", "fuel", "petrol",
            "diesel", "cng", "gas station", "filling station", "pump", "m-tag", "mtag", "fastag",
            "salik", "toll", "parking", "metro bus", "orange line", "subway fare", "transit", "tfl.gov",
            "transport for london", "oyster", "nol card", "airline", "pia ", "airblue", "serene", "flyjinnah", "airsial",
            "emirates", "qatar airways", "etihad", "flydubai", "indigo", "air india", "delta", "united air",
            "american air", "british airways", "lufthansa", "ryanair", "easyjet", "booking.com",
            "airbnb", "agoda", "expedia", "hotel", "daewoo", "faisal movers", "train", "irctc", "amtrak"
        ).any { text.contains(it) } -> "transport"

        // Bills, Utilities & Telecom Postpaid
        listOf(
            "k-electric", "kelectric", "k electric", "lesco", "iesco", "gepco", "mepco", "fesco",
            "pesco", "hesco", "sepco", "qesco", "wapda", "ssgc", "sngpl", "sui gas", "sui northern",
            "sui southern", "wasa", "ptcl", "nayatel", "stormfiber", "transworld", "flash fiber",
            "optix", "fiberlink", "1bill", "kuickpay", "bharat bill", "bbps", "bescom", "tata power",
            "adani elec", "msedcl", "dewa", "sewa", "fewa", "electric", "electricity", "water bill",
            "gas bill", "internet bill", "broadband", "fiber", "utility", "postpaid", "mobile bill",
            "comcast", "xfinity", "spectrum", "verizon", "at&t", "t-mobile", "vodafone bill",
            "insurance", "takaful", "efu life", "jubilee life", "state life", "fbr ", "challan", "tax "
        ).any { text.contains(it) } -> "bills"

        // Rent & Housing
        listOf(
            "rent", "landlord", "mortgage", "apartment", "flat rent", "house rent", "hostel",
            "pg rent", "society maintenance", "dha maintenance", "bahria maintenance", "hoa",
            "property tax", "real estate", "zameen", "plumber", "electrician", "home repair"
        ).any { text.contains(it) } -> "housing"

        // Subscriptions, Cloud & Digital Services
        listOf(
            "netflix", "spotify", "youtube", "yt premium", "icloud", "apple.com/bill", "apple services",
            "google play", "google one", "google storage", "openai", "chatgpt", "claude", "anthropic",
            "cursor", "github", "gitlab", "notion", "figma", "adobe", "canva", "microsoft 365",
            "office 365", "xbox game pass", "ps plus", "dropbox", "proton", "mullvad", "nordvpn",
            "surfshark", "expressvpn", "prime video", "amazon prime", "disney+", "hotstar", "hulu",
            "hbo", "max.com", "tamasha", "tapmad", "shoq", "zee5", "sonyliv", "patreon", "substack",
            "medium.com", "digitalocean", "hetzner", "cloudflare", "aws ", "amazon web services",
            "vercel", "netlify", "supabase", "namecheap", "godaddy", "domain", "subscription", "membership"
        ).any { text.contains(it) } -> "subscriptions"

        // Shopping, Retail & E-Commerce
        listOf(
            "daraz", "amazon", "amzn", "flipkart", "myntra", "ajio", "nykaa", "meesho", "noon.com",
            "shein", "temu", "aliexpress", "alibaba", "ebay", "etsy", "shopify", "priceoye", "telemart",
            "khaadi", "sapphire", "gul ahmed", "gulahmed", "junaid jamshed", "alkaram", "outfitters",
            "breakout", "limelight", "sana safinaz", "ethnc", "nishat", "bonanza", "satrangi",
            "bata", "service shoes", "ndure", "stylo", "hush puppies", "ecs ", "miniso", "decathlon",
            "ikea", "zara", "h&m", "uniqlo", "nike", "adidas", "puma", "skechers", "target",
            "best buy", "apple store", "samsung store", "mi store", "home depot", "lowe's",
            "sephora", "mall", "boutique", "garment", "clothing", "electronics", "hardware", "store", "shop"
        ).any { text.contains(it) } -> "shopping"

        // Health, Medical & Fitness
        listOf(
            "dvago", "d.watson", "dwatson", "sermaid", "clinix", "fazal din", "green valley pharm",
            "shifa", "aga khan", "akuh", "chughtai", "essa lab", "idc ", "islamabad diagnostic",
            "shaukat khanum", "marham", "oladoc", "1mg", "pharmeasy", "netmeds", "apollo", "practo",
            "medplus", "pharmacy", "chemist", "medical", "medicine", "hospital", "clinic", "lab ",
            "diagnostic", "doctor", "dental", "dentist", "optical", "optician", "cvs", "walgreens",
            "boots", "gym", "fitness", "crossfit", "pilates", "yoga", "physiotherapy", "health"
        ).any { text.contains(it) } -> "health"

        // Education & Books
        listOf(
            "university", "college", "school", "academy", "tuition", "semester fee", "coursera",
            "udemy", "edx", "udacity", "skillshare", "brilliant.org", "duolingo", "khan academy",
            "readings", "liberty books", "saeed book", "bookshop", "bookstore", "audible", "kindle",
            "ielts", "toefl", "british council", "lums", "nust", "fast ", "iba ", "giki", "comsats",
            "stationary", "stationery", "exam fee"
        ).any { text.contains(it) } -> "education"

        // Entertainment & Gaming
        listOf(
            "cinema", "cinepax", "nueplex", "universal cinema", "pvr ", "inox", "amc theatre",
            "bookmyshow", "bookme", "ticketwala", "movie", "steam", "steampowered", "epic games",
            "playstation", "xbox", "nintendo", "riot games", "valorant", "pubg", "roblox", "twitch",
            "concert", "ticketmaster", "bowling", "arcade", "amusement", "theme park", "billiard", "snooker"
        ).any { text.contains(it) } -> "entertainment"

        // Personal Care & Grooming
        listOf(
            "salon", "barber", "haircut", "tony & guy", "toni&guy", "depilex", "spa ", "massage",
            "skincare", "cosmetic", "makeup", "laundry", "dry clean", "dryclean", "grooming", "parlour"
        ).any { text.contains(it) } -> "personal_care"

        // Charity & Gifts
        listOf(
            "zakat", "sadqah", "sadaqah", "edhi", "saylani", "chhipa", "akhuwat", "alkhidmat",
            "indus hospital", "tcf ", "citizens foundation", "donation", "charity", "gofundme",
            "unicef", "red cross", "gift", "flower", "bouquet", "eidi"
        ).any { text.contains(it) } -> "charity"

        else -> null
    }
}
