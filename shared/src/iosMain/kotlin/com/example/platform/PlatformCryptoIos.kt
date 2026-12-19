package com.example.platform

/**
 * Implemented in Swift (CryptoKit + CommonCrypto + Security.SecRandomCopyBytes) and registered
 * at app startup in `iOSApp.swift` so iOS uses native Apple crypto without extra cinterop setup.
 */
interface IosCryptoBridge {
  fun randomBytes(size: Int): ByteArray
  fun sha1(data: ByteArray): ByteArray
  fun sha256(data: ByteArray): ByteArray
  fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray
  fun pbkdf2HmacSha512(passwordUtf8: ByteArray, salt: ByteArray, iterations: Int, keyBytes: Int): ByteArray
  fun aes256GcmEncrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray, tagBits: Int): ByteArray
  fun aes256GcmDecrypt(key: ByteArray, iv: ByteArray, ciphertextWithTag: ByteArray, tagBits: Int): ByteArray
}

object IosCryptoRegistry {
  var bridge: IosCryptoBridge? = null
}

actual object PlatformCrypto {
  private fun requireBridge(): IosCryptoBridge =
    IosCryptoRegistry.bridge ?: error("IosCryptoBridge is not registered. Call IosCryptoRegistry.bridge = ... at iOS startup.")

  actual fun sha1(data: ByteArray): ByteArray = requireBridge().sha1(data)

  actual fun sha256(data: ByteArray): ByteArray = requireBridge().sha256(data)

  actual fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray = requireBridge().hmacSha512(key, data)

  actual fun pbkdf2HmacSha512(password: CharArray, salt: ByteArray, iterations: Int, keyBytes: Int): ByteArray {
    val utf8 = password.concatToString().encodeToByteArray()
    return try {
      requireBridge().pbkdf2HmacSha512(utf8, salt, iterations, keyBytes)
    } finally {
      utf8.fill(0)
    }
  }

  actual fun aes256GcmEncrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray, tagBits: Int): ByteArray =
    requireBridge().aes256GcmEncrypt(key, iv, plaintext, tagBits)

  actual fun aes256GcmDecrypt(key: ByteArray, iv: ByteArray, ciphertextWithTag: ByteArray, tagBits: Int): ByteArray =
    requireBridge().aes256GcmDecrypt(key, iv, ciphertextWithTag, tagBits)

  actual fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
    return diff == 0
  }
}
