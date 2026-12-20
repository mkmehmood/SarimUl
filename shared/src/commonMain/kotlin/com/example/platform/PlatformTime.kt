package com.example.platform

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.offsetAt
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** Local calendar fields (1-based month: Jan = 1, Dec = 12; dayOfWeek: Sun = 1 .. Sat = 7). */
data class CalendarParts(
  val year: Int,
  val month: Int,
  val day: Int,
  val hour24: Int = 0,
  val minute: Int = 0,
  val second: Int = 0,
  val millisecond: Int = 0,
  val dayOfWeek: Int = 1,
)

/**
 * Date/time formatting, parsing and local-calendar math, implemented once in common Kotlin on top of
 * `kotlinx-datetime`, so Android, Desktop and iOS produce identical results.
 *
 * Patterns use the `SimpleDateFormat` letters the app relies on (`y M d E h H m s S a`, quoted literals)
 * with US-English month/day names. Parsing ignores trailing text and, when `lenient`, rolls out-of-range
 * fields over (month 13 -> January next year, day 32 -> next month) like `SimpleDateFormat`.
 */
@OptIn(ExperimentalTime::class)
object PlatformTime {
  private val MONTH_NAMES = listOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
  )
  private val DAY_NAMES = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
  private const val MS_PER_DAY = 86_400_000L

  private fun zone(utc: Boolean): TimeZone = if (utc) TimeZone.UTC else TimeZone.currentSystemDefault()

  private fun localDateTime(epochMillis: Long, tz: TimeZone): LocalDateTime =
    Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(tz)

  /** Case-insensitive check that [raw] contains the first [len] chars of [text] at [pos]. */
  private fun regionEq(raw: String, pos: Int, text: String, len: Int): Boolean =
    pos + len <= raw.length && raw.substring(pos, pos + len).equals(text.substring(0, len), ignoreCase = true)

  private fun pad(value: Int, width: Int): String {
    val s = value.toString()
    return if (s.length >= width) s else "0".repeat(width - s.length) + s
  }

  // ---------------------------------------------------------------------------------------------
  // Pattern tokenizer shared by the formatter and the parser
  // ---------------------------------------------------------------------------------------------

  private sealed interface Token {
    data class Literal(val text: String) : Token
    data class Field(val letter: Char, val count: Int) : Token
  }

  private fun tokenize(pattern: String): List<Token> {
    val out = mutableListOf<Token>()
    var i = 0
    while (i < pattern.length) {
      val c = pattern[i]
      when {
        c == '\'' -> {
          if (i + 1 < pattern.length && pattern[i + 1] == '\'') {
            out += Token.Literal("'")
            i += 2
          } else {
            val sb = StringBuilder()
            i++
            while (i < pattern.length) {
              if (pattern[i] == '\'') {
                if (i + 1 < pattern.length && pattern[i + 1] == '\'') {
                  sb.append('\'')
                  i += 2
                  continue
                }
                break
              }
              sb.append(pattern[i])
              i++
            }
            i++ // closing quote
            out += Token.Literal(sb.toString())
          }
        }
        c in 'a'..'z' || c in 'A'..'Z' -> {
          var j = i
          while (j < pattern.length && pattern[j] == c) j++
          out += Token.Field(c, j - i)
          i = j
        }
        else -> {
          out += Token.Literal(c.toString())
          i++
        }
      }
    }
    return out
  }

  // ---------------------------------------------------------------------------------------------
  // Formatting
  // ---------------------------------------------------------------------------------------------

  fun formatPattern(epochMillis: Long, pattern: String, utc: Boolean = false): String {
    val ldt = localDateTime(epochMillis, zone(utc))
    val sb = StringBuilder()
    for (token in tokenize(pattern)) {
      when (token) {
        is Token.Literal -> sb.append(token.text)
        is Token.Field -> {
          val n = token.count
          when (token.letter) {
            'y' -> sb.append(if (n == 2) pad(ldt.year % 100, 2) else pad(ldt.year, n))
            'M' -> sb.append(
              when {
                n >= 4 -> MONTH_NAMES[ldt.month.ordinal]
                n == 3 -> MONTH_NAMES[ldt.month.ordinal].take(3)
                else -> pad(ldt.month.ordinal + 1, n)
              },
            )
            'd' -> sb.append(pad(ldt.day, n))
            'E' -> {
              val name = DAY_NAMES[ldt.dayOfWeek.isoDayNumber - 1]
              sb.append(if (n >= 4) name else name.take(3))
            }
            'H' -> sb.append(pad(ldt.hour, n))
            'h' -> sb.append(pad(if (ldt.hour % 12 == 0) 12 else ldt.hour % 12, n))
            'm' -> sb.append(pad(ldt.minute, n))
            's' -> sb.append(pad(ldt.second, n))
            'S' -> sb.append(pad(ldt.nanosecond / 1_000_000, n))
            'a' -> sb.append(if (ldt.hour < 12) "AM" else "PM")
            else -> repeat(n) { sb.append(token.letter) }
          }
        }
      }
    }
    return sb.toString()
  }

  // ---------------------------------------------------------------------------------------------
  // Parsing
  // ---------------------------------------------------------------------------------------------

  fun parsePattern(raw: String, pattern: String, utc: Boolean = false, lenient: Boolean = true): Long? {
    var year = 1970
    var month = 1
    var day = 1
    var hour = 0
    var hour12: Int? = null
    var minute = 0
    var second = 0
    var ms = 0
    var pm: Boolean? = null
    var pos = 0

    fun readDigits(): Int? {
      val start = pos
      while (pos < raw.length && raw[pos] in '0'..'9') pos++
      if (pos == start || pos - start > 9) return null
      return raw.substring(start, pos).toInt()
    }

    for (token in tokenize(pattern)) {
      when (token) {
        is Token.Literal -> {
          if (!raw.startsWith(token.text, pos)) return null
          pos += token.text.length
        }
        is Token.Field -> when (token.letter) {
          'y' -> {
            val start = pos
            val v = readDigits() ?: return null
            year = if (token.count == 2 && pos - start == 2) 2000 + v else v
          }
          'M' -> if (token.count >= 3) {
            val idx = MONTH_NAMES.indexOfFirst { full ->
              regionEq(raw, pos, full, full.length)
            }
            if (idx >= 0) {
              month = idx + 1
              pos += MONTH_NAMES[idx].length
            } else {
              val short = MONTH_NAMES.indexOfFirst { full ->
                regionEq(raw, pos, full, 3)
              }
              if (short < 0) return null
              month = short + 1
              pos += 3
            }
          } else {
            month = readDigits() ?: return null
          }
          'd' -> day = readDigits() ?: return null
          'H' -> hour = readDigits() ?: return null
          'h' -> hour12 = readDigits() ?: return null
          'm' -> minute = readDigits() ?: return null
          's' -> second = readDigits() ?: return null
          'S' -> ms = readDigits() ?: return null
          'a' -> when {
            regionEq(raw, pos, "AM", 2) -> {
              pm = false
              pos += 2
            }
            regionEq(raw, pos, "PM", 2) -> {
              pm = true
              pos += 2
            }
            else -> return null
          }
          'E' -> {
            val idx = DAY_NAMES.indexOfFirst { full ->
              regionEq(raw, pos, full, full.length)
            }
            if (idx >= 0) {
              pos += DAY_NAMES[idx].length
            } else {
              val short = DAY_NAMES.indexOfFirst { full ->
                regionEq(raw, pos, full, 3)
              }
              if (short < 0) return null
              pos += 3
            }
          }
          else -> return null
        }
      }
    }

    val h12 = hour12
    if (h12 != null) {
      hour = (h12 % 12) + if (pm == true) 12 else 0
    }
    if (!lenient) {
      if (month !in 1..12) return null
      if (day !in 1..daysInMonth(year, month)) return null
      if (h12 != null && h12 !in 1..12) return null
      if (h12 == null && hour !in 0..23) return null
      if (minute !in 0..59 || second !in 0..59 || ms !in 0..999) return null
    }
    return runCatching { epochOf(year, month, day, hour, minute, second, ms, zone(utc)) }.getOrNull()
  }

  private val isoInstantRegex = Regex(
    """^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,9}))?(Z|[+-]\d{2}:?\d{2})$""",
  )

  fun parseIsoInstant(raw: String): Long? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val match = isoInstantRegex.matchEntire(trimmed)
      ?: return parsePattern(trimmed, "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", utc = true, lenient = false)
        ?: parsePattern(trimmed, "yyyy-MM-dd'T'HH:mm:ss'Z'", utc = true, lenient = false)
    val year = match.groupValues[1].toInt()
    val month = match.groupValues[2].toInt()
    val day = match.groupValues[3].toInt()
    val hour = match.groupValues[4].toInt()
    val minute = match.groupValues[5].toInt()
    val second = match.groupValues[6].toInt()
    val fracRaw = match.groupValues[7]
    val ms = if (fracRaw.isEmpty()) 0 else fracRaw.padEnd(3, '0').take(3).toInt()
    val tzRaw = match.groupValues[8]
    val offsetMs = if (tzRaw == "Z") {
      0L
    } else {
      val sign = if (tzRaw[0] == '-') -1L else 1L
      val digits = tzRaw.substring(1).replace(":", "")
      val offH = digits.substring(0, 2).toLong()
      val offM = digits.substring(2, 4).toLong()
      if (offH > 18L || offM > 59L) return null
      sign * ((offH * 60L + offM) * 60_000L)
    }
    if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
    if (day > daysInMonth(year, month)) return null
    val utcMillis = runCatching { epochOf(year, month, day, hour, minute, second, ms, TimeZone.UTC) }.getOrNull()
      ?: return null
    return utcMillis - offsetMs
  }

  fun utcIsoString(epochMillis: Long): String =
    formatPattern(epochMillis, "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", utc = true)

  // ---------------------------------------------------------------------------------------------
  // Calendar math
  // ---------------------------------------------------------------------------------------------

  /**
   * Epoch millis of the wall-clock fields in [tz]. Out-of-range fields roll over like a lenient
   * `java.util.Calendar` (month 13 -> next January, day 0 -> last day of previous month, hour 25 -> next day).
   */
  private fun epochOf(
    year: Int,
    month: Int,
    day: Int,
    hour: Int,
    minute: Int,
    second: Int,
    millisecond: Int,
    tz: TimeZone,
  ): Long {
    val date = LocalDate(year, 1, 1)
      .plus(month - 1, DateTimeUnit.MONTH)
      .plus(day - 1, DateTimeUnit.DAY)
    val msOfDay = (((hour.toLong() * 60L + minute) * 60L + second) * 1000L) + millisecond
    val dayShift = msOfDay.floorDiv(MS_PER_DAY)
    val rem = msOfDay - dayShift * MS_PER_DAY
    val shifted = date.plus(dayShift.toInt(), DateTimeUnit.DAY)
    val ldt = LocalDateTime(shifted, LocalTime.fromMillisecondOfDay(rem.toInt()))
    return ldt.toInstant(tz).toEpochMilliseconds()
  }

  fun startOfDay(epochMillis: Long): Long {
    val tz = zone(false)
    return localDateTime(epochMillis, tz).date.atStartOfDayIn(tz).toEpochMilliseconds()
  }

  fun endOfDay(epochMillis: Long): Long {
    val tz = zone(false)
    val date = localDateTime(epochMillis, tz).date
    return LocalDateTime(date, LocalTime(23, 59, 59, 999_000_000)).toInstant(tz).toEpochMilliseconds()
  }

  fun calendarParts(epochMillis: Long, utc: Boolean = false): CalendarParts {
    val ldt = localDateTime(epochMillis, zone(utc))
    return CalendarParts(
      year = ldt.year,
      month = ldt.month.ordinal + 1,
      day = ldt.day,
      hour24 = ldt.hour,
      minute = ldt.minute,
      second = ldt.second,
      millisecond = ldt.nanosecond / 1_000_000,
      dayOfWeek = ldt.dayOfWeek.isoDayNumber % 7 + 1,
    )
  }

  fun epochFromParts(
    year: Int,
    month: Int,
    day: Int,
    hour24: Int = 0,
    minute: Int = 0,
    second: Int = 0,
    millisecond: Int = 0,
    utc: Boolean = false,
  ): Long = epochOf(year, month, day, hour24, minute, second, millisecond, zone(utc))

  fun addDays(epochMillis: Long, days: Int, startOfDayResult: Boolean = false): Long {
    val tz = zone(false)
    val shifted = Instant.fromEpochMilliseconds(epochMillis).plus(days, DateTimeUnit.DAY, tz).toEpochMilliseconds()
    return if (startOfDayResult) startOfDay(shifted) else shifted
  }

  fun addMonths(epochMillis: Long, months: Int): Long {
    val tz = zone(false)
    return Instant.fromEpochMilliseconds(epochMillis).plus(months, DateTimeUnit.MONTH, tz).toEpochMilliseconds()
  }

  fun daysInMonth(year: Int, month: Int): Int {
    // Month arguments outside 1..12 roll over like a lenient Calendar.
    val y = year + (month - 1).floorDiv(12)
    val m = (month - 1).mod(12) + 1
    val leap = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0
    return when (m) {
      2 -> if (leap) 29 else 28
      4, 6, 9, 11 -> 30
      else -> 31
    }
  }

  fun dayOfWeek(epochMillis: Long): Int =
    localDateTime(epochMillis, zone(false)).dayOfWeek.isoDayNumber % 7 + 1

  fun zoneOffsetMillis(epochMillis: Long): Long =
    zone(false).offsetAt(Instant.fromEpochMilliseconds(epochMillis)).totalSeconds * 1000L
}
