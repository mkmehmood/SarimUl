package com.example.util.format

/** Shared `toInternationalDigits` phone formatter (Pakistan default). */
fun toInternationalDigits(raw: String?, countryCode: String = "92"): String {
  // With several saved numbers, WhatsApp / SMS / statements go to the primary (first) one.
  var d = PhoneNumbers.primary(raw).filter { it.isDigit() }
  if (d.isEmpty()) return ""
  d = when {
    d.startsWith("00") -> d.drop(2)
    d.startsWith("0") -> countryCode + d.drop(1)
    d.length == 10 && d.startsWith("3") -> countryCode + d
    else -> d
  }
  return if (d.length in 8..15) d else ""
}
