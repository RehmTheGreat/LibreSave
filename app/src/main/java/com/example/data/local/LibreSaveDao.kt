package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.model.CategoryEntity
import com.example.data.model.ChatMessageEntity
import com.example.data.model.ClassificationMemoryEntity
import com.example.data.model.IgnoredAlertRuleEntity
import com.example.data.model.LocalModelEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.RawAlertEntity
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

    @Query("SELECT * FROM transactions WHERE needsReview = 1 ORDER BY timestampMillis DESC")
    fun observeNeedsReview(): Flow<List<TransactionEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM transactions WHERE dedupeHash = :hash)")
    suspend fun existsByDedupeHash(hash: String): Boolean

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

    @Query("UPDATE transactions SET type = :txType, categoryId = :categoryId, needsReview = 0 WHERE id = :id")
    suspend fun updateTypeAndCategory(id: Long, txType: String, categoryId: String): Int

    @Query("DELETE FROM transactions WHERE LOWER(merchant) LIKE '%' || LOWER(:pattern) || '%' OR LOWER(rawDescription) LIKE '%' || LOWER(:pattern) || '%' OR LOWER(note) LIKE '%' || LOWER(:pattern) || '%'")
    suspend fun deleteMatchingPattern(pattern: String): Int

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun deleteById(id: Long)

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
}

@Dao
interface MerchantRuleDao {
    @Query("SELECT * FROM merchant_rules ORDER BY matchCount DESC, updatedAt DESC")
    fun observeAll(): Flow<List<MerchantRuleEntity>>

    @Query("SELECT * FROM merchant_rules ORDER BY LENGTH(normalizedPattern) DESC")
    suspend fun getAllOnce(): List<MerchantRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: MerchantRuleEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rules: List<MerchantRuleEntity>)

    @Query("UPDATE merchant_rules SET matchCount = matchCount + 1, updatedAt = :now WHERE id = :id")
    suspend fun incrementMatchCount(id: Long, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM merchant_rules WHERE id = :id")
    suspend fun deleteById(id: Long)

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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(alert: RawAlertEntity): Long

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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: ChatMessageEntity): Long

    @Query("UPDATE chat_messages SET actionApplied = :applied, actionDismissed = :dismissed WHERE id = :id")
    suspend fun updateActionState(id: Long, applied: Boolean, dismissed: Boolean)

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
