package com.example.util

/** One column of the statement table: header text, width in PDF points, and alignment. */
data class PdfColumn(
  val title: String,
  val width: Float,
  val right: Boolean = false,
  val center: Boolean = false,
  val bold: Boolean = false,
  val color: Int? = null,
  /** Per-cell text colour (web `didParseCell`), e.g. type / balance columns. */
  val colorFor: ((String) -> Int?)? = null,
)

/**
 * Any tabular report (customer list, unified entities / expenses, expense category, daily ledger)
 * described once, so it can be sent exactly like an account statement: PDF, PDF to WhatsApp,
 * image to WhatsApp, WhatsApp text or SMS.
 */
data class ReportSpec(
  val fileBase: String,
  val title: String,
  val name: String,
  val rangeLabel: String,
  val columns: List<PdfColumn>,
  val rows: List<List<String>>,
  val summary: List<Pair<String, String>>,
  val closingLabel: String,
  val closingValue: String,
  val accent: Int = rgbInt(40, 167, 69),
  val phone: String = "",
  /** Overrides the "Generated" stamp; defaults to today's date. */
  val generatedLabel: String? = null,
)

/** Everything needed to send one account statement (web `promptStatementShare` flow). */
data class StatementSpec(
  val kind: StatementKind,
  val name: String,
  val phone: String,
  val rangeLabel: String,
  val lines: List<StatementLine>,
  /** Shown in the PDF summary box, e.g. "Total Debit (Sales)" to a formatted amount. */
  val summary: List<Pair<String, String>>,
  val closingLabel: String,
  val closingValue: String,
  /** Text for the "Total balance" line of the WhatsApp / SMS message. */
  val closingForText: String,
  /** Header info block (label to value), left and right of the web statement header. */
  val infoLeft: List<Pair<String, String>> = emptyList(),
  val infoRight: List<Pair<String, String>> = emptyList(),
  /** An opening ("Prior") row leads the table. */
  val hasPrior: Boolean = false,
  val totals: StatementTotals? = null,
  /** Banner / rule colour; defaults per [StatementKind]. */
  val accent: Int? = null,
)

object StatementFormat {
  const val PDF = "PDF"
  const val PDF_WHATSAPP = "PDF_WA"
  const val IMAGE_WHATSAPP = "IMAGE"
  const val WHATSAPP_TEXT = "WHATSAPP"
  const val SMS = "SMS"
}

/** One statement line, shared by the PDF table and the text message (web `_captureAutoTables`). */
data class StatementLine(
  val date: String,
  /** Machine key: SALE/CASH/CREDIT/COLLECTION/MONEY_OUT/REP_RETURN/PAYMENT_IN/PAYMENT_OUT. */
  val type: String,
  val details: String,
  val debit: String,
  val credit: String,
  val balance: String,
)

/** One printed line of an invoice (web `invp-row`). */
data class InvoiceLine(val title: String, val sub: String, val amount: String, val incoming: Boolean = false)

/** One line of the summary box. */
data class SummaryText(val text: String, val color: Int)

/**
 * Summary box under the table. Web statements use [top] / [left] / [right] / [closing]; generic reports
 * use [kv] rows and a [closingKv] line.
 */
data class StatementTotals(
  val fill: Int,
  val top: SummaryText? = null,
  val left: SummaryText? = null,
  val right: SummaryText? = null,
  val closing: SummaryText? = null,
  val kv: List<Pair<String, String>> = emptyList(),
  val closingKv: Pair<String, String>? = null,
)
