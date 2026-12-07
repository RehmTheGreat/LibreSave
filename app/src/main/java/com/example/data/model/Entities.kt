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
    indices = [Index(value = ["normalizedPattern"], unique = true)]
)
data class MerchantRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val normalizedPattern: String,
    val displayMerchant: String,
    val categoryId: String,
    val targetTxType: String? = null,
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
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "local_models")
data class LocalModelEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val variantTag: String,
    val quantization: String,
    val runtimeType: String = LocalRuntimeType.NATIVE_GGUF,
    val modelIdentifier: String, // HuggingFace repo id (e.g. AtomicChat/LFM3-1.7B-Uncensored-GGUF) or filename
    val downloadUrl: String = "",
    val localFilePath: String = "",
    val status: String = ModelDownloadStatus.NOT_DOWNLOADED,
    val progressPercent: Int = 0,
    val fileSizeBytes: Long = 0L,
    val recommendedFlags: String = "",
    val notes: String = ""
)
