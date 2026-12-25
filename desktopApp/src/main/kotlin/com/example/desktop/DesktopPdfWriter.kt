package com.example.desktop

import com.example.util.pdf.DocDrawHelpers
import com.example.util.pdf.DocFontFamily
import com.example.util.pdf.DocImageId
import com.example.util.pdf.DocTextAlign
import com.example.util.pdf.DocTextMeasurer
import com.example.util.pdf.PdfDocumentLayout
import com.example.util.pdf.PdfDrawCommand
import com.example.util.pdf.PdfPageLayout
import com.example.util.pdf.StatementPdfLayoutBuilder
import com.example.util.pdf.StatementPdfSpec
import java.awt.BasicStroke
import java.awt.Color as AwtColor
import java.awt.Font as AwtFont
import java.awt.Graphics2D
import java.awt.LinearGradientPaint
import java.awt.MultipleGradientPaint
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.font.TextAttribute
import java.awt.font.TextLayout
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.text.AttributedString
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

/**
 * Desktop renderer for shared [StatementPdfLayoutBuilder] and [com.example.util.pdf.InvoiceDrawLayoutBuilder]
 * draw-command lists using bundled [DesktopFonts] and AWT `Graphics2D`.
 */
object DesktopPdfWriter {
  private fun awtArgb(argb: Int): AwtColor {
    val a = (argb ushr 24) and 0xFF
    val r = (argb ushr 16) and 0xFF
    val g = (argb ushr 8) and 0xFF
    val b = argb and 0xFF
    return AwtColor(r, g, b, a)
  }

  private fun awtFont(
    family: DocFontFamily,
    size: Float,
    bold: Boolean,
    italic: Boolean,
    trackingEm: Float,
  ): AwtFont = when (family) {
    DocFontFamily.CINZEL -> DesktopFonts.cinzel(size, bold = bold, tracking = trackingEm)
    DocFontFamily.PLAYFAIR -> DesktopFonts.playfairDisplay(size, italic = italic, bold = bold, tracking = trackingEm)
    DocFontFamily.URDU -> DesktopFonts.urdu(size)
    DocFontFamily.BODY -> DesktopFonts.plusJakarta(size, bold = bold, tracking = trackingEm)
  }

  private fun buildUrduTextLayout(
    text: String,
    size: Float,
    bold: Boolean,
    frc: FontRenderContext,
  ): TextLayout {
    val safe = if (text.isEmpty()) " " else text
    val urduFont = DesktopFonts.urdu(size)
    val latinFont = DesktopFonts.plusJakarta(size, bold = bold, tracking = 0f)
    val attr = AttributedString(safe)
    if (DocDrawHelpers.hasArabicOrUrdu(safe)) {
      attr.addAttribute(TextAttribute.RUN_DIRECTION, TextAttribute.RUN_DIRECTION_RTL)
    }
    var i = 0
    while (i < safe.length) {
      val cp = safe.codePointAt(i)
      val charCount = Character.charCount(cp)
      val useUrdu = DocDrawHelpers.hasArabicOrUrdu(String(Character.toChars(cp))) || urduFont.canDisplay(cp)
      attr.addAttribute(TextAttribute.FONT, if (useUrdu) urduFont else latinFont, i, i + charCount)
      i += charCount
    }
    return TextLayout(attr.iterator, frc)
  }

  val awtMeasurer: DocTextMeasurer = DocTextMeasurer { text, family, size, bold, italic, weight, tracking ->
    val scratch = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics()
    try {
      scratch.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
      if (family == DocFontFamily.URDU || DocDrawHelpers.hasArabicOrUrdu(text)) {
        buildUrduTextLayout(text, size, bold || weight >= 600, scratch.fontRenderContext).advance
      } else {
        val font = awtFont(family, size, bold || weight >= 600, italic, tracking)
        scratch.getFontMetrics(font).stringWidth(text).toFloat()
      }
    } finally {
      scratch.dispose()
    }
  }

  private fun loadBrandLogo(): BufferedImage? = runCatching {
    DesktopPdfWriter::class.java.getResourceAsStream("/brand_logo.jpg")?.use { ImageIO.read(it) }
      ?: Thread.currentThread().contextClassLoader.getResourceAsStream("brand_logo.jpg")?.use { ImageIO.read(it) }
  }.getOrNull()

  fun buildPlan(
    spec: StatementPdfSpec,
    measurer: DocTextMeasurer = awtMeasurer,
  ): PdfDocumentLayout = StatementPdfLayoutBuilder.build(spec, measurer)

