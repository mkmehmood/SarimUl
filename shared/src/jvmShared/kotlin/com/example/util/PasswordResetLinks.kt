package com.example.util

import java.net.URLDecoder

/** The pieces of a Firebase password-reset email link the app needs. */
data class PasswordResetLink(val oobCode: String, val continueUrl: String? = null)

/**
 * Reads a Firebase Auth email action link. The plain link is
 * `https://<project>.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=...`; when the reset email is sent
 * with `handleCodeInApp` the same link arrives wrapped as `.../__/auth/links?link=<url-encoded action link>`.
 * Both forms are accepted so tapping the email link can open the app instead of the browser.
 */
object PasswordResetLinks {
  fun parse(url: String?): PasswordResetLink? = parse(url, depth = 0)

  private fun parse(url: String?, depth: Int): PasswordResetLink? {
    val raw = url?.trim().orEmpty()
    if (raw.isEmpty() || depth > 2) return null
    val params = queryParams(raw)
    val nested = params["link"]?.takeIf { it.isNotBlank() }
    if (nested != null) parse(nested, depth + 1)?.let { return it }
    val mode = params["mode"]
    val code = params["oobCode"]
    if (mode.equals("resetPassword", ignoreCase = true) && !code.isNullOrBlank()) {
      return PasswordResetLink(oobCode = code, continueUrl = params["continueUrl"])
    }
    return null
  }

  private fun queryParams(url: String): Map<String, String> {
    val q = url.substringAfter('?', "").substringBefore('#')
    if (q.isEmpty()) return emptyMap()
    val out = LinkedHashMap<String, String>()
    for (pair in q.split('&')) {
      if (pair.isEmpty()) continue
      val k = pair.substringBefore('=')
      val v = pair.substringAfter('=', "")
      val key = runCatching { URLDecoder.decode(k, "UTF-8") }.getOrDefault(k)
      val value = runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
      out.putIfAbsent(key, value)
    }
    return out
  }
}
