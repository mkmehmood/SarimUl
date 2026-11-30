package com.example.util

import android.content.Context
import android.content.Intent
import android.graphics.Color
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream


object PdfExporter {
  /**
   * Generic report in the web statement look (banner, info block, grid table, summary box, footer).
   * Account statements build a [StatementPdfSpec] directly; every other report comes through here.
   */
  fun createStatementPdf(
    context: Context,
    fileBaseName: String,
    kindTitle: String,
    name: String,
    phone: String,
    rangeLabel: String,
    generatedLabel: String,
    columns: List<PdfColumn>,
    rows: List<List<String>>,
    summary: List<Pair<String, String>>,
    closingLabel: String,
    closingValue: String,
    accent: Int = Color.rgb(40, 167, 69),
  ): Result<File> = StatementPdf.create(
    context,
    StatementPdfSpec(
      fileBaseName = fileBaseName,
      title = kindTitle,
      rangeLabel = rangeLabel,
      accent = accent,
      infoLeft = buildList {
        add("Name" to name)
        if (phone.isNotBlank() && phone != "N/A") add("Phone" to phone)
      },
      generated = generatedLabel.substringBefore(" at "),
      footerStamp = generatedLabel,
      columns = columns.map { if (it.right) it.copy(bold = true) else it },
      rows = rows,
      totals = StatementTotals(
        fill = Color.rgb(245, 247, 250),
        kv = summary.filter { it.second.isNotBlank() },
        closingKv = if (closingLabel.isNotBlank() || closingValue.isNotBlank()) closingLabel to closingValue else null,
      ),
      emptyText = "No records for this period.",
    ),
  )

  /** Statement-style PDF for any [ReportSpec]. */
  fun createReportPdf(context: Context, spec: ReportSpec, generatedLabel: String): Result<File> =
    ReportSender.createPdf(context, spec, generatedLabel)

  /** Build the report PDF in the app cache (web statement look: banner, info block, grid table, footer). */
  fun createPdfFile(
    context: Context,
    fileNamePrefix: String,
    title: String,
    subtitle: String,
    lines: List<String>,
  ): Result<File> {
    val stamp = SarimFormat.formatDate(System.currentTimeMillis())
    return createStatementPdf(
      context = context,
      fileBaseName = "${fileNamePrefix}_${System.currentTimeMillis()}",
      kindTitle = title,
      name = subtitle,
      phone = "",
      rangeLabel = "All Time",
      generatedLabel = stamp,
      columns = listOf(PdfColumn("Details", 595f - 2 * 39.7f)),
      rows = lines.map { listOf(it) },
      summary = emptyList(),
      closingLabel = "",
      closingValue = "",
    )
  }

  /**
   * Port of the web `renderJsPdfToCanvases` + `_exportDocAsImageAndOpenWhatsApp`: rasterise each PDF
   * page to a JPEG (scale 3 like the web) so the statement can be sent as pictures.
   */
  fun pdfToJpegs(context: Context, pdf: File, baseName: String, scale: Float = 3f): Result<List<File>> {
    return try {
      val dir = File(context.cacheDir, "exports").apply { mkdirs() }
      val out = mutableListOf<File>()
      android.os.ParcelFileDescriptor.open(pdf, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        android.graphics.pdf.PdfRenderer(fd).use { renderer ->
          for (i in 0 until renderer.pageCount) {
            renderer.openPage(i).use { page ->
              val bmp = android.graphics.Bitmap.createBitmap(
                (page.width * scale).toInt(), (page.height * scale).toInt(), android.graphics.Bitmap.Config.ARGB_8888,
              )
              bmp.eraseColor(Color.WHITE)
              page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
              val suffix = if (renderer.pageCount > 1) "-page${i + 1}" else ""
              val f = File(dir, "$baseName$suffix.jpg")
              FileOutputStream(f).use { os -> bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, os) }
              bmp.recycle()
              out += f
            }
          }
        }
      }
      if (out.isEmpty()) Result.failure(IllegalStateException("Nothing to export.")) else Result.success(out)
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  fun sharePdfReport(
    context: Context,
    fileNamePrefix: String,
    title: String,
    subtitle: String,
    lines: List<String>,
  ): Result<Unit> {
    val file = createPdfFile(context, fileNamePrefix, title, subtitle, lines).getOrElse { return Result.failure(it) }
    return try {
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
      val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, title)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      AppLockGuard.suppressFor()
      val chooser = Intent.createChooser(shareIntent, "Share $title")
      chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(chooser)
      Result.success(Unit)
    } catch (e: Exception) {
      Result.failure(e)
    }
  }


  fun createUnifiedEntitiesPdf(
    context: Context,
    periodLabel: String,
    generatedLabel: String,
    entities: List<com.example.data.local.PaymentEntityRecord>,
    materials: List<com.example.data.local.RawMaterialEntity>,
    transactions: List<com.example.data.local.PaymentTransactionEntity>,
    privacyHidden: Boolean = false,
  ): Result<File> =
    createReportPdf(context, ReportSpecs.unifiedEntitiesSpec(periodLabel, entities, materials, transactions, privacyHidden), generatedLabel)


  fun createUnifiedExpensesPdf(
    context: Context,
    periodLabel: String,
    generatedLabel: String,
    expenses: List<com.example.data.local.PaymentTransactionEntity>,
    privacyHidden: Boolean = false,
  ): Result<File> =
    createReportPdf(context, ReportSpecs.unifiedExpensesSpec(periodLabel, expenses, privacyHidden), generatedLabel)


  /**
   * Mirrors `exportExpenseOverlayToPDF` in `modules/utilities-payments.js`:
   * exports filtered records for a single operating expense category with year-end merged highlight,
   * running cumulative total, and summary totals.
   */
  fun createExpenseCategoryPdf(
    context: Context,
    expenseName: String,
    rangeLabel: String,
    generatedLabel: String,
    expenses: List<com.example.data.local.PaymentTransactionEntity>,
    privacyHidden: Boolean = false,
  ): Result<File> =
    createReportPdf(context, ReportSpecs.expenseCategorySpec(expenseName, rangeLabel, generatedLabel, expenses, privacyHidden), generatedLabel)

}
