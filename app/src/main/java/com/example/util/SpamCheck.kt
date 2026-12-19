package com.example.util

import android.content.Context
import android.telephony.TelephonyManager
import io.michaelrocks.libphonenumber.android.NumberParseException
import io.michaelrocks.libphonenumber.android.PhoneNumberUtil
import io.michaelrocks.libphonenumber.android.PhoneNumberUtil.PhoneNumberType
import java.util.Locale

/**
 * On-device spam check for callers that are not saved accounts. No network and no account data leaves the phone.
 *
 * - Numbers the user blocked (rejected outright by [CallerScreeningService] when Sarim holds the call-screening role).
 * - Google's libphonenumber (Apache-2.0) flags numbers that cannot be real (spoofed / malformed) and number types that
 *   are mostly used for unsolicited calls: premium-rate, shared-cost and internet (VoIP) lines.
 *
 * libphonenumber is a number-format library, not a crowd-sourced spam database, so this is a warning, never a verdict;
 * nothing is blocked unless the user taps "Block number".
 */
object SpamCheck {
  data class Verdict(val reason: String, val blocked: Boolean = false)

  private const val PREFS = "sarim_spam"
  private const val KEY_BLOCKED = "blocked"
  private val lock = Any()

  fun isBlocked(context: Context, number: String): Boolean {
    val key = PhoneNumbers.canonical(number)
    if (key.isEmpty()) return false
    return key in blockedSet(context)
  }

  fun block(context: Context, number: String) {
    val key = PhoneNumbers.canonical(number)
    if (key.isEmpty()) return
    synchronized(lock) {
      val next = blockedSet(context) + key
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet(KEY_BLOCKED, next).apply()
    }
  }

  fun unblock(context: Context, number: String) {
    val key = PhoneNumbers.canonical(number)
    synchronized(lock) {
      val next = blockedSet(context) - key
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet(KEY_BLOCKED, next).apply()
    }
  }

  private fun blockedSet(context: Context): Set<String> =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY_BLOCKED, emptySet())?.toSet().orEmpty()

  /** Null when nothing looks suspicious. */
  fun assess(context: Context, number: String): Verdict? {
    if (number.isBlank()) return null
    if (isBlocked(context, number)) return Verdict("You blocked this number.", blocked = true)
    return runCatching {
      val util = PhoneNumberUtil.createInstance(context.applicationContext)
      val parsed = try {
        util.parse(number, defaultRegion(context))
      } catch (_: NumberParseException) {
        return Verdict("This is not a valid phone number format, which is common with spoofed calls.")
      }
      if (!util.isPossibleNumber(parsed)) {
        return Verdict("This number does not look like a real phone number, which is common with spoofed calls.")
      }
      when (util.getNumberType(parsed)) {
        PhoneNumberType.PREMIUM_RATE -> Verdict("Premium-rate number: calling back can be expensive.")
        PhoneNumberType.SHARED_COST -> Verdict("Shared-cost number, often used by telemarketing.")
        PhoneNumberType.VOIP -> Verdict("Internet (VoIP) number, often used for robocalls and telemarketing.")
        else -> null
      }
    }.getOrNull()
  }

  private fun defaultRegion(context: Context): String {
    val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    val iso = tm?.networkCountryIso?.takeIf { it.isNotBlank() } ?: tm?.simCountryIso?.takeIf { it.isNotBlank() }
    return (iso ?: "pk").uppercase(Locale.ROOT)
  }
}
