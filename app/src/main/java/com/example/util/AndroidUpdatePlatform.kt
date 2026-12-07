package com.example.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.example.BuildConfig
import java.io.File

/**
 * Installs updates downloaded from the GitHub release. Android asks the user to allow installs from this
 * app ("install unknown apps") the first time, then shows the system installer.
 */
class AndroidUpdatePlatform(private val context: Context) : UpdatePlatform {
  override val currentSha: String = BuildConfig.GIT_SHA
  override val assetName: String =
    if (BuildConfig.DEBUG) "GullZubair-Sarim-debug.apk" else "GullZubair-Sarim-release.apk"
  override val checksumsName: String = "SHA256SUMS.txt"
  // filesDir, not cacheDir: Android empties cache folders when storage is low, which killed downloads half way.
  override val cacheDir: File = context.filesDir

  /** Read-only token for a private repository (GitHub secret UPDATE_READ_TOKEN), empty for a public one. */
  override val authToken: String? = BuildConfig.UPDATE_TOKEN.takeIf { it.isNotBlank() }

  override fun needsInstallPermission(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()

  /**
   * A cut-off download is a zip with no end, which the system installer reports only as "App not installed".
   * Reading the package first turns that into a clear message and lets the app fetch the file again.
   */
  override fun validate(file: File): String? {
    val pm = context.packageManager
    @Suppress("DEPRECATION")
    val archive = pm.getPackageArchiveInfo(file.absolutePath, 0)
      ?: return "The downloaded file is damaged. Please download it again."
    if (archive.packageName != context.packageName) return "The downloaded file is not a Sarim update."
    @Suppress("DEPRECATION")
    val installed = runCatching { pm.getPackageInfo(context.packageName, 0) }.getOrNull()
    if (installed != null &&
      PackageInfoCompat.getLongVersionCode(archive) < PackageInfoCompat.getLongVersionCode(installed)
    ) {
      return "This build is older than the version already installed, so Android would refuse it."
    }
    return null
  }

  override fun install(file: File): String? {
    if (needsInstallPermission()) {
      context.startActivity(
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      )
      return "Allow Sarim to install apps in the screen that just opened, then come back. The update continues by itself."
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_VIEW)
      .setDataAndType(uri, "application/vnd.android.package-archive")
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return try {
      context.startActivity(intent)
      null
    } catch (e: ActivityNotFoundException) {
      "This phone has no app installer available. Open the file ${file.name} from your Downloads or Files app."
    } catch (e: SecurityException) {
      "Android blocked the installer. Allow installs from Sarim in Settings, then tap Install."
    }
  }
}
