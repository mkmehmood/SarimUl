package com.example.desktop

import com.example.data.model.HapticIntensity
import com.example.data.model.SoundIntensity
import com.example.data.remote.notifications.NotificationTarget
import com.example.data.remote.sync.RemoteActivityAlert
import com.example.util.security.AppLockGuard
import com.example.util.pdf.DayInvoiceData
import com.example.util.pdf.InvoiceDrawLayoutBuilder
import com.example.util.pdf.InvoiceLayoutSpec
import com.example.util.pdf.InvoiceRenderInput
import com.example.util.OwnerFilePermissions
import com.example.util.pdf.ReportSpec
import com.example.util.security.SafeExternalUrls
import com.example.util.security.SafeFileNames
import com.example.util.resolveInsideDir
import com.example.util.feedback.SarimActionClassifier
import com.example.util.feedback.SarimBatchedActionNotification
import com.example.util.format.SarimFormat
import com.example.util.feedback.SarimOwnActionBatcher
import com.example.util.pdf.StatementFormat
import com.example.util.pdf.StatementKind
import com.example.util.pdf.StatementPdfSpec
import com.example.util.pdf.StatementSpec
import com.example.util.pdf.StatementTextBuilder
import com.example.util.format.toInternationalDigits
import com.example.viewmodel.SarimPlatform
import java.awt.Color as AwtColor
import java.awt.Desktop
import java.awt.GraphicsEnvironment
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon
import java.awt.datatransfer.StringSelection
import java.awt.image.BufferedImage
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.Properties
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Desktop implementation of [SarimPlatform]: PNG invoice & statement rendering, print-ready HTML exports,
 * shared Urdu WhatsApp/SMS formatter, system tray notifications, connectivity monitoring, and flags in ~/.sarim.
 */
