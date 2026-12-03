package com.example.desktop

import com.example.util.PdfColumn
import com.example.util.StatementTotals
import com.example.util.SummaryText
import java.awt.BasicStroke
import java.awt.Color as AwtColor
import java.awt.Font as AwtFont
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Locale
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.math.roundToInt

/** Statement/report layout descriptor mirrored 1:1 with Android [com.example.util.StatementPdfSpec]. */
data class DesktopPdfSpec(
  val fileBaseName: String,
  val title: String,
  val rangeLabel: String,
  val accent: Int,
  val infoLeft: List<Pair<String, String>>,
  val infoRight: List<Pair<String, String>> = emptyList(),
  val generated: String,
  val footerStamp: String,
  val sectionLabel: String? = null,
  val columns: List<PdfColumn>,
  val rows: List<List<String>>,
  val openingRow: Boolean = false,
  val totals: StatementTotals? = null,
  val emptyText: String = "No transactions recorded for this period.",
)

/**
 * Renders multi-page A4 statement & report pages using bundled [DesktopFonts] and exports either
 * a valid multi-page PDF 1.4 document (`createTablePdf`) or paginated JPEG sheets (`createTableJpegs`)
 * matching Android [com.example.util.StatementPdf] + [com.example.util.PdfExporter.pdfToJpegs].
 */
object DesktopPdfWriter {
  private const val MM = 72f / 25.4f
  private fun mm(v: Float): Float = v * MM

  private const val PAGE_W = 595f
  private const val PAGE_H = 842f

  private val GRID = AwtColor(180, 180, 180)
  private val INK = AwtColor(40, 40, 40)
  private val LABEL = AwtColor(80, 80, 80)
  private val BODY_DARK = AwtColor(55, 55, 55)
  private val OPEN_FILL = AwtColor(220, 235, 255)
  private val OPEN_INK = AwtColor(30, 80, 160)
  private val EMPTY_INK = AwtColor(150, 150, 150)
  private val FOOTER_INK = AwtColor(160, 160, 160)

  private enum class Align { LEFT, CENTER, RIGHT }
  private class CellStyle(val size: Float, val bold: Boolean, val color: AwtColor, val fill: AwtColor?)

  private fun awtColor(rgb: Int): AwtColor =
    AwtColor((rgb ushr 16) and 0xFF, (rgb ushr 8) and 0xFF, rgb and 0xFF)

  private fun bodyFont(size: Float, bold: Boolean = false): AwtFont =
    DesktopFonts.plusJakarta(size, bold = bold)

  private fun fit(text: String, g: Graphics2D, font: AwtFont, maxW: Float): String {
    val fm = g.getFontMetrics(font)
    if (fm.stringWidth(text) <= maxW) return text
    var t = text
    while (t.length > 1 && fm.stringWidth("$t\u2026") > maxW) t = t.dropLast(1)
    return "$t\u2026"
  }

  private fun wrap(text: String, g: Graphics2D, font: AwtFont, maxW: Float): List<String> {
    val fm = g.getFontMetrics(font)
    val out = mutableListOf<String>()
    for (para in text.split('\n')) {
      if (para.isBlank()) {
        out += ""
        continue
      }
      var line = ""
      for (word in para.trim().split(' ')) {
        val cand = if (line.isEmpty()) word else "$line $word"
        if (fm.stringWidth(cand) <= maxW) {
          line = cand
          continue
        }
        if (line.isNotEmpty()) out += line
        var w = word
        while (fm.stringWidth(w) > maxW && w.length > 1) {
          var n = w.length
          while (n > 1 && fm.stringWidth(w.substring(0, n)) > maxW) n--
          out += w.substring(0, n)
          w = w.substring(n)
        }
        line = w
      }
      out += line
    }
    return out.ifEmpty { listOf("") }
  }

  private fun loadBrandLogo(): BufferedImage? = runCatching {
    DesktopPdfWriter::class.java.getResourceAsStream("/brand_logo.jpg")?.use { ImageIO.read(it) }
      ?: Thread.currentThread().contextClassLoader.getResourceAsStream("brand_logo.jpg")?.use { ImageIO.read(it) }
  }.getOrNull()