  fun drawCommands(
    g: Graphics2D,
    commands: List<PdfDrawCommand>,
    logo: BufferedImage?,
    scale: Float = 1f,
  ) {
    commands.forEach { cmd ->
      when (cmd) {
        is PdfDrawCommand.RectCmd -> {
          val rx = cmd.cornerRadius * scale
          val shape = if (rx > 0f) {
            RoundRectangle2D.Float(cmd.x * scale, cmd.y * scale, cmd.width * scale, cmd.height * scale, rx, rx)
          } else {
            Rectangle2D.Float(cmd.x * scale, cmd.y * scale, cmd.width * scale, cmd.height * scale)
          }
          cmd.fillArgb?.let { fill ->
            g.color = awtArgb(fill)
            g.fill(shape)
          }
          cmd.strokeArgb?.let { stroke ->
            if (cmd.strokeWidth > 0f) {
              g.color = awtArgb(stroke)
              g.stroke = BasicStroke(cmd.strokeWidth * scale)
              g.draw(shape)
            }
          }
        }

        is PdfDrawCommand.LineCmd -> {
          g.color = awtArgb(cmd.argb)
          val cap = if (cmd.roundCap) BasicStroke.CAP_ROUND else BasicStroke.CAP_BUTT
          g.stroke = if (cmd.dashGap > 0f) {
            BasicStroke(
              cmd.strokeWidth * scale,
              cap,
              BasicStroke.JOIN_ROUND,
              1f,
              floatArrayOf((cmd.dashOn * scale).coerceAtLeast(1.2f), cmd.dashGap * scale),
              0f,
            )
          } else {
            BasicStroke(cmd.strokeWidth * scale, cap, BasicStroke.JOIN_ROUND)
          }
          g.draw(Line2D.Float(cmd.x1 * scale, cmd.y1 * scale, cmd.x2 * scale, cmd.y2 * scale))
        }

        is PdfDrawCommand.CircleCmd -> {
          val r = cmd.radius * scale
          g.color = awtArgb(cmd.fillArgb)
          g.fill(Ellipse2D.Float(cmd.cx * scale - r, cmd.cy * scale - r, 2f * r, 2f * r))
        }

        is PdfDrawCommand.RadialWashCmd -> {
          val prevPaint = g.paint
          g.paint = RadialGradientPaint(
            Point2D.Float(cmd.cx * scale, cmd.cy * scale),
            (cmd.radius * scale).coerceAtLeast(1f),
            cmd.stops,
            Array(cmd.colors.size) { awtArgb(cmd.colors[it]) },
          )
          g.fill(Rectangle2D.Float(cmd.x * scale, cmd.y * scale, cmd.width * scale, cmd.height * scale))
          g.paint = prevPaint
        }

        is PdfDrawCommand.LinearGradientRectCmd -> {
          val prevPaint = g.paint
          val x0 = cmd.x * scale
          val x1 = (cmd.x + cmd.width) * scale
          g.paint = LinearGradientPaint(
            x0,
            0f,
            x1,
            0f,
            cmd.stops,
            Array(cmd.colors.size) { awtArgb(cmd.colors[it]) },
            MultipleGradientPaint.CycleMethod.NO_CYCLE,
          )
          g.fill(
            Rectangle2D.Float(
              x0,
              cmd.y * scale,
              (cmd.width * scale).coerceAtLeast(1f),
              (cmd.height * scale).coerceAtLeast(1f),
            ),
          )
          g.paint = prevPaint
        }

        is PdfDrawCommand.DialArcCmd -> {
          val ax = cmd.arcLeft * scale
          val ay = cmd.arcTop * scale
          val aw = cmd.arcSize * scale
          val prevClip = g.clip
          g.clip = Rectangle2D.Float(cmd.clipX * scale, cmd.clipY * scale, cmd.clipW * scale, cmd.clipH * scale)
          g.color = awtArgb(DocDrawHelpers.withAlpha(cmd.trackArgb, 0.25f))
          g.stroke = BasicStroke(
            cmd.trackWidth * scale,
            BasicStroke.CAP_BUTT,
            BasicStroke.JOIN_ROUND,
            1f,
            floatArrayOf(maxOf(2f, cmd.trackDashOn * scale), maxOf(4f, cmd.trackDashGap * scale)),
            0f,
          )
          g.draw(Arc2D.Float(ax, ay, aw, aw, 0f, 180f, Arc2D.OPEN))
          if (cmd.showProgress && cmd.progress > 0f) {
            g.color = awtArgb(cmd.fillArgb)
            g.stroke = BasicStroke(cmd.fillWidth * scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(Arc2D.Float(ax, ay, aw, aw, 180f, -180f * cmd.progress.coerceIn(0f, 1f), Arc2D.OPEN))
          }
          g.clip = prevClip
        }

        is PdfDrawCommand.ImageCmd -> {
          val lx = cmd.x * scale
          val ly = cmd.y * scale
          val lw = cmd.width * scale
          val lh = cmd.height * scale
          val r = cmd.cornerRadius * scale
          if (r > 0f) {
            g.color = AwtColor.WHITE
            g.fill(RoundRectangle2D.Float(lx, ly, lw, lh, r * 2f, r * 2f))
          }
          logo?.let { img ->
            if (cmd.imageId == DocImageId.BRAND_LOGO) {
              if (r > 0f) {
                val prevClip = g.clip
                val pad = 2f * scale
                g.clip = RoundRectangle2D.Float(lx + pad, ly + pad, lw - 2f * pad, lh - 2f * pad, (r - pad) * 2f, (r - pad) * 2f)
                g.drawImage(img, (lx + pad).roundToInt(), (ly + pad).roundToInt(), (lw - 2f * pad).roundToInt(), (lh - 2f * pad).roundToInt(), null)
                g.clip = prevClip
              } else {
                g.drawImage(img, lx.roundToInt(), ly.roundToInt(), lw.roundToInt(), lh.roundToInt(), null)
              }
            }
          }
          val borderArgb = cmd.borderArgb
          if (borderArgb != null && cmd.borderWidth > 0f) {
            g.color = awtArgb(borderArgb)
            g.stroke = BasicStroke(cmd.borderWidth * scale)
            val inset = scale
            if (r > 0f) {
              g.draw(RoundRectangle2D.Float(lx + inset, ly + inset, lw - 2f * inset, lh - 2f * inset, (r - inset) * 2f, (r - inset) * 2f))
            } else {
              g.draw(Rectangle2D.Float(lx + inset, ly + inset, lw - 2f * inset, lh - 2f * inset))
            }
          }
        }

        is PdfDrawCommand.TextCmd -> {
          g.color = awtArgb(cmd.argb)
          if (cmd.fontFamily == DocFontFamily.URDU || DocDrawHelpers.hasArabicOrUrdu(cmd.text)) {
            val layout = buildUrduTextLayout(
              text = cmd.text,
              size = cmd.fontSize * scale,
              bold = cmd.bold || cmd.weight >= 600,
              frc = g.fontRenderContext,
            )
            val tw = layout.advance
            val drawX = when (cmd.align) {
              DocTextAlign.LEFT -> cmd.x * scale
              DocTextAlign.CENTER -> cmd.x * scale - tw / 2f
              DocTextAlign.RIGHT -> cmd.x * scale - tw
            }
            layout.draw(g, drawX, cmd.y * scale)
          } else {
            val font = awtFont(
              family = cmd.fontFamily,
              size = cmd.fontSize * scale,
              bold = cmd.bold || cmd.weight >= 600,
              italic = cmd.italic,
              trackingEm = cmd.letterSpacingEm,
            )
            g.font = font
            val tw = g.fontMetrics.stringWidth(cmd.text).toFloat()
            val drawX = when (cmd.align) {
              DocTextAlign.LEFT -> cmd.x * scale
              DocTextAlign.CENTER -> cmd.x * scale - tw / 2f
              DocTextAlign.RIGHT -> cmd.x * scale - tw
            }
            g.drawString(cmd.text, drawX, cmd.y * scale)
          }
        }
      }
    }
  }

  fun renderPageImage(
    page: PdfPageLayout,
    scale: Float = 2.4f,
    logo: BufferedImage? = loadBrandLogo(),
    onCommandsRendered: ((List<PdfDrawCommand>) -> Unit)? = null,
  ): BufferedImage {
    val pxW = (page.width * scale).roundToInt().coerceAtLeast(100)
    val pxH = (page.height * scale).roundToInt().coerceAtLeast(100)
    val bmp = BufferedImage(pxW, pxH, BufferedImage.TYPE_INT_RGB)
    val g = bmp.createGraphics()
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
      g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
      g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
      g.color = AwtColor.WHITE
      g.fillRect(0, 0, pxW, pxH)
      drawCommands(g, page.commands, logo, scale)
      onCommandsRendered?.invoke(page.commands)
    } finally {
      g.dispose()
    }
    return bmp
  }

