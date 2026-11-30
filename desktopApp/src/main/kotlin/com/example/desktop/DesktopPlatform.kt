package com.example.desktop

import com.example.data.model.HapticIntensity
import com.example.data.model.SoundIntensity
import com.example.data.remote.RemoteActivityAlert
import com.example.viewmodel.SarimPlatform
import java.awt.Desktop
import java.io.File
import java.net.URI
import java.util.Properties

/** Desktop implementation of [SarimPlatform]: no haptics/GPS, flags in ~/.sarim/flags.properties. */
class DesktopPlatform(private val home: File = File(System.getProperty("user.home"), ".sarim")) : SarimPlatform {
  private val flagsFile = File(home, "flags.properties")
  private val flags = Properties().also { p ->
    runCatching { if (flagsFile.exists()) flagsFile.inputStream().use { p.load(it) } }
  }

  override fun isNetworkConnected(): Boolean = true
  override fun startNetworkMonitor(callback: () -> Unit): AutoCloseable = AutoCloseable { }
  override fun setBackgroundSyncEnabled(enabled: Boolean) {}
  override fun showRemoteActivityNotifications(alerts: List<RemoteActivityAlert>) {}
  override fun notifyStatus(message: String) {}
  override fun notifyFailure(title: String, detail: String) {
    System.err.println("[Sarim] $title: $detail")
  }
  override suspend fun currentLocationOrNull(): Pair<Double, Double>? = null
  override fun tapFeedback() {}
  override fun updateFeedbackSettings(haptic: HapticIntensity, sound: SoundIntensity) {}
  override fun release() {}

  override fun getFlag(key: String, default: Boolean): Boolean =
    flags.getProperty(key)?.toBooleanStrictOrNull() ?: default

  override fun setFlag(key: String, value: Boolean) {
    flags.setProperty(key, value.toString())
    runCatching {
      home.mkdirs()
      flagsFile.outputStream().use { flags.store(it, "Sarim desktop flags") }
    }
  }

  override fun dial(phone: String) {
    runCatching {
      if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
        Desktop.getDesktop().browse(URI("tel:" + phone.filter { it.isDigit() || it == '+' }))
      }
    }
  }

  override fun openWhatsAppChat(phone: String?): Boolean {
    val digits = phone.orEmpty().filter { it.isDigit() }.let { if (it.startsWith("0")) "92" + it.drop(1) else it }
    if (digits.length !in 8..15) return false
    return runCatching {
      Desktop.getDesktop().browse(URI("https://wa.me/$digits"))
      true
    }.getOrDefault(false)
  }

  override fun shareTextFile(fileName: String, mimeType: String, title: String, content: String): Boolean {
    val file = runCatching {
      val dir = File(home, "exports").apply { mkdirs() }
      File(dir, fileName).also { it.writeText(content) }
    }.getOrNull() ?: return false
    runCatching {
      if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
        Desktop.getDesktop().open(file)
      }
    }
    return true
  }
}
