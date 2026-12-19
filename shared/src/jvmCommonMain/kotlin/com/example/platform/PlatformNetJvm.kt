package com.example.platform

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

actual object PlatformHttp {
  actual fun get(
    url: String,
    headers: Map<String, String>,
    connectTimeoutMs: Int,
    readTimeoutMs: Int,
    followRedirects: Boolean,
  ): PlatformHttpResponse {
    val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
      requestMethod = "GET"
      connectTimeout = connectTimeoutMs
      readTimeout = readTimeoutMs
      instanceFollowRedirects = followRedirects
      headers.forEach { (k, v) -> setRequestProperty(k, v) }
    }
    return try {
      val code = conn.responseCode
      val stream = if (code in 200..299) conn.inputStream else conn.errorStream
      val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
      PlatformHttpResponse(code, bytes, flattenHeaders(conn))
    } finally {
      conn.disconnect()
    }
  }

  actual fun post(
    url: String,
    body: ByteArray,
    contentType: String,
    headers: Map<String, String>,
    connectTimeoutMs: Int,
    readTimeoutMs: Int,
  ): PlatformHttpResponse {
    val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
      requestMethod = "POST"
      doOutput = true
      connectTimeout = connectTimeoutMs
      readTimeout = readTimeoutMs
      setRequestProperty("Content-Type", contentType)
      headers.forEach { (k, v) -> setRequestProperty(k, v) }
    }
    return try {
      conn.outputStream.use { it.write(body) }
      val code = conn.responseCode
      val stream = if (code in 200..299) conn.inputStream else conn.errorStream
      val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
      PlatformHttpResponse(code, bytes, flattenHeaders(conn))
    } finally {
      conn.disconnect()
    }
  }

  actual fun downloadToFile(
    url: String,
    targetPath: String,
    headers: Map<String, String>,
    append: Boolean,
    connectTimeoutMs: Int,
    readTimeoutMs: Int,
    maxRedirects: Int,
    onProgress: (bytesRead: Long, contentLength: Long) -> Unit,
    shouldCancel: () -> Boolean,
    allowedRedirectHost: (String) -> Boolean,
  ): PlatformHttpResponse {
    var current = url
    var hops = 0
    while (true) {
      if (shouldCancel()) throw InterruptedException("Cancelled")
      val conn = (URI(current).toURL().openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = connectTimeoutMs
        readTimeout = readTimeoutMs
        instanceFollowRedirects = false
        headers.forEach { (k, v) -> setRequestProperty(k, v) }
      }
      val code = try { conn.responseCode } catch (e: Exception) { conn.disconnect(); throw e }
      if (code in setOf(301, 302, 303, 307, 308)) {
        val loc = conn.getHeaderField("Location").orEmpty()
        conn.disconnect()
        if (++hops > maxRedirects || loc.isBlank()) {
          return PlatformHttpResponse(code, ByteArray(0))
        }
        val next = URI(current).resolve(loc).toString()
        val host = URI(next).host.orEmpty()
        if (!allowedRedirectHost(host)) {
          throw SecurityException("Redirect blocked to disallowed host: $host")
        }
        current = next
        continue
      }
      return try {
        val responseHeaders = flattenHeaders(conn)
        if (code in 200..299) {
          val file = File(targetPath)
          file.parentFile?.mkdirs()
          val existing = if (append && file.exists()) file.length() else 0L
          val contentLen = conn.contentLengthLong
          val total = if (contentLen > 0) existing + contentLen else -1L
          var readSoFar = existing
          conn.inputStream.use { inp ->
            FileOutputStream(file, append).use { out ->
              val buf = ByteArray(16 * 1024)
              while (true) {
                if (shouldCancel()) throw InterruptedException("Cancelled")
                val n = inp.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                readSoFar += n
                onProgress(readSoFar, total)
              }
            }
          }
        }
        PlatformHttpResponse(code, ByteArray(0), responseHeaders)
      } finally {
        conn.disconnect()
      }
    }
  }

  private fun flattenHeaders(conn: HttpURLConnection): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    conn.headerFields?.forEach { (k, v) ->
      if (k != null && !v.isNullOrEmpty()) out[k.lowercase()] = v.last()
    }
    return out
  }
}

actual object PlatformFileOps {
  actual fun joinPath(parent: String, child: String): String = File(parent, child).path
  actual fun ensureDir(path: String): Boolean = File(path).let { it.isDirectory || it.mkdirs() }
  actual fun exists(path: String): Boolean = File(path).exists()
  actual fun isFile(path: String): Boolean = File(path).isFile
  actual fun length(path: String): Long = File(path).length()
  actual fun readText(path: String): String = File(path).readText()
  actual fun writeText(path: String, text: String) {
    val f = File(path)
    f.parentFile?.mkdirs()
    f.writeText(text)
  }
  actual fun delete(path: String): Boolean = File(path).delete()
  actual fun rename(fromPath: String, toPath: String): Boolean = File(fromPath).renameTo(File(toPath))
  actual fun sha256FileHex(path: String): String {
    val md = MessageDigest.getInstance("SHA-256")
    FileInputStream(path).use { inp ->
      val buf = ByteArray(16 * 1024)
      while (true) {
        val n = inp.read(buf)
        if (n < 0) break
        md.update(buf, 0, n)
      }
    }
    return SarimNumberFormat.toHexLower(md.digest())
  }
  actual fun isSafeFlatFileName(name: String): Boolean {
    if (name.isBlank() || name == "." || name == "..") return false
    if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) return false
    if (name.contains("..")) return false
    return true
  }
  actual fun resolveInsideDir(dirPath: String, rawFileName: String): String {
    require(isSafeFlatFileName(rawFileName)) { "Invalid file name: $rawFileName" }
    val dir = File(dirPath).canonicalFile
    val target = File(dir, rawFileName).canonicalFile
    val prefix = if (dir.path.endsWith(File.separator)) dir.path else dir.path + File.separator
    require(target.path.startsWith(prefix)) { "Path escapes target directory: $rawFileName" }
    return target.path
  }
  actual fun listChildNames(dirPath: String): List<String> =
    File(dirPath).list()?.toList().orEmpty()
  actual fun pathExistsAndReadable(path: String): Boolean =
    File(path).let { it.exists() && it.canRead() }
}
