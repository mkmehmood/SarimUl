package com.example.viewmodel

import com.example.data.local.AppPrefs
import com.example.data.local.SarimDao
import com.example.data.model.HapticIntensity
import com.example.data.model.SoundIntensity
import com.example.data.remote.CloudBackend
import com.example.data.remote.RemoteActivityAlert
import com.example.util.DayInvoiceData
import com.example.util.ReportSpec
import com.example.util.StatementSpec

/** Everything platform-specific the ViewModel needs. Android and Desktop each provide one. */
interface SarimPlatform {
  fun isNetworkConnected(): Boolean
  /** Calls [callback] whenever connectivity returns. Close the result to stop. */
  fun startNetworkMonitor(callback: () -> Unit): AutoCloseable
  fun setBackgroundSyncEnabled(enabled: Boolean)
  fun showRemoteActivityNotifications(alerts: List<RemoteActivityAlert>)
  fun notifyStatus(message: String)
  fun notifyFailure(title: String, detail: String)
  suspend fun currentLocationOrNull(): Pair<Double, Double>?
  fun tapFeedback()
  fun updateFeedbackSettings(haptic: HapticIntensity, sound: SoundIntensity)
  fun release()
  fun getFlag(key: String, default: Boolean): Boolean
  fun setFlag(key: String, value: Boolean)
  /** Saves [content] as a file and opens the platform share UI. Returns false on failure. */
  fun shareTextFile(fileName: String, mimeType: String, title: String, content: String): Boolean

  /** Opens the dialer for [phone] (no-op where there is none). */
  fun dial(phone: String) {}
  /** Opens a WhatsApp chat (or wa.me in a browser). Returns false when nothing could be opened. */
  fun openWhatsAppChat(phone: String?): Boolean = false
  /** Sends a report in a StatementFormat. Returns an error message, or null on success. */
  fun sendReport(spec: ReportSpec, format: String): String? = "Sharing reports is not available on this platform yet."
  fun sendStatement(spec: StatementSpec, format: String): String? = "Sharing statements is not available on this platform yet."
  fun shareDayInvoice(data: DayInvoiceData): String? = "Sharing invoices is not available on this platform yet."
}

class SarimDependencies(
  val dao: SarimDao,
  val prefs: AppPrefs,
  val cloud: CloudBackend,
  val platform: SarimPlatform,
)
