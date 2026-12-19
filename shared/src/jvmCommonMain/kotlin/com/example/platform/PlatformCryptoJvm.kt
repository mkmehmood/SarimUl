package com.example.platform

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

actual object PlatformCrypto {
  actual fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)

  actual fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

  actual fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA512")
    mac.init(SecretKeySpec(key, "HmacSHA512"))
    return mac.doFinal(data)
  }

  actual fun pbkdf2HmacSha512(password: CharArray, salt: ByteArray, iterations: Int, keyBytes: Int): ByteArray {
    val spec = PBEKeySpec(password, salt, iterations, keyBytes * 8)
    val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
    return try {
      skf.generateSecret(spec).encoded
    } finally {
      spec.clearPassword()
    }
  }

  actual fun aes256GcmEncrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray, tagBits: Int): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(tagBits, iv))
    return cipher.doFinal(plaintext)
  }

  actual fun aes256GcmDecrypt(key: ByteArray, iv: ByteArray, ciphertextWithTag: ByteArray, tagBits: Int): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(tagBits, iv))
    return cipher.doFinal(ciphertextWithTag)
  }

  actual fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)
}
