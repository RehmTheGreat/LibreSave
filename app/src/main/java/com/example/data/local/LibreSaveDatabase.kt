package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.CategoryEntity
import com.example.data.model.ChatMessageEntity
import com.example.data.model.ClassificationMemoryEntity
import com.example.data.model.IgnoredAlertRuleEntity
import com.example.data.model.LocalModelEntity
import com.example.data.model.LocalRuntimeType
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.ModelDownloadStatus
import com.example.data.model.RawAlertEntity
import com.example.data.model.SubscriptionEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TxType

@Database(
    entities = [
        TransactionEntity::class,
        CategoryEntity::class,
        MerchantRuleEntity::class,
        ClassificationMemoryEntity::class,
        IgnoredAlertRuleEntity::class,
        RawAlertEntity::class,
        ChatMessageEntity::class,
        LocalModelEntity::class,
        SubscriptionEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class LibreSaveDatabase : RoomDatabase() {
    abstract fun transactionDao(): TransactionDao
    abstract fun categoryDao(): CategoryDao
    abstract fun merchantRuleDao(): MerchantRuleDao
    abstract fun classificationMemoryDao(): ClassificationMemoryDao
    abstract fun ignoredAlertRuleDao(): IgnoredAlertRuleDao
    abstract fun rawAlertDao(): RawAlertDao
    abstract fun chatMessageDao(): ChatMessageDao
    abstract fun localModelDao(): LocalModelDao
    abstract fun subscriptionDao(): SubscriptionDao

    companion object {
        @Volatile
        private var INSTANCE: LibreSaveDatabase? = null

        const val MODEL_LFM3_ID = "lfm3_1_7b_uncensored_q4"
        const val MODEL_K2_ID = "k2_horizon_0_9b_heretic_q4"

        // Legacy preset IDs migrated cleanly on upgrade (user-imported custom GGUFs are untouched)
        val legacyLocalModelIds: Set<String> = setOf(
            "lfm3_1_7b_heretic_q4_mp",
            "k2_horizon_0_9b_abliterated_q4_mp",
            "lfm3_1_7b_heretic_q4_gguf",
            "k2_horizon_0_9b_abliterated_q4_gguf",
            "qwen3_1_7b_uncensored_q4",
            "lfm2_5_1_2b_uncensored_q4"
        )

        /**
         * Non-destructive migration from v1 -> v2 so upgrading APKs never lose a user's ledger.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE merchant_rules ADD COLUMN targetTxType TEXT")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS classification_memories (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        memoryText TEXT NOT NULL,
                        createdFrom TEXT NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_classification_memories_createdAt ON classification_memories(createdAt)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS ignored_alert_rules (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        normalizedPattern TEXT NOT NULL,
                        displayLabel TEXT NOT NULL,
                        matchType TEXT NOT NULL,
                        reason TEXT NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_ignored_alert_rules_normalizedPattern ON ignored_alert_rules(normalizedPattern)"
                )
            }
        }

        /**
         * Non-destructive migration from v2 -> v3 adding directionFilter/alwaysAsk on merchant_rules,
         * undoSnapshotJson on chat_messages, and the subscriptions table.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE merchant_rules ADD COLUMN directionFilter TEXT")
                db.execSQL("ALTER TABLE merchant_rules ADD COLUMN alwaysAsk INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN undoSnapshotJson TEXT")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS subscriptions (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        amountMinor INTEGER NOT NULL,
                        billingCycle TEXT NOT NULL,
                        customCycleDays INTEGER NOT NULL,
                        isFreeTrial INTEGER NOT NULL,
                        trialEndMillis INTEGER,
                        nextBillingMillis INTEGER NOT NULL,
                        remindDaysBefore INTEGER NOT NULL,
                        status TEXT NOT NULL,
                        categoryId TEXT NOT NULL,
                        cancelUrl TEXT NOT NULL,
                        notes TEXT NOT NULL,
                        autoDetected INTEGER NOT NULL,
                        lastNotifiedCycleMillis INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_subscriptions_status ON subscriptions(status)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_subscriptions_nextBillingMillis ON subscriptions(nextBillingMillis)")
            }
        }

        fun getInstance(context: Context): LibreSaveDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    LibreSaveDatabase::class.java,
                    "libresave.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }

        val defaultCategories: List<CategoryEntity> = listOf(
            // Real Spending Expenses
            CategoryEntity("food", "Food & Dining", "restaurant", 0xFFF59E0BL, TxType.EXPENSE, true),
            CategoryEntity("groceries", "Groceries", "shopping_cart", 0xFF22C55EL, TxType.EXPENSE, true),
            CategoryEntity("transport", "Transport & Fuel", "directions_car", 0xFF38BDF8L, TxType.EXPENSE, true),
            CategoryEntity("bills", "Bills & Utilities", "receipt_long", 0xFFA78BFAL, TxType.EXPENSE, true),
            CategoryEntity("housing", "Rent & Housing", "home", 0xFF6366F1L, TxType.EXPENSE, true),
            CategoryEntity("shopping", "Shopping", "shopping_bag", 0xFFEC4899L, TxType.EXPENSE, true),
            CategoryEntity("health", "Health & Medical", "medical_services", 0xFF14B8A6L, TxType.EXPENSE, true),
            CategoryEntity("subscriptions", "Subscriptions", "subscriptions", 0xFFF97316L, TxType.EXPENSE, true),
            CategoryEntity("entertainment", "Entertainment", "movie", 0xFFE879F9L, TxType.EXPENSE, true),
            CategoryEntity("education", "Education", "school", 0xFF0EA5E9L, TxType.EXPENSE, true),
            CategoryEntity("personal_care", "Personal Care", "spa", 0xFFFB7185L, TxType.EXPENSE, true),
            CategoryEntity("charity", "Charity & Gifts", "volunteer_activism", 0xFF34D399L, TxType.EXPENSE, true),
            CategoryEntity("other", "Uncategorized", "category", 0xFF64748BL, TxType.EXPENSE, true),

            // Income
            CategoryEntity("salary", "Salary", "payments", 0xFF10B981L, TxType.INCOME, true),
            CategoryEntity("freelance", "Side Income", "work", 0xFF34D399L, TxType.INCOME, true),
            CategoryEntity("refund", "Refunds & Cashback", "replay", 0xFF2DD4BFL, TxType.INCOME, true),

            // Non-Expenses & Transfers (excluded from Monthly Spending Cap)
            CategoryEntity("transfer", "Person / Bank Transfer", "swap_horiz", 0xFF94A3B8L, TxType.NON_EXPENSE, true),
            CategoryEntity("self_transfer", "Self Transfer", "sync_alt", 0xFF60A5FAL, TxType.NON_EXPENSE, true),
            CategoryEntity("wallet_topup", "Wallet Top-Up", "account_balance_wallet", 0xFF818CF8L, TxType.NON_EXPENSE, true),
            CategoryEntity("card_payment", "Card Bill Payment", "credit_card", 0xFF38BDF8L, TxType.NON_EXPENSE, true),
            CategoryEntity("savings_invest", "Savings & Invest", "savings", 0xFF2DD4BFL, TxType.NON_EXPENSE, true),
            CategoryEntity("loan_repayment", "Loan / Split Repay", "handshake", 0xFFA78BFAL, TxType.NON_EXPENSE, true),
            CategoryEntity("atm_cash", "ATM Cash Move", "local_atm", 0xFFCBD5E1L, TxType.NON_EXPENSE, true)
        )

        val defaultLocalModels: List<LocalModelEntity> = listOf(
            LocalModelEntity(
                id = MODEL_LFM3_ID,
                displayName = "LFM3-1.7B",
                variantTag = "Uncensored",
                quantization = "4-bit Q4_K_M · ~1.1 GB",
                runtimeType = LocalRuntimeType.NATIVE_GGUF,
                modelIdentifier = "AtomicChat/LFM3-1.7B-Uncensored-GGUF",
                downloadUrl = "https://huggingface.co/AtomicChat/LFM3-1.7B-Uncensored-GGUF/resolve/main/LFM3-1.7B-Uncensored-AD-Q4_K_M.gguf",
                status = ModelDownloadStatus.NOT_DOWNLOADED,
                notes = "Liquid AI LFM3 tri-hybrid GGUF · fast long-context reasoning"
            ),
            LocalModelEntity(
                id = MODEL_K2_ID,
                displayName = "K2 Horizon 0.9B",
                variantTag = "Heretic",
                quantization = "4-bit Q4_K_M · ~635 MB",
                runtimeType = LocalRuntimeType.NATIVE_GGUF,
                modelIdentifier = "mradermacher/K2-Horizon-0.9B-heretic-i1-GGUF",
                downloadUrl = "https://huggingface.co/mradermacher/K2-Horizon-0.9B-heretic-i1-GGUF/resolve/main/K2-Horizon-0.9B-heretic.i1-Q4_K_M.gguf",
                status = ModelDownloadStatus.NOT_DOWNLOADED,
                notes = "Ultra-fast 0.9B Heretic GGUF · lowest RAM & instant speed"
            )
        )
    }
}

