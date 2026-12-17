package com.example.desktop

import com.example.contract.PdfLayoutParityContractSuite
import com.example.util.DayInvoiceData
import com.example.util.InvoiceDrawLayoutBuilder
import com.example.util.InvoiceLayoutSpec
import com.example.util.InvoiceRenderInput
import com.example.util.PdfDrawCommand
import com.example.util.StatementPdfSpec
import java.io.File
import java.nio.file.Files

class DesktopPdfLayoutParityTest : PdfLayoutParityContractSuite() {
  init {
    DesktopFonts.install()
  }

  override fun createHarness(): PdfParityHarness = object : PdfParityHarness {
    private val home: File = Files.createTempDirectory("sarim-desktop-pdf-parity").toFile()

    override fun renderPdf(spec: StatementPdfSpec): RenderedDocResult {
      val plan = DesktopPdfWriter.buildPlan(spec)
      val renderedTexts = mutableListOf<List<String>>()
      val images = plan.pages.map { page ->
        DesktopPdfWriter.renderPageImage(page, scale = 2.0f) { cmds ->
          renderedTexts += cmds.filterIsInstance<PdfDrawCommand.TextCmd>().map { it.text }
        }
      }
      val outFile = DesktopPdfWriter.writePdfFile(images, File(home, "${spec.fileBaseName}.pdf"))
      return RenderedDocResult(
        outputFile = outFile,
        pageCount = renderedTexts.size,
        pageTexts = renderedTexts,
      )
    }

    override fun renderInvoice(data: DayInvoiceData, fileBase: String): RenderedDocResult {
      val plan = InvoiceDrawLayoutBuilder.build(
        input = InvoiceRenderInput.fromDayInvoice(data, fileBase),
        logoAspectRatioHeightOverWidth = 0.72f,
        measurer = DesktopPdfWriter.awtMeasurer,
      )
      val outFile = File(home, "$fileBase.png")
      val bmp = DesktopPdfWriter.renderPageImage(plan.pages.first(), scale = InvoiceLayoutSpec.SCALE)
      javax.imageio.ImageIO.write(bmp, "png", outFile)
      return RenderedDocResult(
        outputFile = outFile,
        pageCount = plan.pageCount,
        pageTexts = plan.pageTexts(),
      )
    }
  }
}
