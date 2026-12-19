package com.example.platform

/**
 * Cryptographic primitives backed by:
 * - Android / Desktop JVM: JCA (MessageDigest, Mac, SecretKeyFactory, Cipher AES/GCM/NoPadding).
 * - iOS: Apple CryptoKit / CommonCrypto bridge registered at app startup.
 */
expect object PlatformCrypto {
  fun sha1(data: ByteArray): ByteArray
  fun sha256(data: ByteArray): ByteArray
  fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray
  fun pbkdf2HmacSha512(password: CharArray, salt: ByteArray, iterations: Int, keyBytes: Int): ByteArray
  fun aes256GcmEncrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray, tagBits: Int = 128): ByteArray
  fun aes256GcmDecrypt(key: ByteArray, iv: ByteArray, ciphertextWithTag: ByteArray, tagBits: Int = 128): ByteArray
  fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean
}
