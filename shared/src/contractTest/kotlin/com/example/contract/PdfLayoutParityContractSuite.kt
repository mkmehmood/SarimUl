package com.example.contract

import com.example.util.pdf.DayInvoiceData
import com.example.util.pdf.DefaultDocTextMeasurer
import com.example.util.pdf.InvoiceDrawLayoutBuilder
import com.example.util.pdf.InvoiceLine
import com.example.util.pdf.InvoiceRenderInput
import com.example.util.pdf.PdfColumn
import com.example.util.pdf.PdfDocumentLayout
import com.example.util.pdf.ReportSpec
import com.example.util.format.SarimFormat
import com.example.util.pdf.StatementKind
import com.example.util.pdf.StatementLine
import com.example.util.pdf.StatementPdfLayoutBuilder
import com.example.util.pdf.StatementPdfSpec
import com.example.util.pdf.StatementSpec
import com.example.util.pdf.StatementTotals
import com.example.util.pdf.SummaryText
import com.example.util.format.rgbInt
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Shared contract suite verifying that Android and Desktop execute the exact same shared
 * [StatementPdfLayoutBuilder] and [InvoiceDrawLayoutBuilder] draw-command plans and emit
 * matching page counts and text content for statements, reports, and day invoices.
 */
abstract class PdfLayoutParityContractSuite {
  data class RenderedDocResult(
    val outputFile: File,
    val pageCount: Int,
    val pageTexts: List<List<String>>,
  )

  interface PdfParityHarness {
    fun renderPdf(spec: StatementPdfSpec): RenderedDocResult
    fun renderInvoice(data: DayInvoiceData, fileBase: String): RenderedDocResult
  }

  protected abstract fun createHarness(): PdfParityHarness

  private fun sampleStatementSpec(): StatementSpec {
    val lines = (1..75).map { idx ->
      val num = idx.toString().padStart(2, '0')
      StatementLine(
        date = "28 Nov",
        type = if (idx % 2 == 0) "CASH" else "CREDIT",
        details = "Entry #$num Naswar 10 kg",
        debit = "1,200.00",
        credit = if (idx % 2 == 0) "1,200.00" else "-",
        balance = if (idx % 2 == 0) "SETTLED" else "1,200.00",
      )
    }
    return StatementSpec(
      kind = StatementKind.CUSTOMER,
      name = "Khan Traders",
      phone = "03001234567",
      rangeLabel = "NOV 2026",
      lines = listOf(
        StatementLine("Prior", "OPENING", "Opening Balance", "", "", "5,000.00"),
      ) + lines,
      summary = emptyList(),
      closingLabel = "Outstanding Due: 49,400.00",
      closingValue = "",
      closingForText = "49,400.00",
      infoLeft = listOf("Customer" to "Khan Traders", "Phone" to "03001234567"),
      infoRight = listOf("Account" to "Regular"),
      hasPrior = true,
      totals = StatementTotals(
        fill = rgbInt(245, 255, 245),
        top = SummaryText("Opening Balance: 5,000.00", rgbInt(30, 80, 160)),
        left = SummaryText("Period Debit: 90,000.00", rgbInt(220, 53, 69)),
        right = SummaryText("Period Credit: 45,600.00", rgbInt(40, 167, 69)),
        closing = SummaryText("Outstanding Due: 49,400.00", rgbInt(220, 53, 69)),
      ),
    )
  }

  private fun sampleReportSpec(): ReportSpec = ReportSpec(
    fileBase = "parity_entities_report",
    title = "Payment Entities Report",
    name = "All Active Entities (3)",
    rangeLabel = "NOV 2026",
    columns = listOf(
      PdfColumn("Name", 140f),
      PdfColumn("Role", 70f),
      PdfColumn("Balance", 110f, right = true),
      PdfColumn("Status", 90f, right = true),
    ),
    rows = listOf(
      listOf("Peshawar Tobacco Co", "SUPPLIER", "25,000.00", "PAYABLE"),
      listOf("Kohat Traders", "PAYEE", "SETTLED", "SETTLED"),
      listOf("Bannu Leaf Supply", "PAYOR", "12,500.00", "RECEIVABLE"),
    ),
    summary = listOf(
      "Total Payables" to "25,000.00",
      "Total Receivables" to "12,500.00",
    ),
    closingLabel = "Net Position (NET PAYABLE)",
    closingValue = "12,500.00",
    accent = rgbInt(0, 150, 136),
    generatedLabel = "28 Nov 2026",
  )

  private fun sampleDayInvoice(): DayInvoiceData = DayInvoiceData(
    kind = StatementKind.CUSTOMER,
    name = "Khan Traders",
    phone = "03001234567",
    dayKey = "2026-11-28",
    dateLabel = "28 NOV 2026",
    previous = "1,000.00",
    lines = listOf(
      InvoiceLine("Cash sale", "10 kg @ 500.00", "5,000.00", incoming = false),
      InvoiceLine("Collection", "Amount received", "3,000.00", incoming = true),
    ),
    totals = listOf(InvoiceLine("Received", "", "3,000.00", incoming = true)),
    dueLabel = "Balance due",
    dueText = "3,000.00",
    dueNegative = false,
    opening = 1000.0,
    sold = 5000.0,
    got = 3000.0,
  )

