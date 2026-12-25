package com.example.viewmodel

import com.example.data.local.prefs.AppPrefs
import com.example.data.local.SarimDao
import com.example.data.model.HapticIntensity
import com.example.data.model.SoundIntensity
import com.example.data.remote.sync.CloudBackend
import com.example.data.remote.sync.RemoteActivityAlert
import com.example.util.pdf.DayInvoiceData
import com.example.util.pdf.ReportSpec
import com.example.util.pdf.StatementSpec
/** Everything platform-specific the ViewModel needs. Android and Desktop each provide one. */
interface SarimPlatform {
  fun isNetworkConnected(): Boolean
  /** Calls [callback] whenever connectivity returns. Close the result to stop. */
  fun startNetworkMonitor(callback: () -> Unit): AutoCloseable
  fun setBackgroundSyncEnabled(enabled: Boolean)
  fun showRemoteActivityNotifications(alerts: List<RemoteActivityAlert>)
  fun notifyStatus(message: String)
  fun notifyFailure(title: String, detail: String)
  /**
   * "One surface per action": show a save / delete / update confirmation as ONE device notification.
   * Returns true when it was delivered that way, false when the caller must show it in-app instead
   * (notifications unavailable or denied, quiet window, burst limit, or not an action message).
   */
  fun deliverActionNotification(message: String): Boolean = false

  /** Explaining event for a transaction saved on this device ("Sale recorded", "Payment updated"). */
  fun notifyLocalTransaction(event: com.example.util.SarimLocalTxEvent) {}
  suspend fun currentLocationOrNull(): Pair<Double, Double>?
  /** True when coordinates come from coarse network/IP estimation rather than device GPS. */
  val isApproximateLocation: Boolean get() = false
  fun tapFeedback()
  fun updateFeedbackSettings(haptic: HapticIntensity, sound: SoundIntensity)
  /** The vibration and sound for what just happened. Defaults to a plain tap. */
  fun feedback(kind: com.example.util.feedback.FeedbackKind, tone: com.example.util.feedback.FeedbackTone = com.example.util.feedback.FeedbackTone.PRIMARY) { tapFeedback() }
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
  fun sendPdfReport(spec: com.example.util.pdf.StatementPdfSpec, format: String = com.example.util.pdf.StatementFormat.PDF): String? =
    "Sharing PDF reports is not available on this platform yet."
  fun sendStatement(spec: StatementSpec, format: String): String? = "Sharing statements is not available on this platform yet."
  fun shareDayInvoice(data: DayInvoiceData): String? = "Sharing invoices is not available on this platform yet."
  /** Opens coordinates in the device's maps app or browser. Returns false if unavailable. */
  fun openGeoLocation(lat: Double, lng: Double, label: String): Boolean = false
  /** Opens a web URL in the system browser. Returns false if unavailable. */
  fun openExternalUrl(url: String): Boolean = false
  /** Triggers a test haptic pulse for [intensity] and returns a user-facing status string. */
  fun triggerHapticTest(intensity: HapticIntensity): String = "Haptic feedback is not available on this device"
  /** Plays a test confirmation sound for [intensity] and returns a user-facing status string. */
  fun triggerSoundTest(intensity: SoundIntensity): String = "Sound preview unavailable on this device"
  /** Schedules a one-shot background upload when leaving the app with pending changes. */
  fun enqueueBackgroundSync() {}
  /** Updates foreground visibility tracking for background sync / notification suppression. */
  fun onForegroundChanged(foreground: Boolean) {}
  /** Initializes notification channels when the host platform uses OS notification channels. */
  fun ensureNotificationChannels() {}
  /**
   * On-device buyer-behaviour alerts. HIGH insights are individual heads-up notifications on a channel that
   * outranks every other Sarim channel; the rest are grouped into one digest. Tap opens the customer.
   */
  fun showBuyerInsightNotifications(plan: com.example.data.ai.BuyerNotificationPlan) {}
  /**
   * Whole-app alerts from the business-insight and data-audit engines. Same channel and rules as the buyer
   * alerts: audit errors and business trends only, one heads-up each for HIGH, one digest for the rest.
   */
  fun showAppAlertNotifications(plan: com.example.data.ai.AlertPlan<com.example.data.ai.AppAlert>) {}
  /** Starts or stops the periodic background run of the buyer-insights model (Android WorkManager). */
  fun setBuyerInsightsBackgroundEnabled(enabled: Boolean) {}
}

class SarimDependencies(
  val dao: SarimDao,
  val prefs: AppPrefs,
  val cloud: CloudBackend,
  val platform: SarimPlatform,
)
