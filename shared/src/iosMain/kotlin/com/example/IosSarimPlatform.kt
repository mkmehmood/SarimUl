package com.example

import com.example.data.ai.AlertPlan
import com.example.data.ai.AppAlert
import com.example.data.ai.BuyerNotificationPlan
import com.example.data.model.HapticIntensity
import com.example.data.model.SoundIntensity
import com.example.data.remote.sync.RemoteActivityAlert
import com.example.platform.IosLocationHelper
import com.example.platform.IosPdfRenderer
import com.example.platform.SarimUrlCodec
import com.example.platform.epochMillis
import com.example.util.pdf.DayInvoiceData
import com.example.util.feedback.FeedbackKind
import com.example.util.feedback.FeedbackTone
import com.example.util.pdf.InvoiceDrawLayoutBuilder
import com.example.util.pdf.InvoiceLayoutSpec
import com.example.util.pdf.InvoiceRenderInput
import com.example.util.pdf.ReportSpec
import com.example.util.security.SafeExternalUrls
import com.example.util.format.SarimFormat
import com.example.util.pdf.StatementFormat
import com.example.util.pdf.StatementKind
import com.example.util.pdf.StatementPdfSpec
import com.example.util.pdf.StatementSpec
import com.example.util.pdf.StatementTextBuilder
import com.example.viewmodel.SarimPlatform
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AudioToolbox.AudioServicesPlaySystemSound
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDefaults
import platform.Foundation.writeToFile
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.darwin.dispatch_time
import platform.darwin.dispatch_after
import platform.darwin.DISPATCH_TIME_NOW
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIImpactFeedbackGenerator
import platform.UIKit.UIImpactFeedbackStyle
import platform.UIKit.UINotificationFeedbackGenerator
import platform.UIKit.UINotificationFeedbackType
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationInterruptionLevel
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Global hook allowing Swift (`NWPathMonitor` in `iOSApp.swift`) to publish live network
 * reachability updates directly to the running [IosSarimPlatform] instance.
 */
object IosNetworkBridge {
  private var listener: ((Boolean) -> Unit)? = null
  var isReachable: Boolean = true
    private set

  fun attach(onChanged: (Boolean) -> Unit) {
    listener = onChanged
    onChanged(isReachable)
  }

  fun updateReachable(online: Boolean) {
    isReachable = online
    listener?.invoke(online)
  }
}

/**
 * Native iOS [SarimPlatform] implementation backed by UIKit, CoreGraphics PDF, CoreLocation,
 * Foundation, AudioToolbox, and UserNotifications.
 *
 * Android-only OS capabilities with no iOS equivalent:
 * - Call overlay & incoming call screening (`CallOverlayService`, `CallerScreeningService`, `IncomingCallReceiver`)
 * - WorkManager periodic background jobs — iOS uses BGAppRefreshTask wake-ups plus ~30 s of extra time when leaving the app
 * - FCM push tokens (`SarimMessagingService`) — iOS uses live polling + local UserNotifications
 */
