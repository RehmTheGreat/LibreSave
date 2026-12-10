package com.example.data.repository

import com.example.data.model.SubscriptionCycle
import com.example.data.model.SubscriptionEntity
import com.example.data.model.SubscriptionStatus
import com.example.data.model.TransactionEntity
import com.example.data.model.TxType
import java.util.Locale
import kotlin.math.abs

data class DetectedSubscriptionCandidate(
    val patternKey: String,
    val displayName: String,
    val estimatedAmountMinor: Long,
    val billingCycle: String,
    val nextBillingMillis: Long,
    val matchCount: Int,
    val reason: String
)

/**
 * On-device heuristic detector that scans ledger expenses for known subscription merchants
 * or recurring charges with consistent amounts and intervals (~weekly or ~monthly).
 */
object SubscriptionDetector {

    private val knownSubKeywords = listOf(
        "netflix", "spotify", "youtube premium", "youtube music", "icloud", "apple one",
        "google one", "chatgpt", "openai", "claude", "anthropic", "cursor", "github",
        "amazon prime", "prime video", "disney+", "disney plus", "hbo", "max.com",
        "adobe", "microsoft 365", "xbox game pass", "playstation plus", "canva",
        "notion", "figma", "dropbox", "proton", "nordvpn", "mullvad", "surfshark",
        "audible", "kindle unlimited", "patreon", "substack", "medium", "linkedin premium",
        "gym", "fitness", "ptcl", "nayatel", "stormfiber", "starlink", "t-mobile", "verizon"
    )

    fun detectCandidates(
        transactions: List<TransactionEntity>,
        existingSubscriptions: List<SubscriptionEntity>,
        dismissedPatterns: Set<String>,
        nowMillis: Long = System.currentTimeMillis()
    ): List<DetectedSubscriptionCandidate> {
        val trackedNames = existingSubscriptions
            .filter { it.status != SubscriptionStatus.CANCELLED }
            .map { LedgerRepository.normalizePattern(it.name) }
            .toSet()

        val expenses = transactions.filter { it.type == TxType.EXPENSE && it.amountMinor > 0 }
        if (expenses.isEmpty()) return emptyList()

        val grouped = expenses.groupBy { LedgerRepository.normalizePattern(it.merchant) }
            .filterKeys { it.length >= 3 }

        val candidates = mutableListOf<DetectedSubscriptionCandidate>()

        grouped.forEach { (normKey, txs) ->
            if (normKey in dismissedPatterns) return@forEach
            if (trackedNames.any { it.contains(normKey) || normKey.contains(it) }) return@forEach

            val sorted = txs.sortedByDescending { it.timestampMillis }
            val latest = sorted.first()
            val lowerMerchant = "${latest.merchant} ${latest.rawDescription}".lowercase(Locale.US)
            val isKnownSub = knownSubKeywords.any { lowerMerchant.contains(it) }

            if (sorted.size >= 2) {
                // Check amount stability within 12% and interval consistency (overflow-safe integer math)
                val latestAmt = latest.amountMinor
                val tolerance = ((latestAmt / 100L) * 12L + ((latestAmt % 100L) * 12L) / 100L).coerceAtLeast(100L)
                val similar = sorted.filter {
                    abs(it.amountMinor - latestAmt) <= tolerance
                }
                if (similar.size >= 2) {
                    val gapsDays = similar.zipWithNext { newer, older ->
                        ((newer.timestampMillis - older.timestampMillis) / SubscriptionEntity.DAY_MS).toInt()
                    }.filter { it > 0 }

                    val avgGap = if (gapsDays.isNotEmpty()) gapsDays.average() else 0.0
                    val cycle = when {
                        avgGap in 24.0..37.0 -> SubscriptionCycle.MONTHLY
                        avgGap in 5.5..9.0 -> SubscriptionCycle.WEEKLY
                        avgGap in 82.0..98.0 -> SubscriptionCycle.QUARTERLY
                        avgGap in 350.0..380.0 -> SubscriptionCycle.YEARLY
                        else -> null
                    }
                    if (cycle != null) {
                        var nextMillis = SubscriptionEntity.addOneCycle(latest.timestampMillis, cycle)
                        var guard = 0
                        while (nextMillis <= nowMillis && guard < 24) {
                            nextMillis = SubscriptionEntity.addOneCycle(nextMillis, cycle)
                            guard++
                        }
                        candidates += DetectedSubscriptionCandidate(
                            patternKey = normKey,
                            displayName = latest.merchant,
                            estimatedAmountMinor = latestAmt,
                            billingCycle = cycle,
                            nextBillingMillis = nextMillis,
                            matchCount = similar.size,
                            reason = "${similar.size} recurring charges (~${SubscriptionCycle.label(cycle)})"
                        )
                        return@forEach
                    }
                }
            }

            // Single known subscription merchant seen within the last 45 days
            if (isKnownSub && (nowMillis - latest.timestampMillis) <= 45L * SubscriptionEntity.DAY_MS) {
                var nextMillis = SubscriptionEntity.addOneCycle(latest.timestampMillis, SubscriptionCycle.MONTHLY)
                if (nextMillis <= nowMillis) {
                    nextMillis = SubscriptionEntity.addOneCycle(nowMillis, SubscriptionCycle.MONTHLY)
                }
                candidates += DetectedSubscriptionCandidate(
                    patternKey = normKey,
                    displayName = latest.merchant,
                    estimatedAmountMinor = latest.amountMinor,
                    billingCycle = SubscriptionCycle.MONTHLY,
                    nextBillingMillis = nextMillis,
                    matchCount = sorted.size,
                    reason = "Recognized subscription merchant"
                )
            }
        }

        return candidates.sortedByDescending { it.matchCount }.take(8)
    }
}
