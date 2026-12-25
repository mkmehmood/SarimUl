package com.example.util.format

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

  // A run of digits that may be spaced or dashed ("+92 300 1234567", "(042) 111-222-333"). Line breaks and commas
  // end a run, so numbers on separate lines or in a comma list never run into each other.
  private val phoneRun = Regex("\\+?\\d(?:[ \\t\u00A0\\-().]*\\d)+")

  /** Fewer digits than this is treated as a date, amount or house number rather than a phone number. */
  private const val MIN_EXTRACT_DIGITS = 10
  private const val MAX_DIGITS = 15

  /**
   * Finds the phone numbers in free [text] (a pasted message, a contact card, an address block...), in the order
   * they appear and without duplicates. Pakistani mobiles come back as "0300-1234567" whatever way they were written
   * ("+92 300 1234567", "0092-300-1234567", "03001234567"); other numbers keep their digits (and a leading "+").
   */
  fun extract(text: String?): List<String> {
    if (text.isNullOrBlank()) return emptyList()
    val seen = HashSet<String>()
    val out = ArrayList<String>()
    for (run in phoneRun.findAll(text)) {
      val raw = run.value
      val international = raw.startsWith("+")
      val groups = raw.split(' ', '\t', '\u00A0').map { g -> g.filter { it.isDigit() } }.filter { it.isNotEmpty() }
      val digitsOfRun = groups.joinToString("")
      // A "+" number that is not Pakistani (+1 415 555 2671) is one number, whatever its spacing.
      val numbers = if (international && !digitsOfRun.startsWith("92")) listOf(digitsOfRun) else assemble(groups)
      for (digits in numbers) {
        if (digits.length < MIN_EXTRACT_DIGITS || digits.length > MAX_DIGITS) continue
        val formatted = formatExtracted(digits, international)
        if (seen.add(canonical(formatted).ifEmpty { formatted })) out += formatted
      }
    }
    return out
  }

  /** How many digits a number that starts like [d] normally has, or null when that cannot be told from the start. */
  private fun expectedLength(d: String): Int? = when {
    d.startsWith("0092") -> 14
    d.startsWith("92") -> 12
    d.startsWith("03") -> 11
    d.startsWith("0") -> 11
    d.startsWith("3") -> 10
    else -> null
  }

  /** Joins the space-separated digit groups of one run back into whole numbers ("0300 1234567 0321 7654321" is two). */
  private fun assemble(groups: List<String>): List<String> {
    val numbers = ArrayList<String>()
    var cur = ""
    for (g in groups) {
      if (cur.isEmpty()) {
        cur = g
        continue
      }
      val want = expectedLength(cur)
      // Landlines with an area code ("042 35761234", "042 111 222 333") are 10 to 12 digits, so a "0" number that is not
      // a mobile or a "0092" number is complete from 10 digits and never grows past 12.
      val landline = cur.startsWith("0") && !cur.startsWith("03") && !cur.startsWith("0092")
      val complete = want == null || cur.length >= want || (landline && cur.length >= 10)
      val limit = if (landline) 12 else (want ?: MAX_DIGITS)
      if (!complete && cur.length + g.length <= limit) {
        cur += g
      } else {
        numbers += cur
        cur = g
      }
    }
    if (cur.isNotEmpty()) numbers += cur
    return numbers
  }

  private fun formatExtracted(digits: String, international: Boolean): String {
    val local = when {
      digits.startsWith("0092") -> digits.drop(4)
      digits.startsWith("92") && digits.length == 12 -> digits.drop(2)
      digits.startsWith("0") -> digits.drop(1)
      else -> digits
    }
    if (local.length == 10 && local.startsWith("3")) return "0${local.take(3)}-${local.drop(3)}"
    return if (international) "+$digits" else digits
  }
}
