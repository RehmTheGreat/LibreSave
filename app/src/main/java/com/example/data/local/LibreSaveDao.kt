package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.model.AuditLogEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.ChatMessageEntity
import com.example.data.model.ClassificationMemoryEntity
import com.example.data.model.IgnoredAlertRuleEntity
import com.example.data.model.LocalModelEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.RawAlertEntity
import com.example.data.model.SubscriptionEntity
import com.example.data.model.TransactionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionDao {
    @Query("SELECT * FROM transactions ORDER BY timestampMillis DESC, id DESC")
    fun observeAll(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE timestampMillis BETWEEN :startMillis AND :endMillis ORDER BY timestampMillis DESC, id DESC")
    fun observeInRange(startMillis: Long, endMillis: Long): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions ORDER BY timestampMillis DESC, id DESC")
    suspend fun getAllOnce(): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE id = :id")
    suspend fun getById(id: Long): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE LOWER(merchant) LIKE '%' || LOWER(:pattern) || '%' OR LOWER(rawDescription) LIKE '%' || LOWER(:pattern) || '%' OR LOWER(note) LIKE '%' || LOWER(:pattern) || '%'")
    suspend fun findMatchingPattern(pattern: String): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE needsReview = 1 ORDER BY timestampMillis DESC")
    fun observeNeedsReview(): Flow<List<TransactionEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM transactions WHERE dedupeHash = :hash)")
    suspend fun existsByDedupeHash(hash: String): Boolean

    @Query("SELECT * FROM transactions WHERE amountMinor = :amountMinor AND type = :type AND timestampMillis BETWEEN :minTimestamp AND :maxTimestamp")
    suspend fun findRecentCandidates(
        amountMinor: Long,
        type: String,
        minTimestamp: Long,
        maxTimestamp: Long
    ): List<TransactionEntity>

    @Query("UPDATE transactions SET categoryId = :newCategoryId WHERE categoryId = :oldCategoryId")
    suspend fun reassignCategory(oldCategoryId: String, newCategoryId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: TransactionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TransactionEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(entities: List<TransactionEntity>): List<Long>

    @Update
    suspend fun update(entity: TransactionEntity)

    @Query("UPDATE transactions SET categoryId = :categoryId, merchant = :displayMerchant, needsReview = 0 WHERE LOWER(merchant) LIKE '%' || LOWER(:pattern) || '%' OR LOWER(rawDescription) LIKE '%' || LOWER(:pattern) || '%'")
    suspend fun recategorizeByPattern(pattern: String, displayMerchant: String, categoryId: String): Int

    @Query("UPDATE transactions SET categoryId = :categoryId, merchant = :displayMerchant, type = :txType, needsReview = 0 WHERE LOWER(merchant) LIKE '%' || LOWER(:pattern) || '%' OR LOWER(rawDescription) LIKE '%' || LOWER(:pattern) || '%'")
    suspend fun recategorizeAndRetypeByPattern(
        pattern: String,
        displayMerchant: String,
        categoryId: String,
        txType: String
    ): Int

    @Query("UPDATE transactions SET needsReview = 1 WHERE LOWER(merchant) LIKE '%' || LOWER(:pattern) || '%' OR LOWER(rawDescription) LIKE '%' || LOWER(:pattern) || '%'")
    suspend fun markNeedsReviewByPattern(pattern: String): Int

    @Query("UPDATE transactions SET type = :txType, categoryId = :categoryId, needsReview = 0 WHERE id = :id")
    suspend fun updateTypeAndCategory(id: Long, txType: String, categoryId: String): Int

    @Query("DELETE FROM transactions WHERE LOWER(merchant) LIKE '%' || LOWER(:pattern) || '%' OR LOWER(rawDescription) LIKE '%' || LOWER(:pattern) || '%' OR LOWER(note) LIKE '%' || LOWER(:pattern) || '%'")
    suspend fun deleteMatchingPattern(pattern: String): Int

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM transactions WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>): Int

    @Query("DELETE FROM transactions")
    suspend fun deleteAll()
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories ORDER BY isDefault DESC, name ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories")
    suspend fun getAllOnce(): List<CategoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(categories: List<CategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(category: CategoryEntity)

    @Query("DELETE FROM categories WHERE id = :id AND isDefault = 0")
    suspend fun deleteCustom(id: String)

    @Query("DELETE FROM categories WHERE isDefault = 0")
    suspend fun deleteAllCustom(): Int
}

@Dao
interface MerchantRuleDao {
    @Query("SELECT * FROM merchant_rules ORDER BY matchCount DESC, updatedAt DESC")
    fun observeAll(): Flow<List<MerchantRuleEntity>>

    @Query("SELECT * FROM merchant_rules ORDER BY LENGTH(normalizedPattern) DESC")
    suspend fun getAllOnce(): List<MerchantRuleEntity>

    @Query("SELECT * FROM merchant_rules WHERE id = :id")
    suspend fun getById(id: Long): MerchantRuleEntity?

    @Query("SELECT * FROM merchant_rules WHERE normalizedPattern = :pattern LIMIT 1")
    suspend fun getByNormalizedPattern(pattern: String): MerchantRuleEntity?

    @Query(
        "SELECT * FROM merchant_rules WHERE normalizedPattern = :pattern AND " +
            "((:directionFilter IS NULL AND directionFilter IS NULL) OR directionFilter = :directionFilter) LIMIT 1"
    )
    suspend fun getByNormalizedPatternAndDirection(pattern: String, directionFilter: String?): MerchantRuleEntity?

    @Query("UPDATE merchant_rules SET categoryId = :newCategoryId WHERE categoryId = :oldCategoryId")
    suspend fun reassignCategory(oldCategoryId: String, newCategoryId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: MerchantRuleEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rules: List<MerchantRuleEntity>)

    @Query("UPDATE merchant_rules SET matchCount = matchCount + 1, updatedAt = :now WHERE id = :id")
    suspend fun incrementMatchCount(id: Long, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM merchant_rules WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM merchant_rules WHERE normalizedPattern = :pattern")
    suspend fun deleteByNormalizedPattern(pattern: String)

    @Query("DELETE FROM merchant_rules")
    suspend fun deleteAll()
}

@Dao
interface ClassificationMemoryDao {
    @Query("SELECT * FROM classification_memories ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ClassificationMemoryEntity>>

    @Query("SELECT * FROM classification_memories ORDER BY createdAt DESC")
    suspend fun getAllOnce(): List<ClassificationMemoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(memory: ClassificationMemoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(memories: List<ClassificationMemoryEntity>)

    @Query("DELETE FROM classification_memories WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM classification_memories")
    suspend fun deleteAll()
}

@Dao
interface IgnoredAlertRuleDao {
    @Query("SELECT * FROM ignored_alert_rules ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<IgnoredAlertRuleEntity>>

    @Query("SELECT * FROM ignored_alert_rules ORDER BY LENGTH(normalizedPattern) DESC")
    suspend fun getAllOnce(): List<IgnoredAlertRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: IgnoredAlertRuleEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rules: List<IgnoredAlertRuleEntity>)

    @Query("DELETE FROM ignored_alert_rules WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM ignored_alert_rules")
    suspend fun deleteAll()
}

@Dao
interface RawAlertDao {
    @Query("SELECT * FROM raw_alerts ORDER BY receivedAt DESC LIMIT 100")
    fun observeRecent(): Flow<List<RawAlertEntity>>

    @Query("SELECT * FROM raw_alerts ORDER BY receivedAt DESC")
    suspend fun getAllOnce(): List<RawAlertEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(alert: RawAlertEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(alerts: List<RawAlertEntity>)

    @Query("UPDATE raw_alerts SET status = :status, linkedTransactionId = :txId WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String, txId: Long?)

    @Query("DELETE FROM raw_alerts")
    suspend fun clearAll()
}

@Dao
interface ChatMessageDao {
    @Query("SELECT * FROM chat_messages ORDER BY timestampMillis ASC, id ASC")
    fun observeAll(): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages ORDER BY timestampMillis ASC, id ASC")
    suspend fun getAllOnce(): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE id >= :minId ORDER BY timestampMillis ASC, id ASC")
    suspend fun getMessagesFromId(minId: Long): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: ChatMessageEntity): Long

    @Query("UPDATE chat_messages SET actionApplied = :applied, actionDismissed = :dismissed WHERE id = :id")
    suspend fun updateActionState(id: Long, applied: Boolean, dismissed: Boolean)

    @Query("UPDATE chat_messages SET actionApplied = 1, actionDismissed = 0 WHERE id = :id AND actionApplied = 0")
    suspend fun markActionAppliedIfPending(id: Long): Int

    @Query("UPDATE chat_messages SET actionApplied = 0, actionDismissed = 0 WHERE id = :id AND actionApplied = 1")
    suspend fun clearActionAppliedIfApplied(id: Long): Int

    @Query("UPDATE chat_messages SET undoSnapshotJson = :undoJson WHERE id = :id")
    suspend fun updateUndoSnapshot(id: Long, undoJson: String?)

    @Query("UPDATE chat_messages SET content = :content WHERE id = :id")
    suspend fun updateContent(id: Long, content: String)

    @Query("DELETE FROM chat_messages WHERE id >= :minId")
    suspend fun deleteMessagesFromId(minId: Long)

    @Query("DELETE FROM chat_messages")
    suspend fun clearAll()
}

@Dao
interface LocalModelDao {
    @Query("SELECT * FROM local_models ORDER BY id ASC")
    fun observeAll(): Flow<List<LocalModelEntity>>

    @Query("SELECT * FROM local_models ORDER BY id ASC")
    suspend fun getAllOnce(): List<LocalModelEntity>

    @Query("SELECT * FROM local_models WHERE id = :id")
    suspend fun getById(id: String): LocalModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(model: LocalModelEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(models: List<LocalModelEntity>)

    @Query("UPDATE local_models SET downloadUrl = :downloadUrl WHERE id = :id")
    suspend fun updateDownloadUrl(id: String, downloadUrl: String)

    @Query("UPDATE local_models SET status = :status, progressPercent = :progress, localFilePath = :filePath, fileSizeBytes = :sizeBytes WHERE id = :id")
    suspend fun updateDownloadState(
        id: String,
        status: String,
        progress: Int,
        filePath: String,
        sizeBytes: Long
    )

    @Query("DELETE FROM local_models WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface SubscriptionDao {
    @Query("SELECT * FROM subscriptions ORDER BY status ASC, nextBillingMillis ASC")
    fun observeAll(): Flow<List<SubscriptionEntity>>

    @Query("SELECT * FROM subscriptions ORDER BY status ASC, nextBillingMillis ASC")
    suspend fun getAllOnce(): List<SubscriptionEntity>

    @Query("SELECT * FROM subscriptions WHERE id = :id")
    suspend fun getById(id: Long): SubscriptionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(sub: SubscriptionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(subs: List<SubscriptionEntity>)

    @Update
    suspend fun update(sub: SubscriptionEntity)

    @Query("UPDATE subscriptions SET lastNotifiedCycleMillis = :cycleMillis WHERE id = :id")
    suspend fun markNotified(id: Long, cycleMillis: Long)

    @Query("UPDATE subscriptions SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String)

    @Query("UPDATE subscriptions SET categoryId = :newCategoryId WHERE categoryId = :oldCategoryId")
    suspend fun reassignCategory(oldCategoryId: String, newCategoryId: String): Int

    @Query("DELETE FROM subscriptions WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM subscriptions")
    suspend fun deleteAll()
}

@Dao
interface AuditLogDao {
    @Insert
    suspend fun insert(entry: AuditLogEntity): Long

    @Query("SELECT * FROM audit_logs ORDER BY timestampMillis DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int = 200): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs ORDER BY timestampMillis DESC, id DESC LIMIT :limit")
    suspend fun getRecentOnce(limit: Int = 200): List<AuditLogEntity>

    @Query("SELECT * FROM audit_logs WHERE entityType = :entityType AND entityId = :entityId ORDER BY timestampMillis DESC, id DESC")
    suspend fun getForEntity(entityType: String, entityId: Long): List<AuditLogEntity>

    @Query("SELECT COUNT(*) FROM audit_logs")
    suspend fun countAll(): Int

    @Query("SELECT * FROM audit_logs ORDER BY timestampMillis DESC, id DESC")
    suspend fun getAllOnce(): List<AuditLogEntity>
}

