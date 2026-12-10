package com.example.data

import com.example.data.model.SubscriptionCycle
import com.example.data.model.SubscriptionStatus
import com.example.data.model.TxType
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.util.Calendar
import java.util.TimeZone

/**
 * Exact integer-cent / BigDecimal money math, bounds validation, calendar normalization,
 * and CSV formula-injection utilities. Eliminates IEEE-754 floating-point drift across
 * all ingestion, calculation, storage, export, and display paths.
 */
object MoneyMath {
    /** 1,000,000,000.00 major units expressed in minor units (cents/paisa). */
    const val MAX_AMOUNT_MINOR: Long = 100_000_000_000L
    const val MIN_TX_AMOUNT_MINOR: Long = 1L

    private val BD_100 = BigDecimal(100)
    private val BD_52 = BigDecimal(52)
    private val BD_30 = BigDecimal(30)
    private val BD_12 = BigDecimal(12)
    private val BD_3 = BigDecimal(3)
    private val BI_100 = BigInteger.valueOf(100L)

    val VALID_TX_TYPES: Set<String> = setOf(
        TxType.EXPENSE,
        TxType.INCOME,
        TxType.NON_EXPENSE
    )

    val VALID_SUB_CYCLES: Set<String> = setOf(
        SubscriptionCycle.WEEKLY,
        SubscriptionCycle.MONTHLY,
        SubscriptionCycle.QUARTERLY,
        SubscriptionCycle.YEARLY,
        SubscriptionCycle.CUSTOM_DAYS
    )

    val VALID_SUB_STATUSES: Set<String> = setOf(
        SubscriptionStatus.ACTIVE,
        SubscriptionStatus.PAUSED,
        SubscriptionStatus.CANCELLED
    )

    fun isValidTxType(type: String): Boolean = type in VALID_TX_TYPES

    fun isValidTxAmountMinor(minor: Long): Boolean =
        minor in MIN_TX_AMOUNT_MINOR..MAX_AMOUNT_MINOR

    fun isValidSubAmountMinor(minor: Long): Boolean =
        minor in 0L..MAX_AMOUNT_MINOR

    fun isValidCapMinor(minor: Long): Boolean =
        minor in 0L..MAX_AMOUNT_MINOR

    fun isValidCustomCycleDays(days: Int): Boolean =
        days in 1..365

    /**
     * Parses a non-negative decimal string (e.g. "1.005", "1234.56") into minor units
     * using exact BigDecimal RoundingMode.HALF_UP and enforces bounds.
     * Rejects negative values, NaN, Infinity, malformed strings, and values > [maxMinor].
     */
    fun parseMajorToMinor(
        raw: String?,
        allowZero: Boolean = false,
        maxMinor: Long = MAX_AMOUNT_MINOR
    ): Long? {
        val cleaned = raw?.trim()?.replace(",", "") ?: return null
        if (cleaned.isEmpty()) return null
        val bd = try {
            BigDecimal(cleaned)
        } catch (_: NumberFormatException) {
            return null
        }
        return bigDecimalToMinor(bd, allowZero = allowZero, maxMinor = maxMinor)
    }

    /**
     * Parses a signed decimal string (e.g. "-1.005", "+35.855") into signed minor units
     * with symmetric HALF_UP rounding on the magnitude.
     * Returns null on malformed input or if |minor| > [maxMinor].
     */
    fun parseSignedMajorToMinor(
        raw: String?,
        maxMinor: Long = MAX_AMOUNT_MINOR
    ): Long? {
        val cleaned = raw?.trim()?.replace(",", "") ?: return null
        if (cleaned.isEmpty()) return null
        val bd = try {
            BigDecimal(cleaned)
        } catch (_: NumberFormatException) {
            return null
        }
        val sign = bd.signum()
        if (sign == 0) return 0L
        val scaled = try {
            bd.abs().multiply(BD_100).setScale(0, RoundingMode.HALF_UP).longValueExact()
        } catch (_: ArithmeticException) {
            return null
        }
        if (scaled > maxMinor) return null
        return if (sign < 0) -scaled else scaled
    }

