package com.example.capture

import com.example.data.model.AlertStatus
import com.example.data.model.RawAlertEntity
import com.example.data.model.TxSource
import com.example.data.model.TxType
import com.example.data.prefs.AppSettingsRepository
import com.example.data.repository.LedgerRepository
import com.example.notifications.LibreSaveNotificationCenter
import java.util.Calendar
import java.util.Locale

data class AlertIngestionResult(
    val status: String,
    val transactionId: Long?,
    val summary: String
)

class AlertIngestionManager(
    private val repository: LedgerRepository,
    private val settingsRepository: AppSettingsRepository? = null,
    private val notificationCenter: LibreSaveNotificationCenter? = null
) {

    suspend fun ingest(
        sourceType: String,
        sourceOrigin: String,
        title: String,
        body: String,
        timestampMillis: Long = System.currentTimeMillis(),
        isLiveCapture: Boolean = true
    ): AlertIngestionResult {
        // 1. Check user-defined Ignore Rules first (e.g. blocked spam senders or promo keywords)
        val ignoredRule = repository.findMatchingIgnoredRule(sourceOrigin, title, body)
        if (ignoredRule != null) {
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
                summary = "Blocked by ignore rule: ${ignoredRule.displayLabel}"
            )
        }

        // 2. Hardened anti-spam + banking-evidence parser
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
                summary = "Ignored (promo, OTP, or non-transaction alert)"
            )
        }

        // 3. Apply direction-aware merchant rules (respecting `alwaysAsk == true` for variable-purpose contacts)
        val rawDirection = if (parsed.type == TxType.INCOME) "CREDIT" else "DEBIT"
        val matchedRule = repository.findMatchingRule("${parsed.merchant} $body", rawDirection = rawDirection)

        val finalMerchant: String
        val finalCategory: String
        val finalType: String
        val needsReview: Boolean

        if (matchedRule != null && matchedRule.alwaysAsk) {
            finalMerchant = matchedRule.displayMerchant.ifBlank { parsed.merchant }
            finalCategory = parsed.suggestedCategoryId
            finalType = parsed.type
            needsReview = true
        } else if (matchedRule != null) {
            finalMerchant = matchedRule.displayMerchant
            finalCategory = matchedRule.categoryId
            finalType = matchedRule.targetTxType ?: parsed.type
            needsReview = false
        } else {
            finalMerchant = parsed.merchant
            finalCategory = parsed.suggestedCategoryId
            finalType = parsed.type
            needsReview = parsed.needsReview || finalCategory == "other"
        }

        val txSource = if (sourceType == "SMS") TxSource.SMS else TxSource.NOTIFICATION
        val dedupeHash = LedgerRepository.buildDedupeHash(
            amountMinor = parsed.amountMinor,
            type = finalType,
            merchant = finalMerchant,
            timestampMillis = timestampMillis,
            allowDuplicateManual = false
        )

        val insertedId = repository.addTransaction(
            amountMinor = parsed.amountMinor,
            type = finalType,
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
                parsedType = finalType,
                linkedTransactionId = insertedId.takeIf { it > 0L }
            )
        )

        // 4. Live capture notifications + Monthly Cap 80%/100% alert (never spammed during 60-day bulk scan!)
        if (isLiveCapture && insertedId > 0L && notificationCenter != null) {
            val catName = repository.getAllCategoriesOnce()
                .firstOrNull { it.id == finalCategory }?.name ?: finalCategory
            notificationCenter.postLiveTransactionCaptured(
                txId = insertedId,
                merchant = finalMerchant,
                amountMinor = parsed.amountMinor,
                txType = finalType,
                categoryLabel = catName,
                needsReview = needsReview
            )
            if (finalType == TxType.EXPENSE) {
                evaluateMonthlyCapAlert()
            }
        }

        val typeLabel = when (finalType) {
            TxType.INCOME -> "income"
            TxType.NON_EXPENSE -> "non-expense"
            else -> "expense"
        }
        val summary = when (finalStatus) {
            AlertStatus.DUPLICATE -> "Duplicate skipped: $finalMerchant"
            AlertStatus.NEEDS_REVIEW -> "Imported $typeLabel (needs review): $finalMerchant"
            else -> "Imported $typeLabel: $finalMerchant"
        }

        return AlertIngestionResult(
            status = finalStatus,
            transactionId = insertedId.takeIf { it > 0L },
            summary = summary
        )
    }

    suspend fun evaluateMonthlyCapAlert() {
        val settingsRepo = settingsRepository ?: return
        val notif = notificationCenter ?: return
        val settings = settingsRepo.getSettingsOnce()
        if (!settings.notifyBudgetAndSubs || settings.monthlyCapMinor <= 0L) return

        val nowCal = Calendar.getInstance()
        val year = nowCal.get(Calendar.YEAR)
        val month = nowCal.get(Calendar.MONTH)
        val monthKey = String.format(Locale.US, "%04d-%02d", year, month + 1)

        val monthStart = Calendar.getInstance().apply {
            set(year, month, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val monthEnd = Calendar.getInstance().apply {
            set(year, month, getActualMaximum(Calendar.DAY_OF_MONTH), 23, 59, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis

        val monthSpent = repository.getAllTransactionsOnce()
            .filter { it.type == TxType.EXPENSE && it.timestampMillis in monthStart..monthEnd }
            .sumOf { it.amountMinor }

        val pct = ((monthSpent * 100L) / settings.monthlyCapMinor).toInt()
        when {
            pct >= 100 && settings.lastCap100AlertMonth != monthKey -> {
                notif.postMonthlyCapWarning(
                    monthKey = monthKey,
                    percentUsed = pct,
                    spentMinor = monthSpent,
                    capMinor = settings.monthlyCapMinor,
                    isExceeded = true
                )
                settingsRepo.update {
                    it.copy(lastCap80AlertMonth = monthKey, lastCap100AlertMonth = monthKey)
                }
            }
            pct >= 80 && settings.lastCap80AlertMonth != monthKey -> {
                notif.postMonthlyCapWarning(
                    monthKey = monthKey,
                    percentUsed = pct,
                    spentMinor = monthSpent,
                    capMinor = settings.monthlyCapMinor,
                    isExceeded = false
                )
                settingsRepo.update { it.copy(lastCap80AlertMonth = monthKey) }
            }
        }
    }
}

