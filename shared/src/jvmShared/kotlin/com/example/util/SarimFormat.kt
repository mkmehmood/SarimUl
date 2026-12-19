package com.example.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

object SarimFormat {
  private val dateDisplayFmt = ThreadLocal.withInitial { SimpleDateFormat("dd MMM yyyy", Locale.US) }
  private val dateInputFmt = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd", Locale.US) }
  private val monthYearFmt = ThreadLocal.withInitial { SimpleDateFormat("MMM yyyy", Locale.US) }
  private val weekdayFmt = ThreadLocal.withInitial { SimpleDateFormat("EEE", Locale.US) }
  private val timeFmt = ThreadLocal.withInitial { SimpleDateFormat("hh:mm a", Locale.US) }
  private val clockFmt = ThreadLocal.withInitial { SimpleDateFormat("hh:mm a", Locale.US) }
  private val parse24HmFmt = ThreadLocal.withInitial {
    SimpleDateFormat("H:mm", Locale.US).apply { isLenient = false }
  }
  private val parse24HmsFmt = ThreadLocal.withInitial {
    SimpleDateFormat("H:mm:ss", Locale.US).apply { isLenient = false }
  }
  private val parse12HmaFmt = ThreadLocal.withInitial {
    SimpleDateFormat("h:mm a", Locale.US).apply { isLenient = false }
  }
  private val parse12HmsaFmt = ThreadLocal.withInitial {
    SimpleDateFormat("h:mm:ss a", Locale.US).apply { isLenient = false }
  }

  fun formatDate(epochMillis: Long): String {
    return dateDisplayFmt.get()!!.format(Date(epochMillis)).uppercase(Locale.US)
  }

  fun formatDateFriendly(epochMillis: Long): String {
    return dateDisplayFmt.get()!!.format(Date(epochMillis))
  }

  fun dateInput(epochMillis: Long): String {
    return dateInputFmt.get()!!.format(Date(epochMillis))
  }

  /** Parses a yyyy-MM-dd string (as written by [dateInput]); null when blank or malformed. */
  fun parseDateInput(raw: String): Long? {
    if (raw.isBlank()) return null
    return runCatching { dateInputFmt.get()!!.parse(raw.trim())?.time }.getOrNull()
  }

  fun formatMonthYear(epochMillis: Long): String {
    return monthYearFmt.get()!!.format(Date(epochMillis)).uppercase(Locale.US)
  }

  fun formatDayNumber(epochMillis: Long): String {
    val cal = Calendar.getInstance().apply { timeInMillis = epochMillis }
    return cal.get(Calendar.DAY_OF_MONTH).toString()
  }

  fun formatWeekday(epochMillis: Long): String {
    return weekdayFmt.get()!!.format(Date(epochMillis)).uppercase(Locale.US)
  }

  fun formatDayKey(epochMillis: Long): String {
    val cal = Calendar.getInstance().apply { timeInMillis = epochMillis }
    return "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.MONTH) + 1}-${cal.get(Calendar.DAY_OF_MONTH)}"
  }

  fun formatTime(epochMillis: Long): String = timeFmt.get()!!.format(Date(epochMillis))

  fun formatClock(epochMillis: Long): String = clockFmt.get()!!.format(Date(epochMillis))

  /**
   * Normalizes stored time strings (legacy 24-hour "14:30" / "14:30:05" or 12-hour "2:30 pm") to
   * consistent 12-hour "hh:mm a" format, falling back to [fallbackEpoch] when [rawTime] is blank.
   */
  fun formatDisplayTime(rawTime: String?, fallbackEpoch: Long = 0L): String {
    val cleaned = rawTime?.trim().orEmpty()
    if (cleaned.isNotEmpty()) {
      val normalizedAmPm = cleaned.uppercase(Locale.US).replace(Regex("\\s+"), " ")
      val parsed = runCatching { parse12HmaFmt.get()!!.parse(normalizedAmPm) }.getOrNull()
        ?: runCatching { parse12HmsaFmt.get()!!.parse(normalizedAmPm) }.getOrNull()
        ?: runCatching { parse24HmsFmt.get()!!.parse(cleaned) }.getOrNull()
        ?: runCatching { parse24HmFmt.get()!!.parse(cleaned) }.getOrNull()
      if (parsed != null) return timeFmt.get()!!.format(parsed)
      return cleaned
    }
    return if (fallbackEpoch > 0L) formatTime(fallbackEpoch) else ""
  }

  fun startOfDay(epochMillis: Long): Long {
    val cal = Calendar.getInstance().apply {
      timeInMillis = epochMillis
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }
    return cal.timeInMillis
  }

  fun endOfDay(epochMillis: Long): Long {
    val cal = Calendar.getInstance().apply {
      timeInMillis = epochMillis
      set(Calendar.HOUR_OF_DAY, 23)
      set(Calendar.MINUTE, 59)
      set(Calendar.SECOND, 59)
      set(Calendar.MILLISECOND, 999)
    }
    return cal.timeInMillis
  }

