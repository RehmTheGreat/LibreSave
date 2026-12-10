package com.example.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object TxType {
    const val EXPENSE = "EXPENSE"
    const val INCOME = "INCOME"
    const val NON_EXPENSE = "NON_EXPENSE"
}

object TxSource {
    const val MANUAL = "MANUAL"
    const val CSV = "CSV"
    const val PDF = "PDF"
    const val NOTIFICATION = "NOTIFICATION"
    const val SMS = "SMS"
    const val AGENT = "AGENT"
}

object AlertStatus {
    const val IMPORTED = "IMPORTED"
    const val DUPLICATE = "DUPLICATE"
    const val NEEDS_REVIEW = "NEEDS_REVIEW"
    const val IGNORED = "IGNORED"
}

object LocalRuntimeType {
    const val NATIVE_GGUF = "NATIVE_GGUF"
}

object ModelDownloadStatus {
    const val NOT_DOWNLOADED = "NOT_DOWNLOADED"
    const val DOWNLOADING = "DOWNLOADING"
    const val READY = "READY"
    const val ERROR = "ERROR"
}

object IgnoreMatchType {
    const val SENDER = "SENDER"
    const val KEYWORD = "KEYWORD"
}

@Entity(
    tableName = "transactions",
    indices = [
        Index(value = ["timestampMillis"]),
        Index(value = ["categoryId"]),
        Index(value = ["dedupeHash"], unique = true)
    ]
)
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val amountMinor: Long,
    val type: String = TxType.EXPENSE,
    val merchant: String,
    val rawDescription: String = "",
    val note: String = "",
    val categoryId: String = "other",
    val timestampMillis: Long = System.currentTimeMillis(),
    val source: String = TxSource.MANUAL,
    val dedupeHash: String,
    val needsReview: Boolean = false
)

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey val id: String,
    val name: String,
    val iconKey: String,
    val colorHex: Long,
    val type: String = TxType.EXPENSE,
    val isDefault: Boolean = true
)

@Entity(
    tableName = "merchant_rules",
    indices = [Index(value = ["normalizedPattern", "directionFilter"], unique = true)]
)
data class MerchantRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val normalizedPattern: String,
    val displayMerchant: String,
    val categoryId: String,
    val targetTxType: String? = null,
    val directionFilter: String? = null, // "DEBIT", "CREDIT", or null (any)
    val alwaysAsk: Boolean = false,
    val explanation: String = "",
    val createdFrom: String = "MANUAL",
    val matchCount: Int = 1,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "classification_memories",
    indices = [Index(value = ["createdAt"])]
)
data class ClassificationMemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val memoryText: String,
    val createdFrom: String = "AGENT",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "ignored_alert_rules",
    indices = [Index(value = ["normalizedPattern"], unique = true)]
)
data class IgnoredAlertRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val normalizedPattern: String,
    val displayLabel: String,
    val matchType: String = IgnoreMatchType.SENDER,
    val reason: String = "Blocked spam / promo",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "raw_alerts",
    indices = [Index(value = ["receivedAt"])]
)
data class RawAlertEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceType: String, // NOTIFICATION or SMS
    val sourceOrigin: String, // Package name or SMS sender
    val title: String = "",
    val body: String,
    val receivedAt: Long = System.currentTimeMillis(),
    val status: String = AlertStatus.NEEDS_REVIEW,
    val parsedAmountMinor: Long? = null,
    val parsedMerchant: String? = null,
    val parsedType: String? = null,
    val linkedTransactionId: Long? = null
)

@Entity(
    tableName = "chat_messages",
    indices = [Index(value = ["timestampMillis"])]
)
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String, // USER or ASSISTANT
    val content: String,
    val modelLabel: String = "",
    val tokensPerSec: Double? = null,
    val proposedActionJson: String? = null,
    val actionApplied: Boolean = false,
    val actionDismissed: Boolean = false,
    val undoSnapshotJson: String? = null,
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "local_models")
data class LocalModelEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val variantTag: String,
    val quantization: String,
    val runtimeType: String = LocalRuntimeType.NATIVE_GGUF,
    val modelIdentifier: String, // HuggingFace repo id or filename
    val downloadUrl: String = "",
    val localFilePath: String = "",
    val status: String = ModelDownloadStatus.NOT_DOWNLOADED,
    val progressPercent: Int = 0,
    val fileSizeBytes: Long = 0L,
    val recommendedFlags: String = "",
    val notes: String = ""
)

object SubscriptionCycle {
    const val WEEKLY = "WEEKLY"
    const val MONTHLY = "MONTHLY"
    const val QUARTERLY = "QUARTERLY"
    const val YEARLY = "YEARLY"
    const val CUSTOM_DAYS = "CUSTOM_DAYS"

    fun label(cycle: String, customDays: Int = 30): String = when (cycle) {
        WEEKLY -> "Weekly"
        MONTHLY -> "Monthly"
        QUARTERLY -> "Quarterly"
        YEARLY -> "Yearly"
        CUSTOM_DAYS -> "Every ${customDays.coerceAtLeast(1)}d"
        else -> "Monthly"
    }
}

object SubscriptionStatus {
    const val ACTIVE = "ACTIVE"
    const val PAUSED = "PAUSED"
    const val CANCELLED = "CANCELLED"
}

