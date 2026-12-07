package com.example.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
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
  override val cacheDir: File = context.cacheDir

  override fun install(file: File): String? {
    if (!context.packageManager.canRequestPackageInstalls()) {
      context.startActivity(
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      )
      return "Allow Sarim to install apps in the screen that just opened, come back, then tap Install."
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_VIEW)
      .setDataAndType(uri, "application/vnd.android.package-archive")
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(intent)
    return null
  }
}
