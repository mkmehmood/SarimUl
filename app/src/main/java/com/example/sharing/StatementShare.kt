package com.example.sharing

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt
import com.example.util.pdf.DocTextMeasurer
import com.example.util.pdf.InvoiceDrawLayoutBuilder
import com.example.util.pdf.InvoiceLayoutSpec
import com.example.util.pdf.InvoiceLine
import com.example.util.pdf.InvoiceRenderInput
import com.example.util.pdf.PdfColumn
import com.example.util.pdf.PdfDocumentLayout
import com.example.util.pdf.StatementKind
import com.example.util.pdf.StatementLine
import com.example.util.pdf.StatementTextBuilder

/**
 * Android shareable artefacts: the invoice picture (`prepareInvoiceFile`)
 * and the Urdu statement message (`_buildStatementText`), both sent through [DirectShare].
 */
object StatementShare {
  fun buildInvoicePlan(
    context: Context,
    fileBaseName: String,
    name: String,
    phone: String,
    dateLabel: String,
    previousBalance: String?,
    lines: List<InvoiceLine>,
    totalLines: List<InvoiceLine>,
    dueLabel: String,
    dueText: String,
    greeting: String = "Billed to",
    dueNegative: Boolean = false,
    progress: Float = 1f,
    showProgress: Boolean = true,
    logoAspectRatio: Float? = null,
    measurer: DocTextMeasurer? = null,
  ): PdfDocumentLayout {
    val fonts = AndroidDocCommandRenderer.loadFonts(context, loadBundledFonts = true)
    val ratio = logoAspectRatio ?: AndroidDocCommandRenderer.loadBrandLogoBitmap(context)?.let { bmp ->
      (bmp.height.toFloat() / bmp.width.toFloat()).also { bmp.recycle() }
    }
    val input = InvoiceRenderInput(
      fileBaseName = fileBaseName,
      name = name,
      phone = phone,
      dateLabel = dateLabel,
      previousBalance = previousBalance,
      lines = lines,
      totalLines = totalLines,
      dueLabel = dueLabel,
      dueText = dueText,
      greeting = greeting,
      dueNegative = dueNegative,
      progress = progress,
      showProgress = showProgress,
    )
    return InvoiceDrawLayoutBuilder.build(input, ratio, measurer ?: AndroidDocCommandRenderer.measurer(fonts))
  }

  /**
   * Draws the invoice to a PNG using shared [InvoiceDrawLayoutBuilder] and [AndroidDocCommandRenderer].
   */
  fun renderInvoicePng(
    context: Context,
    fileBaseName: String,
    name: String,
    phone: String,
    dateLabel: String,
    previousBalance: String?,
    lines: List<InvoiceLine>,
    totalLines: List<InvoiceLine>,
    dueLabel: String,
    dueText: String,
    greeting: String = "Billed to",
    dueNegative: Boolean = false,
    progress: Float = 1f,
    showProgress: Boolean = true,
  ): Result<File> = runCatching {
    val s = InvoiceLayoutSpec.SCALE
    val fonts = AndroidDocCommandRenderer.loadFonts(context, loadBundledFonts = true)
    val logo = AndroidDocCommandRenderer.loadBrandLogoBitmap(context)
    val logoRatio = logo?.takeIf { it.width > 0 }?.let { it.height.toFloat() / it.width.toFloat() }
    val plan = buildInvoicePlan(
      context = context,
      fileBaseName = fileBaseName,
      name = name,
      phone = phone,
      dateLabel = dateLabel,
      previousBalance = previousBalance,
      lines = lines,
      totalLines = totalLines,
      dueLabel = dueLabel,
      dueText = dueText,
      greeting = greeting,
      dueNegative = dueNegative,
      progress = progress,
      showProgress = showProgress,
      logoAspectRatio = logoRatio,
      measurer = AndroidDocCommandRenderer.measurer(fonts),
    )
    val page = plan.pages.first()
    val bmp = Bitmap.createBitmap(
      (page.width * s).roundToInt().coerceAtLeast(1),
      (page.height * s).roundToInt().coerceAtLeast(1),
      Bitmap.Config.ARGB_8888,
    )
    val canvas = Canvas(bmp)
    canvas.drawColor(Color.WHITE)
    AndroidDocCommandRenderer.drawPage(
      canvas = canvas,
      commands = page.commands,
      fonts = fonts,
      logo = logo,
      scale = s,
    )
    logo?.recycle()

    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    val safe = fileBaseName.replace(Regex("[^A-Za-z0-9_.\\-]"), "_")
    val file = File(dir, "$safe.png")
    FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bmp.recycle()
    file
  }

  /** An RTL Urdu WhatsApp/SMS-friendly statement. */
  fun buildStatementText(
    kind: StatementKind,
    name: String,
    phone: String,
    dateLabel: String,
    rangeLabel: String,
    lines: List<StatementLine>,
    closing: String,
  ): String = StatementTextBuilder.buildStatementText(
    kind = kind,
    name = name,
    phone = phone,
    dateLabel = dateLabel,
    rangeLabel = rangeLabel,
    lines = lines,
    closing = closing,
  )

  /** The same RTL Urdu WhatsApp / SMS layout as [buildStatementText], for any [ReportSpec] table. */
  fun buildReportText(
    title: String,
    name: String,
    phone: String,
    dateLabel: String,
    rangeLabel: String,
    columns: List<PdfColumn>,
    rows: List<List<String>>,
    summary: List<Pair<String, String>>,
    closingLabel: String,
    closingValue: String,
  ): String = StatementTextBuilder.buildReportText(
    title = title,
    name = name,
    phone = phone,
    dateLabel = dateLabel,
    rangeLabel = rangeLabel,
    columns = columns,
    rows = rows,
    summary = summary,
    closingLabel = closingLabel,
    closingValue = closingValue,
  )
}
