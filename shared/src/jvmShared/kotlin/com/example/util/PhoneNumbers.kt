package com.example.util

/**
 * Several mobile numbers per entity / customer / rep customer.
 *
 * The numbers are stored in the existing single `phone` column / Firestore `phone` field as a comma-separated list
 * ("0300-1234567, 0321-7654321"). The first number is the primary one (used for dial, WhatsApp, SMS and statements),
 * so no schema migration is needed and records written by older app versions (one number) read back unchanged.
 */
object PhoneNumbers {
  const val SEPARATOR = ", "
  const val MAX_NUMBERS = 5

  private val splitter = Regex("[,;\\n]+")

  /** Every non-blank number in [raw], trimmed, in stored order, without duplicates (compared by digits). */
  fun split(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return emptyList()
    val seen = HashSet<String>()
    val out = ArrayList<String>()
    for (part in raw.split(splitter)) {
      val n = part.trim()
      if (n.isEmpty()) continue
      val key = canonical(n).ifEmpty { n }
      if (seen.add(key)) out += n
    }
    return out
  }

  /** Joins numbers back into the stored form, dropping blanks and duplicates. */
  fun join(numbers: List<String>): String = split(numbers.joinToString(",")).joinToString(SEPARATOR)

  /** First (primary) number, or "" when none. */
  fun primary(raw: String?): String = split(raw).firstOrNull().orEmpty()

  /** Digits only, without trunk "0" / "00" prefix or the Pakistan "92" country code, so "0300…" == "+92 300…". */
  fun canonical(number: String?): String {
    var d = (number ?: "").filter { it.isDigit() }
    if (d.isEmpty()) return ""
    if (d.startsWith("00")) d = d.drop(2)
    if (d.startsWith("92") && d.length >= 11) d = d.drop(2)
    else if (d.startsWith("0")) d = d.drop(1)
    return d
  }

  /** True when [incoming] (e.g. the caller id of a phone call) is one of the numbers saved in [stored]. */
  fun matches(stored: String?, incoming: String?): Boolean {
    val inc = canonical(incoming)
    if (inc.length < 7) return false
    return split(stored).any { canonical(it) == inc }
  }

  /** The saved number in [stored] that [incoming] matches (as typed in the record), or "" when none does. */
  fun matching(stored: String?, incoming: String?): String {
    val inc = canonical(incoming)
    if (inc.length < 7) return ""
    return split(stored).firstOrNull { canonical(it) == inc }.orEmpty()
  }

  /** Every number must be individually valid ([SarimFormat.isValidPhone]); an empty list is valid. */
  fun allValid(raw: String?): Boolean = split(raw).all { SarimFormat.isValidPhone(it) }
}