@OptIn(ExperimentalForeignApi::class)
class IosSarimPlatform(
  private val defaults: NSUserDefaults = NSUserDefaults.standardUserDefaults,
) : SarimPlatform {

  private var hapticIntensity: HapticIntensity = HapticIntensity.MEDIUM
  private var soundIntensity: SoundIntensity = SoundIntensity.STANDARD
  private var networkOnline: Boolean = IosNetworkBridge.isReachable
  private var networkCallback: (() -> Unit)? = null
  private var isForeground: Boolean = true

  private val actionBatcher = com.example.util.feedback.SarimOwnActionBatcher(
    scheduleFlush = { delayMs, flushFn ->
      var cancelled = false
      val ns = delayMs.coerceAtLeast(0L) * 1_000_000L
      dispatch_after(dispatch_time(DISPATCH_TIME_NOW, ns), dispatch_get_main_queue()) {
        if (!cancelled) flushFn()
      }
      AutoCloseable { cancelled = true }
    },
    onFlush = { batch ->
      val body = if (batch.items.size == 1) {
        batch.contentText
      } else {
        batch.items.take(5).joinToString("\n") { "${it.title} — ${it.body}" }
      }
      postLocalNotification(
        id = if (batch.failedCount > 0) "sarim_action_fail" else "sarim_action_batch",
        title = batch.title,
        body = body,
        timeSensitive = batch.failedCount > 0,
      )
    },
  )

  init {
    IosNetworkBridge.attach { online -> updateNetworkReachable(online) }
  }

  fun updateNetworkReachable(online: Boolean) {
    val wasOffline = !networkOnline
    networkOnline = online
    if (wasOffline && online) {
      networkCallback?.invoke()
    }
  }

  override fun isNetworkConnected(): Boolean = networkOnline

  override fun startNetworkMonitor(callback: () -> Unit): AutoCloseable {
    networkCallback = callback
    return AutoCloseable {
      if (networkCallback === callback) networkCallback = null
    }
  }

  override fun setBackgroundSyncEnabled(enabled: Boolean) {
    setFlag(KEY_BG_SYNC_ENABLED, enabled)
  }

  override fun onForegroundChanged(foreground: Boolean) {
    isForeground = foreground
  }

  override fun setBuyerInsightsBackgroundEnabled(enabled: Boolean) {
    setFlag(KEY_BUYER_INSIGHTS_BG_ENABLED, enabled)
  }

  fun isBuyerInsightsBackgroundEnabled(): Boolean =
    getFlag(KEY_BUYER_INSIGHTS_BG_ENABLED, true)

  private var backgroundSyncHandler: (() -> Unit)? = null

  fun setBackgroundSyncHandler(handler: () -> Unit) {
    backgroundSyncHandler = handler
  }

  /**
   * Called when the app leaves the foreground: ask iOS for extra run time (about 30 s) so pending changes finish
   * uploading instead of waiting for the next app open.
   */
  override fun enqueueBackgroundSync() {
    val handler = backgroundSyncHandler ?: return
    val app = UIApplication.sharedApplication
    var taskId = UIBackgroundTaskInvalid
    taskId = app.beginBackgroundTaskWithName("sarim.sync") {
      if (taskId != UIBackgroundTaskInvalid) app.endBackgroundTask(taskId)
    }
    handler()
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 25L * 1_000_000_000L), dispatch_get_main_queue()) {
      if (taskId != UIBackgroundTaskInvalid) app.endBackgroundTask(taskId)
    }
  }

  override fun showRemoteActivityNotifications(alerts: List<RemoteActivityAlert>) {
    alerts.take(3).forEachIndexed { idx, alert ->
      postLocalNotification(
        id = "sarim_remote_${idx}_${alert.title.hashCode()}",
        title = alert.title.ifBlank { "Sarim Update" },
        body = alert.body,
      )
    }
  }

  override fun notifyStatus(message: String) {
    if (message.isNotBlank()) {
      actionBatcher.notifyStatus(message)
    }
  }

  override fun notifyFailure(title: String, detail: String) {
    actionBatcher.notifyFailure(title, detail)
  }

  override fun notifyLocalTransaction(event: com.example.util.SarimLocalTxEvent) {
    actionBatcher.notifyEvent(event)
  }

  override fun deliverActionNotification(message: String): Boolean {
    if (message.isBlank()) return false
    return actionBatcher.tryNotifyStatus(message)
  }

  override suspend fun currentLocationOrNull(): Pair<Double, Double>? =
    IosLocationHelper.currentLocationOrNull()

  override fun tapFeedback() {
    feedback(FeedbackKind.TAP, FeedbackTone.PRIMARY)
  }

  override fun updateFeedbackSettings(haptic: HapticIntensity, sound: SoundIntensity) {
    hapticIntensity = haptic
    soundIntensity = sound
  }

  override fun feedback(kind: FeedbackKind, tone: FeedbackTone) {
    dispatch_async(dispatch_get_main_queue()) {
      if (hapticIntensity != HapticIntensity.DISABLED) {
        when {
          tone == FeedbackTone.SUCCESS || kind == FeedbackKind.CONFIRM ->
            UINotificationFeedbackGenerator().notificationOccurred(UINotificationFeedbackType.UINotificationFeedbackTypeSuccess)
          tone == FeedbackTone.ERROR || tone == FeedbackTone.DANGER || kind == FeedbackKind.REJECT ->
            UINotificationFeedbackGenerator().notificationOccurred(UINotificationFeedbackType.UINotificationFeedbackTypeError)
          tone == FeedbackTone.WARNING ->
            UINotificationFeedbackGenerator().notificationOccurred(UINotificationFeedbackType.UINotificationFeedbackTypeWarning)
          else -> {
            val style = when (hapticIntensity) {
              HapticIntensity.LIGHT -> UIImpactFeedbackStyle.UIImpactFeedbackStyleLight
              HapticIntensity.STRONG, HapticIntensity.EXTREME -> UIImpactFeedbackStyle.UIImpactFeedbackStyleHeavy
              else -> UIImpactFeedbackStyle.UIImpactFeedbackStyleMedium
            }
            UIImpactFeedbackGenerator(style = style).impactOccurred()
          }
        }
      }
      if (soundIntensity != SoundIntensity.MUTED) {
        AudioServicesPlaySystemSound(1104u)
      }
    }
  }

  override fun triggerHapticTest(intensity: HapticIntensity): String {
    if (intensity == HapticIntensity.DISABLED) return "Haptics are disabled"
    val style = when (intensity) {
      HapticIntensity.LIGHT -> UIImpactFeedbackStyle.UIImpactFeedbackStyleLight
      HapticIntensity.STRONG, HapticIntensity.EXTREME -> UIImpactFeedbackStyle.UIImpactFeedbackStyleHeavy
      else -> UIImpactFeedbackStyle.UIImpactFeedbackStyleMedium
    }
    dispatch_async(dispatch_get_main_queue()) {
      UIImpactFeedbackGenerator(style = style).impactOccurred()
    }
    return "Triggered ${intensity.name.lowercase()} haptic"
  }

  override fun triggerSoundTest(intensity: SoundIntensity): String {
    if (intensity == SoundIntensity.MUTED) return "Sound is muted"
    AudioServicesPlaySystemSound(1104u)
    return "Played confirmation sound"
  }

  override fun release() {
    actionBatcher.release()
    networkCallback = null
  }

  override fun getFlag(key: String, default: Boolean): Boolean {
    val nsKey = "sarim.flag.$key"
    return if (defaults.objectForKey(nsKey) == null) default else defaults.boolForKey(nsKey)
  }

  override fun setFlag(key: String, value: Boolean) {
    defaults.setBool(value, forKey = "sarim.flag.$key")
  }

  override fun shareTextFile(fileName: String, mimeType: String, title: String, content: String): Boolean {
    val safeName = fileName.replace("/", "_").replace("\\", "_").ifBlank { "export.txt" }
    val path = NSTemporaryDirectory() + safeName
    val written = (content as NSString).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    if (!written) return false
    presentShareSheet(listOf(NSURL.fileURLWithPath(path)))
    return true
  }

  override fun sendReport(spec: ReportSpec, format: String): String? {
    val now = epochMillis()
    val generated = spec.generatedLabel ?: SarimFormat.formatDate(now)
    if (format == StatementFormat.WHATSAPP_TEXT || format == StatementFormat.SMS) {
      val text = StatementTextBuilder.buildReportText(
        title = spec.title,
        name = spec.name,
        phone = spec.phone,
        dateLabel = generated,
        rangeLabel = spec.rangeLabel,
        columns = spec.columns,
        rows = spec.rows,
        summary = spec.summary,
        closingLabel = spec.closingLabel,
        closingValue = spec.closingValue,
      )
      return shareTextMessage(spec.phone, text)
    }
    val pdfSpec = StatementPdfSpec.forReport(spec, generated)
    return sharePdfSpec(pdfSpec, spec.phone, format)
  }

  override fun sendPdfReport(spec: StatementPdfSpec, format: String): String? =
    sharePdfSpec(spec, phone = "", format = format)

  override fun sendStatement(spec: StatementSpec, format: String): String? {
    val now = epochMillis()
    val generated = SarimFormat.formatDate(now)
    val safeName = "${spec.kind.filePrefix}_${spec.name.replace(Regex("[^A-Za-z0-9]"), "_")}_${SarimFormat.dateInput(now)}"
    if (format == StatementFormat.WHATSAPP_TEXT || format == StatementFormat.SMS) {
      val text = StatementTextBuilder.buildStatementText(
        kind = spec.kind,
        name = spec.name,
        phone = spec.phone,
        dateLabel = generated,
        rangeLabel = spec.rangeLabel,
        lines = spec.lines,
        closing = spec.closingForText,
      )
      return shareTextMessage(spec.phone, text)
    }
    val pdfSpec = StatementPdfSpec.forStatement(spec, safeName, now)
    return sharePdfSpec(pdfSpec, spec.phone, format)
  }

  override fun shareDayInvoice(data: DayInvoiceData): String? {
    val safeName = "Invoice_${data.name.replace(Regex("[^A-Za-z0-9]"), "_")}_${data.dayKey}"
    val progress = InvoiceLayoutSpec.computeDialProgress(data.opening, data.sold, data.got)
    val input = InvoiceRenderInput.fromDayInvoice(data, safeName).copy(
      progress = progress,
      showProgress = data.kind != StatementKind.ENTITY,
    )
    val plan = InvoiceDrawLayoutBuilder.build(
      input = input,
      logoAspectRatioHeightOverWidth = IosPdfRenderer.brandLogoAspectRatio(),
      measurer = IosPdfRenderer.uiKitMeasurer,
    )
    val pngPath = plan.pages.firstOrNull()?.let { firstPage ->
      IosPdfRenderer.renderPageToPngPath(firstPage, safeName, scale = InvoiceLayoutSpec.SCALE).getOrNull()
    }
    if (pngPath != null) {
      presentShareSheet(listOf(NSURL.fileURLWithPath(pngPath)))
      if (data.phone.isNotBlank()) openWhatsAppChat(data.phone)
      return null
    }
    val lines = buildList {
      add(data.name)
      add("Date: ${data.dateLabel}")
      if (!data.previous.isNullOrBlank()) add("Previous: ${data.previous}")
      add("Opening: ${SarimFormat.formatRs(data.opening)}")
      add("Sold: ${SarimFormat.formatRs(data.sold)}")
      add("Received: ${SarimFormat.formatRs(data.got)}")
      add("${data.dueLabel}: ${data.dueText}")
    }
    return shareTextMessage(data.phone, lines.joinToString("\n"))
  }

  private fun sharePdfSpec(spec: StatementPdfSpec, phone: String, format: String): String? {
    val path = IosPdfRenderer.createTablePdf(spec)
      .getOrElse { return it.message ?: "Unable to render PDF on iOS." }
    presentShareSheet(listOf(NSURL.fileURLWithPath(path)))
    if (format == StatementFormat.PDF_WHATSAPP && phone.isNotBlank()) {
      openWhatsAppChat(phone)
    }
    return null
  }

  private fun shareTextMessage(phone: String, text: String): String? {
    val digits = phone.filter { it.isDigit() }
    if (digits.isNotEmpty()) {
      val encoded = SarimUrlCodec.encode(text)
      if (openUrlString("https://wa.me/$digits?text=$encoded")) return null
    }
    presentShareSheet(listOf(text))
    return null
  }

  override fun dial(phone: String) {
    val cleaned = phone.filter { it.isDigit() || it == '+' }
    if (cleaned.isNotEmpty()) openUrlString("tel:$cleaned")
  }

  override fun openWhatsAppChat(phone: String?): Boolean {
    val digits = phone.orEmpty().filter { it.isDigit() }
    val url = if (digits.isNotEmpty()) "https://wa.me/$digits" else "https://wa.me/"
    return openUrlString(url)
  }

  override fun openGeoLocation(lat: Double, lng: Double, label: String): Boolean {
    val q = SarimUrlCodec.encode(label.ifBlank { "Location" })
    return openUrlString("https://maps.apple.com/?ll=$lat,$lng&q=$q")
  }

  override fun openExternalUrl(url: String): Boolean {
    val safe = SafeExternalUrls.parseSafeExternalUri(url)?.raw ?: return false
    return openUrlString(safe)
  }

  override fun ensureNotificationChannels() {
    val center = UNUserNotificationCenter.currentNotificationCenter()
    center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { _, _ -> }
  }

  override fun showBuyerInsightNotifications(plan: BuyerNotificationPlan) {
    plan.individual.forEach { item ->
      postLocalNotification("buyer_${item.key}", item.title, item.detail, timeSensitive = true)
    }
    if (plan.digest.isNotEmpty()) {
      if (plan.digest.size == 1) {
        val single = plan.digest.first()
        postLocalNotification("buyer_digest_${single.key}", single.title, single.detail)
      } else {
        postLocalNotification(
          id = "buyer_digest",
          title = "${plan.digest.size} buyer insights to review",
          body = plan.digest.take(5).joinToString("\n") { "${it.customerName}: ${it.kind.label}" },
        )
      }
    }
  }

  override fun showAppAlertNotifications(plan: AlertPlan<AppAlert>) {
    plan.individual.forEach { item ->
      postLocalNotification("alert_${item.key}", item.title, item.detail, timeSensitive = true)
    }
    if (plan.digest.isNotEmpty()) {
      if (plan.digest.size == 1) {
        val single = plan.digest.first()
        postLocalNotification("alert_digest_${single.key}", single.title, single.detail)
      } else {
        postLocalNotification(
          id = "alert_digest",
          title = "${plan.digest.size} business and data alerts",
          body = plan.digest.take(5).joinToString("\n") { it.title },
        )
      }
    }
  }

  private fun openUrlString(raw: String): Boolean {
    val url = NSURL.URLWithString(raw) ?: return false
    dispatch_async(dispatch_get_main_queue()) {
      UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any>(), completionHandler = null)
    }
    return true
  }

  private fun postLocalNotification(
    id: String,
    title: String,
    body: String,
    timeSensitive: Boolean = false,
  ) {
    val content = UNMutableNotificationContent().apply {
      setTitle(title)
      setBody(body)
      if (timeSensitive) {
        setInterruptionLevel(UNNotificationInterruptionLevel.UNNotificationInterruptionLevelTimeSensitive)
      }
    }
    val req = UNNotificationRequest.requestWithIdentifier(id, content = content, trigger = null)
    UNUserNotificationCenter.currentNotificationCenter().addNotificationRequest(req, withCompletionHandler = null)
  }

  internal fun presentShareSheet(items: List<Any>) {
    dispatch_async(dispatch_get_main_queue()) {
      val root = UIApplication.sharedApplication.keyWindow?.rootViewController ?: return@dispatch_async
      val vc = UIActivityViewController(activityItems = items, applicationActivities = null)
      root.presentViewController(vc, animated = true, completion = null)
    }
  }

  private companion object {
    const val KEY_BG_SYNC_ENABLED = "bg_sync_enabled"
    const val KEY_BUYER_INSIGHTS_BG_ENABLED = "buyer_insights_bg_enabled"
  }
}
