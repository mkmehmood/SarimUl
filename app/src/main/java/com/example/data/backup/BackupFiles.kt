package com.example.data.backup

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.example.util.SafeFileNames
import java.io.ByteArrayOutputStream
import java.io.File

/** File helpers for encrypted `.gznd` backups: download, open-with and share. */
object BackupFiles {
  const val EXTENSION = BackupNames.EXTENSION
  private const val MAX_BACKUP_BYTES = 64 * 1024 * 1024

  /**
   * A MIME type no system registry maps to an extension. With `application/octet-stream` Android's
   * file picker / MediaStore append `.bin`, which broke the `.gznd` name.
   */
  const val MIME = BackupNames.MIME


  /**
   * Accepts `.gznd` (and the mistyped `.gnzd`), plus the `.gznd.bin` / `.gznd.txt` names that
   * Android pickers and downloads add to files with an unknown type.
   */
  fun hasBackupExtension(name: String?): Boolean = BackupNames.hasBackupExtension(name)

  /** True only for a clean `.gznd` name (used to detect a provider that appended an extension). */
  fun isExactBackupName(name: String?): Boolean = BackupNames.isExactBackupName(name)

  /** Display name of a content/file URI, or its last path segment. */
  fun displayName(context: Context, uri: Uri): String? {
    if (uri.scheme == "file") return uri.lastPathSegment
    return runCatching {
      context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
      }
    }.getOrNull() ?: uri.lastPathSegment
  }

  /** The backup file URI carried by an "Open with" / "Share to" intent, if any. */
  fun uriFromIntent(intent: Intent?): Uri? {
    intent ?: return null
    return when (intent.action) {
      Intent.ACTION_VIEW -> intent.data?.takeIf { uri ->
        val scheme = uri.scheme?.lowercase()
        scheme == "content" || scheme == "file"
      }
      Intent.ACTION_SEND -> {
        val streamUri = if (Build.VERSION.SDK_INT >= 33) {
          intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
          @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        streamUri?.takeIf { uri ->
          val scheme = uri.scheme?.lowercase()
          scheme == "content" || scheme == "file"
        }
      }
      else -> null
    }
  }

  /** Reads a handed-over backup right away (the temporary URI grant ends with the task). */
  fun readIncoming(context: Context, uri: Uri): IncomingBackup? {
    val rawName = displayName(context, uri) ?: "backup.$EXTENSION"
    val safeName = SafeFileNames.sanitizeFileName(rawName, "backup.$EXTENSION")
    val bytes = runCatching {
      context.contentResolver.openInputStream(uri)?.use { stream ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
          val n = stream.read(buf)
          if (n < 0) break
          total += n
          if (total > MAX_BACKUP_BYTES) {
            return IncomingBackup(
              name = safeName,
              bytes = ByteArray(0),
              error = "This backup file exceeds the 64 MB safety limit.",
            )
          }
          out.write(buf, 0, n)
        }
        out.toByteArray()
      }
    }.getOrNull() ?: return null
    return IncomingBackup(safeName, bytes)
  }

  /**
   * Saves straight into the public Downloads folder (Android 10+, no permission needed) and keeps
   * the exact `.gznd` name. Returns the visible location, or a failure so the caller can fall back
   * to the system "save as" picker.
   */
  fun saveToDownloads(context: Context, fileName: String, bytes: ByteArray): Result<String> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
      return Result.failure(IllegalStateException("Direct download needs Android 10+"))
    }
    return runCatching { saveToDownloadsApi29(context, fileName, bytes) }
  }

  @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
  private fun saveToDownloadsApi29(context: Context, fileName: String, bytes: ByteArray): String {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
      put(MediaStore.Downloads.DISPLAY_NAME, fileName)
      put(MediaStore.Downloads.MIME_TYPE, MIME)
      put(MediaStore.Downloads.RELATIVE_PATH, "Download/")
      put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
      ?: error("Could not create the file in Downloads")
    try {
      resolver.openOutputStream(uri, "wt")?.use { it.write(bytes); it.flush() } ?: error("Could not open the file for writing")
      val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
      resolver.update(uri, done, null, null)
      // If a provider tacked on another extension (e.g. ".bin"), restore the .gznd name.
      val saved = displayName(context, uri)
      if (saved != null && !isExactBackupName(saved)) {
        runCatching { resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, fileName) }, null, null) }
      }
    } catch (e: Exception) {
      runCatching { resolver.delete(uri, null, null) }
      throw e
    }
    return "Downloads/${displayName(context, uri) ?: fileName}"
  }

  /** A cache copy plus FileProvider URI for the share sheet, typed so receivers can reopen it here. */
  fun shareFile(context: Context, fileName: String, bytes: ByteArray): Pair<File, Uri> {
    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    val safeName = SafeFileNames.sanitizeFileName(fileName, "backup.$EXTENSION")
    val file = SafeFileNames.resolveInsideDir(dir, safeName).apply { writeBytes(bytes) }
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    return file to uri
  }
}