    /**
     * Converts a major-unit Double (at legacy call sites) via exact decimal representation
     * (BigDecimal.valueOf avoids binary float expansion like 1.0049999999999998).
     * Rejects NaN, Infinity, negative values, and values exceeding [maxMinor].
     */
    fun majorDoubleToMinor(
        value: Double,
        allowZero: Boolean = false,
        maxMinor: Long = MAX_AMOUNT_MINOR
    ): Long? {
        if (!value.isFinite()) return null
        return bigDecimalToMinor(BigDecimal.valueOf(value), allowZero = allowZero, maxMinor = maxMinor)
    }

    /**
     * Reads a JSON field ("amount", "monthlyCap", etc.) strictly as a non-negative decimal
     * without silent abs() sign flipping or Double precision drift.
     */
    fun parseJsonAmountToMinor(
        obj: JSONObject,
        key: String,
        allowZero: Boolean = false,
        maxMinor: Long = MAX_AMOUNT_MINOR
    ): Long? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key) ?: return null
        return when (raw) {
            is BigDecimal -> bigDecimalToMinor(raw, allowZero, maxMinor)
            is Long -> bigDecimalToMinor(BigDecimal.valueOf(raw), allowZero, maxMinor)
            is Int -> bigDecimalToMinor(BigDecimal.valueOf(raw.toLong()), allowZero, maxMinor)
            is Double -> majorDoubleToMinor(raw, allowZero, maxMinor)
            is Float -> majorDoubleToMinor(raw.toDouble(), allowZero, maxMinor)
            is Number -> parseMajorToMinor(raw.toString(), allowZero, maxMinor)
            is String -> parseMajorToMinor(raw, allowZero, maxMinor)
            else -> null
        }
    }

    private fun bigDecimalToMinor(
        bd: BigDecimal,
        allowZero: Boolean,
        maxMinor: Long
    ): Long? {
        if (bd.signum() < 0) return null
        val scaled = try {
            bd.multiply(BD_100).setScale(0, RoundingMode.HALF_UP).longValueExact()
        } catch (_: ArithmeticException) {
            return null
        }
        if (scaled < 0L || scaled > maxMinor) return null
        if (!allowZero && scaled == 0L) return null
        return scaled
    }

    /** Saturating addition for minor units so sums never overflow/wrap around Long.MAX_VALUE. */
    fun safeAddMinor(a: Long, b: Long): Long {
        if (b > 0L && a > Long.MAX_VALUE - b) return Long.MAX_VALUE
        if (b < 0L && a < Long.MIN_VALUE - b) return Long.MIN_VALUE
        return a + b
    }

    fun sumMinorSafe(values: Iterable<Long>): Long {
        var total = 0L
        for (v in values) {
            total = safeAddMinor(total, v)
        }
        return total
    }

    /** Overflow-safe integer percentage used (floor, clamped to 0..Int.MAX_VALUE). */
    fun percentUsed(spentMinor: Long, capMinor: Long): Int {
        if (spentMinor <= 0L || capMinor <= 0L) return 0
        val pct = BigInteger.valueOf(spentMinor)
            .multiply(BI_100)
            .divide(BigInteger.valueOf(capMinor))
        return if (pct > BigInteger.valueOf(Int.MAX_VALUE.toLong())) Int.MAX_VALUE else pct.toInt()
    }

    /** Overflow-safe floating ratio for UI progress bars. */
    fun ratioUsed(spentMinor: Long, capMinor: Long): Float {
        if (spentMinor <= 0L || capMinor <= 0L) return 0f
        return BigDecimal.valueOf(spentMinor)
            .divide(BigDecimal.valueOf(capMinor), 6, RoundingMode.HALF_UP)
            .toFloat()
            .coerceAtLeast(0f)
    }

    /**
     * Exact HALF_UP monthly normalization for subscriptions without Long multiplication overflow.
     */
    fun normalizeMonthlyMinor(
        amountMinor: Long,
        billingCycle: String,
        customCycleDays: Int
    ): Long {
        if (amountMinor <= 0L) return 0L
        val amt = BigDecimal.valueOf(amountMinor)
        val result = when (billingCycle) {
            SubscriptionCycle.WEEKLY -> amt.multiply(BD_52).divide(BD_12, 0, RoundingMode.HALF_UP)
            SubscriptionCycle.MONTHLY -> amt
            SubscriptionCycle.QUARTERLY -> amt.divide(BD_3, 0, RoundingMode.HALF_UP)
            SubscriptionCycle.YEARLY -> amt.divide(BD_12, 0, RoundingMode.HALF_UP)
            SubscriptionCycle.CUSTOM_DAYS -> {
                val days = customCycleDays.coerceIn(1, 365)
                amt.multiply(BD_30).divide(BigDecimal.valueOf(days.toLong()), 0, RoundingMode.HALF_UP)
            }
            else -> amt
        }
        return try {
            result.longValueExact()
        } catch (_: ArithmeticException) {
            Long.MAX_VALUE
        }
    }

    /** Exact ungrouped decimal formatting ("1234.56") without Double conversion. Safe for Long.MIN_VALUE. */
    fun formatMinorDecimal(minor: Long): String {
        val negative = minor < 0L
        val absVal = BigInteger.valueOf(minor).abs()
        val (whole, frac) = absVal.divideAndRemainder(BI_100)
        val fracStr = frac.toString().padStart(2, '0')
        return if (negative) "-$whole.$fracStr" else "$whole.$fracStr"
    }

    /** Editable decimal string that preserves fractional cents (e.g. 15075 -> "150.75", 15000 -> "150"). */
    fun formatMinorEditable(minor: Long): String {
        val absVal = BigInteger.valueOf(minor).abs()
        val (whole, frac) = absVal.divideAndRemainder(BI_100)
        val prefix = if (minor < 0L) "-" else ""
        return if (frac == BigInteger.ZERO) {
            "$prefix$whole"
        } else {
            "$prefix$whole.${frac.toString().padStart(2, '0')}"
        }
    }

    /** Exact grouped currency formatting ("$1,234.56") without Double precision loss. Safe for Long.MIN_VALUE. */
    fun formatMinorCurrency(minor: Long, currency: String, showPlus: Boolean = false): String {
        val negative = minor < 0L
        val absVal = BigInteger.valueOf(minor).abs()
        val (whole, frac) = absVal.divideAndRemainder(BI_100)
        val wholeGrouped = groupThousands(whole.toString())
        val fracStr = frac.toString().padStart(2, '0')
        val formatted = "$wholeGrouped.$fracStr"
        return when {
            negative -> "-$currency$formatted"
            showPlus -> "+$currency$formatted"
            else -> "$currency$formatted"
        }
    }

    private fun groupThousands(digits: String): String {
        val len = digits.length
        if (len <= 3) return digits
        val sb = StringBuilder(len + len / 3)
        val firstGroup = len % 3
        if (firstGroup > 0) {
            sb.append(digits, 0, firstGroup)
            if (len > firstGroup) sb.append(',')
        }
        var i = firstGroup
        while (i < len) {
            sb.append(digits, i, i + 3)
            i += 3
            if (i < len) sb.append(',')
        }
        return sb.toString()
    }

    /**
     * Converts Material 3 DatePicker UTC midnight millis into local calendar noon
     * on the exact same YYYY-MM-DD so negative UTC offsets never shift to the previous day/month.
     */
    fun utcDatePickerMillisToLocalNoon(utcMidnightMillis: Long, timeZone: TimeZone = TimeZone.getDefault()): Long {
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = utcMidnightMillis
        }
        return Calendar.getInstance(timeZone).apply {
            clear()
            set(
                utcCal.get(Calendar.YEAR),
                utcCal.get(Calendar.MONTH),
                utcCal.get(Calendar.DAY_OF_MONTH),
                12,
                0,
                0
            )
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    /**
     * Converts a local timestamp into UTC midnight for the same local YYYY-MM-DD
     * so Material 3 DatePicker opens on the exact local calendar date.
     */
    fun localMillisToUtcDatePickerMillis(localMillis: Long, timeZone: TimeZone = TimeZone.getDefault()): Long {
        val localCal = Calendar.getInstance(timeZone).apply {
            timeInMillis = localMillis
        }
        return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(
                localCal.get(Calendar.YEAR),
                localCal.get(Calendar.MONTH),
                localCal.get(Calendar.DAY_OF_MONTH),
                0,
                0,
                0
            )
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    /** Neutralizes spreadsheet formula injection in CSV export cells (=, +, -, @, tab, CR). */
    fun sanitizeCsvCell(raw: String): String {
        val trimmedLeading = raw.trimStart(' ')
        return if (trimmedLeading.isNotEmpty() && trimmedLeading[0] in charArrayOf('=', '+', '-', '@', '\t', '\r')) {
            "'$raw"
        } else {
            raw
        }
    }
}
