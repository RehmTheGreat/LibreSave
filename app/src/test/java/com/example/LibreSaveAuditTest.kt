package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AgentActionExecutor
import com.example.ai.ProposedAgentAction
import com.example.capture.AlertIngestionManager
import com.example.capture.BankAlertParser
import com.example.data.MoneyMath
import com.example.data.local.LibreSaveDatabase
import com.example.data.model.AuditAction
import com.example.data.model.ChatMessageEntity
import com.example.data.model.SubscriptionCycle
import com.example.data.model.SubscriptionEntity
import com.example.data.model.TxSource
import com.example.data.model.TxType
import com.example.data.prefs.AppSettingsRepository
import com.example.data.repository.LedgerRepository
import com.example.parser.StatementParser
import com.example.ui.components.formatMoney
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/**
 * Baseline + regression + concurrency audit tests for LibreSave.
 * Covers money math edge cases, rounding boundaries, calendar/year-end boundaries,
 * DB constraints, atomicity, CSV export safety, and concurrent writes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibreSaveAuditTest {

    private lateinit var context: Context
    private lateinit var db: LibreSaveDatabase
    private lateinit var settingsRepo: AppSettingsRepository
    private lateinit var repository: LedgerRepository
    private lateinit var executor: AgentActionExecutor
    private lateinit var alertIngestion: AlertIngestionManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, LibreSaveDatabase::class.java)
            .addCallback(LibreSaveDatabase.INTEGRITY_CALLBACK)
            .allowMainThreadQueries()
            .build()
        settingsRepo = AppSettingsRepository(context)
        repository = LedgerRepository(db, settingsRepo)
        executor = AgentActionExecutor(repository, settingsRepo, onReclassifyUncategorized = { 0 })
        alertIngestion = AlertIngestionManager(repository, settingsRepo, null)
        runBlocking {
            repository.ensureSeeded()
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    // -------------------------------------------------------------------------
    // 1. Baseline Correct Money Behavior (Should Pass Both Before & After Fix)
    // -------------------------------------------------------------------------

    @Test
    fun baseline_standardAmountsFormatAndParseAccurately() {
        assertEquals("$0.00", formatMoney(0L, "$"))
        assertEquals("$0.01", formatMoney(1L, "$"))
        assertEquals("$1,234.56", formatMoney(123_456L, "$"))
        assertEquals("+$500.00", formatMoney(50_000L, "$", showPlus = true))
        assertEquals("-$99.95", formatMoney(-9_995L, "$"))

        val sms = BankAlertParser.parse(
            title = "Chase Alert",
            body = "You spent $42.50 at Trader Joe's using card ending 1234",
            origin = "CHASE"
        )
        assertNotNull(sms)
        assertEquals(4_250L, sms!!.amountMinor)
        assertEquals(TxType.EXPENSE, sms.type)
    }

    @Test
    fun baseline_csvParsesZeroSkippedAndPositiveAmounts() {
        val csv = """
            Date,Description,Debit,Credit
            2026-01-15,Coffee Shop,4.75,
            2026-01-16,Zero Fee,0.00,
            2026-01-31,Payroll Deposit,,2500.00
        """.trimIndent()
        val rows = StatementParser.parseCsvText(csv)
        assertEquals(2, rows.size)
        assertEquals(475L, rows[0].amountMinor)
        assertEquals(TxType.EXPENSE, rows[0].type)
        assertEquals(250_000L, rows[1].amountMinor)
        assertEquals(TxType.INCOME, rows[1].type)
    }

    @Test
    fun baseline_yearEndTransactionBoundariesIsolateMonthsCorrectly() = runBlocking {
        val dec31End = Calendar.getInstance().apply {
            set(2025, Calendar.DECEMBER, 31, 23, 59, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis
        val jan1Start = Calendar.getInstance().apply {
            set(2026, Calendar.JANUARY, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        repository.addTransaction(
            amountMinor = 10_000L,
            type = TxType.EXPENSE,
            merchant = "New Years Eve Dinner",
            categoryId = "food",
            timestampMillis = dec31End,
            source = TxSource.MANUAL
        )
        repository.addTransaction(
            amountMinor = 25_000L,
            type = TxType.EXPENSE,
            merchant = "New Years Day Brunch",
            categoryId = "food",
            timestampMillis = jan1Start,
            source = TxSource.MANUAL
        )

        val decStart = Calendar.getInstance().apply {
            set(2025, Calendar.DECEMBER, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val janEnd = Calendar.getInstance().apply {
            set(2026, Calendar.JANUARY, 31, 23, 59, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis

        val all = repository.getAllTransactionsOnce()
        val decSum = all.filter { it.type == TxType.EXPENSE && it.timestampMillis in decStart..dec31End }.sumOf { it.amountMinor }
        val janSum = all.filter { it.type == TxType.EXPENSE && it.timestampMillis in jan1Start..janEnd }.sumOf { it.amountMinor }
        assertEquals(10_000L, decSum)
        assertEquals(25_000L, janSum)
    }

    // -------------------------------------------------------------------------
    // 2. Money Math Edge Cases (Half-Cent Rounding, Large Amounts, Overflow)
    // -------------------------------------------------------------------------

    @Test
    fun audit_F01_halfCentRoundingBoundariesUseExactHalfUpNotBinaryFloat() {
        // IEEE-754 bug: 1.005 * 100.0 == 100.49999999999999 -> roundToLong() gives 100 instead of 101!
        // 35.855 * 100.0 == 3585.4999999999995 -> roundToLong() gives 3585 instead of 3586!
        val csv = """
            Date,Description,Amount
            2026-03-01,FX Coffee,-1.005
            2026-03-02,FX Hotel,-35.855
            2026-03-03,FX Tax,-2.675
        """.trimIndent()
        val rows = StatementParser.parseCsvText(csv)
        assertEquals(3, rows.size)
        assertEquals("1.005 must round HALF_UP to 101 minor units", 101L, rows[0].amountMinor)
        assertEquals("35.855 must round HALF_UP to 3586 minor units", 3586L, rows[1].amountMinor)
        assertEquals("2.675 must round HALF_UP to 268 minor units", 268L, rows[2].amountMinor)
    }

    @Test
    fun audit_F01_veryLargeAmountsFormatWithoutFloatPrecisionLoss() {
        // 999,999,999.99 (just under 1B cap) and 1,000,000,000.00 (exact 1B cap)
        assertEquals("$999,999,999.99", formatMoney(99_999_999_999L, "$"))
        assertEquals("$1,000,000,000.00", formatMoney(100_000_000_000L, "$"))
        // Values exceeding Double's 53-bit exact mantissa (2^53 = 9,007,199,254,740,992)
        val hugeMinor = 90_071_992_547_409_93L // 90,071,992,547,409.93
        assertEquals("$90,071,992,547,409.93", formatMoney(hugeMinor, "$"))
        // Long.MIN_VALUE must never return a broken double-negative or crash
        val minFormatted = formatMoney(Long.MIN_VALUE, "$")
        assertTrue("Long.MIN_VALUE format must start with -$ and have no NaN", minFormatted.startsWith("-$"))
        assertFalse("Long.MIN_VALUE format must not contain double minus", minFormatted.startsWith("--"))
    }

    @Test
    fun audit_F01_subscriptionNormalizedMonthlyRoundsHalfUpWithoutOverflow() {
        val yearly = SubscriptionEntity(
            name = "Domain",
            amountMinor = 1_199L, // $11.99/yr -> 99.916... cents -> should round HALF_UP to 100 ($1.00/mo)
            billingCycle = SubscriptionCycle.YEARLY,
            nextBillingMillis = System.currentTimeMillis()
        )
        assertEquals(100L, yearly.normalizedMonthlyMinor())

        val largeWeekly = SubscriptionEntity(
            name = "Max Weekly",
            amountMinor = 100_000_000_000L, // $1,000,000,000.00/week
            billingCycle = SubscriptionCycle.WEEKLY,
            nextBillingMillis = System.currentTimeMillis()
        )
        // 100,000,000,000 * 52 / 12 = 433,333,333,333.33 -> 433,333,333,333L (no overflow)
        assertEquals(433_333_333_333L, largeWeekly.normalizedMonthlyMinor())
    }

    // -------------------------------------------------------------------------
    // 3. Input Validation & Bounds Enforcement (0, Negative, > 1B)
    // -------------------------------------------------------------------------

    @Test
    fun audit_F08_repositoryRejectsZeroNegativeAndOverOneBillionTransactions() = runBlocking {
        val zeroId = repository.addTransaction(
            amountMinor = 0L,
            type = TxType.EXPENSE,
            merchant = "Zero Charge",
            categoryId = "other"
        )
        val negId = repository.addTransaction(
            amountMinor = -500L,
            type = TxType.EXPENSE,
            merchant = "Negative Charge",
            categoryId = "other"
        )
        val overCapId = repository.addTransaction(
            amountMinor = 100_000_000_001L, // 1,000,000,000.01 (> 1B limit)
            type = TxType.EXPENSE,
            merchant = "Absurd Charge",
            categoryId = "other"
        )
        val badTypeId = repository.addTransaction(
            amountMinor = 500L,
            type = "BOGUS_TYPE",
            merchant = "Bad Type",
            categoryId = "other"
        )

        assertTrue("Zero amount transaction must be rejected", zeroId <= 0L)
        assertTrue("Negative amount transaction must be rejected", negId <= 0L)
        assertTrue("Amount > 1B major units must be rejected", overCapId <= 0L)
        assertTrue("Unknown transaction type must be rejected", badTypeId <= 0L)
        assertEquals(0, repository.getAllTransactionsOnce().size)
    }

    @Test
    fun audit_F08_agentExecutorRejectsNegativeAndOverCapAmountsInsteadOfAbs() = runBlocking {
        val negativeAction = ProposedAgentAction(
            actionType = "TRANSACTIONS",
            summary = "Add negative expense",
            payload = JSONObject().apply {
                put("op", "ADD")
                put("amount", -50.0)
                put("type", TxType.EXPENSE)
                put("merchant", "Bad Agent Tx")
            }
        )
        val negResult = executor.execute(negativeAction)
        assertTrue("Negative amount must fail instead of silently calling abs()", negResult.isFailure)

        val overLimitAction = ProposedAgentAction(
            actionType = "TRANSACTIONS",
            summary = "Add absurd expense",
            payload = JSONObject().apply {
                put("op", "ADD")
                put("amount", 1_000_000_000.01)
                put("type", TxType.EXPENSE)
                put("merchant", "Billion Plus")
            }
        )
        val overResult = executor.execute(overLimitAction)
        assertTrue("Amount over 1B must fail validation", overResult.isFailure)
        assertEquals(0, repository.getAllTransactionsOnce().size)
    }

    // -------------------------------------------------------------------------
    // 4. Calendar, Month-End, Leap-Year & Strict Date Validation
    // -------------------------------------------------------------------------

    @Test
    fun audit_F13_subscriptionMonthEndPreservesAnchorAcrossFebAndLeapYear() {
        val jan31_2026 = Calendar.getInstance().apply {
            set(2026, Calendar.JANUARY, 31, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val sub = SubscriptionEntity(
            name = "Rent",
            amountMinor = 100_000L,
            billingCycle = SubscriptionCycle.MONTHLY,
            nextBillingMillis = jan31_2026
        )
        val mar1_2026 = Calendar.getInstance().apply {
            set(2026, Calendar.MARCH, 1, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        // Advancing from Jan 31 past Mar 1 should land on Mar 31, not drift permanently to Mar 28!
        val marMillis = sub.advanceBillingPast(mar1_2026)
        val marCal = Calendar.getInstance().apply { timeInMillis = marMillis }
        assertEquals(Calendar.MARCH, marCal.get(Calendar.MONTH))
        assertEquals("Month-end anchor day 31 must not permanently drift to 28", 31, marCal.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun audit_F13_agentRejectsImpossibleCalendarDateLikeFeb31() = runBlocking {
        val action = ProposedAgentAction(
            actionType = "TRANSACTIONS",
            summary = "Add impossible date",
            payload = JSONObject().apply {
                put("op", "ADD")
                put("amount", 10.0)
                put("type", TxType.EXPENSE)
                put("merchant", "Date Test")
                put("date", "2026-02-31")
            }
        )
        val result = executor.execute(action)
        assertTrue("Impossible date 2026-02-31 must be rejected, not rolled to Mar 3", result.isFailure)
    }

    // -------------------------------------------------------------------------
    // 5. DB Constraints, Composite Merchant Rule Index & Orphan Cleanup
    // -------------------------------------------------------------------------

    @Test
    fun audit_F06_separateDebitAndCreditRulesForSameContactCoexistInSqlite() = runBlocking {
        repository.saveMerchantRuleAndApply(
            rawPattern = "Ali Raza",
            displayMerchant = "Ali Raza",
            categoryId = "food",
            targetTxType = TxType.EXPENSE,
            directionFilter = "DEBIT",
            applyToExisting = false
        )
        repository.saveMerchantRuleAndApply(
            rawPattern = "Ali Raza",
            displayMerchant = "Ali Raza",
            categoryId = "salary",
            targetTxType = TxType.INCOME,
            directionFilter = "CREDIT",
            applyToExisting = false
        )

        val rules = repository.getAllRulesOnce().filter { it.normalizedPattern == "ali raza" }
        assertEquals(
            "DEBIT and CREDIT rules for the same contact must both be stored in SQLite",
            2,
            rules.size
        )
    }

    @Test
    fun audit_F06_deletingCustomCategoryReassignsOrphanedTransactionsToOther() = runBlocking {
        val cat = repository.addCustomCategory("Pet Care", TxType.EXPENSE, 0xFF38BDF8L)
        val txId = repository.addTransaction(
            amountMinor = 5_000L,
            type = TxType.EXPENSE,
            merchant = "Vet Clinic",
            categoryId = cat.id
        )
        assertTrue(txId > 0L)

        repository.deleteCustomCategory(cat.id)
        val updated = repository.getAllTransactionsOnce().first { it.id == txId }
        assertEquals("Deleted category references must be reassigned to 'other'", "other", updated.categoryId)
    }

    // -------------------------------------------------------------------------
    // 6. Multi-Step Atomicity & CSV Formula Injection
    // -------------------------------------------------------------------------

    @Test
    fun audit_F02_agentBatchRollsBackEarlierStepWhenLaterStepFails() = runBlocking {
        val batch = ProposedAgentAction(
            actionType = "BATCH",
            summary = "Two step batch where step 2 fails",
            payload = JSONObject().apply {
                put("actions", JSONArray().apply {
                    put(JSONObject().apply {
                        put("actionType", "TRANSACTIONS")
                        put("payload", JSONObject().apply {
                            put("op", "ADD")
                            put("amount", 25.00)
                            put("type", TxType.EXPENSE)
                            put("merchant", "Step One Coffee")
                        })
                    })
                    put(JSONObject().apply {
                        put("actionType", "TRANSACTIONS")
                        put("payload", JSONObject().apply {
                            put("op", "DELETE")
                            put("transactionIds", JSONArray().apply { put(999999L) })
                        })
                    })
                })
            }
        )

        val result = executor.execute(batch)
        assertTrue("Batch with failing step 2 must fail", result.isFailure)
        assertEquals(
            "Step 1 transaction must be rolled back when step 2 fails",
            0,
            repository.getAllTransactionsOnce().size
        )
    }

    @Test
    fun audit_F15_csvExportNeutralizesSpreadsheetFormulas() = runBlocking {
        repository.addTransaction(
            amountMinor = 1_234L,
            type = TxType.EXPENSE,
            merchant = "=CMD|' /C calc'!A0",
            categoryId = "other",
            note = "+SUM(1,2)"
        )
        val csv = repository.exportTransactionsCsv()
        val dataLine = csv.lines().drop(1).first { it.isNotBlank() }
        assertFalse("CSV merchant must not start raw cell with '='", dataLine.contains("\",=CMD") || dataLine.contains("\"=CMD"))
        assertFalse("CSV note must not start raw cell with '+'", dataLine.contains("\",+SUM") || dataLine.contains("\"+SUM"))
    }

    // -------------------------------------------------------------------------
    // 7. Concurrency Tests (Race Conditions & Duplicate Prevention)
    // -------------------------------------------------------------------------

    @Test
    fun audit_F03_concurrentAppSettingsUpdatesDoNotClobberEachOther() = runBlocking {
        // Reset baseline settings
        settingsRepo.update {
            it.copy(monthlyCapMinor = 100_000L, lastServerSyncMillis = 0L, lastCap80AlertMonth = "")
        }

        // Run concurrent updates across three distinct fields on Dispatchers.Default
        coroutineScope {
            val jobs = (1..15).flatMap { i ->
                listOf(
                    async(Dispatchers.Default) {
                        settingsRepo.update { it.copy(monthlyCapMinor = 250_000L + i) }
                    },
                    async(Dispatchers.Default) {
                        settingsRepo.update { it.copy(lastServerSyncMillis = 1_700_000_000_000L + i) }
                    },
                    async(Dispatchers.Default) {
                        settingsRepo.update { it.copy(lastCap80AlertMonth = "2026-12") }
                    }
                )
            }
            jobs.awaitAll()
        }

        val finalSettings = settingsRepo.getSettingsOnce()
        assertTrue(
            "monthlyCapMinor update was lost during concurrent DataStore writes (got ${finalSettings.monthlyCapMinor})",
            finalSettings.monthlyCapMinor >= 250_001L
        )
        assertTrue(
            "lastServerSyncMillis update was lost during concurrent DataStore writes (got ${finalSettings.lastServerSyncMillis})",
            finalSettings.lastServerSyncMillis >= 1_700_000_000_001L
        )
        assertEquals(
            "lastCap80AlertMonth update was lost during concurrent DataStore writes",
            "2026-12",
            finalSettings.lastCap80AlertMonth
        )
    }

    @Test
    fun audit_F09_simultaneousSmsAndNotificationAcrossTenMinuteBoundaryDeduplicate() = runBlocking {
        // 10:09:59.000 vs 10:10:01.000 — 2 seconds apart, but straddling a 10-minute bucket!
        val bucketBoundaryMs = (1_700_000_000_000L / 600_000L) * 600_000L
        val notifTime = bucketBoundaryMs - 1_000L // xx:09:59
        val smsTime = bucketBoundaryMs + 1_000L   // xx:10:01

        coroutineScope {
            val d1 = async(Dispatchers.Default) {
                alertIngestion.ingest(
                    sourceType = "NOTIFICATION",
                    sourceOrigin = "com.bank.app",
                    title = "Bank Debit",
                    body = "You spent $18.50 at Starbucks using card 4421",
                    timestampMillis = notifTime,
                    isLiveCapture = false
                )
            }
            val d2 = async(Dispatchers.Default) {
                alertIngestion.ingest(
                    sourceType = "SMS",
                    sourceOrigin = "BANK",
                    title = "Bank SMS",
                    body = "You spent $18.50 at Starbucks using card 4421",
                    timestampMillis = smsTime,
                    isLiveCapture = false
                )
            }
            listOf(d1, d2).awaitAll()
        }

        val txs = repository.getAllTransactionsOnce()
        assertEquals(
            "SMS and Notification 2 seconds apart across a 10-min boundary must NOT double-count",
            1,
            txs.size
        )
    }

    // -------------------------------------------------------------------------
    // 8. SQLite Integrity Triggers, Append-Only Audit Log, DB v3->v4 Migration,
    //    Atomic Chat Action CAS & Timezone-Safe DatePicker Normalization
    // -------------------------------------------------------------------------

    @Test
    fun audit_F06_sqliteTriggersRejectInvalidTransactionAndSubscriptionBounds() {
        val wdb = db.openHelper.writableDatabase
        val invalidTxStatements = listOf(
            "INSERT INTO transactions (amountMinor, type, merchant, rawDescription, note, categoryId, timestampMillis, source, dedupeHash, needsReview) VALUES (0, 'EXPENSE', 'Zero', '', '', 'other', 1700000000000, 'MANUAL', 'h_zero', 0)",
            "INSERT INTO transactions (amountMinor, type, merchant, rawDescription, note, categoryId, timestampMillis, source, dedupeHash, needsReview) VALUES (-5, 'EXPENSE', 'Neg', '', '', 'other', 1700000000000, 'MANUAL', 'h_neg', 0)",
            "INSERT INTO transactions (amountMinor, type, merchant, rawDescription, note, categoryId, timestampMillis, source, dedupeHash, needsReview) VALUES (100000000001, 'EXPENSE', 'Huge', '', '', 'other', 1700000000000, 'MANUAL', 'h_huge', 0)",
            "INSERT INTO transactions (amountMinor, type, merchant, rawDescription, note, categoryId, timestampMillis, source, dedupeHash, needsReview) VALUES (500, 'BOGUS', 'BadType', '', '', 'other', 1700000000000, 'MANUAL', 'h_type', 0)"
        )
        invalidTxStatements.forEach { sql ->
            val threw = try {
                wdb.execSQL(sql)
                false
            } catch (_: SQLiteException) {
                true
            }
            assertTrue("Expected SQLite trigger to reject: $sql", threw)
        }

        val invalidSubStatements = listOf(
            "INSERT INTO subscriptions (name, amountMinor, billingCycle, customCycleDays, isFreeTrial, trialEndMillis, nextBillingMillis, remindDaysBefore, status, categoryId, cancelUrl, notes, autoDetected, lastNotifiedCycleMillis, createdAt) VALUES ('NegSub', -1, 'MONTHLY', 30, 0, NULL, 1700000000000, 3, 'ACTIVE', 'bills', '', '', 0, 0, 1700000000000)",
            "INSERT INTO subscriptions (name, amountMinor, billingCycle, customCycleDays, isFreeTrial, trialEndMillis, nextBillingMillis, remindDaysBefore, status, categoryId, cancelUrl, notes, autoDetected, lastNotifiedCycleMillis, createdAt) VALUES ('ZeroDays', 999, 'CUSTOM_DAYS', 0, 0, NULL, 1700000000000, 3, 'ACTIVE', 'bills', '', '', 0, 0, 1700000000000)"
        )
        invalidSubStatements.forEach { sql ->
            val threw = try {
                wdb.execSQL(sql)
                false
            } catch (_: SQLiteException) {
                true
            }
            assertTrue("Expected SQLite trigger to reject subscription: $sql", threw)
        }
    }

    @Test
    fun audit_F07_auditLogRecordsCrudAndEnforcesAppendOnly() = runBlocking {
        val txId = repository.addTransaction(
            amountMinor = 2_500L,
            type = TxType.EXPENSE,
            merchant = "Audit Cafe",
            categoryId = "food",
            source = TxSource.MANUAL
        )
        assertTrue(txId > 0L)

        val created = repository.getTransactionById(txId)!!
        repository.updateTransaction(created.copy(amountMinor = 3_000L, merchant = "Audit Cafe Edited"))
        repository.deleteTransaction(txId)

        val logs = db.auditLogDao().getForEntity("TRANSACTION", txId)
        val actions = logs.map { it.action }.toSet()
        assertTrue("Expected CREATE in audit_logs", AuditAction.CREATE in actions)
        assertTrue("Expected UPDATE in audit_logs", AuditAction.UPDATE in actions)
        assertTrue("Expected DELETE in audit_logs", AuditAction.DELETE in actions)

        val updateLog = logs.first { it.action == AuditAction.UPDATE }
        assertNotNull("UPDATE audit log must capture beforeJson", updateLog.beforeJson)
        assertNotNull("UPDATE audit log must capture afterJson", updateLog.afterJson)
        assertTrue(updateLog.beforeJson!!.contains("2500"))
        assertTrue(updateLog.afterJson!!.contains("3000"))

        val wdb = db.openHelper.writableDatabase
        val updateRejected = try {
            wdb.execSQL("UPDATE audit_logs SET summary = 'tampered'")
            false
        } catch (_: SQLiteException) {
            true
        }
        val deleteRejected = try {
            wdb.execSQL("DELETE FROM audit_logs")
            false
        } catch (_: SQLiteException) {
            true
        }
        assertTrue("audit_logs must reject UPDATE via SQLite trigger", updateRejected)
        assertTrue("audit_logs must reject DELETE via SQLite trigger", deleteRejected)
    }

    @Test
    fun audit_F06_F07_migration3To4PreservesDataSanitizesLegacyAndAddsAuditLogs() = runBlocking {
        val dbFile = File(context.cacheDir, "libresave_mig_v3_v4_test.db")
        if (dbFile.exists()) dbFile.delete()

        // Build a real v3 SQLite schema and populate valid + legacy out-of-bounds rows
        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            rawDb.version = 3
            rawDb.execSQL(
                """
                CREATE TABLE transactions (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    amountMinor INTEGER NOT NULL,
                    type TEXT NOT NULL,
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
            rawDb.execSQL("CREATE INDEX index_transactions_timestampMillis ON transactions(timestampMillis)")
            rawDb.execSQL("CREATE INDEX index_transactions_categoryId ON transactions(categoryId)")
            rawDb.execSQL("CREATE UNIQUE INDEX index_transactions_dedupeHash ON transactions(dedupeHash)")

            rawDb.execSQL(
                """
                CREATE TABLE categories (
                    id TEXT PRIMARY KEY NOT NULL,
                    name TEXT NOT NULL,
                    iconKey TEXT NOT NULL,
                    colorHex INTEGER NOT NULL,
                    type TEXT NOT NULL,
                    isDefault INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                CREATE TABLE merchant_rules (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    normalizedPattern TEXT NOT NULL,
                    displayMerchant TEXT NOT NULL,
                    categoryId TEXT NOT NULL,
                    targetTxType TEXT,
                    directionFilter TEXT,
                    alwaysAsk INTEGER NOT NULL,
                    explanation TEXT NOT NULL,
                    createdFrom TEXT NOT NULL,
                    matchCount INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL("CREATE UNIQUE INDEX index_merchant_rules_normalizedPattern ON merchant_rules(normalizedPattern)")

            rawDb.execSQL(
                """
                CREATE TABLE raw_alerts (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    sourceType TEXT NOT NULL,
                    sourceOrigin TEXT NOT NULL,
                    title TEXT NOT NULL,
                    body TEXT NOT NULL,
                    receivedAt INTEGER NOT NULL,
                    status TEXT NOT NULL,
                    parsedAmountMinor INTEGER,
                    parsedMerchant TEXT,
                    parsedType TEXT,
                    linkedTransactionId INTEGER
                )
                """.trimIndent()
            )
            rawDb.execSQL("CREATE INDEX index_raw_alerts_receivedAt ON raw_alerts(receivedAt)")

            rawDb.execSQL(
                """
                CREATE TABLE chat_messages (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    role TEXT NOT NULL,
                    content TEXT NOT NULL,
                    modelLabel TEXT NOT NULL,
                    tokensPerSec REAL,
                    proposedActionJson TEXT,
                    actionApplied INTEGER NOT NULL,
                    actionDismissed INTEGER NOT NULL,
                    undoSnapshotJson TEXT,
                    timestampMillis INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL("CREATE INDEX index_chat_messages_timestampMillis ON chat_messages(timestampMillis)")

            rawDb.execSQL(
                """
                CREATE TABLE local_models (
                    id TEXT PRIMARY KEY NOT NULL,
                    displayName TEXT NOT NULL,
                    variantTag TEXT NOT NULL,
                    quantization TEXT NOT NULL,
                    runtimeType TEXT NOT NULL,
                    modelIdentifier TEXT NOT NULL,
                    downloadUrl TEXT NOT NULL,
                    localFilePath TEXT NOT NULL,
                    status TEXT NOT NULL,
                    progressPercent INTEGER NOT NULL,
                    fileSizeBytes INTEGER NOT NULL,
                    recommendedFlags TEXT NOT NULL,
                    notes TEXT NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL(
                """
                CREATE TABLE classification_memories (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    memoryText TEXT NOT NULL,
                    createdFrom TEXT NOT NULL,
                    createdAt INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL("CREATE INDEX index_classification_memories_createdAt ON classification_memories(createdAt)")

            rawDb.execSQL(
                """
                CREATE TABLE ignored_alert_rules (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    normalizedPattern TEXT NOT NULL,
                    displayLabel TEXT NOT NULL,
                    matchType TEXT NOT NULL,
                    reason TEXT NOT NULL,
                    createdAt INTEGER NOT NULL
                )
                """.trimIndent()
            )
            rawDb.execSQL("CREATE UNIQUE INDEX index_ignored_alert_rules_normalizedPattern ON ignored_alert_rules(normalizedPattern)")

            rawDb.execSQL(
                """
                CREATE TABLE subscriptions (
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
            rawDb.execSQL("CREATE INDEX index_subscriptions_status ON subscriptions(status)")
            rawDb.execSQL("CREATE INDEX index_subscriptions_nextBillingMillis ON subscriptions(nextBillingMillis)")

            // Seed one valid transaction and one legacy corrupted negative transaction
            rawDb.execSQL(
                "INSERT INTO transactions (id, amountMinor, type, merchant, rawDescription, note, categoryId, timestampMillis, source, dedupeHash, needsReview) VALUES (1, 1599, 'EXPENSE', 'Valid Coffee', '', '', 'food', 1700000000000, 'MANUAL', 'h1', 0)"
            )
            rawDb.execSQL(
                "INSERT INTO transactions (id, amountMinor, type, merchant, rawDescription, note, categoryId, timestampMillis, source, dedupeHash, needsReview) VALUES (2, -50, 'BOGUS', 'Legacy Broken', '', '', 'other', 1700000001000, 'MANUAL', 'h2', 0)"
            )
            rawDb.execSQL(
                "INSERT INTO merchant_rules (id, normalizedPattern, displayMerchant, categoryId, targetTxType, directionFilter, alwaysAsk, explanation, createdFrom, matchCount, updatedAt) VALUES (1, 'ali raza', 'Ali Raza', 'food', 'EXPENSE', 'DEBIT', 0, '', 'MANUAL', 1, 1700000000000)"
            )
        } finally {
            rawDb.close()
        }

        val migratedDb = Room.databaseBuilder(context, LibreSaveDatabase::class.java, dbFile.absolutePath)
            .addMigrations(LibreSaveDatabase.MIGRATION_1_2, LibreSaveDatabase.MIGRATION_2_3, LibreSaveDatabase.MIGRATION_3_4)
            .addCallback(LibreSaveDatabase.INTEGRITY_CALLBACK)
            .allowMainThreadQueries()
            .build()
        try {
            val txs = migratedDb.transactionDao().getAllOnce().sortedBy { it.id }
            assertEquals("Both legacy rows must survive migration", 2, txs.size)
            assertEquals(1_599L, txs[0].amountMinor)
            assertEquals("Valid Coffee", txs[0].merchant)
            assertEquals("Legacy negative amountMinor must be sanitized to 1", 1L, txs[1].amountMinor)
            assertEquals("Legacy bogus type must be sanitized to EXPENSE", TxType.EXPENSE, txs[1].type)

            // Adding CREDIT rule for same contact after migration must coexist with DEBIT rule
            val migratedRepo = LedgerRepository(migratedDb, settingsRepo)
            migratedRepo.saveMerchantRuleAndApply(
                rawPattern = "Ali Raza",
                displayMerchant = "Ali Raza",
                categoryId = "salary",
                targetTxType = TxType.INCOME,
                directionFilter = "CREDIT",
                applyToExisting = false
            )
            val rules = migratedDb.merchantRuleDao().getAllOnce().filter { it.normalizedPattern == "ali raza" }
            assertEquals(2, rules.size)

            // Verify audit_logs table exists and is usable
            assertEquals(0, migratedDb.auditLogDao().countAll())
            migratedRepo.addTransaction(
                amountMinor = 4_200L,
                type = TxType.EXPENSE,
                merchant = "Post-Migration Tx",
                categoryId = "food"
            )
            assertTrue(migratedDb.auditLogDao().countAll() >= 1)
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun audit_F04_atomicChatActionCasAllowsSingleWinnerUnderConcurrency() = runBlocking {
        val msgId = db.chatMessageDao().insert(
            ChatMessageEntity(
                role = "assistant",
                content = "Proposed change",
                proposedActionJson = "{\"actionType\":\"SET_CAP\",\"summary\":\"Set cap\",\"payload\":{\"amount\":500}}",
                actionApplied = false
            )
        )

        val applyWinners = coroutineScope {
            (1..12).map {
                async(Dispatchers.Default) {
                    repository.tryClaimChatActionApply(msgId)
                }
            }.awaitAll().count { it }
        }
        assertEquals("Exactly one concurrent caller must win tryClaimChatActionApply", 1, applyWinners)

        val undoWinners = coroutineScope {
            (1..12).map {
                async(Dispatchers.Default) {
                    repository.tryClaimChatActionUndo(msgId)
                }
            }.awaitAll().count { it }
        }
        assertEquals("Exactly one concurrent caller must win tryClaimChatActionUndo", 1, undoWinners)
    }

    @Test
    fun audit_F13_datePickerUtcMidnightNormalizesToLocalDayInNegativeTimezone() {
        val originalTz = TimeZone.getDefault()
        try {
            val laTz = TimeZone.getTimeZone("America/Los_Angeles")
            TimeZone.setDefault(laTz)

            // Material 3 DatePicker returns 2026-03-01T00:00:00Z
            val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                set(2026, Calendar.MARCH, 1, 0, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val normalizedLocal = MoneyMath.utcDatePickerMillisToLocalNoon(utcCal.timeInMillis)
            val localCal = Calendar.getInstance(laTz).apply { timeInMillis = normalizedLocal }
            assertEquals(2026, localCal.get(Calendar.YEAR))
            assertEquals(Calendar.MARCH, localCal.get(Calendar.MONTH))
            assertEquals(
                "DatePicker UTC midnight for Mar 1 must NOT shift to Feb 28 in America/Los_Angeles",
                1,
                localCal.get(Calendar.DAY_OF_MONTH)
            )
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }
}
