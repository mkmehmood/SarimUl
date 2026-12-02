package com.example.util

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** The pieces of a Firebase password-reset email link the app needs. */
data class PasswordResetLink(
  val oobCode: String,
  val emailHint: String? = null,
  val continueUrl: String? = null,
  val sourceUrl: String = "",
)

/**
 * Reads a Firebase Auth email action link. Accepts:
 * - Standard `/__/auth/action?mode=resetPassword&oobCode=...`
 * - Wrapped App Links `/__/auth/links?link=<url-encoded action link>` (plus `deep_link_id` / `continueUrl`)
 * - Dedicated `/reset-password?oobCode=...`
 * - Custom scheme `sarim://auth` or `sarim://reset-password`
 * on trusted Firebase Hosting domains (`calculator-fabd3.firebaseapp.com`, `calculator-fabd3.web.app`).
 */
object PasswordResetLinks {
  val ALLOWED_WEB_HOSTS = setOf(
    "gull-and-zubair-3207d.firebaseapp.com",
    "gull-and-zubair-3207d.web.app",
    "calculator-fabd3.firebaseapp.com",
    "calculator-fabd3.web.app",
  )

  private const val CUSTOM_SCHEME = "sarim"
  private val ALLOWED_CUSTOM_HOSTS = setOf("auth", "reset-password")
  private val NESTED_LINK_PARAMS = listOf("link", "deep_link_id", "continueUrl")

  fun parse(url: String?): PasswordResetLink? = parse(url, depth = 0)

  private fun parse(url: String?, depth: Int): PasswordResetLink? {
    val raw = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (depth > 2) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase()?.trim().orEmpty()
    val host = uri.host?.lowercase()?.trim().orEmpty()
    val path = uri.path?.lowercase()?.trim().orEmpty()

    val trustedOrigin = when (scheme) {
      "https" -> host in ALLOWED_WEB_HOSTS
      CUSTOM_SCHEME -> host in ALLOWED_CUSTOM_HOSTS
      else -> false
    }
    if (!trustedOrigin) return null

    val params = queryParams(uri.rawQuery)

    for (key in NESTED_LINK_PARAMS) {
      val nested = params[key]?.takeIf { it.isNotBlank() } ?: continue
      parse(nested, depth + 1)?.let { return it }
    }

    val oobCode = params["oobCode"]?.trim().orEmpty()
    val mode = params["mode"]?.trim().orEmpty()
    val isDedicatedResetRoute =
      path.endsWith("/reset-password") || (scheme == CUSTOM_SCHEME && host == "reset-password")
    val modeAllowed = mode.equals("resetPassword", ignoreCase = true) || (mode.isEmpty() && isDedicatedResetRoute)

    if (oobCode.isNotEmpty() && modeAllowed && isValidOobCode(oobCode)) {
      val emailHint = params["email"]?.trim()?.takeIf { it.contains('@') }
      val continueUrl = params["continueUrl"]?.trim()?.takeIf { it.isNotBlank() }
      return PasswordResetLink(
        oobCode = oobCode,
        emailHint = emailHint,
        continueUrl = continueUrl,
        sourceUrl = raw,
      )
    }
    return null
  }

  private fun isValidOobCode(code: String): Boolean {
    if (code.length !in 6..512) return false
    return code.all { ch -> !ch.isISOControl() && !ch.isWhitespace() }
  }

  private fun queryParams(rawQuery: String?): Map<String, String> {
    val q = rawQuery?.trim().orEmpty()
    if (q.isEmpty()) return emptyMap()
    val out = LinkedHashMap<String, String>()
    for (pair in q.split('&')) {
      if (pair.isEmpty()) continue
      val eq = pair.indexOf('=')
      val k = if (eq >= 0) pair.substring(0, eq) else pair
      val v = if (eq >= 0) pair.substring(eq + 1) else ""
      val key = runCatching { URLDecoder.decode(k, StandardCharsets.UTF_8.name()) }.getOrNull() ?: continue
      val value = runCatching { URLDecoder.decode(v, StandardCharsets.UTF_8.name()) }.getOrDefault(v)
      if (key.isNotEmpty()) out.putIfAbsent(key, value)
    }
    return out
  }
}
