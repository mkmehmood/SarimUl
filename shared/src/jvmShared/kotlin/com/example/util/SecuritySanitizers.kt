package com.example.util

import java.io.File
import java.net.URI
import java.util.Locale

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

  /**
   * Resolves a flat filename under [directory], failing if the resulting path would leave
   * [directory]'s canonical subtree or contains path separators / traversal tokens.
   */
  fun resolveInsideDir(directory: File, rawFileName: String): File {
    require(rawFileName.isNotBlank()) { "Filename must not be blank" }
    require(!rawFileName.contains('\u0000')) { "Filename contains null byte" }
    require(!rawFileName.contains('/') && !rawFileName.contains('\\')) { "Path separators are not allowed" }
    require(rawFileName != "." && rawFileName != ".." && !rawFileName.contains("..")) {
      "Path traversal tokens are not allowed"
    }
    val parent = directory.canonicalFile
    val child = File(parent, rawFileName).canonicalFile
    val parentPrefix = parent.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
    require(child.path.startsWith(parentPrefix)) { "Resolved path escapes target directory" }
    return child
  }
}

/**
 * Validates external URIs before passing them to Android `ACTION_VIEW` or Desktop `Desktop.browse(...)`,
 * blocking dangerous schemes such as `javascript:`, `file://`, `content://`, or `intent://`.
 */
object SafeExternalUrls {
  private val ALLOWED_WEB_SCHEMES = setOf("https", "http")
  private val ALLOWED_CONTACT_SCHEMES = setOf("tel", "mailto")

  fun parseSafeExternalUri(rawUrl: String): URI? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty() || trimmed.any { it.code < 0x20 || it.code == 0x7f }) return null
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
    return when {
      scheme in ALLOWED_WEB_SCHEMES -> {
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty()) null else uri
      }
      scheme in ALLOWED_CONTACT_SCHEMES -> {
        val ssp = uri.schemeSpecificPart?.trim().orEmpty()
        if (ssp.isEmpty()) null else uri
      }
      else -> null
    }
  }

  /** True when [rawUrl] uses HTTPS, or HTTP exclusively on loopback test servers when allowed. */
  fun isHttpsOrLocalTest(rawUrl: String, allowLoopbackHttp: Boolean = false): Boolean {
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
    if (scheme == "https" && !uri.host.isNullOrBlank()) return true
    if (allowLoopbackHttp && scheme == "http") {
      val host = uri.host?.lowercase(Locale.US) ?: return false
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
 * Restricts directories (`0700`) and files (`0600`) to owner-only access on POSIX and JVM systems,
 * preventing other local users or unprivileged readers from accessing cached databases or sessions.
 */
object OwnerFilePermissions {
  fun restrictDir(dir: File?) {
    if (dir == null) return
    runCatching {
      dir.mkdirs()
      dir.setReadable(false, false)
      dir.setWritable(false, false)
      dir.setExecutable(false, false)
      dir.setReadable(true, true)
      dir.setWritable(true, true)
      dir.setExecutable(true, true)
      applyPosixMode(dir, "rwx------")
    }
  }

  fun restrictFile(file: File?) {
    if (file == null || !file.exists()) return
    runCatching {
      file.setExecutable(false, false)
      file.setReadable(false, false)
      file.setWritable(false, false)
      file.setReadable(true, true)
      file.setWritable(true, true)
      applyPosixMode(file, "rw-------")
    }
  }

  private fun applyPosixMode(target: File, perms: String) {
    // Reflection keeps shared bytecode compatible with Android minSdk 24 while using strict NIO POSIX on Desktop/API 26+.
    runCatching {
      val filesCls = Class.forName("java.nio.file.Files")
      val pathCls = Class.forName("java.nio.file.Path")
      val posixCls = Class.forName("java.nio.file.attribute.PosixFilePermissions")
      val path = File::class.java.getMethod("toPath").invoke(target)
      val permSet = posixCls.getMethod("fromString", String::class.java).invoke(null, perms)
      filesCls.getMethod("setPosixFilePermissions", pathCls, Set::class.java).invoke(null, path, permSet)
    }
  }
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
    return String(out, Charsets.UTF_8)
  }

  /** Helper useful in tests and build tooling; produces deterministic masked arrays. */
  fun encode(plain: String, seed: Long): Pair<IntArray, IntArray> {
    val bytes = plain.toByteArray(Charsets.UTF_8)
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
