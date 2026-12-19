package com.example.platform

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

/** Current wall-clock time in milliseconds since the Unix epoch (UTC). */
@OptIn(kotlin.time.ExperimentalTime::class)
fun epochMillis(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

/** Cryptographically secure random bytes. */
expect fun randomBytes(size: Int): ByteArray

/** Random RFC 4122 v4 UUID string (lowercase). */
@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
fun randomUuid(): String = kotlin.uuid.Uuid.random().toString()

/** Unicode NFKC normalization (used for formula/material key deduplication). */
expect fun normalizeNfkc(value: String): String

/** Returns true when [t] represents a network/IO connectivity failure. */
expect fun isIoError(t: Throwable?): Boolean

/** Background dispatcher for blocking IO across Android, Desktop JVM, and iOS. */
val sarimIoDispatcher: CoroutineDispatcher = Dispatchers.IO

/** Platform-appropriate ASCII lowercase helper (avoids Locale.ROOT/Locale.US imports). */
fun String.lowerAscii(): String = buildString(length) {
  for (c in this@lowerAscii) {
    append(if (c in 'A'..'Z') (c + 32) else c)
  }
}

/** Platform-appropriate ASCII uppercase helper (avoids Locale.US imports). */
fun String.upperAscii(): String = buildString(length) {
  for (c in this@upperAscii) {
    append(if (c in 'a'..'z') (c - 32) else c)
  }
}

/** Locale-invariant case-insensitive equality for ASCII keys/emails/tags. */
fun equalsAsciiIgnoreCase(a: String?, b: String?): Boolean {
  if (a === b) return true
  if (a == null || b == null || a.length != b.length) return false
  return a.equals(b, ignoreCase = true)
}
