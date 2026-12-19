package com.example.platform

import java.io.IOException
import java.security.SecureRandom
import java.text.Normalizer
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

private val secureRandom = SecureRandom()

actual fun epochMillis(): Long = System.currentTimeMillis()

actual fun randomBytes(size: Int): ByteArray = ByteArray(size).also { secureRandom.nextBytes(it) }

actual fun randomUuid(): String = UUID.randomUUID().toString()

actual fun normalizeNfkc(value: String): String =
  Normalizer.normalize(value, Normalizer.Form.NFKC)

actual fun isIoError(t: Throwable?): Boolean =
  t is IOException && t !is java.io.FileNotFoundException

actual val sarimIoDispatcher: CoroutineDispatcher = Dispatchers.IO
