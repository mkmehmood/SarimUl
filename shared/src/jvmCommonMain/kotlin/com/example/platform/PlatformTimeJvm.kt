package com.example.platform

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

actual object PlatformTime {
  private val utcTz: TimeZone = TimeZone.getTimeZone("UTC")
  private val isoFmt = ThreadLocal.withInitial {
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = utcTz }
  }

  actual fun formatPattern(epochMillis: Long, pattern: String, utc: Boolean): String {
    val sdf = SimpleDateFormat(pattern, Locale.US)
    if (utc) sdf.timeZone = utcTz
    return sdf.format(Date(epochMillis))
  }

  actual fun parsePattern(raw: String, pattern: String, utc: Boolean, lenient: Boolean): Long? = runCatching {
    val sdf = SimpleDateFormat(pattern, Locale.US).apply {
      isLenient = lenient
      if (utc) timeZone = utcTz
    }
    sdf.parse(raw)?.time
  }.getOrNull()

  private val isoInstantRegex = Regex(
    """^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,9}))?(Z|[+-]\d{2}:?\d{2})$""",
  )

  actual fun parseIsoInstant(raw: String): Long? {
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
    val cal = Calendar.getInstance(utcTz).apply {
      isLenient = false
      clear()
      set(year, month - 1, day, hour, minute, second)
      set(Calendar.MILLISECOND, ms)
    }
    return runCatching { cal.timeInMillis - offsetMs }.getOrNull()
  }

  actual fun utcIsoString(epochMillis: Long): String =
    isoFmt.get()!!.format(Date(epochMillis))

  actual fun startOfDay(epochMillis: Long): Long {
    val cal = Calendar.getInstance().apply {
      timeInMillis = epochMillis
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }
    return cal.timeInMillis
  }

  actual fun endOfDay(epochMillis: Long): Long {
    val cal = Calendar.getInstance().apply {
      timeInMillis = epochMillis
      set(Calendar.HOUR_OF_DAY, 23)
      set(Calendar.MINUTE, 59)
      set(Calendar.SECOND, 59)
      set(Calendar.MILLISECOND, 999)
    }
    return cal.timeInMillis
  }

  actual fun calendarParts(epochMillis: Long, utc: Boolean): CalendarParts {
    val cal = if (utc) Calendar.getInstance(utcTz) else Calendar.getInstance()
    cal.timeInMillis = epochMillis
    return CalendarParts(
      year = cal.get(Calendar.YEAR),
      month = cal.get(Calendar.MONTH) + 1,
      day = cal.get(Calendar.DAY_OF_MONTH),
      hour24 = cal.get(Calendar.HOUR_OF_DAY),
      minute = cal.get(Calendar.MINUTE),
      second = cal.get(Calendar.SECOND),
      millisecond = cal.get(Calendar.MILLISECOND),
      dayOfWeek = cal.get(Calendar.DAY_OF_WEEK),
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
    val cal = if (utc) Calendar.getInstance(utcTz) else Calendar.getInstance()
    cal.set(Calendar.YEAR, year)
    cal.set(Calendar.MONTH, month - 1)
    cal.set(Calendar.DAY_OF_MONTH, day)
    cal.set(Calendar.HOUR_OF_DAY, hour24)
    cal.set(Calendar.MINUTE, minute)
    cal.set(Calendar.SECOND, second)
    cal.set(Calendar.MILLISECOND, millisecond)
    return cal.timeInMillis
  }

  actual fun addDays(epochMillis: Long, days: Int, startOfDayResult: Boolean): Long {
    val cal = Calendar.getInstance().apply {
      timeInMillis = epochMillis
      add(Calendar.DAY_OF_YEAR, days)
      if (startOfDayResult) {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
      }
    }
    return cal.timeInMillis
  }

  actual fun addMonths(epochMillis: Long, months: Int): Long {
    val cal = Calendar.getInstance().apply {
      timeInMillis = epochMillis
      add(Calendar.MONTH, months)
    }
    return cal.timeInMillis
  }

  actual fun daysInMonth(year: Int, month: Int): Int {
    val cal = Calendar.getInstance().apply {
      set(Calendar.YEAR, year)
      set(Calendar.MONTH, month - 1)
      set(Calendar.DAY_OF_MONTH, 1)
    }
    return cal.getActualMaximum(Calendar.DAY_OF_MONTH)
  }

  actual fun dayOfWeek(epochMillis: Long): Int {
    val cal = Calendar.getInstance().apply { timeInMillis = epochMillis }
    return cal.get(Calendar.DAY_OF_WEEK)
  }

  actual fun zoneOffsetMillis(epochMillis: Long): Long =
    TimeZone.getDefault().getOffset(epochMillis).toLong()
}
