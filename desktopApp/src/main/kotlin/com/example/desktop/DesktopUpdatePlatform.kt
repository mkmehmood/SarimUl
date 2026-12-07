package com.example.desktop

import com.example.util.UpdatePlatform
import java.awt.Desktop
import java.io.File
import java.util.Properties

/** Downloads the installer for this operating system and opens it, like double-clicking it. */
class DesktopUpdatePlatform : UpdatePlatform {
  private val os = System.getProperty("os.name").orEmpty().lowercase()

  override val currentSha: String = runCatching {
    DesktopUpdatePlatform::class.java.getResourceAsStream("/build-info.properties")?.use { s ->
      Properties().apply { load(s) }.getProperty("gitSha")?.trim()
    }
  }.getOrNull().orEmpty().ifBlank { "dev" }

  override val assetName: String = when {
    "win" in os -> "Sarim-Desktop-windows.exe"
    "mac" in os -> "Sarim-Desktop-macos.dmg"
    else -> "Sarim-Desktop-linux.deb"
  }
  override val checksumsName: String = "SHA256SUMS-desktop.txt"
  override val cacheDir: File = File(System.getProperty("java.io.tmpdir"), "sarim-update")

  override fun install(file: File): String? {
    val opened = runCatching {
      if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
        Desktop.getDesktop().open(file); true
      } else false
    }.getOrDefault(false) || runCatching {
      if ("win" in os || "mac" in os) false
      else { ProcessBuilder("xdg-open", file.absolutePath).start(); true }
    }.getOrDefault(false)
    return if (opened) "The installer was opened. Close Sarim and finish the installer to update."
    else "Open this file to update: ${file.absolutePath}"
  }
}