  @Test
  fun multiPageStatement_producesSamePageCountAndTextContent() {
    val harness = createHarness()
    val fixedNow = 1_764_326_400_000L // deterministic timestamp
    val pdfSpec = StatementPdfSpec.forStatement(sampleStatementSpec(), "parity_statement", fixedNow)
    val reference: PdfDocumentLayout = StatementPdfLayoutBuilder.build(pdfSpec, DefaultDocTextMeasurer)
    val rendered = harness.renderPdf(pdfSpec)

    assertTrue("Expected non-empty PDF output file", rendered.outputFile.exists() && rendered.outputFile.length() > 100L)
    assertTrue(
      "PDF should start with %PDF- header",
      rendered.outputFile.readBytes().copyOfRange(0, 5).toString(Charsets.US_ASCII) == "%PDF-",
    )
    assertEquals("75-row statement must produce exact multi-page count (3 pages)", 3, reference.pageCount)
    assertEquals("Platform PDF page count must match shared layout", reference.pageCount, rendered.pageCount)
    assertEquals("Rendered page texts size must match pageCount", reference.pageCount, rendered.pageTexts.size)

    reference.pages.forEachIndexed { idx, expectedPage ->
      val actualPageTexts = rendered.pageTexts[idx]
      assertEquals(
        "Page ${idx + 1} extracted text content must match shared layout 1:1",
        expectedPage.textContent(),
        actualPageTexts,
      )
    }

    // Verify key content appears across pages
    val allText = rendered.pageTexts.flatten()
    assertTrue(allText.contains("GULL AND ZUBAIR NASWAR DEALERS"))
    assertTrue(allText.any { it.contains("Entry #01 Naswar 10 kg") })
    assertTrue(allText.any { it.contains("Entry #75 Naswar 10 kg") })
    assertTrue(allText.contains("Outstanding Due: 49,400.00"))
    assertTrue(allText.contains("Page 1 of ${rendered.pageCount}"))
    assertTrue(allText.contains("Page ${rendered.pageCount} of ${rendered.pageCount}"))
  }

  @Test
  fun reportSpec_andEmptyReport_produceSamePageCountAndTextContent() {
    val harness = createHarness()
    val report = sampleReportSpec()
    val pdfSpec = StatementPdfSpec.forReport(report, report.generatedLabel ?: SarimFormat.formatDate(0L))
    val ref = StatementPdfLayoutBuilder.build(pdfSpec, DefaultDocTextMeasurer)
    val rendered = harness.renderPdf(pdfSpec)

    assertTrue(rendered.outputFile.exists() && rendered.outputFile.length() > 100L)
    assertEquals(1, ref.pageCount)
    assertEquals(ref.pageCount, rendered.pageCount)
    assertEquals(ref.pageTexts(), rendered.pageTexts)
    assertTrue(rendered.pageTexts.flatten().contains("Peshawar Tobacco Co"))
    assertTrue(rendered.pageTexts.flatten().contains("Net Position (NET PAYABLE)"))

    val emptySpec = pdfSpec.copy(fileBaseName = "parity_empty_report", rows = emptyList())
    val emptyRef = StatementPdfLayoutBuilder.build(emptySpec, DefaultDocTextMeasurer)
    val emptyRendered = harness.renderPdf(emptySpec)
    assertEquals(1, emptyRef.pageCount)
    assertEquals(emptyRef.pageCount, emptyRendered.pageCount)
    assertEquals(emptyRef.pageTexts(), emptyRendered.pageTexts)
    assertTrue(emptyRendered.pageTexts.flatten().contains(emptySpec.emptyText))
  }

  @Test
  fun dayInvoice_producesSamePageCountAndTextContent() {
    val harness = createHarness()
    val data = sampleDayInvoice()
    val fileBase = "parity_day_invoice"
    val ref = InvoiceDrawLayoutBuilder.build(InvoiceRenderInput.fromDayInvoice(data, fileBase), 0.72f, DefaultDocTextMeasurer)
    val rendered = harness.renderInvoice(data, fileBase)

    assertTrue("Expected rendered invoice PNG file", rendered.outputFile.exists() && rendered.outputFile.length() > 100L)
    val magic = rendered.outputFile.readBytes().take(4).map { it.toInt() and 0xFF }
    assertEquals(listOf(0x89, 0x50, 0x4E, 0x47), magic)
    assertEquals(1, ref.pageCount)
    assertEquals(ref.pageCount, rendered.pageCount)
    assertEquals(ref.pageTexts(), rendered.pageTexts)
  }
}
