package com.example.sharing

import android.content.Context
import com.example.util.pdf.DayInvoiceData
import com.example.util.pdf.InvoiceLayoutSpec
import com.example.util.pdf.StatementKind
import com.example.util.ShareOutcome

/** Android: renders the day invoice PNG and sends it to the customer's WhatsApp chat. */
object DayInvoiceSharer {
  fun share(context: Context, data: DayInvoiceData): String? {
    val png = StatementShare.renderInvoicePng(
      context = context,
      fileBaseName = "Invoice_${data.name}_${data.dayKey}",
      name = data.name,
      phone = data.phone,
      dateLabel = data.dateLabel,
      previousBalance = data.previous,
      lines = data.lines,
      totalLines = data.totals,
      dueLabel = data.dueLabel,
      dueText = data.dueText,
      greeting = data.kind.greeting,
      dueNegative = data.dueNegative,
      progress = InvoiceLayoutSpec.computeDialProgress(data.opening, data.sold, data.got),
      showProgress = data.kind != StatementKind.ENTITY,
    ).getOrElse { return it.localizedMessage ?: "Unable to share invoice" }
    return if (DirectShare.shareFiles(context, listOf(png), "image/png", data.phone, title = "Invoice") == ShareOutcome.FAILED) "Unable to share invoice" else null
  }
}