class DesktopPlatform(
  private val home: File = File(System.getProperty("user.home"), ".sarim"),
  private val connectivityProbe: (() -> Boolean)? = null,
  private val locationProvider: DesktopLocationProvider = DesktopLocationProvider(),
) : SarimPlatform {
  private val flagsFile = File(home, "flags.properties")
  private val flags = Properties().also { p ->
    runCatching { if (flagsFile.exists()) flagsFile.inputStream().use { p.load(it) } }
  }
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val networkCallbacks = CopyOnWriteArrayList<() -> Unit>()
  @Volatile private var cachedOnline: Boolean = connectivityProbe?.invoke() ?: true
  @Volatile private var trayIcon: TrayIcon? = null
  @Volatile private var trayAttempted: Boolean = false
  @Volatile private var lastNotificationTarget: NotificationTarget? = null
  @Volatile private var notificationClickHandler: ((NotificationTarget) -> Unit)? = null
  @Volatile private var backgroundSyncEnabled: Boolean = false
  @Volatile private var backgroundSyncHandler: (suspend () -> Unit)? = null
  private var backgroundSyncJob: Job? = null
  @Volatile private var soundSetting: SoundIntensity = SoundIntensity.STANDARD
  private val trayLock = Any()
  private val actionBatcher = SarimOwnActionBatcher(
    scheduleFlush = { delayMs, flushFn ->
      val job = scope.launch {
        delay(delayMs)
        flushFn()
      }
      AutoCloseable { job.cancel() }
    },
    onFlush = ::postBatchedActionNotification,
  )

  init {
    if (connectivityProbe == null) {
      scope.launch {
        reportNetworkState(checkNetwork())
      }
    }
  }

  private fun checkNetwork(): Boolean = connectivityProbe?.invoke() ?: probeNetwork()

  fun refreshConnectivity(): Boolean = checkNetwork().also { reportNetworkState(it) }

  fun reportNetworkState(online: Boolean) {
    val changed = cachedOnline != online
    cachedOnline = online
    if (changed) {
      networkCallbacks.forEach { cb -> runCatching { cb() } }
    }
  }

  private fun probeNetwork(): Boolean {
    val hosts = listOf("firestore.googleapis.com" to 443, "1.1.1.1" to 443)
    for ((host, port) in hosts) {
      val reachable = runCatching {
        Socket().use { socket ->
          socket.connect(InetSocketAddress(host, port), 1500)
          true
        }
      }.getOrDefault(false)
      if (reachable) return true
    }
    return false
  }

  override fun isNetworkConnected(): Boolean = cachedOnline

  override fun startNetworkMonitor(callback: () -> Unit): AutoCloseable {
    networkCallbacks += callback
    val monitorJob = if (connectivityProbe != null) {
      null
    } else {
      scope.launch {
        reportNetworkState(checkNetwork())
        while (isActive) {
          delay(4_000L)
          reportNetworkState(checkNetwork())
        }
      }
    }
    return AutoCloseable {
      monitorJob?.cancel()
      networkCallbacks -= callback
    }
  }

  fun setBackgroundSyncHandler(handler: suspend () -> Unit) {
    backgroundSyncHandler = handler
  }

  fun setNotificationClickHandler(handler: (NotificationTarget) -> Unit) {
    notificationClickHandler = handler
  }

  override fun setBackgroundSyncEnabled(enabled: Boolean) {
    backgroundSyncEnabled = enabled
    backgroundSyncJob?.cancel()
    backgroundSyncJob = if (enabled) {
      scope.launch {
        while (isActive) {
          delay(120_000L)
          if (backgroundSyncEnabled && isNetworkConnected()) {
            runCatching { backgroundSyncHandler?.invoke() }
          }
        }
      }
    } else {
      null
    }
  }

  override fun enqueueBackgroundSync() {
    if (!backgroundSyncEnabled || !isNetworkConnected()) return
    scope.launch {
      runCatching { backgroundSyncHandler?.invoke() }
    }
  }

  override fun showRemoteActivityNotifications(alerts: List<RemoteActivityAlert>) {
    alerts.firstOrNull { it.targetKey.isNotBlank() }?.let { first ->
      lastNotificationTarget = NotificationTarget(
        k = first.targetKey,
        id = first.targetId,
      )
    }
    alerts.forEach { alert ->
      postDesktopNotification(
        title = alert.title,
        body = "${alert.category}: ${alert.body}",
        type = TrayIcon.MessageType.INFO,
      )
    }
  }

  override fun notifyStatus(message: String) {
    actionBatcher.notifyStatus(message)
  }

  override fun notifyLocalTransaction(event: com.example.util.SarimLocalTxEvent) {
    if (!GraphicsEnvironment.isHeadless() && SystemTray.isSupported()) actionBatcher.notifyEvent(event)
  }

  override fun deliverActionNotification(message: String): Boolean =
    !GraphicsEnvironment.isHeadless() && SystemTray.isSupported() && actionBatcher.tryNotifyStatus(message)

  override fun showBuyerInsightNotifications(plan: com.example.data.ai.BuyerNotificationPlan) {
    // Tray pop-ups while the app runs: one per HIGH insight, one digest for the rest. Tap opens the customer.
    plan.individual.forEach { ins ->
      lastNotificationTarget = NotificationTarget("customer", ins.customerId)
      postDesktopNotification(ins.title, ins.detail, TrayIcon.MessageType.WARNING)
    }
    if (plan.digest.isNotEmpty()) {
      val first = plan.digest.first()
      if (plan.digest.size == 1) {
        lastNotificationTarget = NotificationTarget("customer", first.customerId)
        postDesktopNotification(first.title, first.detail, TrayIcon.MessageType.INFO)
      } else {
        postDesktopNotification(
          "${plan.digest.size} buyer insights to review",
          plan.digest.take(5).joinToString("\n") { "${it.customerName}: ${it.kind.label}" },
          TrayIcon.MessageType.INFO,
        )
      }
    }
  }

  override fun showAppAlertNotifications(plan: com.example.data.ai.AlertPlan<com.example.data.ai.AppAlert>) {
    plan.individual.forEach { a ->
      a.customerId?.let { lastNotificationTarget = NotificationTarget("customer", it) }
      postDesktopNotification(a.title, a.detail, TrayIcon.MessageType.WARNING)
    }
    if (plan.digest.isNotEmpty()) {
      if (plan.digest.size == 1) {
        val a = plan.digest.first()
        a.customerId?.let { lastNotificationTarget = NotificationTarget("customer", it) }
        postDesktopNotification(a.title, a.detail, TrayIcon.MessageType.INFO)
      } else {
        postDesktopNotification(
          "${plan.digest.size} business and data alerts",
          plan.digest.take(5).joinToString("\n") { it.title },
          TrayIcon.MessageType.INFO,
        )
      }
    }
  }

  override fun notifyFailure(title: String, detail: String) {
    System.err.println("[Sarim] $title: $detail")
    actionBatcher.notifyFailure(title, detail)
  }

  private fun postBatchedActionNotification(batch: SarimBatchedActionNotification) {
    batch.singleTarget?.takeIf { it.k.isNotBlank() }?.let { target ->
      lastNotificationTarget = target
    }
    val type = when {
      batch.failedCount > 0 -> TrayIcon.MessageType.ERROR
      batch.accentColor == SarimActionClassifier.COLOR_AMBER -> TrayIcon.MessageType.WARNING
      else -> TrayIcon.MessageType.INFO
    }
    val body = if (batch.items.size == 1) {
      batch.contentText
    } else {
      batch.items.take(5).joinToString("\n") { "${it.title} — ${it.body}" }
    }
    postDesktopNotification(batch.title, body, type)
  }


  @Volatile private var trayOpenHandler: (() -> Unit)? = null
  @Volatile private var trayExitHandler: (() -> Unit)? = null

  /** True when the OS has a system tray, so closing the window can keep the app running in the background. */
  fun isTrayAvailable(): Boolean = !GraphicsEnvironment.isHeadless() && SystemTray.isSupported()

  /**
   * Registers what the tray icon's "Open" / "Quit" items and a double-click do, and makes sure the icon exists.
   * With the icon present, closing the window can hide it instead of quitting, so sync, alerts and buyer insights keep running.
   */
  fun setTrayHandlers(onOpen: () -> Unit, onExit: () -> Unit) {
    trayOpenHandler = onOpen
    trayExitHandler = onExit
    runCatching { ensureTrayIcon() }
  }

  private fun ensureTrayIcon(): TrayIcon? = synchronized(trayLock) {
    if (!trayAttempted) {
      trayAttempted = true
      val img = runCatching {
        Thread.currentThread().contextClassLoader.getResourceAsStream("icon.png")?.use { ImageIO.read(it) }
      }.getOrNull() ?: BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB).also { bi ->
        val g = bi.createGraphics()
        g.color = AwtColor(16, 185, 129)
        g.fillOval(1, 1, 14, 14)
        g.dispose()
      }
      val menu = java.awt.PopupMenu().apply {
        add(java.awt.MenuItem("Open Sarim").apply { addActionListener { trayOpenHandler?.invoke() } })
        addSeparator()
        add(java.awt.MenuItem("Quit").apply { addActionListener { trayExitHandler?.invoke() } })
      }
      val ti = TrayIcon(img, "Sarim — Gull & Zubair").apply {
        isImageAutoSize = true
        popupMenu = menu
        addActionListener {
          trayOpenHandler?.invoke()
          lastNotificationTarget?.let { t -> notificationClickHandler?.invoke(t) }
        }
      }
      runCatching {
        SystemTray.getSystemTray().add(ti)
        trayIcon = ti
      }
    }
    trayIcon
  }

  private fun postDesktopNotification(title: String, body: String, type: TrayIcon.MessageType) {
    runCatching {
      if (GraphicsEnvironment.isHeadless() || !SystemTray.isSupported()) return
      val icon = ensureTrayIcon()
      icon?.displayMessage(title, body, type)
    }
  }

  override val isApproximateLocation: Boolean get() = true

  override suspend fun currentLocationOrNull(): Pair<Double, Double>? {
    if (connectivityProbe != null && !isNetworkConnected()) return null
    return locationProvider.currentLocationOrNull()
  }

  override fun tapFeedback() {
    feedback(com.example.util.feedback.FeedbackKind.TAP, com.example.util.feedback.FeedbackTone.PRIMARY)
  }

  override fun feedback(kind: com.example.util.feedback.FeedbackKind, tone: com.example.util.feedback.FeedbackTone) {
    val activeSound = soundSetting
    if (activeSound == SoundIntensity.MUTED) return
    val freqHz = when {
      tone == com.example.util.feedback.FeedbackTone.ERROR || tone == com.example.util.feedback.FeedbackTone.DANGER || kind == com.example.util.feedback.FeedbackKind.REJECT -> 420.0
      tone == com.example.util.feedback.FeedbackTone.WARNING -> 560.0
      tone == com.example.util.feedback.FeedbackTone.SUCCESS || kind == com.example.util.feedback.FeedbackKind.CONFIRM -> 1040.0
      else -> 880.0
    }
    scope.launch {
      playDesktopTone(activeSound, freqHz = freqHz)
    }
  }

  override fun updateFeedbackSettings(haptic: HapticIntensity, sound: SoundIntensity) {
    soundSetting = sound
  }

  override fun release() {
    actionBatcher.release()
    backgroundSyncJob?.cancel()
    backgroundSyncJob = null
    networkCallbacks.clear()
    scope.cancel()
    synchronized(trayLock) {
      trayIcon?.let { ti ->
        runCatching {
          if (!GraphicsEnvironment.isHeadless() && SystemTray.isSupported()) {
            SystemTray.getSystemTray().remove(ti)
          }
        }
      }
      trayIcon = null
    }
  }

  override fun getFlag(key: String, default: Boolean): Boolean =
    flags.getProperty(key)?.toBooleanStrictOrNull() ?: default

  override fun setFlag(key: String, value: Boolean) {
    flags.setProperty(key, value.toString())
    runCatching {
      OwnerFilePermissions.restrictDir(home)
      flagsFile.outputStream().use { flags.store(it, "Sarim desktop flags") }
      OwnerFilePermissions.restrictFile(flagsFile)
    }
  }

  override fun dial(phone: String) {
    val clean = com.example.util.format.PhoneNumbers.primary(phone).filter { it.isDigit() || it == '+' }
    if (clean.isNotEmpty()) openExternalUrl("tel:$clean")
  }

  override fun openWhatsAppChat(phone: String?): Boolean {
    val digits = whatsappDigits(phone) ?: return false
    return openExternalUrl("https://wa.me/$digits")
  }

  override fun openGeoLocation(lat: Double, lng: Double, label: String): Boolean {
    val q = URLEncoder.encode(label.ifBlank { "Visit Pin" }, "UTF-8")
    return openExternalUrl(
      String.format(Locale.US, "https://www.openstreetmap.org/?mlat=%.6f&mlon=%.6f#map=16/%.6f/%.6f&q=%s", lat, lng, lat, lng, q),
    )
  }

  override fun openExternalUrl(url: String): Boolean = runCatching {
    val safeUri = SafeExternalUrls.parseSafeExternalUri(url) ?: return@runCatching false
    AppLockGuard.suppressFor()
    if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
      Desktop.getDesktop().browse(java.net.URI(safeUri.raw))
      true
    } else false
  }.getOrDefault(false)

  override fun triggerHapticTest(intensity: HapticIntensity): String =
    "Haptic vibration requires mobile hardware (${intensity.label} saved for mobile sync)"

  override fun triggerSoundTest(intensity: SoundIntensity): String {
    if (intensity == SoundIntensity.MUTED) return "Sound muted"
    if (playDesktopTone(intensity)) {
      return "Played desktop chime (${intensity.label})"
    }
    if (!GraphicsEnvironment.isHeadless()) {
      val beeped = runCatching {
        Toolkit.getDefaultToolkit().beep()
        true
      }.getOrDefault(false)
      if (beeped) return "Played system alert beep (${intensity.label})"
    }
    return "Audio output unavailable on this system (${intensity.label} saved)"
  }

  private fun playDesktopTone(intensity: SoundIntensity, freqHz: Double = 880.0): Boolean {
    val amplitude = when (intensity) {
      SoundIntensity.MUTED -> return false
      SoundIntensity.SOFT -> 0.14
      SoundIntensity.STANDARD -> 0.30
      SoundIntensity.LOUD -> 0.55
      SoundIntensity.EXTREME -> 0.85
    }
    return runCatching {
      val sampleRate = 44_100f
      val durationMs = 55
      val samples = ((sampleRate * durationMs) / 1000f).roundToInt().coerceAtLeast(1)
      val buffer = ByteArray(samples * 2)
      for (i in 0 until samples) {
        val env = sin(PI * i / samples)
        val wave = sin(2.0 * PI * freqHz * i / sampleRate) * amplitude * env
        val pcm = (wave * Short.MAX_VALUE).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        buffer[i * 2] = (pcm and 0xFF).toByte()
        buffer[i * 2 + 1] = ((pcm ushr 8) and 0xFF).toByte()
      }
      val format = AudioFormat(sampleRate, 16, 1, true, false)
      val info = DataLine.Info(SourceDataLine::class.java, format)
      if (!AudioSystem.isLineSupported(info)) return@runCatching false
      val line = AudioSystem.getLine(info) as SourceDataLine
      line.open(format, buffer.size)
      line.start()
      line.write(buffer, 0, buffer.size)
      line.drain()
      line.stop()
      line.close()
      true
    }.getOrDefault(false)
  }

  override fun shareTextFile(fileName: String, mimeType: String, title: String, content: String): Boolean {
    val file = writeExportFile(fileName, content) ?: return false
    openLocalFile(file)
    return true
  }

  override fun sendReport(spec: ReportSpec, format: String): String? {
    val now = System.currentTimeMillis()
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
      return shareTextMessage(spec.fileBase, spec.phone, text)
    }
    val safeName = spec.fileBase.replace(Regex("[^A-Za-z0-9_.\\-]"), "_")
    val exportsDir = File(home, "exports").apply { mkdirs() }
    val pdfSpec = StatementPdfSpec.forReport(spec.copy(fileBase = safeName), generated)
    if (format == StatementFormat.IMAGE_WHATSAPP) {
      val imgs = DesktopPdfWriter.createTableJpegs(exportsDir, pdfSpec, safeName)
        .getOrElse { return it.localizedMessage ?: "Unable to render report images." }
      openLocalFile(if (imgs.size == 1) imgs.first() else exportsDir)
      if (spec.phone.isNotBlank()) openWhatsAppChat(spec.phone)
      return null
    }
    val pdfFile = DesktopPdfWriter.createTablePdf(exportsDir, pdfSpec).getOrElse {
      val html = buildReportHtml(spec, generated)
      val htmlFile = writeExportFile("$safeName.html", html) ?: return "Unable to write report export."
      openLocalFile(htmlFile)
      if (format == StatementFormat.PDF_WHATSAPP && spec.phone.isNotBlank()) {
        openWhatsAppChat(spec.phone)
      }
      return null
    }
    openLocalFile(pdfFile)
    if (format == StatementFormat.PDF_WHATSAPP && spec.phone.isNotBlank()) {
      openWhatsAppChat(spec.phone)
    }
    return null
  }

  override fun sendPdfReport(spec: StatementPdfSpec, format: String): String? {
    val exportsDir = File(home, "exports").apply { mkdirs() }
    val pdfFile = DesktopPdfWriter.createTablePdf(exportsDir, spec)
      .getOrElse { return it.localizedMessage ?: "Unable to create PDF export." }
    openLocalFile(pdfFile)
    return null
  }

  override fun sendStatement(spec: StatementSpec, format: String): String? {
    val now = System.currentTimeMillis()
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
      return shareTextMessage(safeName, spec.phone, text)
    }
    val exportsDir = File(home, "exports").apply { mkdirs() }
    val pdfSpec = StatementPdfSpec.forStatement(spec, safeName, now)
    if (format == StatementFormat.IMAGE_WHATSAPP) {
      val imgs = DesktopPdfWriter.createTableJpegs(exportsDir, pdfSpec, safeName)
        .getOrElse { return it.localizedMessage ?: "Unable to render statement images." }
      openLocalFile(if (imgs.size == 1) imgs.first() else exportsDir)
      if (spec.phone.isNotBlank()) openWhatsAppChat(spec.phone)
      return null
    }
    val pdfFile = DesktopPdfWriter.createTablePdf(exportsDir, pdfSpec).getOrElse {
      val html = buildStatementHtml(spec, generated)
      val htmlFile = writeExportFile("$safeName.html", html) ?: return "Unable to write statement export."
      openLocalFile(htmlFile)
      if (format == StatementFormat.PDF_WHATSAPP && spec.phone.isNotBlank()) {
        openWhatsAppChat(spec.phone)
      }
      return null
    }
    openLocalFile(pdfFile)
    if (format == StatementFormat.PDF_WHATSAPP && spec.phone.isNotBlank()) {
      openWhatsAppChat(spec.phone)
    }
    return null
  }

  override fun shareDayInvoice(data: DayInvoiceData): String? {
    val safeName = "Invoice_${data.name.replace(Regex("[^A-Za-z0-9]"), "_")}_${data.dayKey}"
    val progress = InvoiceLayoutSpec.computeDialProgress(data.opening, data.sold, data.got)
    val png = renderInvoicePng(
      fileBase = safeName,
      data = data,
      progress = progress,
      showProgress = data.kind != StatementKind.ENTITY,
    ).getOrNull()
    if (png != null) {
      openLocalFile(png)
      if (data.phone.isNotBlank()) openWhatsAppChat(data.phone)
      return null
    }
    val file = writeExportFile("$safeName.html", buildInvoiceHtml(data)) ?: return "Unable to create invoice file."
    openLocalFile(file)
    return null
  }

  private fun shareTextMessage(baseName: String, phone: String, text: String): String? {
    runCatching {
      if (!GraphicsEnvironment.isHeadless()) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
      }
    }
    val file = writeExportFile("${baseName}_message.txt", text)
    val digits = whatsappDigits(phone)
    if (digits != null) {
      val url = "https://wa.me/$digits?text=${URLEncoder.encode(text, "UTF-8")}"
      if (openExternalUrl(url)) return null
    }
    if (file != null) {
      openLocalFile(file)
      return null
    }
    return "Unable to open message export."
  }

  private fun writeExportFile(fileName: String, content: String): File? = runCatching {
    val dir = File(home, "exports")
    OwnerFilePermissions.restrictDir(dir)
    val safeName = SafeFileNames.sanitizeFileName(fileName, fallback = "export.txt")
    val target = SafeFileNames.resolveInsideDir(dir, safeName)
    target.writeText(content)
    OwnerFilePermissions.restrictFile(target)
    target
  }.getOrNull()

  private fun openLocalFile(file: File) {
    runCatching {
      AppLockGuard.suppressFor()
      if (Desktop.isDesktopSupported()) {
        val d = Desktop.getDesktop()
        when {
          d.isSupported(Desktop.Action.OPEN) -> d.open(file)
          d.isSupported(Desktop.Action.BROWSE) -> d.browse(file.toURI())
        }
      }
    }
  }

  private fun whatsappDigits(phone: String?): String? = toInternationalDigits(phone).takeIf { it.isNotEmpty() }

  private fun loadBrandLogo(): BufferedImage? = runCatching {
    DesktopPlatform::class.java.getResourceAsStream("/brand_logo.jpg")?.use { ImageIO.read(it) }
      ?: Thread.currentThread().contextClassLoader.getResourceAsStream("brand_logo.jpg")?.use { ImageIO.read(it) }
  }.getOrNull()

  /** Renders the daily invoice PNG using shared [InvoiceDrawLayoutBuilder] and [DesktopPdfWriter]. */
  private fun renderInvoicePng(
    fileBase: String,
    data: DayInvoiceData,
    progress: Float,
    showProgress: Boolean,
  ): Result<File> = runCatching {
    val logo = loadBrandLogo()
    val logoRatio = logo?.takeIf { it.width > 0 }?.let { it.height.toFloat() / it.width.toFloat() }
    val input = InvoiceRenderInput.fromDayInvoice(data, fileBase).copy(
      progress = progress,
      showProgress = showProgress,
    )
    val plan = InvoiceDrawLayoutBuilder.build(input, logoRatio, DesktopPdfWriter.awtMeasurer)
    val bmp = DesktopPdfWriter.renderPageImage(plan.pages.first(), scale = InvoiceLayoutSpec.SCALE, logo = logo)
    val dir = File(home, "exports").apply { mkdirs() }
    val outFile = File(dir, "$fileBase.png")
    ImageIO.write(bmp, "png", outFile)
    outFile
  }

  private fun esc(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

  private fun buildReportHtml(spec: ReportSpec, generated: String): String = buildString {
    val hexAccent = String.format("#%06X", spec.accent and 0xFFFFFF)
    appendLine("<!doctype html><html><head><meta charset='utf-8'><title>${esc(spec.title)}</title>")
    appendLine("<style>body{font-family:'Plus Jakarta Sans',system-ui,-apple-system,sans-serif;margin:28px;color:#0f172a;background:#f8fafc}")
    appendLine(".card{max-width:960px;margin:auto;background:#fff;border-radius:14px;padding:24px;box-shadow:0 4px 20px rgba(0,0,0,.06)}")
    appendLine(".bar{display:flex;justify-content:space-between;align-items:center;border-bottom:3px solid $hexAccent;padding-bottom:12px;margin-bottom:16px}")
    appendLine("h1{margin:0;color:$hexAccent;font-size:22px}.meta{color:#475569;font-size:13px;margin-top:4px}")
    appendLine(".printBtn{background:$hexAccent;color:#fff;border:none;border-radius:8px;padding:8px 14px;font-weight:700;cursor:pointer}@media print{.printBtn{display:none}}")
    appendLine("table{width:100%;border-collapse:collapse;font-size:13px}th,td{padding:8px 10px;border-bottom:1px solid #e2e8f0;text-align:left}")
    appendLine("th{background:$hexAccent;color:#fff;font-weight:700}.num{text-align:right}.ctr{text-align:center}")
    appendLine(".summary{margin-top:16px;padding:14px;background:#f8fafc;border-radius:10px;border-left:4px solid $hexAccent}</style></head><body><div class='card'>")
    appendLine("<div class='bar'><div><h1>${esc(spec.title)}</h1><div class='meta'>GULL AND ZUBAIR NASWAR DEALERS &bull; ${esc(spec.name)} &bull; ${esc(spec.rangeLabel)} &bull; Generated ${esc(generated)}</div></div><button class='printBtn' onclick='window.print()'>Print / Save PDF</button></div>")
    appendLine("<table><thead><tr>")
    spec.columns.forEach { col ->
      val cls = when {
        col.right -> " class='num'"
        col.center -> " class='ctr'"
        else -> ""
      }
      appendLine("<th$cls>${esc(col.title)}</th>")
    }
    appendLine("</tr></thead><tbody>")
    spec.rows.forEach { row ->
      appendLine("<tr>")
      spec.columns.forEachIndexed { idx, col ->
        val cell = esc(row.getOrElse(idx) { "" }).replace("\n", "<br/>")
        val cls = when {
          col.right -> " class='num'"
          col.center -> " class='ctr'"
          else -> ""
        }
        appendLine("<td$cls>$cell</td>")
      }
      appendLine("</tr>")
    }
    appendLine("</tbody></table><div class='summary'>")
    spec.summary.forEach { (k, v) -> appendLine("<div><strong>${esc(k)}:</strong> ${esc(v)}</div>") }
    appendLine("<div style='margin-top:6px;font-size:15px'><strong>${esc(spec.closingLabel)}: ${esc(spec.closingValue)}</strong></div>")
    appendLine("</div></div></body></html>")
  }

  private fun buildStatementHtml(spec: StatementSpec, generated: String): String {
    val accentHex = String.format("#%06X", (spec.accent ?: 0x28A745) and 0xFFFFFF)
    return buildString {
      appendLine("<!doctype html><html><head><meta charset='utf-8'><title>${esc(spec.kind.pdfTitle)} — ${esc(spec.name)}</title>")
      appendLine("<style>body{font-family:'Plus Jakarta Sans',system-ui,-apple-system,sans-serif;margin:28px;color:#0f172a;background:#f8fafc}")
      appendLine(".card{max-width:960px;margin:auto;background:#fff;border-radius:14px;padding:24px;box-shadow:0 4px 20px rgba(0,0,0,.06)}")
      appendLine(".bar{display:flex;justify-content:space-between;align-items:center;border-bottom:3px solid $accentHex;padding-bottom:12px;margin-bottom:16px}")
      appendLine("h1{margin:0;color:$accentHex;font-size:22px}.meta{color:#475569;font-size:13px;margin-top:4px}")
      appendLine(".printBtn{background:$accentHex;color:#fff;border:none;border-radius:8px;padding:8px 14px;font-weight:700;cursor:pointer}@media print{.printBtn{display:none}}")
      appendLine("table{width:100%;border-collapse:collapse;font-size:13px}th,td{padding:8px 10px;border-bottom:1px solid #e2e8f0;text-align:left}")
      appendLine("th{background:$accentHex;color:#fff}.num{text-align:right}.ctr{text-align:center}.sum{margin-top:16px;padding:14px;background:#f8fafc;border-radius:10px;border-left:4px solid $accentHex}</style></head><body><div class='card'>")
      appendLine("<div class='bar'><div><h1>${esc(spec.kind.pdfTitle)}</h1><div class='meta'>GULL AND ZUBAIR NASWAR DEALERS &bull; ${esc(spec.name)} ${if (spec.phone.isNotBlank()) "&bull; ${esc(spec.phone)}" else ""} &bull; ${esc(spec.rangeLabel)} &bull; Generated ${esc(generated)}</div></div><button class='printBtn' onclick='window.print()'>Print / Save PDF</button></div>")
      appendLine("<table><thead><tr><th>Date</th><th>Type</th><th>Details</th><th class='num'>Debit</th><th class='num'>Credit</th><th class='ctr'>Balance</th></tr></thead><tbody>")
      spec.lines.forEach { l ->
        appendLine("<tr><td>${esc(l.date)}</td><td>${esc(l.type).replace("\n", "<br/>")}</td><td>${esc(l.details).replace("\n", "<br/>")}</td><td class='num'>${esc(l.debit)}</td><td class='num'>${esc(l.credit)}</td><td class='ctr'>${esc(l.balance).replace("\n", "<br/>")}</td></tr>")
      }
      appendLine("</tbody></table><div class='sum'>")
      spec.totals?.top?.let { appendLine("<div>${esc(it.text)}</div>") }
      spec.totals?.left?.let { appendLine("<div>${esc(it.text)}</div>") }
      spec.totals?.right?.let { appendLine("<div>${esc(it.text)}</div>") }
      spec.totals?.closing?.let { appendLine("<div style='margin-top:6px;font-weight:700;font-size:15px'>${esc(it.text)}</div>") }
      appendLine("</div></div></body></html>")
    }
  }

  private fun buildInvoiceHtml(data: DayInvoiceData): String = buildString {
    appendLine("<!doctype html><html><head><meta charset='utf-8'><title>Invoice — ${esc(data.name)}</title>")
    appendLine("<style>body{font-family:'Plus Jakarta Sans',system-ui,-apple-system,sans-serif;margin:28px;color:#0f172a;background:#f8fafc}")
    appendLine(".card{max-width:560px;margin:auto;background:#fff;border-radius:16px;padding:24px;box-shadow:0 4px 20px rgba(0,0,0,.08)}")
    appendLine("h1{margin:0 0 4px;color:#15803d;font-size:20px}.meta{color:#64748b;font-size:13px;margin-bottom:14px}")
    appendLine(".row{display:flex;justify-content:space-between;padding:8px 0;border-bottom:1px solid #f1f5f9}.sub{font-size:12px;color:#64748b}")
    appendLine(".due{margin-top:14px;padding:12px;border-radius:10px;background:#f0fdf4;display:flex;justify-content:space-between;font-weight:700}</style></head><body><div class='card'>")
    appendLine("<h1>Gull &amp; Zubair — Daily Invoice</h1>")
    appendLine("<div class='meta'>${esc(data.name)} &bull; ${esc(data.dateLabel)}</div>")
    data.previous?.let { appendLine("<div class='row'><div>Previous balance</div><div>${esc(it)}</div></div>") }
    data.lines.forEach { l ->
      appendLine("<div class='row'><div><strong>${esc(l.title)}</strong>${if (l.sub.isNotBlank()) "<div class='sub'>${esc(l.sub)}</div>" else ""}</div><div>${esc(l.amount)}</div></div>")
    }
    data.totals.forEach { l -> appendLine("<div class='row'><div><strong>${esc(l.title)}</strong></div><div><strong>${esc(l.amount)}</strong></div></div>") }
    appendLine("<div class='due'><span>${esc(data.dueLabel)}</span><span>${esc(data.dueText)}</span></div>")
    appendLine("<div style='margin-top:14px;font-size:12px;color:#64748b'>${esc(data.kind.greeting)}</div></div></body></html>")
  }
}