  fun renderPages(spec: DesktopPdfSpec, dpiScale: Float = 2.4f): List<BufferedImage> {
    val padH = mm(2.5f)
    val padV = mm(2.5f)
    val marginX = mm(14f)
    val availW = PAGE_W - 2f * marginX
    val rawW = spec.columns.map { it.width }
    val scale = if (rawW.sum() > availW) availW / rawW.sum() else 1f
    val colW = rawW.map { it * scale }
    val tableW = colW.sum()
    val accentColor = awtColor(spec.accent)

    fun bodyStyle(rowIdx: Int, ci: Int, text: String): CellStyle {
      val col = spec.columns[ci]
      if (spec.openingRow && rowIdx == 0) return CellStyle(8f, true, OPEN_INK, OPEN_FILL)
      val colRgb = col.colorFor?.invoke(text) ?: col.color
      val color = if (colRgb != null) awtColor(colRgb) else INK
      return CellStyle(7.5f, col.bold, color, null)
    }

    val headStyle = if (spec.openingRow) {
      CellStyle(8f, true, OPEN_INK, OPEN_FILL)
    } else {
      CellStyle(8.5f, true, AwtColor.WHITE, accentColor)
    }

    val scratchImg = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB)
    val sg = scratchImg.createGraphics()
    val headLines: List<List<String>>
    val headH: Float
    val rowLines: List<List<List<String>>>
    val rowH: List<Float>
    try {
      sg.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
      fun heightFor(lines: Int, size: Float) = lines * size * 1.15f + 2f * padV

      headLines = spec.columns.mapIndexed { i, c ->
        wrap(c.title, sg, bodyFont(headStyle.size, headStyle.bold), (colW[i] - 2f * padH).coerceAtLeast(12f))
      }
      headH = headLines.maxOf { heightFor(it.size, headStyle.size) }

      rowLines = spec.rows.mapIndexed { ri, row ->
        spec.columns.indices.map { ci ->
          val text = row.getOrElse(ci) { "" }
          val st = bodyStyle(ri, ci, text)
          wrap(text, sg, bodyFont(st.size, st.bold), (colW[ci] - 2f * padH).coerceAtLeast(12f))
        }
      }
      rowH = spec.rows.indices.map { ri ->
        val size = bodyStyle(ri, 0, "").size
        rowLines[ri].maxOf { heightFor(it.size, size) }
      }
    } finally {
      sg.dispose()
    }

    val firstStart = if (spec.sectionLabel != null) mm(66f) else mm(61f)
    val nextStart = mm(10f)
    val bottom = mm(285f)
    val pageRanges = mutableListOf<IntRange>()
    var yCursor = firstStart + headH
    var from = 0
    spec.rows.indices.forEach { i ->
      if (yCursor + rowH[i] > bottom && i > from) {
        pageRanges += from until i
        from = i
        yCursor = nextStart + headH
      }
      yCursor += rowH[i]
    }
    pageRanges += from until spec.rows.size
    val tableEndY = if (spec.rows.isEmpty()) firstStart + mm(15f) else yCursor

    val totals = spec.totals
    val boxH = when {
      totals == null -> 0f
      totals.kv.isNotEmpty() -> mm(4f) + totals.kv.size * 15f + (if (totals.closingKv != null) 26f else 6f)
      totals.top != null -> mm(28f)
      else -> mm(20f)
    }
    var summaryTop = tableEndY + mm(5f)
    var summaryPage = pageRanges.lastIndex
    if (totals != null && summaryTop + boxH > bottom) {
      pageRanges += IntRange.EMPTY
      summaryPage = pageRanges.lastIndex
      summaryTop = mm(20f)
    }

    val pxW = (PAGE_W * dpiScale).roundToInt().coerceAtLeast(595)
    val pxH = (PAGE_H * dpiScale).roundToInt().coerceAtLeast(842)
    val logo = loadBrandLogo()