  fun renderPlan(
    plan: PdfDocumentLayout,
    dpiScale: Float = 2.4f,
  ): List<BufferedImage> {
    val logo = loadBrandLogo()
    return plan.pages.map { page ->
      renderPageImage(page, scale = dpiScale, logo = logo)
    }
  }

  fun renderPages(
    spec: StatementPdfSpec,
    dpiScale: Float = 2.4f,
    measurer: DocTextMeasurer = awtMeasurer,
  ): List<BufferedImage> = renderPlan(buildPlan(spec, measurer), dpiScale)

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
  fun createTablePdf(exportsDir: File, spec: StatementPdfSpec): Result<File> = runCatching {
    exportsDir.mkdirs()
    val safe = spec.fileBaseName.replace(Regex("[^A-Za-z0-9_.\\-]"), "_")
    val pages = renderPages(spec, dpiScale = 2.4f)
    writePdfFile(pages, File(exportsDir, "$safe.pdf"))
  }

  /** Renders [spec] into paginated high-DPI `.jpg` files (`-page1.jpg`, `-page2.jpg`, ...) matching Android `PdfExporter.pdfToJpegs`. */
  fun createTableJpegs(exportsDir: File, spec: StatementPdfSpec, baseName: String = spec.fileBaseName): Result<List<File>> = runCatching {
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
