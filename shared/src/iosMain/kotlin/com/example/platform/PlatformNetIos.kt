package com.example.platform

import kotlinx.cinterop.BooleanVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.stringByDeletingLastPathComponent
import platform.Foundation.stringByStandardizingPath
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile
import platform.posix.memcpy

/**
 * Implemented in Swift using `URLSession` and registered at app startup in `iOSApp.swift`.
 */
interface IosHttpBridge {
  fun request(
    method: String,
    url: String,
    headers: Map<String, String>,
    body: ByteArray?,
    connectTimeoutMs: Int,
    readTimeoutMs: Int,
    followRedirects: Boolean,
  ): PlatformHttpResponse
}

object IosHttpRegistry {
  var bridge: IosHttpBridge? = null
}

actual object PlatformHttp {
  actual fun get(
    url: String,
    headers: Map<String, String>,
    connectTimeoutMs: Int,
    readTimeoutMs: Int,
    followRedirects: Boolean,
  ): PlatformHttpResponse {
    val bridge = IosHttpRegistry.bridge ?: return PlatformHttpResponse(0, ByteArray(0))
    return bridge.request("GET", url, headers, null, connectTimeoutMs, readTimeoutMs, followRedirects)
  }

  actual fun post(
    url: String,
    body: ByteArray,
    contentType: String,
    headers: Map<String, String>,
    connectTimeoutMs: Int,
    readTimeoutMs: Int,
  ): PlatformHttpResponse {
    val bridge = IosHttpRegistry.bridge ?: return PlatformHttpResponse(0, ByteArray(0))
    val merged = LinkedHashMap<String, String>(headers.size + 1)
    merged.putAll(headers)
    merged["Content-Type"] = contentType
    return bridge.request("POST", url, merged, body, connectTimeoutMs, readTimeoutMs, true)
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
  ): PlatformHttpResponse = PlatformHttpResponse(501, "File self-updater is disabled on iOS".encodeToByteArray())
}

@OptIn(ExperimentalForeignApi::class)
actual object PlatformFileOps {
  private val fm: NSFileManager get() = NSFileManager.defaultManager

  actual fun joinPath(parent: String, child: String): String =
    if (parent.endsWith("/")) "$parent$child" else "$parent/$child"

  actual fun ensureDir(path: String): Boolean =
    fm.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null)

  actual fun exists(path: String): Boolean = fm.fileExistsAtPath(path)

  actual fun isFile(path: String): Boolean = memScoped {
    val isDir = alloc<BooleanVar>()
    fm.fileExistsAtPath(path, isDirectory = isDir.ptr) && !isDir.value
  }

  actual fun length(path: String): Long {
    val attrs = fm.attributesOfItemAtPath(path, error = null) ?: return 0L
    val size = attrs[NSFileSize] as? NSNumber ?: return 0L
    return size.longLongValue
  }

  actual fun readText(path: String): String =
    NSString.stringWithContentsOfFile(path, encoding = NSUTF8StringEncoding, error = null).orEmpty()

  actual fun writeText(path: String, text: String) {
    val parent = (path as NSString).stringByDeletingLastPathComponent
    if (parent.isNotEmpty()) {
      ensureDir(parent)
    }
    (text as NSString).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
  }

  actual fun delete(path: String): Boolean = fm.removeItemAtPath(path, error = null)

  actual fun rename(fromPath: String, toPath: String): Boolean =
    fm.moveItemAtPath(fromPath, toPath = toPath, error = null)

  actual fun sha256FileHex(path: String): String {
    val data = NSData.dataWithContentsOfFile(path) ?: return ""
    val size = data.length.toInt()
    val bytes = ByteArray(size)
    if (size > 0) {
      val src = data.bytes ?: return ""
      bytes.usePinned { pinned ->
        memcpy(pinned.addressOf(0), src, data.length)
      }
    }
    return SarimNumberFormat.toHexLower(PlatformCrypto.sha256(bytes))
  }

  actual fun isSafeFlatFileName(name: String): Boolean {
    if (name.isBlank() || name == "." || name == "..") return false
    if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) return false
    if (name.contains("..")) return false
    return true
  }

  actual fun resolveInsideDir(dirPath: String, rawFileName: String): String {
    require(isSafeFlatFileName(rawFileName)) { "Invalid file name: $rawFileName" }
    val base = (dirPath as NSString).stringByStandardizingPath.trimEnd('/')
    val candidate = (joinPath(base, rawFileName) as NSString).stringByStandardizingPath
    val prefix = "$base/"
    require(candidate.startsWith(prefix)) { "Path escapes target directory: $rawFileName" }
    return candidate
  }

  actual fun listChildNames(dirPath: String): List<String> =
    fm.contentsOfDirectoryAtPath(dirPath, error = null)?.mapNotNull { it as? String }.orEmpty()

  actual fun pathExistsAndReadable(path: String): Boolean =
    fm.isReadableFileAtPath(path)
}
