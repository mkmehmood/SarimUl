package com.example.sharing

import android.content.Context
import android.graphics.Color
import java.io.File
import java.io.FileOutputStream
import com.example.util.pdf.PdfColumn
import com.example.util.pdf.ReportSpec
import com.example.util.pdf.StatementPdfSpec


object PdfExporter {
  /**
   * Generic report in the statement look (banner, info block, grid table, summary box, footer).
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
    StatementPdfSpec.forReport(
      fileBaseName = fileBaseName,
      kindTitle = kindTitle,
      name = name,
      phone = phone,
      rangeLabel = rangeLabel,
      generatedLabel = generatedLabel,
      columns = columns,
      rows = rows,
      summary = summary,
      closingLabel = closingLabel,
      closingValue = closingValue,
      accent = accent,
    ),
  )

  /** Statement-style PDF for any [ReportSpec]. */
  fun createReportPdf(context: Context, spec: ReportSpec, generatedLabel: String): Result<File> =
    ReportSender.createPdf(context, spec, generatedLabel)

  /**
   * Rasterise each PDF
   * page to a JPEG (scale 3) so the statement can be sent as pictures.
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
}
