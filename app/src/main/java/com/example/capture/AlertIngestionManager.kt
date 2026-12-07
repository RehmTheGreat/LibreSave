package com.example.capture

import com.example.data.model.AlertStatus
import com.example.data.model.RawAlertEntity
import com.example.data.model.TxSource
import com.example.data.repository.LedgerRepository

data class AlertIngestionResult(
    val status: String,
    val transactionId: Long?,
    val summary: String
)

class AlertIngestionManager(private val repository: LedgerRepository) {

    suspend fun ingest(
        sourceType: String,
        sourceOrigin: String,
        title: String,
        body: String,
        timestampMillis: Long = System.currentTimeMillis()
    ): AlertIngestionResult {
        val parsed = BankAlertParser.parse(title = title, body = body, origin = sourceOrigin)
        if (parsed == null) {
            repository.logRawAlert(
                RawAlertEntity(
                    sourceType = sourceType,
                    sourceOrigin = sourceOrigin,
                    title = title,
                    body = body,
                    receivedAt = timestampMillis,
                    status = AlertStatus.IGNORED
                )
            )
            return AlertIngestionResult(
                status = AlertStatus.IGNORED,
                transactionId = null,
                summary = "Ignored (not a financial debit/credit alert)"
            )
        }

        // Apply learned merchant rules first
        val matchedRule = repository.findMatchingRule("${parsed.merchant} $body")
        val finalMerchant = matchedRule?.displayMerchant ?: parsed.merchant
        val finalCategory = matchedRule?.categoryId ?: parsed.suggestedCategoryId
        val needsReview = matchedRule == null && finalCategory == "other"

        val txSource = if (sourceType == "SMS") TxSource.SMS else TxSource.NOTIFICATION
        val dedupeHash = LedgerRepository.buildDedupeHash(
            amountMinor = parsed.amountMinor,
            type = parsed.type,
            merchant = finalMerchant,
            timestampMillis = timestampMillis,
            allowDuplicateManual = false
        )

        val insertedId = repository.addTransaction(
            amountMinor = parsed.amountMinor,
            type = parsed.type,
            merchant = finalMerchant,
            categoryId = finalCategory,
            note = "Auto-captured from $sourceType ($sourceOrigin)",
            rawDescription = "$title — $body".trim(' ', '—'),
            timestampMillis = timestampMillis,
            source = txSource,
            needsReview = needsReview,
            customDedupeHash = dedupeHash
        )

        val finalStatus = when {
            insertedId <= 0L -> AlertStatus.DUPLICATE
            needsReview -> AlertStatus.NEEDS_REVIEW
            else -> AlertStatus.IMPORTED
        }

        repository.logRawAlert(
            RawAlertEntity(
                sourceType = sourceType,
                sourceOrigin = sourceOrigin,
                title = title,
                body = body,
                receivedAt = timestampMillis,
                status = finalStatus,
                parsedAmountMinor = parsed.amountMinor,
                parsedMerchant = finalMerchant,
                parsedType = parsed.type,
                linkedTransactionId = insertedId.takeIf { it > 0L }
            )
        )

        val summary = when (finalStatus) {
            AlertStatus.DUPLICATE -> "Duplicate skipped: $finalMerchant"
            AlertStatus.NEEDS_REVIEW -> "Imported (needs category review): $finalMerchant"
            else -> "Imported ${parsed.type.lowercase()}: $finalMerchant"
        }

        return AlertIngestionResult(
            status = finalStatus,
            transactionId = insertedId.takeIf { it > 0L },
            summary = summary
        )
    }
}
