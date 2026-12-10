package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.AuditLogEntity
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
        SubscriptionEntity::class,
        AuditLogEntity::class
    ],
    version = 4,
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
    abstract fun auditLogDao(): AuditLogDao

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

        /**
         * Non-destructive migration from v3 -> v4:
         * - Rebuilds transactions and subscriptions with SQLite CHECK constraints (sanitizing any legacy out-of-bounds rows safely)
         * - Upgrades merchant_rules unique index to (normalizedPattern, directionFilter) so DEBIT and CREDIT rules coexist
         * - Adds append-only audit_logs table
         * - Installs SQLite integrity & append-only triggers
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Rebuild transactions with CHECK constraints (1 .. 100,000,000,000 minor units, valid TxType)
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS transactions_v4 (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        amountMinor INTEGER NOT NULL CHECK(amountMinor >= 1 AND amountMinor <= 100000000000),
                        type TEXT NOT NULL CHECK(type IN ('EXPENSE', 'INCOME', 'NON_EXPENSE')),
                        merchant TEXT NOT NULL,
                        rawDescription TEXT NOT NULL,
                        note TEXT NOT NULL,
                        categoryId TEXT NOT NULL,
                        timestampMillis INTEGER NOT NULL,
                        source TEXT NOT NULL,
                        dedupeHash TEXT NOT NULL,
                        needsReview INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO transactions_v4 (id, amountMinor, type, merchant, rawDescription, note, categoryId, timestampMillis, source, dedupeHash, needsReview)
                    SELECT
                        id,
                        CASE
                            WHEN amountMinor < 1 THEN 1
                            WHEN amountMinor > 100000000000 THEN 100000000000
                            ELSE amountMinor
                        END,
                        CASE
                            WHEN type IN ('EXPENSE', 'INCOME', 'NON_EXPENSE') THEN type
                            ELSE 'EXPENSE'
                        END,
                        merchant, rawDescription, note, categoryId, timestampMillis, source, dedupeHash, needsReview
                    FROM transactions
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE transactions")
                db.execSQL("ALTER TABLE transactions_v4 RENAME TO transactions")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_transactions_timestampMillis ON transactions(timestampMillis)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_transactions_categoryId ON transactions(categoryId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_transactions_dedupeHash ON transactions(dedupeHash)")

                // 2. Rebuild subscriptions with CHECK constraints
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS subscriptions_v4 (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        amountMinor INTEGER NOT NULL CHECK(amountMinor >= 0 AND amountMinor <= 100000000000),
                        billingCycle TEXT NOT NULL CHECK(billingCycle IN ('WEEKLY', 'MONTHLY', 'QUARTERLY', 'YEARLY', 'CUSTOM_DAYS')),
                        customCycleDays INTEGER NOT NULL CHECK(customCycleDays >= 1 AND customCycleDays <= 365),
                        isFreeTrial INTEGER NOT NULL,
                        trialEndMillis INTEGER,
                        nextBillingMillis INTEGER NOT NULL,
                        remindDaysBefore INTEGER NOT NULL,
                        status TEXT NOT NULL CHECK(status IN ('ACTIVE', 'PAUSED', 'CANCELLED')),
                        categoryId TEXT NOT NULL,
                        cancelUrl TEXT NOT NULL,
                        notes TEXT NOT NULL,
                        autoDetected INTEGER NOT NULL,
                        lastNotifiedCycleMillis INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO subscriptions_v4 (id, name, amountMinor, billingCycle, customCycleDays, isFreeTrial, trialEndMillis, nextBillingMillis, remindDaysBefore, status, categoryId, cancelUrl, notes, autoDetected, lastNotifiedCycleMillis, createdAt)
                    SELECT
                        id,
                        name,
                        CASE
                            WHEN amountMinor < 0 THEN 0
                            WHEN amountMinor > 100000000000 THEN 100000000000
                            ELSE amountMinor
                        END,
                        CASE
                            WHEN billingCycle IN ('WEEKLY', 'MONTHLY', 'QUARTERLY', 'YEARLY', 'CUSTOM_DAYS') THEN billingCycle
                            ELSE 'MONTHLY'
                        END,
                        CASE
                            WHEN customCycleDays < 1 THEN 1
                            WHEN customCycleDays > 365 THEN 365
                            ELSE customCycleDays
                        END,
                        isFreeTrial, trialEndMillis, nextBillingMillis, remindDaysBefore,
                        CASE
                            WHEN status IN ('ACTIVE', 'PAUSED', 'CANCELLED') THEN status
                            ELSE 'ACTIVE'
                        END,
                        categoryId, cancelUrl, notes, autoDetected, lastNotifiedCycleMillis, createdAt
                    FROM subscriptions
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE subscriptions")
                db.execSQL("ALTER TABLE subscriptions_v4 RENAME TO subscriptions")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_subscriptions_status ON subscriptions(status)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_subscriptions_nextBillingMillis ON subscriptions(nextBillingMillis)")

                // 3. Upgrade merchant_rules unique index to composite (normalizedPattern, directionFilter)
                db.execSQL("DROP INDEX IF EXISTS index_merchant_rules_normalizedPattern")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_merchant_rules_normalizedPattern_directionFilter ON merchant_rules(normalizedPattern, directionFilter)"
                )

                // 4. Create append-only audit_logs table
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS audit_logs (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        entityType TEXT NOT NULL,
                        entityId INTEGER,
                        action TEXT NOT NULL,
                        source TEXT NOT NULL,
                        beforeJson TEXT,
                        afterJson TEXT,
                        summary TEXT NOT NULL,
                        timestampMillis INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_audit_logs_timestampMillis ON audit_logs(timestampMillis)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_audit_logs_entityType_entityId ON audit_logs(entityType, entityId)")

                installIntegrityTriggers(db)
            }
        }

        /**
         * Installs SQLite-level integrity & append-only triggers on both fresh installs and migrated DBs
         * so constraints hold even when Room creates tables directly from @Entity definitions.
         */
        fun installIntegrityTriggers(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS trg_tx_insert_check
                BEFORE INSERT ON transactions
                BEGIN
                    SELECT CASE
                        WHEN NEW.amountMinor < 1 OR NEW.amountMinor > 100000000000
                            THEN RAISE(ABORT, 'Transaction amountMinor out of bounds (1..100000000000)')
                        WHEN NEW.type NOT IN ('EXPENSE', 'INCOME', 'NON_EXPENSE')
                            THEN RAISE(ABORT, 'Invalid transaction type')
                    END;
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS trg_tx_update_check
                BEFORE UPDATE ON transactions
                BEGIN
                    SELECT CASE
                        WHEN NEW.amountMinor < 1 OR NEW.amountMinor > 100000000000
                            THEN RAISE(ABORT, 'Transaction amountMinor out of bounds (1..100000000000)')
                        WHEN NEW.type NOT IN ('EXPENSE', 'INCOME', 'NON_EXPENSE')
                            THEN RAISE(ABORT, 'Invalid transaction type')
                    END;
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS trg_sub_insert_check
                BEFORE INSERT ON subscriptions
                BEGIN
                    SELECT CASE
                        WHEN NEW.amountMinor < 0 OR NEW.amountMinor > 100000000000
                            THEN RAISE(ABORT, 'Subscription amountMinor out of bounds (0..100000000000)')
                        WHEN NEW.customCycleDays < 1 OR NEW.customCycleDays > 365
                            THEN RAISE(ABORT, 'Subscription customCycleDays out of bounds (1..365)')
                        WHEN NEW.billingCycle NOT IN ('WEEKLY', 'MONTHLY', 'QUARTERLY', 'YEARLY', 'CUSTOM_DAYS')
                            THEN RAISE(ABORT, 'Invalid subscription billingCycle')
                        WHEN NEW.status NOT IN ('ACTIVE', 'PAUSED', 'CANCELLED')
                            THEN RAISE(ABORT, 'Invalid subscription status')
                    END;
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS trg_sub_update_check
                BEFORE UPDATE ON subscriptions
                BEGIN
                    SELECT CASE
                        WHEN NEW.amountMinor < 0 OR NEW.amountMinor > 100000000000
                            THEN RAISE(ABORT, 'Subscription amountMinor out of bounds (0..100000000000)')
                        WHEN NEW.customCycleDays < 1 OR NEW.customCycleDays > 365
                            THEN RAISE(ABORT, 'Subscription customCycleDays out of bounds (1..365)')
                        WHEN NEW.billingCycle NOT IN ('WEEKLY', 'MONTHLY', 'QUARTERLY', 'YEARLY', 'CUSTOM_DAYS')
                            THEN RAISE(ABORT, 'Invalid subscription billingCycle')
                        WHEN NEW.status NOT IN ('ACTIVE', 'PAUSED', 'CANCELLED')
                            THEN RAISE(ABORT, 'Invalid subscription status')
                    END;
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS trg_audit_no_update
                BEFORE UPDATE ON audit_logs
                BEGIN
                    SELECT RAISE(ABORT, 'audit_logs is append-only');
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS trg_audit_no_delete
                BEFORE DELETE ON audit_logs
                BEGIN
                    SELECT RAISE(ABORT, 'audit_logs is append-only');
                END
                """.trimIndent()
            )
        }

        val INTEGRITY_CALLBACK: Callback = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                installIntegrityTriggers(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                installIntegrityTriggers(db)
            }
        }

        fun getInstance(context: Context): LibreSaveDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    LibreSaveDatabase::class.java,
                    "libresave.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .addCallback(INTEGRITY_CALLBACK)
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

