package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.example.data.local.PreferencesManager
import com.example.data.local.SarimDatabaseProvider
import com.example.data.model.HapticIntensity
import com.example.data.model.SoundIntensity
import com.example.data.remote.FirebaseSyncManager
import com.example.data.remote.sync.RemoteActivityAlert
import com.example.data.remote.SarimPush
import com.example.sharing.DirectShare
import com.example.platform.FeedbackManager
import com.example.platform.LocationHelper
import com.example.notifications.OwnActionNotifier
import com.example.util.ShareOutcome
import com.example.util.pdf.DayInvoiceData
import com.example.sharing.DayInvoiceSharer
import com.example.sharing.ReportSender
import com.example.util.pdf.ReportSpec
import com.example.sharing.StatementSender
import com.example.util.pdf.StatementSpec
import com.example.util.resolveInsideDir
import android.content.Intent
import android.net.Uri
import com.example.work.PendingSyncWorker
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import java.io.File

class AndroidSarimPlatform(private val app: Application) : SarimPlatform {
  val feedback = FeedbackManager(app)
  private val notifier by lazy { OwnActionNotifier(app) }
  private val sharePrefs = app.getSharedPreferences("sarim_share", Context.MODE_PRIVATE)

  private fun connectivity() = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

  override fun isNetworkConnected(): Boolean = try {
    val cm = connectivity()
    val net = cm?.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(net) ?: return false
    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
  } catch (_: Exception) {
    false
  }

  override fun startNetworkMonitor(callback: () -> Unit): AutoCloseable {
    val cm = connectivity()
    val cb = object : ConnectivityManager.NetworkCallback() {
      override fun onAvailable(network: Network) { callback() }
      override fun onLost(network: Network) { callback() }
    }
    runCatching { cm?.registerDefaultNetworkCallback(cb) }
    return AutoCloseable { runCatching { cm?.unregisterNetworkCallback(cb) } }
  }

  init {
    SarimPush.ensureChannel(app)
    com.example.notifications.BuyerInsightNotifier.ensureChannel(app)
  }

  override fun setBackgroundSyncEnabled(enabled: Boolean) {
    if (enabled) PendingSyncWorker.schedulePeriodic(app) else PendingSyncWorker.cancelAll(app)
  }

  override fun enqueueBackgroundSync() {
    PendingSyncWorker.enqueueNow(app)
  }

  override fun onForegroundChanged(foreground: Boolean) {
    com.example.work.AppForeground.visible.set(foreground)
  }

  override fun ensureNotificationChannels() {
    SarimPush.ensureChannel(app)
    com.example.notifications.BuyerInsightNotifier.ensureChannel(app)
  }

  override fun showBuyerInsightNotifications(plan: com.example.data.ai.BuyerNotificationPlan) {
    com.example.notifications.BuyerInsightNotifier.show(app, plan)
  }

  override fun showAppAlertNotifications(plan: com.example.data.ai.AlertPlan<com.example.data.ai.AppAlert>) {
    com.example.notifications.BuyerInsightNotifier.showApp(app, plan)
  }

  override fun setBuyerInsightsBackgroundEnabled(enabled: Boolean) {
    if (enabled) com.example.work.BuyerInsightsWorker.schedulePeriodic(app) else com.example.work.BuyerInsightsWorker.cancel(app)
  }

  override fun showRemoteActivityNotifications(alerts: List<RemoteActivityAlert>) {
    alerts.forEach { alert ->
      val target = SarimPush.parseTarget(null, alert.targetKey, alert.targetId)
      SarimPush.showRemoteActivityNotification(
        context = app,
        title = alert.title,
        body = alert.body,
        target = target,
        tag = alert.tag,
        subText = alert.category,
        accentColor = alert.colorHex,
      )
    }
  }

