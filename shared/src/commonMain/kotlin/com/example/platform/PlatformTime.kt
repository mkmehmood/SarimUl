package com.example.platform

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
 * Date/time formatting and local-calendar math backed by:
 * - Android / Desktop JVM: SimpleDateFormat / Calendar / TimeZone (exact parity with existing behavior).
 * - iOS: NSDateFormatter / NSCalendar / NSTimeZone.
 */
expect object PlatformTime {
  fun formatPattern(epochMillis: Long, pattern: String, utc: Boolean = false): String
  fun parsePattern(raw: String, pattern: String, utc: Boolean = false, lenient: Boolean = true): Long?
  fun parseIsoInstant(raw: String): Long?
  fun utcIsoString(epochMillis: Long): String
  fun startOfDay(epochMillis: Long): Long
  fun endOfDay(epochMillis: Long): Long
  fun calendarParts(epochMillis: Long, utc: Boolean = false): CalendarParts
  fun epochFromParts(
    year: Int,
    month: Int,
    day: Int,
    hour24: Int = 0,
    minute: Int = 0,
    second: Int = 0,
    millisecond: Int = 0,
    utc: Boolean = false,
  ): Long
  fun addDays(epochMillis: Long, days: Int, startOfDayResult: Boolean = false): Long
  fun addMonths(epochMillis: Long, months: Int): Long
  fun daysInMonth(year: Int, month: Int): Int
  fun dayOfWeek(epochMillis: Long): Int
  fun zoneOffsetMillis(epochMillis: Long): Long
}
