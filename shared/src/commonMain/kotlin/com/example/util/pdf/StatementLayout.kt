package com.example.util.pdf

import com.example.util.format.rgbInt

/**
 * Shared statement table layout (columns, colour rules, accent, row mapping) used by both
 * Android [StatementSender] and Desktop [DesktopPlatform] so exported PDFs and images match 1:1.
 */
object StatementLayout {
  private val ORANGE = rgbInt(200, 100, 0)
  private val RED = rgbInt(220, 53, 69)
  private val GREEN = rgbInt(40, 167, 69)
  private val GRAY = rgbInt(100, 100, 100)

  private fun mm(v: Float): Float = v * 72f / 25.4f

  fun accentRgb(kind: StatementKind): Int = when (kind) {
    StatementKind.CUSTOMER -> rgbInt(40, 167, 69)
    StatementKind.REP -> rgbInt(79, 70, 229)
    StatementKind.ENTITY -> rgbInt(0, 122, 200)
  }

  /** Type column colours (later matches win). */
  fun typeColor(t: String): Int? {
    var c: Int? = null
    if (t.contains("CASH")) c = GREEN
    if (t.contains("CREDIT")) c = ORANGE
    if (t.contains("COLLECTION")) c = GREEN
    if (t.contains("PARTIAL")) c = ORANGE
    if (t.contains("OLD DEBT")) c = RED
    if (t.contains("MONEY OUT")) c = RED
    return c
  }

  fun saleBalanceColor(t: String): Int = when {
    t == "SETTLED" -> GRAY
    t.contains("OVERPAID") -> GREEN
    else -> RED
  }

  fun entityTypeColor(t: String): Int = when (t) {
    "OUT" -> RED
    "CR" -> ORANGE
    else -> GREEN
  }

  fun entityBalanceColor(t: String): Int = when {
    t.contains("SETTLED") -> GRAY
    t.contains("OWE") -> RED
    else -> GREEN
  }

  fun columnsFor(kind: StatementKind): List<PdfColumn> {
    val isEntity = kind == StatementKind.ENTITY
    val isRep = kind == StatementKind.REP
    return if (isEntity) listOf(
      PdfColumn("Date", mm(22f), center = true),
      PdfColumn("Description", mm(55f)),
      PdfColumn("Type", mm(13f), center = true, bold = true, colorFor = { entityTypeColor(it) }),
      PdfColumn("Payment OUT", mm(28f), right = true, bold = true, color = RED),
      PdfColumn("Payment IN", mm(28f), right = true, bold = true, color = GREEN),
      PdfColumn("Running Balance", mm(30f), center = true, bold = true, colorFor = { entityBalanceColor(it) }),
    ) else listOf(
      PdfColumn("Date", mm(22f), center = true),
      PdfColumn("Type", mm(22f), center = true, bold = true, colorFor = { typeColor(it) }),
      PdfColumn("Details", mm(if (isRep) 52f else 62f)),
      PdfColumn("Debit (Sale)", mm(if (isRep) 27f else 24f), right = true, bold = true, color = RED),
      PdfColumn("Credit (Rcvd)", mm(if (isRep) 27f else 24f), right = true, bold = true, color = GREEN),
      PdfColumn("Balance", mm(if (isRep) 26f else 24f), center = true, bold = true, colorFor = { saleBalanceColor(it) }),
    )
  }

  fun rowsFor(spec: StatementSpec): List<List<String>> {
    val isEntity = spec.kind == StatementKind.ENTITY
    return spec.lines.map { l ->
      val opening = l.type == "OPENING"
      if (isEntity) {
        val type = when (l.type) {
          "PAYMENT_IN" -> "IN"
          "PAYMENT_OUT" -> "OUT"
          "OPENING" -> "\u2014"
          else -> l.type
        }
        listOf(l.date, l.details, type, l.debit, l.credit, l.balance)
      } else {
        listOf(l.date, if (opening) "\u2014" else l.type, l.details, l.debit, l.credit, l.balance)
      }
    }
  }
}
