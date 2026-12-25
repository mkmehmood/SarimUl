package com.example.sharing

import android.content.Context
import com.example.util.format.SarimFormat
import com.example.util.pdf.StatementFormat
import com.example.util.pdf.StatementPdfSpec
import com.example.util.pdf.StatementSpec
import com.example.util.ShareOutcome


/**
 * Statement senders: PDF file, PDF/images straight into the customer's WhatsApp chat
 *, the Urdu text message and SMS.
 * Returns an error message, or null when the share sheet / app was opened.
 */
object StatementSender {
  fun createPdf(context: Context, spec: StatementSpec, fileBase: String, now: Long): Result<java.io.File> =
    StatementPdf.create(context, StatementPdfSpec.forStatement(spec, fileBase, now))

  fun send(context: Context, spec: StatementSpec, format: String): String? {
    val now = System.currentTimeMillis()
    val generated = SarimFormat.formatDate(now)
    val safeName = spec.name.replace(Regex("[^A-Za-z0-9]"), "_")
    val base = "${spec.kind.filePrefix}_${safeName}_${SarimFormat.dateInput(now)}"

    if (format == StatementFormat.WHATSAPP_TEXT || format == StatementFormat.SMS) {
      val text = StatementShare.buildStatementText(
        kind = spec.kind,
        name = spec.name,
        phone = spec.phone,
        dateLabel = generated,
        rangeLabel = spec.rangeLabel,
        lines = spec.lines,
        closing = spec.closingForText,
      )
      val outcome = if (format == StatementFormat.SMS) DirectShare.sendSms(context, text, spec.phone)
      else DirectShare.shareTextToWhatsApp(context, text, spec.phone, spec.kind.pdfTitle)
      return if (outcome == ShareOutcome.NOT_INSTALLED || outcome == ShareOutcome.FAILED) "No app available to send the message." else null
    }

    val pdf = createPdf(context, spec, base, now).getOrElse { return it.localizedMessage ?: "Unable to create the statement." }
    return ReportSender.sendRendered(context, pdf, spec.kind.pdfTitle, spec.phone, base, format)
      ?.replace("report", "statement")
  }
}
