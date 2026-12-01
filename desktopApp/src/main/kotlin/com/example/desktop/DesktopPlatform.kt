package com.example.desktop

import com.example.data.model.HapticIntensity
import com.example.data.model.SoundIntensity
import com.example.data.remote.RemoteActivityAlert
import com.example.util.DayInvoiceData
import com.example.util.ReportSpec
import com.example.util.SarimFormat
import com.example.util.StatementFormat
import com.example.util.StatementKind
import com.example.util.StatementSpec
import com.example.viewmodel.SarimPlatform
import java.awt.Desktop
import java.awt.Toolkit
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.Properties
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Desktop implementation of [SarimPlatform]: file/HTML exports, browser/WhatsApp links, connectivity monitoring, flags in ~/.sarim. */
class DesktopPlatform(private val home: File = File(System.getProperty("user.home"), ".sarim")) : SarimPlatform {
  private val flagsFile = File(home, "flags.properties")
  private val flags = Properties().also { p ->
    runCatching { if (flagsFile.exists()) flagsFile.inputStream().use { p.load(it) } }
  }
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val networkCallbacks = CopyOnWriteArrayList<() -> Unit>()
  @Volatile private var cachedOnline: Boolean = true

  init {
    scope.launch {
      reportNetworkState(probeNetwork())
    }
  }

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
    val monitorJob = scope.launch {
      reportNetworkState(probeNetwork())
      while (isActive) {
        delay(4_000L)
        reportNetworkState(probeNetwork())
      }
    }
    return AutoCloseable {
      monitorJob.cancel()
      networkCallbacks -= callback
    }
  }

  override fun setBackgroundSyncEnabled(enabled: Boolean) {}
  override fun showRemoteActivityNotifications(alerts: List<RemoteActivityAlert>) {}
  override fun notifyStatus(message: String) {}
  override fun notifyFailure(title: String, detail: String) {
    System.err.println("[Sarim] $title: $detail")
  }
  override suspend fun currentLocationOrNull(): Pair<Double, Double>? = null
  override fun tapFeedback() {}
  override fun updateFeedbackSettings(haptic: HapticIntensity, sound: SoundIntensity) {}
  override fun release() {
    networkCallbacks.clear()
    scope.cancel()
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
    return openExternalUrl(String.format(Locale.US, "https://www.openstreetmap.org/?mlat=%.6f&mlon=%.6f#map=16/%.6f/%.6f&q=%s", lat, lng, lat, lng, q))
  }

  override fun openExternalUrl(url: String): Boolean = runCatching {
    if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
      Desktop.getDesktop().browse(URI(url))
      true
    } else false
  }.getOrDefault(false)

  override fun triggerHapticTest(intensity: HapticIntensity): String =
    "Haptic vibration requires mobile hardware (${intensity.label} saved for mobile sync)"

  override fun triggerSoundTest(intensity: SoundIntensity): String {
    if (intensity == SoundIntensity.MUTED) return "Sound muted"
    return runCatching {
      Toolkit.getDefaultToolkit().beep()
      "Played desktop system chime (${intensity.label})"
    }.getOrElse { "Audio output unavailable on this system" }
  }

  override fun shareTextFile(fileName: String, mimeType: String, title: String, content: String): Boolean {
    val file = writeExportFile(fileName, content) ?: return false
    openLocalFile(file)
    return true
  }

  override fun sendReport(spec: ReportSpec, format: String): String? {
    if (format == StatementFormat.WHATSAPP_TEXT || format == StatementFormat.SMS) {
      val text = buildReportPlainText(spec)
      return shareTextMessage(spec.fileBase, spec.phone, text)
    }
    val html = buildReportHtml(spec)
    val safeName = spec.fileBase.replace(Regex("[^A-Za-z0-9_.\\-]"), "_") + ".html"
    val file = writeExportFile(safeName, html) ?: return "Unable to write report export."
    openLocalFile(file)
    return null
  }

  override fun sendStatement(spec: StatementSpec, format: String): String? {
    val safeName = "${spec.kind.filePrefix}_${spec.name.replace(Regex("[^A-Za-z0-9]"), "_")}_${SarimFormat.dateInput(System.currentTimeMillis())}"
    if (format == StatementFormat.WHATSAPP_TEXT || format == StatementFormat.SMS) {
      val text = buildStatementPlainText(spec)
      return shareTextMessage(safeName, spec.phone, text)
    }
    val html = buildStatementHtml(spec)
    val file = writeExportFile("$safeName.html", html) ?: return "Unable to write statement export."
    openLocalFile(file)
    return null
  }

  override fun shareDayInvoice(data: DayInvoiceData): String? {
    val safeName = "Invoice_${data.name.replace(Regex("[^A-Za-z0-9]"), "_")}_${data.dayKey}.html"
    val file = writeExportFile(safeName, buildInvoiceHtml(data)) ?: return "Unable to create invoice file."
    openLocalFile(file)
    return null
  }

  private fun shareTextMessage(baseName: String, phone: String, text: String): String? {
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
      if (Desktop.isDesktopSupported()) {
        val d = Desktop.getDesktop()
        when {
          d.isSupported(Desktop.Action.OPEN) -> d.open(file)
          d.isSupported(Desktop.Action.BROWSE) -> d.browse(file.toURI())
        }
      }
    }
  }

  private fun whatsappDigits(phone: String?): String? {
    val digits = phone.orEmpty().filter { it.isDigit() }.let { if (it.startsWith("0")) "92" + it.drop(1) else it }
    return digits.takeIf { it.length in 8..15 }
  }

  private fun esc(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

  private fun buildReportPlainText(spec: ReportSpec): String = buildString {
    appendLine(spec.title)
    appendLine("${spec.name} | ${spec.rangeLabel}")
    appendLine("--------------------------------")
    spec.rows.forEach { row -> appendLine(row.joinToString(" · ")) }
    if (spec.summary.isNotEmpty()) {
      appendLine("--------------------------------")
      spec.summary.forEach { (k, v) -> appendLine("$k: $v") }
    }
    appendLine("${spec.closingLabel}: ${spec.closingValue}")
  }

  private fun buildStatementPlainText(spec: StatementSpec): String = buildString {
    appendLine("${spec.kind.pdfTitle} — ${spec.name}")
    appendLine("Period: ${spec.rangeLabel}")
    appendLine("--------------------------------")
    spec.lines.forEach { l ->
      appendLine("${l.date.ifBlank { "-" }} | ${l.type.replace('\n', ' ')} | ${l.details.replace('\n', ' ')} | Dr: ${l.debit} | Cr: ${l.credit} | Bal: ${l.balance.replace('\n', ' ')}")
    }
    appendLine("--------------------------------")
    appendLine("Closing Balance: ${spec.closingForText}")
  }

  private fun buildReportHtml(spec: ReportSpec): String = buildString {
    val hexAccent = String.format("#%06X", spec.accent and 0xFFFFFF)
    appendLine("<!doctype html><html><head><meta charset='utf-8'><title>${esc(spec.title)}</title>")
    appendLine("<style>body{font-family:system-ui,-apple-system,sans-serif;margin:28px;color:#0f172a;background:#f8fafc}")
    appendLine(".card{max-width:960px;margin:auto;background:#fff;border-radius:14px;padding:24px;box-shadow:0 4px 20px rgba(0,0,0,.06)}")
    appendLine("h1{margin:0 0 4px;color:$hexAccent;font-size:22px}.meta{color:#475569;font-size:13px;margin-bottom:16px}")
    appendLine("table{width:100%;border-collapse:collapse;font-size:13px}th,td{padding:8px 10px;border-bottom:1px solid #e2e8f0;text-align:left}")
    appendLine("th{background:#f1f5f9;font-weight:700}.num{text-align:right}.ctr{text-align:center}")
    appendLine(".summary{margin-top:16px;padding:14px;background:#f8fafc;border-radius:10px;border-left:4px solid $hexAccent}</style></head><body><div class='card'>")
    appendLine("<h1>${esc(spec.title)}</h1>")
    appendLine("<div class='meta'>${esc(spec.name)} &bull; ${esc(spec.rangeLabel)} &bull; Generated ${esc(spec.generatedLabel ?: SarimFormat.formatDate(System.currentTimeMillis()))}</div>")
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

  private fun buildStatementHtml(spec: StatementSpec): String {
    val accentHex = String.format("#%06X", (spec.accent ?: 0x28A745) and 0xFFFFFF)
    return buildString {
      appendLine("<!doctype html><html><head><meta charset='utf-8'><title>${esc(spec.kind.pdfTitle)} — ${esc(spec.name)}</title>")
      appendLine("<style>body{font-family:system-ui,-apple-system,sans-serif;margin:28px;color:#0f172a;background:#f8fafc}")
      appendLine(".card{max-width:960px;margin:auto;background:#fff;border-radius:14px;padding:24px;box-shadow:0 4px 20px rgba(0,0,0,.06)}")
      appendLine("h1{margin:0 0 4px;color:$accentHex;font-size:22px}.meta{color:#475569;font-size:13px;margin-bottom:16px}")
      appendLine("table{width:100%;border-collapse:collapse;font-size:13px}th,td{padding:8px 10px;border-bottom:1px solid #e2e8f0;text-align:left}")
      appendLine("th{background:#f1f5f9}.num{text-align:right}.ctr{text-align:center}.sum{margin-top:16px;padding:14px;background:#f8fafc;border-radius:10px;border-left:4px solid $accentHex}</style></head><body><div class='card'>")
      appendLine("<h1>${esc(spec.kind.pdfTitle)}</h1>")
      appendLine("<div class='meta'>${esc(spec.name)} ${if (spec.phone.isNotBlank()) "&bull; ${esc(spec.phone)}" else ""} &bull; ${esc(spec.rangeLabel)}</div>")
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
    appendLine("<style>body{font-family:system-ui,-apple-system,sans-serif;margin:28px;color:#0f172a;background:#f8fafc}")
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
