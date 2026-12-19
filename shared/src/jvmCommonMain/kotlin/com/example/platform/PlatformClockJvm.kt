package com.example.platform

import java.io.IOException
import java.security.SecureRandom
import java.text.Normalizer

private val secureRandom = SecureRandom()

actual fun randomBytes(size: Int): ByteArray = ByteArray(size).also { secureRandom.nextBytes(it) }

actual fun normalizeNfkc(value: String): String =
  Normalizer.normalize(value, Normalizer.Form.NFKC)

actual fun isIoError(t: Throwable?): Boolean =
  t is IOException && t !is java.io.FileNotFoundException
