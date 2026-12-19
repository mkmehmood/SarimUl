package com.example.platform

data class PlatformHttpResponse(
  val code: Int,
  val body: ByteArray,
  val headers: Map<String, String> = emptyMap(),
) {
  val isSuccessful: Boolean get() = code in 200..299
  fun bodyText(): String = body.decodeToString()
}

/**
 * Minimal HTTP client seam backed by:
 * - Android / Desktop JVM: HttpURLConnection.
 * - iOS: NSURLSession (via registered bridge or Darwin implementation).
 */
expect object PlatformHttp {
  fun get(
    url: String,
    headers: Map<String, String> = emptyMap(),
    connectTimeoutMs: Int = 8_000,
    readTimeoutMs: Int = 10_000,
    followRedirects: Boolean = true,
  ): PlatformHttpResponse

  fun post(
    url: String,
    body: ByteArray,
    contentType: String = "application/json; charset=utf-8",
    headers: Map<String, String> = emptyMap(),
    connectTimeoutMs: Int = 8_000,
    readTimeoutMs: Int = 10_000,
  ): PlatformHttpResponse

  /** Downloads [url] to [targetPath], returning HTTP status code and response headers. */
  fun downloadToFile(
    url: String,
    targetPath: String,
    headers: Map<String, String> = emptyMap(),
    append: Boolean = false,
    connectTimeoutMs: Int = 12_000,
    readTimeoutMs: Int = 30_000,
    maxRedirects: Int = 5,
    onProgress: (bytesRead: Long, contentLength: Long) -> Unit = { _, _ -> },
    shouldCancel: () -> Boolean = { false },
    allowedRedirectHost: (String) -> Boolean = { true },
  ): PlatformHttpResponse
}

/**
 * Minimal local file helpers for the shared AppUpdater and diagnostics (disabled on iOS where no cache dir is configured).
 */
expect object PlatformFileOps {
  fun joinPath(parent: String, child: String): String
  fun ensureDir(path: String): Boolean
  fun exists(path: String): Boolean
  fun isFile(path: String): Boolean
  fun length(path: String): Long
  fun readText(path: String): String
  fun writeText(path: String, text: String)
  fun delete(path: String): Boolean
  fun rename(fromPath: String, toPath: String): Boolean
  fun sha256FileHex(path: String): String
  fun isSafeFlatFileName(name: String): Boolean
  fun resolveInsideDir(dirPath: String, rawFileName: String): String
  fun listChildNames(dirPath: String): List<String>
  fun pathExistsAndReadable(path: String): Boolean
}
