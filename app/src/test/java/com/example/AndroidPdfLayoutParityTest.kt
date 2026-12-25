package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import com.example.contract.PdfLayoutParityContractSuite
import com.example.util.pdf.DayInvoiceData
import com.example.util.pdf.InvoiceLayoutSpec
import com.example.util.pdf.StatementKind
import com.example.sharing.StatementPdf
import com.example.util.pdf.StatementPdfSpec
import com.example.sharing.StatementShare
import java.io.FileOutputStream
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AndroidPdfLayoutParityTest : PdfLayoutParityContractSuite() {
  override fun createHarness(): PdfParityHarness = object : PdfParityHarness {
    private val context: Context = ApplicationProvider.getApplicationContext()

    override fun renderPdf(spec: StatementPdfSpec): RenderedDocResult {
      val plan = StatementPdf.buildPlan(context, spec)
      val capturedPages = mutableListOf<List<String>>()
      val file = StatementPdf.renderPlan(
        context = context,
        plan = plan,
        targetFactory = {
          object : StatementPdf.PdfTarget {
            private val pageBitmaps = mutableListOf<Bitmap>()
            private var currentBitmap: Bitmap? = null
            private var currentTexts: MutableList<String>? = null

            override fun startPage(width: Int, height: Int, pageNumber: Int): Canvas {
              val bmp = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
              val texts = mutableListOf<String>()
              currentBitmap = bmp
              currentTexts = texts
              return object : Canvas(bmp) {
                override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                  texts += text
                  super.drawText(text, x, y, paint)
                }
              }
            }

            override fun finishPage() {
              currentBitmap?.let { pageBitmaps += it }
              currentTexts?.let { capturedPages += it }
              currentBitmap = null
              currentTexts = null
            }

            override fun writeTo(out: FileOutputStream) {
              val body = buildString {
                append("%PDF-1.4\n")
                append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
                append("2 0 obj\n<< /Type /Pages /Count ${pageBitmaps.size} >>\nendobj\n")
                append("trailer\n<< /Root 1 0 R >>\n%%EOF\n")
              }
              out.write(body.toByteArray(Charsets.US_ASCII))
            }

            override fun close() {
              pageBitmaps.forEach { it.recycle() }
              pageBitmaps.clear()
            }
          }
        },
      ).getOrThrow()

      return RenderedDocResult(
        outputFile = file,
        pageCount = capturedPages.size,
        pageTexts = capturedPages,
      )
    }

    override fun renderInvoice(data: DayInvoiceData, fileBase: String): RenderedDocResult {
      val plan = StatementShare.buildInvoicePlan(
        context = context,
        fileBaseName = fileBase,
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
      )
      val file = StatementShare.renderInvoicePng(
        context = context,
        fileBaseName = fileBase,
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
      ).getOrThrow()
      return RenderedDocResult(
        outputFile = file,
        pageCount = plan.pageCount,
        pageTexts = plan.pageTexts(),
      )
    }
  }
}
