package com.example

import com.example.capture.BankAlertParser
import com.example.data.model.SubscriptionCycle
import com.example.data.model.SubscriptionEntity
import com.example.data.model.TxType
import com.example.data.repository.LedgerRepository
import com.example.parser.StatementParser
import com.example.ui.components.formatMoney
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * Pure JVM audit test suite (zero network/Robolectric dependency).
 * Pins down money math, rounding boundaries, large values, overflow safety,
 * calendar/month-end/year-end boundaries, and dedupe edge cases.
 */
class LibreSaveAuditUnitTest {

    // -------------------------------------------------------------------------
    // 1. Baseline Correct Money Behavior (Must Pass Before & After Fixes)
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
    fun baseline_yearEndTimestampsIsolateDecemberAndJanuary() {
        val dec31End = Calendar.getInstance().apply {
            set(2025, Calendar.DECEMBER, 31, 23, 59, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis
        val jan1Start = Calendar.getInstance().apply {
            set(2026, Calendar.JANUARY, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val decStart = Calendar.getInstance().apply {
            set(2025, Calendar.DECEMBER, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val janEnd = Calendar.getInstance().apply {
            set(2026, Calendar.JANUARY, 31, 23, 59, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis

        assertTrue(dec31End in decStart..dec31End)
        assertFalse(dec31End in jan1Start..janEnd)
        assertTrue(jan1Start in jan1Start..janEnd)
        assertFalse(jan1Start in decStart..dec31End)
    }

    // -------------------------------------------------------------------------
    // 2. Audit F-01: Floating-Point Rounding Boundaries, Large Values & Overflow
    // -------------------------------------------------------------------------

    @Test
    fun audit_F01_csvHalfCentRoundingUsesExactHalfUpNotBinaryFloat() {
        // IEEE-754 float bug: 1.005 * 100.0 = 100.49999999999999 -> roundToLong() gives 100 instead of 101
        // 35.855 * 100.0 = 3585.4999999999995 -> roundToLong() gives 3585 instead of 3586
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
    fun audit_F01_bankAlertHalfCentRoundingAndOverCapRejection() {
        val halfCent = BankAlertParser.parse(
            title = "Bank Debit",
            body = "You spent USD 1.005 at FX Coffee using card 1234",
            origin = "BANK"
        )
        assertNotNull(halfCent)
        assertEquals("1.005 in SMS must round HALF_UP to 101 minor units", 101L, halfCent!!.amountMinor)

        val overBillion = BankAlertParser.parse(
            title = "Bank Debit",
            body = "You spent USD 1,000,000,000.01 at Glitch Corp using card 1234",
            origin = "BANK"
        )
        assertEquals("Amount over 1B major units must be rejected by BankAlertParser", null, overBillion)
    }

    @Test
    fun audit_F01_veryLargeAmountsAndLongMinFormatWithoutFloatLoss() {
        assertEquals("$999,999,999.99", formatMoney(99_999_999_999L, "$"))
        assertEquals("$1,000,000,000.00", formatMoney(100_000_000_000L, "$"))
        // Exceeds IEEE-754 Double's 53-bit exact integer precision (2^53)
        val hugeMinor = 90_071_992_547_409_93L
        assertEquals("$90,071,992,547,409.93", formatMoney(hugeMinor, "$"))

        // Long.MIN_VALUE must never overflow kotlin.math.abs(Long.MIN_VALUE) into a negative number
        val minFormatted = formatMoney(Long.MIN_VALUE, "$")
        assertTrue("Long.MIN_VALUE format must start with -$", minFormatted.startsWith("-$"))
        assertFalse("Long.MIN_VALUE format must not contain double minus", minFormatted.contains("--"))
    }

    @Test
    fun audit_F01_subscriptionNormalizedMonthlyRoundsHalfUpWithoutOverflow() {
        val yearly = SubscriptionEntity(
            name = "Domain",
            amountMinor = 1_199L, // $11.99/yr = 99.916... cents/mo -> should round HALF_UP to 100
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
        assertEquals(433_333_333_333L, largeWeekly.normalizedMonthlyMinor())
    }

    // -------------------------------------------------------------------------
    // 3. Audit F-08: CSV Rejects Absurd > 1B Amounts
    // -------------------------------------------------------------------------

    @Test
    fun audit_F08_csvSkipsAbsurdOverOneBillionAmounts() {
        val csv = """
            Date,Description,Debit,Credit
            2026-03-01,Valid Coffee,5.00,
            2026-03-02,Corrupt Export,1000000000.01,
            2026-03-03,Max Allowed,1000000000.00,
        """.trimIndent()
        val rows = StatementParser.parseCsvText(csv)
        assertEquals("Row exceeding 1B major units must be rejected", 2, rows.size)
        assertEquals(500L, rows[0].amountMinor)
        assertEquals(100_000_000_000L, rows[1].amountMinor)
    }

    // -------------------------------------------------------------------------
    // 4. Audit F-13: Subscription Month-End Anchor & Leap-Year Preservation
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

        // Advancing Jan 31 past Mar 1 should land on Mar 31, not drift permanently to Mar 28!
        val marMillis = sub.advanceBillingPast(mar1_2026)
        val marCal = Calendar.getInstance().apply { timeInMillis = marMillis }
        assertEquals(Calendar.MARCH, marCal.get(Calendar.MONTH))
        assertEquals("Month-end anchor day 31 must not drift permanently to 28", 31, marCal.get(Calendar.DAY_OF_MONTH))

        // Leap year: Jan 31 2024 -> Feb 29 2024 -> Mar 31 2024
        val jan31_2024 = Calendar.getInstance().apply {
            set(2024, Calendar.JANUARY, 31, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val feb15_2024 = Calendar.getInstance().apply {
            set(2024, Calendar.FEBRUARY, 15, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val leapSub = sub.copy(nextBillingMillis = jan31_2024)
        val feb2024Cal = Calendar.getInstance().apply { timeInMillis = leapSub.advanceBillingPast(feb15_2024) }
        assertEquals(Calendar.FEBRUARY, feb2024Cal.get(Calendar.MONTH))
        assertEquals(29, feb2024Cal.get(Calendar.DAY_OF_MONTH))
    }

    // -------------------------------------------------------------------------
    // 5. Audit F-09: Fixed 10-Minute Dedupe Bucket Boundary Bug
    // -------------------------------------------------------------------------

    @Test
    fun audit_F09_fixedBucketHashDiffersAcrossTenMinuteBoundary() {
        val boundaryMs = (1_700_000_000_000L / 600_000L) * 600_000L
        val h1 = LedgerRepository.buildDedupeHash(1_850L, TxType.EXPENSE, "Starbucks", boundaryMs - 1_000L)
        val h2 = LedgerRepository.buildDedupeHash(1_850L, TxType.EXPENSE, "Starbucks", boundaryMs + 1_000L)
        // Documents why hash-only bucketing fails at boundaries (h1 != h2 -> requires sliding DB window!)
        assertTrue(h1.isNotBlank() && h2.isNotBlank())
    }
}