  override fun notifyStatus(message: String) { notifier.notifyStatus(message) }
  override fun deliverActionNotification(message: String): Boolean = notifier.tryNotifyStatus(message)
  override fun notifyLocalTransaction(event: com.example.util.SarimLocalTxEvent) { notifier.notifyLocalTransaction(event) }
  override fun notifyFailure(title: String, detail: String) { notifier.notifyFailure(title, detail) }
  override suspend fun currentLocationOrNull(): Pair<Double, Double>? = LocationHelper.getCurrentLocationOrNull(app)
  override fun tapFeedback() { feedback.performTapFeedback() }
  override fun updateFeedbackSettings(haptic: HapticIntensity, sound: SoundIntensity) { feedback.updateSettings(haptic, sound) }
  override fun feedback(kind: com.example.util.feedback.FeedbackKind, tone: com.example.util.feedback.FeedbackTone) { feedback.perform(kind, tone) }
  override fun release() { feedback.release() }
  override fun getFlag(key: String, default: Boolean): Boolean = sharePrefs.getBoolean(key, default)
  override fun setFlag(key: String, value: Boolean) { sharePrefs.edit().putBoolean(key, value).apply() }

  override fun dial(phone: String) {
    // Phones may be stored as "(0300) 123-4567"; the dialer only needs the digits and a leading "+".
    val dialable = com.example.util.format.PhoneNumbers.primary(phone).trim().let { p -> (if (p.startsWith("+")) "+" else "") + p.filter { it.isDigit() } }
    if (dialable.isEmpty()) return
    runCatching { app.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$dialable")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
  }
  override fun openWhatsAppChat(phone: String?): Boolean = DirectShare.openWhatsAppChat(app, phone)
  override fun sendReport(spec: ReportSpec, format: String): String? = ReportSender.send(app, spec, format)
  override fun sendPdfReport(spec: com.example.util.pdf.StatementPdfSpec, format: String): String? {
    val pdf = com.example.sharing.StatementPdf.create(app, spec).getOrElse {
      return it.localizedMessage ?: "Unable to create the PDF report."
    }
    return ReportSender.sendRendered(app, pdf, spec.title, "", spec.fileBaseName, format)
  }
  override fun sendStatement(spec: StatementSpec, format: String): String? = StatementSender.send(app, spec, format)
  override fun shareDayInvoice(data: DayInvoiceData): String? = DayInvoiceSharer.share(app, data)

  override fun openGeoLocation(lat: Double, lng: Double, label: String): Boolean = runCatching {
    com.example.util.security.AppLockGuard.suppressFor()
    val uri = Uri.parse("geo:$lat,$lng?q=$lat,$lng(${Uri.encode(label)})")
    app.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
  }.getOrDefault(false)

  override fun openExternalUrl(url: String): Boolean = runCatching {
    val safeUri = com.example.util.security.SafeExternalUrls.parseSafeExternalUri(url) ?: return false
    com.example.util.security.AppLockGuard.suppressFor()
    app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUri.toString())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
  }.getOrDefault(false)

  override fun triggerHapticTest(intensity: HapticIntensity): String = feedback.triggerHaptic(intensity)
  override fun triggerSoundTest(intensity: SoundIntensity): String = feedback.triggerSound(intensity)

  override fun shareTextFile(fileName: String, mimeType: String, title: String, content: String): Boolean {
    val file = runCatching {
      val dir = File(app.cacheDir, "exports").apply { mkdirs() }
      val safeName = com.example.util.security.SafeFileNames.sanitizeFileName(fileName, "export.txt")
      com.example.util.security.SafeFileNames.resolveInsideDir(dir, safeName).also { it.writeText(content) }
    }.getOrNull() ?: return false
    return DirectShare.shareViaChooser(app, file, mimeType, title) != ShareOutcome.FAILED
  }
}

/** Builds the Android dependencies for [SarimViewModel]. */
class SarimViewModelFactory(private val app: Application) : ViewModelProvider.Factory {
  @Suppress("UNCHECKED_CAST")
  override fun <T : ViewModel> create(modelClass: Class<T>): T {
    val deps = SarimDependencies(
      dao = SarimDatabaseProvider.getInstance(app).dao(),
      prefs = PreferencesManager(app),
      cloud = FirebaseSyncManager(app),
      platform = AndroidSarimPlatform(app),
    )
    return SarimViewModel(deps) as T
  }
}

/** Concrete Android handles for UI code that needs Firebase/Android APIs. */
val SarimViewModel.syncManager: FirebaseSyncManager get() = cloud as FirebaseSyncManager
val SarimViewModel.feedbackManager: FeedbackManager get() = (platform as AndroidSarimPlatform).feedback
