package com.example.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSString
import platform.Foundation.precomposedStringWithCompatibilityMapping
import platform.posix.arc4random_buf

@OptIn(ExperimentalForeignApi::class)
actual fun randomBytes(size: Int): ByteArray {
  val out = ByteArray(size.coerceAtLeast(0))
  if (out.isEmpty()) return out
  // Uses Swift-registered SecRandomCopyBytes bridge when available, else Apple kernel CSPRNG arc4random_buf.
  val bridge = IosCryptoRegistry.bridge
  if (bridge != null) return bridge.randomBytes(size)
  out.usePinned { pinned ->
    arc4random_buf(pinned.addressOf(0), out.size.convert())
  }
  return out
}

actual fun normalizeNfkc(value: String): String =
  (value as NSString).precomposedStringWithCompatibilityMapping

actual fun isIoError(t: Throwable?): Boolean {
  val msg = t?.message.orEmpty().lowercase()
  return "network" in msg || "timeout" in msg || "timed out" in msg ||
    "offline" in msg || "unavailable" in msg || "connection" in msg
}
