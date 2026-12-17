package com.example.util

/**
 * Prevents background-resume biometric re-lock from firing immediately when the user leaves the app
 * intentionally for a system picker, share sheet, dialer, or maps app.
 */
object AppLockGuard {
  @Volatile private var suppressUntilMs: Long = 0L

  fun suppressFor(durationMs: Long = 30_000L) {
    val safeMs = durationMs.coerceIn(0L, 120_000L)
    val next = System.currentTimeMillis() + safeMs
    if (next > suppressUntilMs) suppressUntilMs = next
  }

  fun isSuppressed(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs < suppressUntilMs

  fun consumeIfSuppressed(nowMs: Long = System.currentTimeMillis()): Boolean {
    val active = nowMs < suppressUntilMs
    suppressUntilMs = 0L
    return active
  }
}
