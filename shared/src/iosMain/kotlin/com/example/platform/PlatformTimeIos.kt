package com.example.platform

import kotlin.math.floor
import kotlin.math.roundToLong
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitNanosecond
import platform.Foundation.NSCalendarUnitSecond
import platform.Foundation.NSCalendarUnitWeekday
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.NSDateComponents
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localTimeZone
import platform.Foundation.secondsFromGMTForDate
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.timeZoneWithName

actual object PlatformTime {
  private val enUsPosix = NSLocale(localeIdentifier = "en_US_POSIX")
  private val utcZone: NSTimeZone = NSTimeZone.timeZoneWithName("UTC") ?: NSTimeZone.localTimeZone

  private fun gregorian(utc: Boolean): NSCalendar {
    val cal = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
    cal.timeZone = if (utc) utcZone else NSTimeZone.localTimeZone
    return cal
  }

  private fun dateOf(ms: Long): NSDate = NSDate.dateWithTimeIntervalSince1970(ms / 1000.0)

  private fun formatter(pattern: String, utc: Boolean): NSDateFormatter = NSDateFormatter().apply {
    locale = enUsPosix
    dateFormat = pattern
    timeZone = if (utc) utcZone else NSTimeZone.localTimeZone
  }

  actual fun formatPattern(epochMillis: Long, pattern: String, utc: Boolean): String =
    formatter(pattern, utc).stringFromDate(dateOf(epochMillis))

  actual fun parsePattern(raw: String, pattern: String, utc: Boolean, lenient: Boolean): Long? {
    val fmt = formatter(pattern, utc)
    fmt.lenient = lenient
    val date = fmt.dateFromString(raw) ?: return null
    return (date.timeIntervalSince1970 * 1000.0).roundToLong()
  }

  actual fun parseIsoInstant(raw: String): Long? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    return parsePattern(trimmed, "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", utc = true, lenient = false)
      ?: parsePattern(trimmed, "yyyy-MM-dd'T'HH:mm:ss'Z'", utc = true, lenient = false)
      ?: parsePattern(trimmed, "yyyy-MM-dd'T'HH:mm:ss.SSSXXXXX", utc = true, lenient = false)
      ?: parsePattern(trimmed, "yyyy-MM-dd'T'HH:mm:ssXXXXX", utc = true, lenient = false)
  }

  actual fun utcIsoString(epochMillis: Long): String =
    formatPattern(epochMillis, "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", utc = true)

  actual fun startOfDay(epochMillis: Long): Long {
    val cal = gregorian(utc = false)
    val start = cal.startOfDayForDate(dateOf(epochMillis))
    return (start.timeIntervalSince1970 * 1000.0).roundToLong()
  }

  actual fun endOfDay(epochMillis: Long): Long {
    val p = calendarParts(epochMillis, utc = false)
    return epochFromParts(p.year, p.month, p.day, hour24 = 23, minute = 59, second = 59, millisecond = 999, utc = false)
  }

  actual fun calendarParts(epochMillis: Long, utc: Boolean): CalendarParts {
    val cal = gregorian(utc)
    val units = NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay or
      NSCalendarUnitHour or NSCalendarUnitMinute or NSCalendarUnitSecond or
      NSCalendarUnitNanosecond or NSCalendarUnitWeekday
    val c = cal.components(units, fromDate = dateOf(epochMillis))
    val ms = floor(c.nanosecond / 1_000_000.0).toInt().coerceIn(0, 999)
    return CalendarParts(
      year = c.year.toInt(),
      month = c.month.toInt(),
      day = c.day.toInt(),
      hour24 = c.hour.toInt(),
      minute = c.minute.toInt(),
      second = c.second.toInt(),
      millisecond = ms,
      dayOfWeek = c.weekday.toInt(),
    )
  }

  actual fun epochFromParts(
    year: Int,
    month: Int,
    day: Int,
    hour24: Int,
    minute: Int,
    second: Int,
    millisecond: Int,
    utc: Boolean,
  ): Long {
    val cal = gregorian(utc)
    val c = NSDateComponents().apply {
      this.year = year.toLong()
      this.month = month.toLong()
      this.day = day.toLong()
      this.hour = hour24.toLong()
      this.minute = minute.toLong()
      this.second = second.toLong()
      this.nanosecond = millisecond.toLong() * 1_000_000L
    }
    val date = cal.dateFromComponents(c) ?: return 0L
    return (date.timeIntervalSince1970 * 1000.0).roundToLong()
  }

  actual fun addDays(epochMillis: Long, days: Int, startOfDayResult: Boolean): Long {
    val cal = gregorian(utc = false)
    val delta = NSDateComponents().apply { day = days.toLong() }
    val next = cal.dateByAddingComponents(delta, toDate = dateOf(epochMillis), options = 0uL) ?: return epochMillis
    val nextMs = (next.timeIntervalSince1970 * 1000.0).roundToLong()
    return if (startOfDayResult) startOfDay(nextMs) else nextMs
  }

  actual fun addMonths(epochMillis: Long, months: Int): Long {
    val cal = gregorian(utc = false)
    val delta = NSDateComponents().apply { month = months.toLong() }
    val next = cal.dateByAddingComponents(delta, toDate = dateOf(epochMillis), options = 0uL) ?: return epochMillis
    return (next.timeIntervalSince1970 * 1000.0).roundToLong()
  }

  @OptIn(ExperimentalForeignApi::class)
  actual fun daysInMonth(year: Int, month: Int): Int {
    val cal = gregorian(utc = false)
    val first = NSDateComponents().apply {
      this.year = year.toLong()
      this.month = month.toLong()
      this.day = 1L
    }
    val date = cal.dateFromComponents(first) ?: return 30
    return cal.rangeOfUnit(NSCalendarUnitDay, inUnit = NSCalendarUnitMonth, forDate = date).useContents { length.toInt() }
  }

  actual fun dayOfWeek(epochMillis: Long): Int = calendarParts(epochMillis, utc = false).dayOfWeek

  actual fun zoneOffsetMillis(epochMillis: Long): Long =
    NSTimeZone.localTimeZone.secondsFromGMTForDate(dateOf(epochMillis)) * 1000L
}
