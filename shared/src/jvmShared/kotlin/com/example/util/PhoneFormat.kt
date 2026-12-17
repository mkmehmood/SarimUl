package com.example.util

/** Shared port of the web app's `phone-format.js` `toInternationalDigits` (Pakistan default). */
fun toInternationalDigits(raw: String?, countryCode: String = "92"): String {
  var d = (raw ?: "").filter { it.isDigit() }
  if (d.isEmpty()) return ""
  d = when {
    d.startsWith("00") -> d.drop(2)
    d.startsWith("0") -> countryCode + d.drop(1)
    d.length == 10 && d.startsWith("3") -> countryCode + d
    else -> d
  }
  return if (d.length in 8..15) d else ""
}
