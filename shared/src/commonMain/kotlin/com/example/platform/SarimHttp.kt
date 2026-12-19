package com.example.platform

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.ByteArrayContent
import kotlinx.coroutines.withContext

/** Cross-platform HTTP response returned by [SarimHttp] (powered by Ktor on Android, Desktop, and iOS). */
data class SarimHttpResponse(
  val code: Int,
  val body: ByteArray,
  val headers: Map<String, String> = emptyMap(),
) {
  val isSuccessful: Boolean get() = code in 200..299
  fun bodyText(): String = body.decodeToString()
}

/** Provides the platform Ktor engine (`OkHttp` on Android/Desktop JVM, `Darwin` on iOS). */
internal expect fun createPlatformHttpClient(followRedirects: Boolean = true): HttpClient

/**
 * Single shared Ktor-based HTTP client for Android, Desktop JVM, and iOS.
 * Replaces the custom `PlatformHttp` expect/actual wrapper and the Swift `AppleHttpBridge`.
 */
object SarimHttp {
  val client: HttpClient by lazy { createPlatformHttpClient(followRedirects = true) }
  private val noRedirectClient: HttpClient by lazy { createPlatformHttpClient(followRedirects = false) }

  suspend fun request(
    method: HttpMethod,
    url: String,
    body: ByteArray? = null,
    contentType: String? = null,
    headers: Map<String, String> = emptyMap(),
    connectTimeoutMs: Long = 10_000L,
    readTimeoutMs: Long = 15_000L,
    followRedirects: Boolean = true,
  ): SarimHttpResponse = withContext(sarimIoDispatcher) {
    val active = if (followRedirects) client else noRedirectClient
    val response = active.request(url) {
      this.method = method
      headers.forEach { (k, v) -> header(k, v) }
      timeout {
        this.connectTimeoutMillis = connectTimeoutMs
        this.socketTimeoutMillis = readTimeoutMs
        this.requestTimeoutMillis = connectTimeoutMs + readTimeoutMs
      }
      if (body != null) {
        val parsedCt = contentType?.let { runCatching { ContentType.parse(it) }.getOrNull() }
          ?: ContentType.Application.Json
        setBody(ByteArrayContent(body, contentType = parsedCt))
      }
    }
    val respHeaders = LinkedHashMap<String, String>()
    response.headers.forEach { key, values ->
      respHeaders[key.lowerAscii()] = values.firstOrNull().orEmpty()
    }
    SarimHttpResponse(
      code = response.status.value,
      body = response.readRawBytes(),
      headers = respHeaders,
    )
  }

  suspend fun get(
    url: String,
    headers: Map<String, String> = emptyMap(),
    connectTimeoutMs: Long = 8_000L,
    readTimeoutMs: Long = 10_000L,
    followRedirects: Boolean = true,
  ): SarimHttpResponse = request(
    method = HttpMethod.Get,
    url = url,
    headers = headers,
    connectTimeoutMs = connectTimeoutMs,
    readTimeoutMs = readTimeoutMs,
    followRedirects = followRedirects,
  )

  suspend fun post(
    url: String,
    body: ByteArray,
    contentType: String = "application/json; charset=utf-8",
    headers: Map<String, String> = emptyMap(),
    connectTimeoutMs: Long = 10_000L,
    readTimeoutMs: Long = 15_000L,
  ): SarimHttpResponse = request(
    method = HttpMethod.Post,
    url = url,
    body = body,
    contentType = contentType,
    headers = headers,
    connectTimeoutMs = connectTimeoutMs,
    readTimeoutMs = readTimeoutMs,
  )

  suspend fun patch(
    url: String,
    body: ByteArray,
    contentType: String = "application/json; charset=utf-8",
    headers: Map<String, String> = emptyMap(),
    connectTimeoutMs: Long = 10_000L,
    readTimeoutMs: Long = 15_000L,
  ): SarimHttpResponse = request(
    method = HttpMethod.Patch,
    url = url,
    body = body,
    contentType = contentType,
    headers = headers,
    connectTimeoutMs = connectTimeoutMs,
    readTimeoutMs = readTimeoutMs,
  )

  suspend fun delete(
    url: String,
    headers: Map<String, String> = emptyMap(),
    connectTimeoutMs: Long = 10_000L,
    readTimeoutMs: Long = 15_000L,
  ): SarimHttpResponse = request(
    method = HttpMethod.Delete,
    url = url,
    headers = headers,
    connectTimeoutMs = connectTimeoutMs,
    readTimeoutMs = readTimeoutMs,
  )
}
