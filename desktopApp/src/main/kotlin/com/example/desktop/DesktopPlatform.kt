package com.example.desktop

import com.example.data.model.HapticIntensity
import com.example.data.model.SoundIntensity
import com.example.data.remote.NotificationTarget
import com.example.data.remote.RemoteActivityAlert
import com.example.util.AppLockGuard
import com.example.util.DayInvoiceData
import com.example.util.InvoiceLayoutSpec
import com.example.util.ReportSpec
import com.example.util.SarimActionClassifier
import com.example.util.SarimBatchedActionNotification
import com.example.util.SarimFormat
import com.example.util.SarimOwnActionBatcher
import com.example.util.StatementFormat
import com.example.util.StatementKind
import com.example.util.StatementLayout
import com.example.util.StatementSpec
import com.example.util.StatementTextBuilder
import com.example.util.StatementTotals
import com.example.util.toInternationalDigits
import com.example.viewmodel.SarimPlatform
import java.awt.BasicStroke
import java.awt.Color as AwtColor
import java.awt.Desktop
import java.awt.Font as AwtFont
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.LinearGradientPaint
import java.awt.MultipleGradientPaint
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon
import java.awt.datatransfer.StringSelection
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Point2D
import java.awt.geom.RoundRectangle2D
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
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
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

  private fun postDesktopNotification(title: String, body: String, type: TrayIcon.MessageType) {
    runCatching {
      if (GraphicsEnvironment.isHeadless() || !SystemTray.isSupported()) return
      val icon = synchronized(trayLock) {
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
          val ti = TrayIcon(img, "Sarim — Gull & Zubair").apply {
            isImageAutoSize = true
            addActionListener {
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
      icon?.displayMessage(title, body, type)
    }
  }

  override suspend fun currentLocationOrNull(): Pair<Double, Double>? = null

  override fun tapFeedback() {
    val activeSound = soundSetting
    if (activeSound == SoundIntensity.MUTED) return
    scope.launch {
      playDesktopTone(activeSound)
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
      home.mkdirs()
      flagsFile.outputStream().use { flags.store(it, "Sarim desktop flags") }
    }
  }

  override fun dial(phone: String) {
    val clean = phone.filter { it.isDigit() || it == '+' }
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
    AppLockGuard.suppressFor()
    if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
      Desktop.getDesktop().browse(URI(url))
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

  private fun playDesktopTone(intensity: SoundIntensity): Boolean {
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
      val freqHz = 880.0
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
    val pdfSpec = DesktopPdfSpec(
      fileBaseName = safeName,
      title = spec.title,
      rangeLabel = spec.rangeLabel,
      accent = spec.accent,
      infoLeft = buildList {
        add("Name" to spec.name)
        if (spec.phone.isNotBlank() && spec.phone != "N/A") add("Phone" to spec.phone)
      },
      generated = generated.substringBefore(" at "),
      footerStamp = generated,
      columns = spec.columns.map { if (it.right) it.copy(bold = true) else it },
      rows = spec.rows,
      totals = StatementTotals(
        fill = 0xF5F7FA,
        kv = spec.summary.filter { it.second.isNotBlank() },
        closingKv = if (spec.closingLabel.isNotBlank() || spec.closingValue.isNotBlank()) spec.closingLabel to spec.closingValue else null,
      ),
      emptyText = "No records for this period.",
    )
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
    val isEntity = spec.kind == StatementKind.ENTITY
    val accent = spec.accent ?: StatementLayout.accentRgb(spec.kind)
    val columns = StatementLayout.columnsFor(spec.kind)
    val rows = StatementLayout.rowsFor(spec)
    val exportsDir = File(home, "exports").apply { mkdirs() }
    val pdfSpec = DesktopPdfSpec(
      fileBaseName = safeName,
      title = spec.kind.pdfTitle,
      rangeLabel = spec.rangeLabel,
      accent = accent,
      infoLeft = spec.infoLeft.ifEmpty {
        listOfNotNull("Name" to spec.name, spec.phone.takeIf { it.isNotBlank() }?.let { "Phone" to it })
      },
      infoRight = spec.infoRight,
      generated = generated,
      footerStamp = "$generated at ${SarimFormat.formatClock(now)}",
      sectionLabel = if (isEntity) "PAYMENT TRANSACTIONS" else "INDIVIDUAL TRANSACTIONS",
      columns = columns,
      rows = rows,
      openingRow = spec.hasPrior,
      totals = spec.totals ?: StatementTotals(
        fill = 0xECFDF5,
        kv = spec.summary,
        closingKv = spec.closingLabel to spec.closingValue,
      ),
      emptyText = if (isEntity) "No payment transactions recorded for this period." else "No sales recorded for this period.",
    )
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
    val dir = File(home, "exports").apply { mkdirs() }
    File(dir, fileName).also { it.writeText(content) }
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

  private fun wrapAwt(text: String, g: Graphics2D, font: AwtFont, maxW: Float): List<String> {
    val fm = g.getFontMetrics(font)
    return InvoiceLayoutSpec.wrapWords(text, maxW) { fm.stringWidth(it).toFloat() }
  }

  /** Renders the daily invoice PNG using shared [InvoiceLayoutSpec] matching Android 1:1. */
  private fun renderInvoicePng(
    fileBase: String,
    data: DayInvoiceData,
    progress: Float,
    showProgress: Boolean,
  ): Result<File> = runCatching {
    val s = InvoiceLayoutSpec.SCALE
    val w = InvoiceLayoutSpec.CANVAS_WIDTH
    val pad = InvoiceLayoutSpec.PAD
    val innerW = InvoiceLayoutSpec.INNER_WIDTH
    fun awtArgb(argb: Int) = AwtColor(argb, true)
    fun alphaColor(argb: Int, a: Float) = AwtColor(InvoiceLayoutSpec.withAlpha(argb, a), true)
    val ink = awtArgb(InvoiceLayoutSpec.COLOR_INK)
    val strong = awtArgb(InvoiceLayoutSpec.COLOR_STRONG)
    val danger = awtArgb(InvoiceLayoutSpec.COLOR_DANGER)
    val accentArgb = InvoiceLayoutSpec.COLOR_ACCENT
    val cyanArgb = InvoiceLayoutSpec.COLOR_CYAN
    val amber = awtArgb(InvoiceLayoutSpec.COLOR_AMBER)

    val logo = loadBrandLogo()
    val brandFont = DesktopFonts.cinzel(InvoiceLayoutSpec.BRAND_SIZE * s, bold = true, tracking = 0.08f)
    val tagFont = DesktopFonts.plusJakarta(InvoiceLayoutSpec.TAG_SIZE * s, bold = true, tracking = 0.25f)
    val greetFont = DesktopFonts.plusJakarta(InvoiceLayoutSpec.GREET_SIZE * s, bold = true, tracking = 0.22f)
    val nameFont = DesktopFonts.cinzel(InvoiceLayoutSpec.NAME_SIZE * s, bold = true, tracking = 0.03f)
    val phoneFont = DesktopFonts.plusJakarta(InvoiceLayoutSpec.PHONE_SIZE * s, bold = true, tracking = 0.14f)
    val whenFont = DesktopFonts.plusJakarta(InvoiceLayoutSpec.WHEN_SIZE * s, bold = true, tracking = 0.18f)
    val titleFont = DesktopFonts.plusJakarta(InvoiceLayoutSpec.TITLE_SIZE * s, bold = true)
    val subFont = DesktopFonts.plusJakarta(InvoiceLayoutSpec.SUB_SIZE * s, bold = false)
    val amtFont = DesktopFonts.plusJakarta(InvoiceLayoutSpec.AMOUNT_SIZE * s, bold = true)
    val dueKeyFont = DesktopFonts.plusJakarta(InvoiceLayoutSpec.DUE_KEY_SIZE * s, bold = true, tracking = 0.22f)
    val dueValFont = DesktopFonts.cinzel(InvoiceLayoutSpec.DUE_VALUE_SIZE * s, bold = true, tracking = 0.02f)
    val thanksFont = DesktopFonts.playfairDisplay(InvoiceLayoutSpec.THANKS_SIZE * s, italic = true)

    val rows = InvoiceLayoutSpec.buildRows(data)
    val scratch = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics()
    val textLeft = InvoiceLayoutSpec.TEXT_LEFT
    val textRight = InvoiceLayoutSpec.TEXT_RIGHT
    class Laid(val r: InvoiceLayoutSpec.RowSpec, val titleLines: List<String>, val subLines: List<String>, val h: Float)
    val laid: List<Laid>
    val nameLines: List<String>
    try {
      val amtFm = scratch.getFontMetrics(amtFont)
      laid = rows.map { r ->
        val maxW = (textRight - textLeft - 12f) * s - amtFm.stringWidth(r.displayAmount)
        val tl = wrapAwt(r.title, scratch, titleFont, maxW.coerceAtLeast(80f))
        val sl = if (r.sub.isBlank()) emptyList() else wrapAwt(r.sub, scratch, subFont, maxW.coerceAtLeast(80f))
        Laid(r, tl, sl, InvoiceLayoutSpec.rowHeight(tl.size, sl.size))
      }
      nameLines = wrapAwt(data.name.uppercase(), scratch, nameFont, (innerW - 60f) * s)
    } finally {
      scratch.dispose()
    }

    val logoH = if (logo != null) innerW * logo.height / logo.width else 0f
    val hasPhone = data.phone.isNotBlank() && data.phone != "N/A"
    val m = InvoiceLayoutSpec.computeVerticalMetrics(
      logoH = logoH,
      nameLineCount = nameLines.size,
      hasPhone = hasPhone,
      rowHeights = laid.map { it.h },
    )

    val bmp = BufferedImage((w * s).roundToInt(), (m.totalH * s).roundToInt().coerceAtLeast(100), BufferedImage.TYPE_INT_RGB)
    val g = bmp.createGraphics()
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
      g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
      g.color = AwtColor.WHITE
      g.fillRect(0, 0, bmp.width, bmp.height)

      // Top radial wash
      g.paint = RadialGradientPaint(
        Point2D.Float(w * s / 2f, (-60f + 0.42f * 520f) * s),
        398f * s,
        floatArrayOf(0f, 0.38f, 0.68f),
        arrayOf(alphaColor(accentArgb, 0.22f), alphaColor(cyanArgb, 0.12f), alphaColor(cyanArgb, 0f)),
      )
      g.fillRect(0, 0, bmp.width, bmp.height)

      // Logo card
      if (logo != null) {
        val lx = pad * s
        val ly = m.logoTop * s
        val lw = innerW * s
        val lh = logoH * s
        val arc = 28f
        g.color = AwtColor.WHITE
        g.fill(RoundRectangle2D.Float(lx, ly, lw, lh, arc, arc))
        val prevClip = g.clip
        g.clip = RoundRectangle2D.Float(lx + 4f, ly + 4f, lw - 8f, lh - 8f, arc - 4f, arc - 4f)
        g.drawImage(logo, (lx + 4f).roundToInt(), (ly + 4f).roundToInt(), (lw - 8f).roundToInt(), (lh - 8f).roundToInt(), null)
        g.clip = prevClip
        g.color = alphaColor(InvoiceLayoutSpec.COLOR_INK, 0.55f)
        g.stroke = BasicStroke(2f * s)
        g.draw(RoundRectangle2D.Float(lx + s, ly + s, lw - 2f * s, lh - 2f * s, arc - 2f, arc - 2f))
      }

      fun drawCentered(text: String, font: AwtFont, color: AwtColor, baselineCss: Float) {
        g.font = font
        g.color = color
        val tw = g.fontMetrics.stringWidth(text)
        g.drawString(text, w * s / 2f - tw / 2f, baselineCss * s)
      }

      drawCentered(InvoiceLayoutSpec.BRAND_TITLE, brandFont, strong, InvoiceLayoutSpec.baseline(m.brandTop, InvoiceLayoutSpec.BRAND_SIZE, m.brandH))
      drawCentered(InvoiceLayoutSpec.BRAND_TAGLINE, tagFont, ink, InvoiceLayoutSpec.baseline(m.tagTop, InvoiceLayoutSpec.TAG_SIZE, m.tagH))

      // Divider rule
      val rx0 = (w / 2f - 60f) * s
      val rx1 = (w / 2f + 60f) * s
      g.paint = LinearGradientPaint(
        rx0, 0f, rx1, 0f,
        floatArrayOf(0f, 0.5f, 1f),
        arrayOf(alphaColor(InvoiceLayoutSpec.COLOR_STRONG, 0f), alphaColor(InvoiceLayoutSpec.COLOR_STRONG, 0.32f), alphaColor(InvoiceLayoutSpec.COLOR_STRONG, 0f)),
        MultipleGradientPaint.CycleMethod.NO_CYCLE,
      )
      g.fillRect(rx0.roundToInt(), (m.ruleTop * s).roundToInt(), (rx1 - rx0).roundToInt(), (1f * s).roundToInt().coerceAtLeast(1))
      g.color = ink
      g.fill(Ellipse2D.Float(w * s / 2f - 2.5f * s, (m.ruleTop + 0.5f) * s - 2.5f * s, 5f * s, 5f * s))

      // Dial arc
      run {
        val k = m.dialW / 300f
        val svgH = 80f * k
        val left = (w - m.dialW) / 2f
        val svgTop = m.dialTop + m.dialH - svgH
        fun vx(x: Float) = (left + x * k) * s
        fun vy(yv: Float) = (svgTop + (yv - 70f) * k) * s
        val ax = vx(26f)
        val ay = vy(26f)
        val aw = vx(274f) - vx(26f)
        g.color = alphaColor(InvoiceLayoutSpec.COLOR_STRONG, 0.25f)
        g.stroke = BasicStroke(1.4f * k * s, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(4f * s, 8f * s), 0f)
        g.draw(Arc2D.Float(ax, ay, aw, aw, 0f, 180f, Arc2D.OPEN))
        if (showProgress) {
          val p = progress.coerceIn(0f, 1f)
          if (p > 0f) {
            g.color = ink
            g.stroke = BasicStroke(3f * k * s, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(Arc2D.Float(ax, ay, aw, aw, 180f, -180f * p, Arc2D.OPEN))
          }
        }
        fun dot(cx: Float, cy: Float, r: Float) {
          g.color = amber
          g.fill(Ellipse2D.Float(cx - r * k * s, cy - r * k * s, 2f * r * k * s, 2f * r * k * s))
        }
        dot(vx(26f), vy(150f), 3.8f)
        dot(vx(274f), vy(150f), 3.8f)
        if (showProgress) {
          val pt = InvoiceLayoutSpec.dialMarkerPoint(progress)
          dot(vx(pt.x), vy(pt.y), 3.6f)
        }
      }

      // Dial text
      var ty = m.dialTop + m.dialH - m.dialContent
      drawCentered(data.kind.greeting.uppercase(), greetFont, ink, InvoiceLayoutSpec.baseline(ty, InvoiceLayoutSpec.GREET_SIZE, m.greetH))
      ty += m.greetH + 2f
      nameLines.forEachIndexed { i, ln ->
        drawCentered(ln, nameFont, strong, ty + i * InvoiceLayoutSpec.NAME_SIZE * 1.12f + InvoiceLayoutSpec.NAME_SIZE * 0.92f)
      }
      ty += m.nameH
      if (m.phoneH > 0f) {
        ty += 2f
        drawCentered(data.phone, phoneFont, strong, InvoiceLayoutSpec.baseline(ty, InvoiceLayoutSpec.PHONE_SIZE, InvoiceLayoutSpec.PHONE_SIZE * 1.3f))
        ty += InvoiceLayoutSpec.PHONE_SIZE * 1.3f
      }
      ty += 5f
      g.font = whenFont
      val kW = g.fontMetrics.stringWidth("DATE")
      val vW = g.fontMetrics.stringWidth(data.dateLabel.uppercase())
      val sx = w * s / 2f - (kW + 10f * s + vW) / 2f
      val dBl = InvoiceLayoutSpec.baseline(ty, InvoiceLayoutSpec.WHEN_SIZE, InvoiceLayoutSpec.WHEN_SIZE * 1.3f) * s
      g.color = ink
      g.drawString("DATE", sx, dBl)
      g.color = strong
      g.drawString(data.dateLabel.uppercase(), sx + kW + 10f * s, dBl)

      // Line-item panel
      val panelRect = RoundRectangle2D.Float(pad * s, m.panelTop * s, innerW * s, m.panelH * s, 20f * s, 20f * s)
      g.color = alphaColor(0xFFFFFFFF.toInt(), 0.85f)
      g.fill(panelRect)
      g.color = alphaColor(InvoiceLayoutSpec.COLOR_STRONG, 0.22f)
      g.stroke = BasicStroke(1f * s)
      g.draw(panelRect)

      var ry = m.panelTop + 1f
      laid.forEachIndexed { i, item ->
        val isLast = i == laid.lastIndex
        if (item.r.kind == InvoiceLayoutSpec.RowKind.TOTAL) {
          g.color = alphaColor(InvoiceLayoutSpec.COLOR_STRONG, 0.28f)
          g.stroke = BasicStroke(1f * s)
          g.drawLine((textLeft * s).roundToInt(), (ry * s).roundToInt(), (textRight * s).roundToInt(), (ry * s).roundToInt())
        }
        var rowY = ry + 5f
        g.font = titleFont
        g.color = if (item.r.kind == InvoiceLayoutSpec.RowKind.PREVIOUS) danger else strong
        item.titleLines.forEach { ln ->
          g.drawString(ln, textLeft * s, (rowY + InvoiceLayoutSpec.TITLE_SIZE * 1.05f) * s)
          rowY += InvoiceLayoutSpec.TITLE_LINE_HEIGHT
        }
        if (item.subLines.isNotEmpty()) {
          rowY += 1f
          g.font = subFont
          g.color = alphaColor(InvoiceLayoutSpec.COLOR_STRONG, 0.72f)
          item.subLines.forEach { ln ->
            g.drawString(ln, textLeft * s, (rowY + InvoiceLayoutSpec.SUB_SIZE * 1.02f) * s)
            rowY += InvoiceLayoutSpec.SUB_LINE_HEIGHT
          }
        }
        val amtTxt = item.r.displayAmount
        g.font = amtFont
        g.color = when {
          item.r.kind == InvoiceLayoutSpec.RowKind.PREVIOUS -> danger
          item.r.incoming -> ink
          else -> strong
        }
        val aw = g.fontMetrics.stringWidth(amtTxt)
        val firstBl = (ry + 5f + InvoiceLayoutSpec.TITLE_SIZE * 1.05f) * s
        g.drawString(amtTxt, textRight * s - aw, firstBl)
        ry += item.h
        if (!isLast && item.r.kind != InvoiceLayoutSpec.RowKind.TOTAL && laid[i + 1].r.kind != InvoiceLayoutSpec.RowKind.TOTAL) {
          g.color = alphaColor(InvoiceLayoutSpec.COLOR_STRONG, 0.24f)
          g.stroke = BasicStroke(1.2f * s, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(1.5f * s, 4f * s), 0f)
          g.drawLine((textLeft * s).roundToInt(), ((ry - 1f) * s).roundToInt(), (textRight * s).roundToInt(), ((ry - 1f) * s).roundToInt())
        }
      }

      drawCentered(data.dueLabel.uppercase(), dueKeyFont, ink, InvoiceLayoutSpec.baseline(m.dueKTop, InvoiceLayoutSpec.DUE_KEY_SIZE, InvoiceLayoutSpec.DUE_KEY_SIZE * 1.3f))
      drawCentered(data.dueText, dueValFont, if (data.dueNegative) ink else strong, m.dueVTop + InvoiceLayoutSpec.DUE_VALUE_SIZE * 0.95f)
      drawCentered(InvoiceLayoutSpec.THANK_YOU_TEXT, thanksFont, strong, InvoiceLayoutSpec.baseline(m.thanksTop, InvoiceLayoutSpec.THANKS_SIZE, InvoiceLayoutSpec.THANKS_SIZE * 1.3f))
      g.color = ink
      g.fill(Ellipse2D.Float(w * s / 2f - 3f * s, m.footTop * s, 6f * s, 6f * s))
    } finally {
      g.dispose()
    }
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
