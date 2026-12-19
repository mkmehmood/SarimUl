package com.example.security

import com.example.platform.PlatformCrypto
import com.example.platform.randomBytes
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Shared cross-platform lock-secret record & PBKDF2-HMAC-SHA512 codec (`commonMain`).
 * Replaces platform-specific `java.security` / `javax.crypto` hashing in Desktop/iOS preferences.
 */
@OptIn(ExperimentalEncodingApi::class)
object SarimLockSecretCodec {
  const val ALGO_PBKDF2_SHA512_V3: String = "pbkdf2_sha512_v3"
  private const val ITERATIONS: Int = 120_000
  private const val KEY_BYTES: Int = 32
  private const val SALT_BYTES: Int = 16

  data class EncodedLockSecret(
    val uid: String,
    val algo: String,
    val saltBase64: String,
    val hashBase64: String,
  )

  fun create(uid: String, secret: String): EncodedLockSecret? {
    if (uid.isBlank() || secret.isEmpty()) return null
    val salt = randomBytes(SALT_BYTES)
    val digest = derive(salt, uid, secret)
    return EncodedLockSecret(
      uid = uid,
      algo = ALGO_PBKDF2_SHA512_V3,
      saltBase64 = Base64.encode(salt),
      hashBase64 = Base64.encode(digest),
    )
  }

  fun verify(
    record: EncodedLockSecret,
    uid: String,
    entered: String,
  ): Boolean {
    if (uid.isBlank() || entered.isEmpty() || record.uid != uid) return false
    if (record.saltBase64.isBlank() || record.hashBase64.isBlank()) return false
    val salt = runCatching { Base64.decode(record.saltBase64) }.getOrNull() ?: return false
    val expected = runCatching { Base64.decode(record.hashBase64) }.getOrNull() ?: return false
    return when (record.algo) {
      ALGO_PBKDF2_SHA512_V3 -> PlatformCrypto.constantTimeEquals(expected, derive(salt, uid, entered))
      else -> false
    }
  }

  fun derive(salt: ByteArray, uid: String, secret: String): ByteArray {
    val chars = (uid + "\u0000" + secret).toCharArray()
    return try {
      PlatformCrypto.pbkdf2HmacSha512(
        password = chars,
        salt = salt,
        iterations = ITERATIONS,
        keyBytes = KEY_BYTES,
      )
    } finally {
      chars.fill('\u0000')
    }
  }

  fun legacySha256(salt: ByteArray, uid: String, secret: String): ByteArray {
    val uidBytes = uid.encodeToByteArray()
    val secretBytes = secret.encodeToByteArray()
    val buf = ByteArray(salt.size + uidBytes.size + 1 + secretBytes.size)
    salt.copyInto(buf, 0)
    uidBytes.copyInto(buf, salt.size)
    buf[salt.size + uidBytes.size] = 0
    secretBytes.copyInto(buf, salt.size + uidBytes.size + 1)
    return PlatformCrypto.sha256(buf)
  }
}
