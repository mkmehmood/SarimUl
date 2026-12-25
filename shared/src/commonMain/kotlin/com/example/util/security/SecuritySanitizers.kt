package com.example.util.security

import com.example.platform.SarimUri
import com.example.platform.lowerAscii

/**
 * Path-confinement and filename sanitization helpers preventing directory traversal
 * (`../`, `..\\`, null bytes, or nested path separators) across file exports and updates.
 */
object SafeFileNames {
  private val UNSAFE_CHARS = Regex("[^A-Za-z0-9._\\-]")

  /** Returns a flat, single-segment filename safe for creation inside a target directory. */
  fun sanitizeFileName(raw: String, fallback: String = "file.bin"): String {
    val cleaned = raw
      .replace('\u0000', '_')
      .substringAfterLast('/')
      .substringAfterLast('\\')
      .trim()
      .replace(UNSAFE_CHARS, "_")
      .trimStart('.')
    return when {
      cleaned.isBlank() || cleaned == "." || cleaned == ".." -> fallback
      else -> cleaned.take(120)
    }
  }
}

/**
 * Validates external URIs before passing them to Android `ACTION_VIEW`, Desktop `Desktop.browse(...)`,
 * or iOS `UIApplication.shared.open`, blocking dangerous schemes such as `javascript:`, `file://`,
 * `content://`, or `intent://`.
 */
object SafeExternalUrls {
  private val ALLOWED_WEB_SCHEMES = setOf("https", "http")
  private val ALLOWED_CONTACT_SCHEMES = setOf("tel", "mailto")

  fun parseSafeExternalUri(rawUrl: String): SarimUri? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty() || trimmed.any { it.code < 0x20 || it.code == 0x7f }) return null
    val uri = SarimUri.parse(trimmed) ?: return null
    val scheme = uri.scheme?.lowerAscii() ?: return null
    return when {
      scheme in ALLOWED_WEB_SCHEMES -> {
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty()) null else uri
      }
      scheme in ALLOWED_CONTACT_SCHEMES -> {
        val ssp = uri.schemeSpecificPart.trim()
        if (ssp.isEmpty()) null else uri
      }
      else -> null
    }
  }

  /** True when [rawUrl] uses HTTPS, or HTTP exclusively on loopback test servers when allowed. */
  fun isHttpsOrLocalTest(rawUrl: String, allowLoopbackHttp: Boolean = false): Boolean {
    val uri = SarimUri.parse(rawUrl.trim()) ?: return false
    val scheme = uri.scheme?.lowerAscii() ?: return false
    if (scheme == "https" && !uri.host.isNullOrBlank()) return true
    if (allowLoopbackHttp && scheme == "http") {
      val host = uri.host?.lowerAscii() ?: return false
      return host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"
    }
    return false
  }
}

/**
 * Redacts PII, bearer tokens, API keys, and account identifiers before writing diagnostic logs.
 */
object SensitiveRedactor {
  private val EMAIL_REGEX = Regex("""([A-Za-z0-9._%+\-])[A-Za-z0-9._%+\-]*@([A-Za-z0-9.\-]+\.[A-Za-z]{2,})""")
  private val BEARER_REGEX = Regex("""(?i)(Bearer\s+)[A-Za-z0-9._\-+/=]+""")
  private val KEY_PARAM_REGEX = Regex("""(?i)([?&](?:key|token|oobCode|access_token|refresh_token)=)[^&\s]+""")

  fun redactEmail(email: String?): String {
    val trimmed = email?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    val at = trimmed.indexOf('@')
    if (at <= 0) return "***"
    val domain = trimmed.substring(at + 1)
    return "${trimmed[0]}***@$domain"
  }

  fun redactUid(uid: String?): String {
    val trimmed = uid?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    return if (trimmed.length <= 6) "***" else "${trimmed.take(3)}…${trimmed.takeLast(3)}"
  }

  fun sanitizeLogMessage(raw: String): String =
    raw
      .replace(BEARER_REGEX, "$1[REDACTED]")
      .replace(KEY_PARAM_REGEX, "$1[REDACTED]")
      .replace(EMAIL_REGEX) { m -> "${m.groupValues[1]}***@${m.groupValues[2]}" }
}

/**
 * Reconstructs build-time XOR-masked UTF-8 configuration values so casual `strings` / dex inspection
 * does not surface raw identifiers, update tokens, or pinned fingerprints directly.
 */
object SecretObfuscator {
  fun decode(masked: IntArray, mask: IntArray): String {
    if (masked.isEmpty() || masked.size != mask.size) return ""
    val out = ByteArray(masked.size)
    for (i in masked.indices) {
      out[i] = ((masked[i] xor mask[i]) and 0xFF).toByte()
    }
    return out.decodeToString()
  }

  /** Helper useful in tests and build tooling; produces deterministic masked arrays. */
  fun encode(plain: String, seed: Long): Pair<IntArray, IntArray> {
    val bytes = plain.encodeToByteArray()
    val masked = IntArray(bytes.size)
    val mask = IntArray(bytes.size)
    var state = seed xor -0x61c8864680b583ebL
    for (i in bytes.indices) {
      state = state * 6364136223846793005L + 1442695040888963407L
      val k = ((state ushr 24) and 0xFF).toInt() xor ((i * 37 + 0x5A) and 0xFF)
      mask[i] = k
      masked[i] = (bytes[i].toInt() and 0xFF) xor k
    }
    return masked to mask
  }
}
