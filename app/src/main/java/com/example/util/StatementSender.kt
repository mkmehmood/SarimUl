package com.example.util

import android.content.Context


/**
 * Port of the web statement senders: PDF file, PDF/images straight into the customer's WhatsApp chat
 * (`_exportDocAsImageAndOpenWhatsApp`), the Urdu text message (`_shareStatementText`) and SMS.
 * Returns an error message, or null when the share sheet / app was opened.
 */
object StatementSender {
  /** Builds the web-layout statement PDF for [spec]. */
  fun createPdf(context: Context, spec: StatementSpec, fileBase: String, now: Long): Result<java.io.File> {
    val isEntity = spec.kind == StatementKind.ENTITY
    val columns = StatementLayout.columnsFor(spec.kind)
    val rows = StatementLayout.rowsFor(spec)
    return StatementPdf.create(
      context,
      StatementPdfSpec(
        fileBaseName = fileBase,
        title = spec.kind.pdfTitle,
        rangeLabel = spec.rangeLabel,
        accent = spec.accent ?: StatementLayout.accentRgb(spec.kind),
        infoLeft = spec.infoLeft.ifEmpty { listOfNotNull("Name" to spec.name, spec.phone.takeIf { it.isNotBlank() }?.let { "Phone" to it }) },
        infoRight = spec.infoRight,
        generated = SarimFormat.formatDate(now),
        footerStamp = "${SarimFormat.formatDate(now)} at ${SarimFormat.formatClock(now)}",
        sectionLabel = if (isEntity) "PAYMENT TRANSACTIONS" else "INDIVIDUAL TRANSACTIONS",
        columns = columns,
        rows = rows,
        openingRow = spec.hasPrior,
        totals = spec.totals,
        emptyText = if (isEntity) "No payment transactions recorded for this period." else "No sales recorded for this period.",
      ),
    )
  }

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
