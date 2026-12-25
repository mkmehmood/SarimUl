package com.example.util.format

import com.example.platform.PlatformTime
import com.example.platform.epochMillis
import com.example.platform.upperAscii
import kotlin.math.abs
import kotlin.math.roundToLong

object SarimFormat {
  private const val PATTERN_DATE_DISPLAY = "dd MMM yyyy"
  private const val PATTERN_DATE_INPUT = "yyyy-MM-dd"
  private const val PATTERN_MONTH_YEAR = "MMM yyyy"
  private const val PATTERN_WEEKDAY = "EEE"
  private const val PATTERN_TIME = "hh:mm a"

  fun formatDate(epochMillis: Long): String {
    return PlatformTime.formatPattern(epochMillis, PATTERN_DATE_DISPLAY).upperAscii()
  }

  fun formatDateFriendly(epochMillis: Long): String {
    return PlatformTime.formatPattern(epochMillis, PATTERN_DATE_DISPLAY)
  }

  fun dateInput(epochMillis: Long): String {
    return PlatformTime.formatPattern(epochMillis, PATTERN_DATE_INPUT)
  }

  /** Parses a yyyy-MM-dd string (as written by [dateInput]); null when blank or malformed. */
  fun parseDateInput(raw: String): Long? {
    if (raw.isBlank()) return null
    return PlatformTime.parsePattern(raw.trim(), PATTERN_DATE_INPUT)
  }

  fun formatMonthYear(epochMillis: Long): String {
    return PlatformTime.formatPattern(epochMillis, PATTERN_MONTH_YEAR).upperAscii()
  }

  fun formatDayNumber(epochMillis: Long): String {
    return PlatformTime.calendarParts(epochMillis).day.toString()
  }

  fun formatWeekday(epochMillis: Long): String {
    return PlatformTime.formatPattern(epochMillis, PATTERN_WEEKDAY).upperAscii()
  }

  fun formatDayKey(epochMillis: Long): String {
    val parts = PlatformTime.calendarParts(epochMillis)
    return "${parts.year}-${parts.month}-${parts.day}"
  }

  fun formatTime(epochMillis: Long): String = PlatformTime.formatPattern(epochMillis, PATTERN_TIME)

  fun formatClock(epochMillis: Long): String = PlatformTime.formatPattern(epochMillis, PATTERN_TIME)

  /**
   * Normalizes stored time strings (legacy 24-hour "14:30" / "14:30:05" or 12-hour "2:30 pm") to
   * consistent 12-hour "hh:mm a" format, falling back to [fallbackEpoch] when [rawTime] is blank.
   */
  fun formatDisplayTime(rawTime: String?, fallbackEpoch: Long = 0L): String {
    val cleaned = rawTime?.trim().orEmpty()
    if (cleaned.isNotEmpty()) {
      val normalizedAmPm = cleaned.upperAscii().replace(Regex("\\s+"), " ")
      val parsed = PlatformTime.parsePattern(normalizedAmPm, "h:mm a", lenient = false)
        ?: PlatformTime.parsePattern(normalizedAmPm, "h:mm:ss a", lenient = false)
        ?: PlatformTime.parsePattern(cleaned, "H:mm:ss", lenient = false)
        ?: PlatformTime.parsePattern(cleaned, "H:mm", lenient = false)
      if (parsed != null) return PlatformTime.formatPattern(parsed, PATTERN_TIME)
      return cleaned
    }
    return if (fallbackEpoch > 0L) formatTime(fallbackEpoch) else ""
  }

  fun startOfDay(epochMillis: Long): Long = PlatformTime.startOfDay(epochMillis)

  fun endOfDay(epochMillis: Long): Long = PlatformTime.endOfDay(epochMillis)

  fun isInDateRange(epochMillis: Long, fromEpoch: Long, toEpoch: Long): Boolean {
    if (epochMillis <= 0L) return false
    val start = if (fromEpoch > 0L) startOfDay(fromEpoch) else Long.MIN_VALUE
    val end = if (toEpoch == Long.MAX_VALUE || toEpoch <= 0L) Long.MAX_VALUE else endOfDay(toEpoch)
    return epochMillis in start..end
  }

  fun daysAgo(days: Int): Long = PlatformTime.addDays(epochMillis(), -days, startOfDayResult = true)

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
    return startOfDay(epochMillis) > startOfDay(epochMillis())
  }

  fun initials(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
      parts.isEmpty() -> "?"
      parts.size == 1 -> parts[0].take(2).upperAscii()
      else -> "${parts.first().first()}${parts.last().first()}".upperAscii()
    }
  }
}