  fun isInDateRange(epochMillis: Long, fromEpoch: Long, toEpoch: Long): Boolean {
    if (epochMillis <= 0L) return false
    val start = if (fromEpoch > 0L) startOfDay(fromEpoch) else Long.MIN_VALUE
    val end = if (toEpoch == Long.MAX_VALUE || toEpoch <= 0L) Long.MAX_VALUE else endOfDay(toEpoch)
    return epochMillis in start..end
  }

  fun daysAgo(days: Int): Long {
    val cal = Calendar.getInstance().apply {
      add(Calendar.DAY_OF_YEAR, -days)
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }
    return cal.timeInMillis
  }

  /**
   * Formats a number using South Asian digit grouping (e.g., 14,09,764 or 1,72,578.64) without leading signs;
   * negative or directional states are conveyed by UI color and labels.
   */
  fun formatSouthAsian(value: Double, decimals: Int = 2, trimTrailingZero: Boolean = true): String {
    if (value.isNaN() || value.isInfinite()) return "0"
    val absVal = abs(value)
    val factor = when (decimals) {
      0 -> 1.0
      1 -> 10.0
      3 -> 1000.0
      else -> 100.0
    }
    val scaled = (absVal * factor).roundToLong()
    val intPart = scaled / factor.toLong()
    val fracPart = scaled % factor.toLong()

    val intStr = intPart.toString()
    val grouped = if (intStr.length <= 3) {
      intStr
    } else {
      val last3 = intStr.takeLast(3)
      val rest = intStr.dropLast(3)
      val restGrouped = rest.reversed().chunked(2).joinToString(",").reversed()
      "$restGrouped,$last3"
    }

    val fracStr = if (decimals == 0) {
      ""
    } else {
      val padded = fracPart.toString().padStart(decimals, '0')
      if (trimTrailingZero) {
        val trimmed = padded.trimEnd('0')
        if (trimmed.isEmpty()) "" else ".$trimmed"
      } else {
        ".$padded"
      }
    }
    return grouped + fracStr
  }

  /**
   * Money text. No "Rs" prefix or +/- sign is added; [showSymbol] is kept only so existing call
   * sites still compile.
   */
  @Suppress("UNUSED_PARAMETER")
  fun formatRs(value: Double, showSymbol: Boolean = true, privacyHidden: Boolean = false): String {
    if (privacyHidden) return "••••"
    return formatSouthAsian(value, decimals = 2, trimTrailingZero = true)
  }

  /**
   * Money text for entries that move money. Signs were removed on request: direction is shown by colour and
   * the In/Out label, so this is "3,00,000" (Pakistani digit grouping, e.g. 1,50,399) for either direction.
   * The [isPlus] argument is kept only so existing call sites keep compiling.
   */
  @Suppress("UNUSED_PARAMETER")
  fun formatSignedRs(value: Double, isPlus: Boolean = true, privacyHidden: Boolean = false): String =
    formatRs(abs(value), true, privacyHidden)

  fun formatKg(value: Double): String {
    return "${formatSouthAsian(value, decimals = 3, trimTrailingZero = true)} kg"
  }

  fun formatQty(value: Double, decimals: Int = 3): String {
    return formatSouthAsian(value, decimals = decimals, trimTrailingZero = true)
  }

  fun parseSafeDouble(raw: String): Double? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.contains('e', ignoreCase = true) || trimmed.contains(' ')) return null
    if (trimmed.count { it == '.' } > 1) return null
    return trimmed.toDoubleOrNull()
  }

  /**
   * An optional leading "+", then only digits, spaces, dashes and
   * parentheses (so "(0300) 1234567" is accepted), with 7 to 15 digits in total.
   */
  fun isValidPhone(phone: String): Boolean {
    // A stored value may hold several numbers ("0300-1234567, 0321-7654321"); each one must be valid.
    val all = PhoneNumbers.split(phone)
    if (all.size > 1) return all.size <= PhoneNumbers.MAX_NUMBERS && all.all { isValidPhone(it) }
    val v = (all.firstOrNull() ?: phone).trim()
    if (v.isEmpty()) return false
    val body = if (v.startsWith("+")) v.substring(1) else v
    if (body.isEmpty() || !body.all { it.isDigit() || it == ' ' || it == '-' || it == '(' || it == ')' }) return false
    return body.count { it.isDigit() } in 7..15
  }

  fun isFutureDate(epochMillis: Long): Boolean {
    return startOfDay(epochMillis) > startOfDay(System.currentTimeMillis())
  }

  fun initials(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
      parts.isEmpty() -> "?"
      parts.size == 1 -> parts[0].take(2).uppercase(Locale.US)
      else -> "${parts.first().first()}${parts.last().first()}".uppercase(Locale.US)
    }
  }
}