    return pageRanges.mapIndexed { pi, range ->
      val bmp = BufferedImage(pxW, pxH, BufferedImage.TYPE_INT_RGB)
      val g = bmp.createGraphics()
      try {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        g.color = AwtColor.WHITE
        g.fillRect(0, 0, pxW, pxH)
        g.scale(dpiScale.toDouble(), dpiScale.toDouble())

        fun drawText(text: String, x: Float, y: Float, font: AwtFont, color: AwtColor, align: Align = Align.LEFT) {
          g.font = font
          g.color = color
          val w = g.fontMetrics.stringWidth(text).toFloat()
          val drawX = when (align) {
            Align.LEFT -> x
            Align.CENTER -> x - w / 2f
            Align.RIGHT -> x - w
          }
          g.drawString(text, drawX, y)
        }

        var ty: Float
        if (pi == 0) {
          g.color = accentColor
          g.fillRect(0, 0, PAGE_W.roundToInt(), mm(22f).roundToInt())
          logo?.let {
            g.drawImage(it, mm(6f).roundToInt(), mm(2.5f).roundToInt(), mm(23.72f).roundToInt(), mm(17f).roundToInt(), null)
          }
          drawText(
            "GULL AND ZUBAIR NASWAR DEALERS",
            PAGE_W / 2f,
            mm(10f) + 5f,
            DesktopFonts.cinzel(15f, bold = true),
            AwtColor.WHITE,
            Align.CENTER,
          )
          drawText(
            "Naswar Manufacturers & Dealers",
            PAGE_W / 2f,
            mm(17f) + 3f,
            bodyFont(9f, false),
            AwtColor.WHITE,
            Align.CENTER,
          )
          val titleFont = bodyFont(12f, true)
          val titleFitted = fit("${spec.title} \u00B7 ${spec.rangeLabel}", g, titleFont, PAGE_W - 2f * marginX)
          drawText(titleFitted, PAGE_W / 2f, mm(30f) + 4f, titleFont, AwtColor(50, 50, 50), Align.CENTER)

          val labFont = bodyFont(9f, true)
          val valFont = bodyFont(9f, false)
          val labFm = g.getFontMetrics(labFont)
          val left = spec.infoLeft
          val right = spec.infoRight + ("Generated" to spec.generated)
          val leftOff = maxOf(mm(22f), (left.maxOfOrNull { labFm.stringWidth("${it.first}:").toFloat() } ?: 0f) + mm(4f))
          val rightOff = maxOf(mm(22f), right.maxOf { labFm.stringWidth("${it.first}:").toFloat() } + mm(4f))
          val infoY = mm(38f)
          left.forEachIndexed { i, (k, v) ->
            val by = infoY + i * mm(5f) + 6f
            drawText("$k:", marginX, by, labFont, LABEL)
            drawText(fit(v, g, valFont, PAGE_W / 2f - mm(4f) - (marginX + leftOff)), marginX + leftOff, by, valFont, LABEL)
          }
          right.forEachIndexed { i, (k, v) ->
            val by = infoY + i * mm(5f) + 6f
            drawText("$k:", PAGE_W / 2f, by, labFont, LABEL)
            drawText(fit(v, g, valFont, PAGE_W - marginX - (PAGE_W / 2f + rightOff)), PAGE_W / 2f + rightOff, by, valFont, LABEL)
          }
          g.color = accentColor
          g.stroke = BasicStroke(mm(0.5f))
          g.draw(java.awt.geom.Line2D.Float(marginX, mm(56f), PAGE_W - marginX, mm(56f)))
          spec.sectionLabel?.let { drawText(it, marginX, mm(61f) + 3f, bodyFont(8.5f, true), accentColor) }
          ty = firstStart
        } else {
          ty = nextStart
        }

        if (spec.rows.isEmpty() && pi == 0) {
          drawText(spec.emptyText, PAGE_W / 2f, firstStart + mm(10f), bodyFont(10f, false), EMPTY_INK, Align.CENTER)
        } else if (range.count() > 0) {
          val gridStroke = BasicStroke(mm(0.15f))
          fun drawRow(cells: List<List<String>>, styles: (Int) -> CellStyle, h: Float, isHead: Boolean) {
            var x = marginX
            spec.columns.forEachIndexed { ci, col ->
              val st = styles(ci)
              val w = colW[ci]
              st.fill?.let { fill ->
                g.color = fill
                g.fill(java.awt.geom.Rectangle2D.Float(x, ty, w, h))
              }
              g.color = GRID
              g.stroke = gridStroke
              g.draw(java.awt.geom.Rectangle2D.Float(x, ty, w, h))
              val align = when {
                isHead || col.center -> Align.CENTER
                col.right -> Align.RIGHT
                else -> Align.LEFT
              }
              val f = bodyFont(st.size, st.bold)
              val tx = when (align) {
                Align.CENTER -> x + w / 2f
                Align.RIGHT -> x + w - padH
                Align.LEFT -> x + padH
              }
              cells[ci].forEachIndexed { li, line ->
                drawText(line, tx, ty + padV + li * st.size * 1.15f + st.size * 0.85f, f, st.color, align)
              }
              x += w
            }
            ty += h
          }
          drawRow(headLines, { headStyle }, headH, true)
          range.forEach { ri ->
            drawRow(rowLines[ri], { ci -> bodyStyle(ri, ci, spec.rows[ri].getOrElse(ci) { "" }) }, rowH[ri], false)
          }
        }

        if (totals != null && pi == summaryPage) {
          val top = summaryTop
          val rect = RoundRectangle2D.Float(marginX, top, PAGE_W - 2f * marginX, boxH, mm(2f), mm(2f))
          g.color = awtColor(totals.fill)
          g.fill(rect)
          g.color = accentColor
          g.stroke = BasicStroke(mm(0.3f))
          g.draw(rect)

          if (totals.kv.isNotEmpty()) {
            val lp = bodyFont(8.5f, false)
            val vp = bodyFont(8.5f, true)
            var sy = top + mm(4f) + 8f
            totals.kv.forEach { (k, v) ->
              drawText(fit(k, g, lp, tableW * 0.62f), marginX + 10f, sy, lp, BODY_DARK)
              drawText(v, PAGE_W - marginX - 10f, sy, vp, AwtColor.BLACK, Align.RIGHT)
              sy += 15f
            }
            totals.closingKv?.let { (k, v) ->
              val cp = bodyFont(10f, true)
              drawText(k, marginX + 10f, sy + 8f, cp, accentColor)
              drawText(v, PAGE_W - marginX - 10f, sy + 8f, cp, accentColor, Align.RIGHT)
            }
          } else {
            fun center(t: SummaryText?, cx: Float, by: Float, bold: Boolean = false) {
              if (t == null || t.text.isBlank()) return
              drawText(t.text, cx, by, bodyFont(8f, bold), awtColor(t.color), Align.CENTER)
            }
            val hasTop = totals.top != null
            center(totals.top, PAGE_W / 2f, top + mm(7f) + 3f)
            val rowY = top + mm(if (hasTop) 15f else 8f) + 3f
            center(totals.left, PAGE_W / 4f, rowY)
            center(totals.right, PAGE_W * 3f / 4f, rowY)
            center(totals.closing, PAGE_W / 2f, top + mm(if (hasTop) 23f else 15f) + 3f, bold = true)
          }
        }

        val fp = bodyFont(7f, false)
        drawText("Page ${pi + 1} of ${pageRanges.size}", PAGE_W / 2f, mm(287f), fp, FOOTER_INK, Align.CENTER)
        drawText(
          "Generated on ${spec.footerStamp} | GULL AND ZUBAIR NASWAR DEALERS",
          PAGE_W / 2f,
          mm(291f),
          fp,
          FOOTER_INK,
          Align.CENTER,
        )
      } finally {
        g.dispose()
      }
      bmp
    }
  }

  private fun encodeJpegBytes(image: BufferedImage, quality: Float = 0.90f): ByteArray {
    val baos = ByteArrayOutputStream()
    val writer = ImageIO.getImageWritersByFormatName("jpeg").asSequence().firstOrNull()
    if (writer != null) {
      try {
        val param = writer.defaultWriteParam.apply {
          compressionMode = ImageWriteParam.MODE_EXPLICIT
          compressionQuality = quality
        }
        MemoryCacheImageOutputStream(baos).use { mcios ->
          writer.output = mcios
          writer.write(null, IIOImage(image, null, null), param)
        }
      } finally {
        writer.dispose()
      }
    } else {
      ImageIO.write(image, "jpg", baos)
    }
    return baos.toByteArray()
  }

  private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
    var count: Long = 0L
      private set

    override fun write(b: Int) {
      delegate.write(b)
      count++
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
      delegate.write(b, off, len)
      count += len
    }

    override fun flush() = delegate.flush()
    override fun close() = delegate.close()
  }

  /**
   * Serializes rendered A4 [pages] into a spec-compliant multi-page `%PDF-1.4` binary document
   * with embedded DCTDecode JPEG streams and exact byte-offset cross-reference table.
   */
  fun writePdfFile(pages: List<BufferedImage>, outFile: File): File {
    require(pages.isNotEmpty()) { "At least one page is required to write a PDF." }
    outFile.parentFile?.mkdirs()
    val pageCount = pages.size
    val firstPageContentBase = 3
    val offsets = LongArray(firstPageContentBase + pageCount * 3)

    BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
      val out = CountingOutputStream(bos)
      fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))

      writeAscii("%PDF-1.4\n")
      out.write(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))

      offsets[1] = out.count
      writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

      val pageObjIds = (0 until pageCount).map { idx -> firstPageContentBase + idx * 3 + 2 }
      offsets[2] = out.count
      writeAscii("2 0 obj\n<< /Type /Pages /Kids [${pageObjIds.joinToString(" ") { "$it 0 R" }}] /Count $pageCount >>\nendobj\n")

      pages.forEachIndexed { i, img ->
        val imgObjId = firstPageContentBase + i * 3
        val contentObjId = imgObjId + 1
        val pageObjId = imgObjId + 2
        val jpeg = encodeJpegBytes(img, quality = 0.90f)

        offsets[imgObjId] = out.count
        writeAscii(
          "$imgObjId 0 obj\n" +
            "<< /Type /XObject /Subtype /Image /Width ${img.width} /Height ${img.height} " +
            "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpeg.size} >>\nstream\n",
        )
        out.write(jpeg)
        writeAscii("\nendstream\nendobj\n")

        val drawCmd = "q\n595 0 0 842 0 0 cm\n/Im$i Do\nQ\n".toByteArray(Charsets.US_ASCII)
        offsets[contentObjId] = out.count
        writeAscii("$contentObjId 0 obj\n<< /Length ${drawCmd.size} >>\nstream\n")
        out.write(drawCmd)
        writeAscii("endstream\nendobj\n")

        offsets[pageObjId] = out.count
        writeAscii(
          "$pageObjId 0 obj\n" +
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] " +
            "/Resources << /XObject << /Im$i $imgObjId 0 R >> >> " +
            "/Contents $contentObjId 0 R >>\nendobj\n",
        )
      }

      val totalObjects = offsets.size
      val xrefOffset = out.count
      writeAscii("xref\n0 $totalObjects\n")
      writeAscii("0000000000 65535 f \n")
      for (objId in 1 until totalObjects) {
        writeAscii(String.format(Locale.US, "%010d 00000 n \n", offsets[objId]))
      }
      writeAscii("trailer\n<< /Size $totalObjects /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
      out.flush()
    }
    return outFile
  }

  /** Renders [spec] into a multi-page A4 `.pdf` file in [exportsDir]. */
  fun createTablePdf(exportsDir: File, spec: DesktopPdfSpec): Result<File> = runCatching {
    exportsDir.mkdirs()
    val safe = spec.fileBaseName.replace(Regex("[^A-Za-z0-9_.\\-]"), "_")
    val pages = renderPages(spec, dpiScale = 2.4f)
    writePdfFile(pages, File(exportsDir, "$safe.pdf"))
  }

  /** Renders [spec] into paginated high-DPI `.jpg` files (`-page1.jpg`, `-page2.jpg`, ...) matching Android `PdfExporter.pdfToJpegs`. */
  fun createTableJpegs(exportsDir: File, spec: DesktopPdfSpec, baseName: String = spec.fileBaseName): Result<List<File>> = runCatching {
    exportsDir.mkdirs()
    val safe = baseName.replace(Regex("[^A-Za-z0-9_.\\-]"), "_")
    val pages = renderPages(spec, dpiScale = 2.6f)
    pages.mapIndexed { idx, img ->
      val suffix = if (pages.size > 1) "-page${idx + 1}" else ""
      val file = File(exportsDir, "$safe$suffix.jpg")
      file.writeBytes(encodeJpegBytes(img, quality = 0.92f))
      file
    }
  }
}