@Entity(
    tableName = "subscriptions",
    indices = [
        Index(value = ["status"]),
        Index(value = ["nextBillingMillis"])
    ]
)
data class SubscriptionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val amountMinor: Long,
    val billingCycle: String = SubscriptionCycle.MONTHLY,
    val customCycleDays: Int = 30,
    val isFreeTrial: Boolean = false,
    val trialEndMillis: Long? = null,
    val nextBillingMillis: Long,
    val remindDaysBefore: Int = 2,
    val status: String = SubscriptionStatus.ACTIVE,
    val categoryId: String = "subscriptions",
    val cancelUrl: String = "",
    val notes: String = "",
    val autoDetected: Boolean = false,
    val lastNotifiedCycleMillis: Long = 0L,
    val createdAt: Long = System.currentTimeMillis()
) {
    /** Normalized monthly spend in minor units (cents/paisa). Active free trials count as 0 until paid. */
    fun normalizedMonthlyMinor(): Long {
        if (status != SubscriptionStatus.ACTIVE) return 0L
        if (isFreeTrial) return 0L
        return com.example.data.MoneyMath.normalizeMonthlyMinor(amountMinor, billingCycle, customCycleDays)
    }

    /** The upcoming deadline timestamp to alert on (trial end for free trials, otherwise next billing). */
    fun effectiveTargetMillis(): Long = if (isFreeTrial && trialEndMillis != null) trialEndMillis else nextBillingMillis

    /** Returns true if active, within reminder window, not already past by >24h, and not yet notified for this cycle. */
    fun shouldFireReminder(nowMillis: Long): Boolean {
        if (status != SubscriptionStatus.ACTIVE) return false
        val target = effectiveTargetMillis()
        if (lastNotifiedCycleMillis == target) return false
        val windowMs = remindDaysBefore.coerceAtLeast(0).toLong() * DAY_MS
        val diff = target - nowMillis
        return diff <= windowMs && diff >= -DAY_MS
    }

    /** Days remaining until target date (0 = today, negative = overdue). */
    fun daysUntilTarget(nowMillis: Long): Int {
        val diff = effectiveTargetMillis() - nowMillis
        return if (diff >= 0) ((diff + DAY_MS - 1) / DAY_MS).toInt() else (diff / DAY_MS).toInt()
    }

    /** Advances [nextBillingMillis] forward from its original anchor day until strictly after [nowMillis]. */
    fun advanceBillingPast(nowMillis: Long): Long {
        if (nextBillingMillis > nowMillis) return nextBillingMillis
        var step = 1
        var next = nextBillingMillis
        while (next <= nowMillis && step <= 120) {
            next = addCyclesFromAnchor(nextBillingMillis, billingCycle, customCycleDays, step)
            step++
        }
        return next
    }

    companion object {
        const val DAY_MS = 86_400_000L

        fun addOneCycle(baseMillis: Long, billingCycle: String, customCycleDays: Int = 30): Long =
            addCyclesFromAnchor(baseMillis, billingCycle, customCycleDays, cycles = 1)

        fun addCyclesFromAnchor(
            anchorMillis: Long,
            billingCycle: String,
            customCycleDays: Int = 30,
            cycles: Int = 1
        ): Long {
            val steps = cycles.coerceAtLeast(1)
            val cal = java.util.Calendar.getInstance().apply { timeInMillis = anchorMillis }
            when (billingCycle) {
                SubscriptionCycle.WEEKLY -> cal.add(java.util.Calendar.DAY_OF_YEAR, 7 * steps)
                SubscriptionCycle.MONTHLY -> cal.add(java.util.Calendar.MONTH, steps)
                SubscriptionCycle.QUARTERLY -> cal.add(java.util.Calendar.MONTH, 3 * steps)
                SubscriptionCycle.YEARLY -> cal.add(java.util.Calendar.YEAR, steps)
                SubscriptionCycle.CUSTOM_DAYS -> cal.add(
                    java.util.Calendar.DAY_OF_YEAR,
                    customCycleDays.coerceIn(1, 365) * steps
                )
                else -> cal.add(java.util.Calendar.MONTH, steps)
            }
            return cal.timeInMillis
        }
    }
}

object AuditAction {
    const val CREATE = "CREATE"
    const val UPDATE = "UPDATE"
    const val DELETE = "DELETE"
    const val BULK_UPDATE = "BULK_UPDATE"
    const val BULK_DELETE = "BULK_DELETE"
    const val RESET = "RESET"
    const val RESTORE = "RESTORE"
}

/**
 * Append-only financial audit log. Protected by SQLite BEFORE UPDATE / BEFORE DELETE triggers
 * so every creation, edit, deletion, bulk action, reset, and restore of financial records leaves
 * an immutable local trace.
 */
@Entity(
    tableName = "audit_logs",
    indices = [
        Index(value = ["timestampMillis"]),
        Index(value = ["entityType", "entityId"])
    ]
)
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val entityType: String, // TRANSACTION, SUBSCRIPTION, CATEGORY, WORKSPACE
    val entityId: Long? = null,
    val action: String, // AuditAction.*
    val source: String, // MANUAL, AGENT, NOTIFICATION_ACTION, IMPORT, RESTORE, SYSTEM
    val beforeJson: String? = null,
    val afterJson: String? = null,
    val summary: String = "",
    val timestampMillis: Long = System.currentTimeMillis()
)

