package com.example.data.backup

import com.example.platform.PlatformCrypto
import com.example.platform.lowerAscii
import com.example.platform.randomBytes

/** Error codes: WRONG_ACCOUNT, WRONG_CREDENTIALS, INVALID_FORMAT. */
class BackupCryptoException(val code: String) : Exception(code)

/**
 * `.gznd` v4 container, byte-compatible with existing backups:
 *
 *   "GZND_ENC_V4" (11) | SHA-256(uid) (32) | salt (32) | iv (12) | AES-256-GCM ciphertext+tag
 *
 * Key = PBKDF2-HMAC-SHA512(email.lowercase().trim() + ":" + password + ":" + uid, salt, 210000 iterations, 256 bit).
 */
object SarimBackupCrypto {
  private val MAGIC_V4 = "GZND_ENC_V4".encodeToByteArray()
  private const val SALT_LEN = 32
  private const val IV_LEN = 12
  private const val UID_HASH_LEN = 32
  private const val PBKDF2_ITERS = 210_000
  private const val KEY_BYTES = 32

  fun encrypt(plaintext: ByteArray, email: String, password: String, uid: String): ByteArray {
    val salt = randomBytes(SALT_LEN)
    val iv = randomBytes(IV_LEN)
    return encryptWith(plaintext, email, password, uid, salt, iv)
  }

  fun encryptWith(plaintext: ByteArray, email: String, password: String, uid: String, salt: ByteArray, iv: ByteArray): ByteArray {
    val key = deriveKey(email, password, uid, salt)
    val ct = PlatformCrypto.aes256GcmEncrypt(key, iv, plaintext, 128)
    return MAGIC_V4 + uidHash(uid) + salt + iv + ct
  }

  fun decrypt(file: ByteArray, email: String, password: String, uid: String): ByteArray {
    val magicLen = MAGIC_V4.size
    val minLen = magicLen + UID_HASH_LEN + SALT_LEN + IV_LEN + 16
    if (file.size < minLen || !file.copyOfRange(0, magicLen).contentEquals(MAGIC_V4)) {
      throw BackupCryptoException("INVALID_FORMAT")
    }
    var off = magicLen
    val storedUidHash = file.copyOfRange(off, off + UID_HASH_LEN); off += UID_HASH_LEN
    if (!PlatformCrypto.constantTimeEquals(storedUidHash, uidHash(uid))) throw BackupCryptoException("WRONG_ACCOUNT")
    val salt = file.copyOfRange(off, off + SALT_LEN); off += SALT_LEN
    val iv = file.copyOfRange(off, off + IV_LEN); off += IV_LEN
    val ct = file.copyOfRange(off, file.size)
    val key = deriveKey(email, password, uid, salt)
    return try {
      PlatformCrypto.aes256GcmDecrypt(key, iv, ct, 128)
    } catch (_: Exception) {
      throw BackupCryptoException("WRONG_CREDENTIALS")
    }
  }

  /** True when [file] starts with the v4 header (used to tell .gznd from legacy plain JSON). */
  fun looksEncrypted(file: ByteArray): Boolean =
    file.size >= MAGIC_V4.size && file.copyOfRange(0, MAGIC_V4.size).contentEquals(MAGIC_V4)

  fun userMessage(e: BackupCryptoException): String = when (e.code) {
    "WRONG_ACCOUNT" -> "This backup belongs to a different account and cannot be restored here."
    "WRONG_CREDENTIALS" -> "Incorrect password. Decryption failed."
    "INVALID_FORMAT" -> "This file is not a valid encrypted backup."
    else -> "Decryption failed."
  }

  private fun uidHash(uid: String): ByteArray = PlatformCrypto.sha256(uid.encodeToByteArray())

  private fun deriveKey(email: String, password: String, uid: String, salt: ByteArray): ByteArray {
    val ikm = (email.lowerAscii().trim() + ":" + password + ":" + uid).encodeToByteArray()
    return pbkdf2HmacSha512(ikm, salt, PBKDF2_ITERS, KEY_BYTES)
  }

  /** Straight PBKDF2 over raw bytes so the result is identical on every platform build. */
  fun pbkdf2HmacSha512(password: ByteArray, salt: ByteArray, iterations: Int, dkLen: Int): ByteArray {
    val hLen = 64
    val blocks = (dkLen + hLen - 1) / hLen
    val out = ByteArray(blocks * hLen)
    for (i in 1..blocks) {
      val blockIdx = byteArrayOf((i ushr 24).toByte(), (i ushr 16).toByte(), (i ushr 8).toByte(), i.toByte())
      var u = PlatformCrypto.hmacSha512(password, salt + blockIdx)
      val t = u.copyOf()
      for (j in 1 until iterations) {
        u = PlatformCrypto.hmacSha512(password, u)
        for (k in t.indices) t[k] = (t[k].toInt() xor u[k].toInt()).toByte()
      }
      t.copyInto(out, destinationOffset = (i - 1) * hLen, startIndex = 0, endIndex = hLen)
    }
    return out.copyOf(dkLen)
  }
}
