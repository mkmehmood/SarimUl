package com.example.util.pdf

import kotlin.math.PI

data class InvoiceRenderInput(
  val fileBaseName: String,
  val name: String,
  val phone: String,
  val dateLabel: String,
  val previousBalance: String?,
  val lines: List<InvoiceLine>,
  val totalLines: List<InvoiceLine>,
  val dueLabel: String,
  val dueText: String,
  val greeting: String = "Billed to",
  val dueNegative: Boolean = false,
  val progress: Float = 1f,
  val showProgress: Boolean = true,
) {
  companion object {
    fun fromDayInvoice(data: DayInvoiceData, fileBaseName: String): InvoiceRenderInput =
      InvoiceRenderInput(
        fileBaseName = fileBaseName,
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
  }
}

/**
 * Shared day-invoice canvas layout builder emitting a [PdfDocumentLayout] in CSS logical coordinates
 * (`width = 420f`, `height = m.totalH`). Android and Desktop both render these exact commands at
 * `InvoiceLayoutSpec.SCALE` (2x) for PNG output, eliminating all duplicate invoice layout geometry.
 */
object InvoiceDrawLayoutBuilder {
  private const val WHITE = 0xFFFFFFFF.toInt()

  fun build(
    input: InvoiceRenderInput,
    logoAspectRatioHeightOverWidth: Float? = null,
    measurer: DocTextMeasurer = DefaultDocTextMeasurer,
  ): PdfDocumentLayout {
    val w = InvoiceLayoutSpec.CANVAS_WIDTH
    val pad = InvoiceLayoutSpec.PAD
    val innerW = InvoiceLayoutSpec.INNER_WIDTH
    val ink = InvoiceLayoutSpec.COLOR_INK
    val strong = InvoiceLayoutSpec.COLOR_STRONG
    val danger = InvoiceLayoutSpec.COLOR_DANGER
    val accent = InvoiceLayoutSpec.COLOR_ACCENT
    val cyan = InvoiceLayoutSpec.COLOR_CYAN
    val amber = InvoiceLayoutSpec.COLOR_AMBER
    fun alpha(c: Int, a: Float) = InvoiceLayoutSpec.withAlpha(c, a)

    fun measure(
      text: String,
      family: DocFontFamily,
      size: Float,
      weight: Int,
      trackingEm: Float = 0f,
      italic: Boolean = false,
    ): Float = measurer.measureText(
      text = text,
      fontFamily = family,
      fontSize = size,
      bold = weight >= 600,
      italic = italic,
      weight = weight,
      letterSpacingEm = trackingEm,
    )

    fun wrap(
      text: String,
      maxW: Float,
      family: DocFontFamily,
      size: Float,
      weight: Int,
      trackingEm: Float = 0f,
    ): List<String> = InvoiceLayoutSpec.wrapWords(text, maxW) {
      measure(it, family, size, weight, trackingEm)
    }

    val rows = InvoiceLayoutSpec.buildRows(input.previousBalance, input.lines, input.totalLines)
    val textLeft = InvoiceLayoutSpec.TEXT_LEFT
    val textRight = InvoiceLayoutSpec.TEXT_RIGHT

    class LaidRow(
      val r: InvoiceLayoutSpec.RowSpec,
      val titleLines: List<String>,
      val subLines: List<String>,
      val h: Float,
      val titleColor: Int,
      val titleWeight: Int,
      val amountColor: Int,
    )

    val laid = rows.map { r ->
      val amtW = measure(r.displayAmount, DocFontFamily.BODY, InvoiceLayoutSpec.AMOUNT_SIZE, 800)
      val titleWeight = if (r.kind == InvoiceLayoutSpec.RowKind.TOTAL) 600 else 700
      val titleColor = if (r.kind == InvoiceLayoutSpec.RowKind.PREVIOUS) danger else strong
      val amtColor = when {
        r.kind == InvoiceLayoutSpec.RowKind.PREVIOUS -> danger
        r.incoming -> ink
        else -> strong
      }
      val maxW = (textRight - textLeft - 12f) - amtW
      val tl = wrap(r.title, maxW.coerceAtLeast(40f), DocFontFamily.BODY, InvoiceLayoutSpec.TITLE_SIZE, titleWeight)
      val sl = if (r.sub.isBlank()) {
        emptyList()
      } else {
        wrap(r.sub, maxW.coerceAtLeast(40f), DocFontFamily.BODY, InvoiceLayoutSpec.SUB_SIZE, 500)
      }
      LaidRow(r, tl, sl, InvoiceLayoutSpec.rowHeight(tl.size, sl.size), titleColor, titleWeight, amtColor)
    }

    val nameLines = wrap(
      text = input.name.uppercase(),
      maxW = innerW - 60f,
      family = DocFontFamily.CINZEL,
      size = InvoiceLayoutSpec.NAME_SIZE,
      weight = 600,
      trackingEm = 0.03f,
    )
    val logoH = if (logoAspectRatioHeightOverWidth != null && logoAspectRatioHeightOverWidth > 0f) {
      innerW * logoAspectRatioHeightOverWidth
    } else {
      0f
    }
    val hasPhone = input.phone.isNotBlank() && input.phone != "N/A"
    val m = InvoiceLayoutSpec.computeVerticalMetrics(
      logoH = logoH,
      nameLineCount = nameLines.size,
      hasPhone = hasPhone,
      rowHeights = laid.map { it.h },
    )

    val cmds = mutableListOf<PdfDrawCommand>()

    // Paper background + top radial wash
    cmds += PdfDrawCommand.RectCmd(0f, 0f, w, m.totalH, fillArgb = WHITE)
    cmds += PdfDrawCommand.RadialWashCmd(
      x = 0f,
      y = 0f,
      width = w,
      height = m.totalH,
      cx = w / 2f,
      cy = -60f + 0.42f * 520f,
      radius = 398.2f,
      colors = intArrayOf(alpha(accent, 0.26f), alpha(cyan, 0.14f), alpha(cyan, 0f)),
      stops = floatArrayOf(0f, 0.38f, 0.68f),
    )

    // Logo card
    if (logoH > 0f) {
      cmds += PdfDrawCommand.ImageCmd(
        imageId = DocImageId.BRAND_LOGO,
        x = pad,
        y = m.logoTop,
        width = innerW,
        height = logoH,
        cornerRadius = 14f,
        borderArgb = alpha(ink, 0.55f),
        borderWidth = 2f,
        ringArgb = alpha(accent, 0.14f),
        ringWidth = 5f,
        shadowRadius = 15f,
        shadowOffsetY = 12f,
        shadowArgb = alpha(accent, 0.22f),
      )
    }

    fun addCentered(
      text: String,
      baselineY: Float,
      family: DocFontFamily,
      size: Float,
      argb: Int,
      weight: Int,
      trackingEm: Float = 0f,
      italic: Boolean = false,
      shadowRadius: Float = 0f,
      shadowArgb: Int? = null,
    ) {
      cmds += PdfDrawCommand.TextCmd(
        text = text,
        x = w / 2f,
        y = baselineY,
        fontSize = size,
        argb = argb,
        bold = weight >= 600,
        italic = italic,
        weight = weight,
        align = DocTextAlign.CENTER,
        fontFamily = family,
        letterSpacingEm = trackingEm,
        shadowRadius = shadowRadius,
        shadowArgb = shadowArgb,
      )
    }

    addCentered(
      text = InvoiceLayoutSpec.BRAND_TITLE,
      baselineY = InvoiceLayoutSpec.baseline(m.brandTop, InvoiceLayoutSpec.BRAND_SIZE, m.brandH),
      family = DocFontFamily.CINZEL,
      size = InvoiceLayoutSpec.BRAND_SIZE,
      argb = strong,
      weight = 600,
      trackingEm = 0.1f,
    )
    addCentered(
      text = InvoiceLayoutSpec.BRAND_TAGLINE,
      baselineY = InvoiceLayoutSpec.baseline(m.tagTop, InvoiceLayoutSpec.TAG_SIZE, m.tagH),
      family = DocFontFamily.BODY,
      size = InvoiceLayoutSpec.TAG_SIZE,
      argb = ink,
      weight = 700,
      trackingEm = 0.3f,
    )

    // Gradient rule with center dot
    cmds += PdfDrawCommand.LinearGradientRectCmd(
      x = w / 2f - 60f,
      y = m.ruleTop,
      width = 120f,
      height = 1f,
      colors = intArrayOf(alpha(strong, 0f), alpha(strong, 0.32f), alpha(strong, 0f)),
      stops = floatArrayOf(0f, 0.5f, 1f),
    )
    cmds += PdfDrawCommand.CircleCmd(w / 2f, m.ruleTop + 0.5f, 4.5f, alpha(accent, 0.14f))
    cmds += PdfDrawCommand.CircleCmd(w / 2f, m.ruleTop + 0.5f, 2.5f, ink)

    // Dial arc + marker dots
    run {
      val k = m.dialW / 300f
      val svgH = 80f * k
      val left = (w - m.dialW) / 2f
      val svgTop = m.dialTop + m.dialH - svgH
      fun vx(x: Float) = left + x * k
      fun vy(yv: Float) = svgTop + (yv - 70f) * k
      val arcL = vx(26f)
      val arcT = vy(26f)
      val arcSize = vx(274f) - vx(26f)
      val totalLen = (PI * 124.0 * k).toFloat()
      cmds += PdfDrawCommand.DialArcCmd(
        clipX = left - 20f,
        clipY = svgTop,
        clipW = m.dialW + 40f,
        clipH = svgH + 20f,
        arcLeft = arcL,
        arcTop = arcT,
        arcSize = arcSize,
        fadeTopY = vy(70f),
        fadeBottomY = vy(100f),
        trackArgb = alpha(strong, 0.32f),
        trackWidth = 1.4f * k,
        trackDashOn = totalLen * 0.0045f,
        trackDashGap = totalLen * 0.0135f,
        progress = input.progress.coerceIn(0f, 1f),
        showProgress = input.showProgress,
        fillArgb = ink,
        fillWidth = 3f * k,
      )
      fun dot(cx: Float, cy: Float, r: Float) {
        cmds += PdfDrawCommand.CircleCmd(cx, cy, 8f * k, alpha(amber, 0.24f))
        cmds += PdfDrawCommand.CircleCmd(cx, cy, r * k, amber)
      }
      dot(vx(26f), vy(150f), 3.8f)
      dot(vx(274f), vy(150f), 3.8f)
      if (input.showProgress) {
        val pt = InvoiceLayoutSpec.dialMarkerPoint(input.progress)
        dot(vx(pt.x), vy(pt.y), 3.6f)
      }
    }

    // Dial text block
    run {
      var ty = m.dialTop + m.dialH - m.dialContent
      addCentered(
        text = input.greeting.uppercase(),
        baselineY = InvoiceLayoutSpec.baseline(ty, InvoiceLayoutSpec.GREET_SIZE, m.greetH),
        family = DocFontFamily.BODY,
        size = InvoiceLayoutSpec.GREET_SIZE,
        argb = ink,
        weight = 700,
        trackingEm = 0.26f,
      )
      ty += m.greetH + 2f
      nameLines.forEachIndexed { i, ln ->
        addCentered(
          text = ln,
          baselineY = ty + i * InvoiceLayoutSpec.NAME_SIZE * 1.12f + InvoiceLayoutSpec.NAME_SIZE * 0.92f,
          family = DocFontFamily.CINZEL,
          size = InvoiceLayoutSpec.NAME_SIZE,
          argb = strong,
          weight = 600,
          trackingEm = 0.03f,
        )
      }
      ty += m.nameH
      if (m.phoneH > 0f) {
        ty += 2f
        addCentered(
          text = input.phone,
          baselineY = InvoiceLayoutSpec.baseline(ty, InvoiceLayoutSpec.PHONE_SIZE, InvoiceLayoutSpec.PHONE_SIZE * 1.3f),
          family = DocFontFamily.BODY,
          size = InvoiceLayoutSpec.PHONE_SIZE,
          argb = strong,
          weight = 600,
          trackingEm = 0.16f,
        )
        ty += InvoiceLayoutSpec.PHONE_SIZE * 1.3f
      }
      ty += 5f
      val kW = measure("DATE", DocFontFamily.BODY, InvoiceLayoutSpec.WHEN_SIZE, 700, 0.22f)
      val vW = measure(input.dateLabel.uppercase(), DocFontFamily.BODY, InvoiceLayoutSpec.WHEN_SIZE, 700, 0.22f)
      val totalW = kW + 10f + vW
      val sx = w / 2f - totalW / 2f
      val bl = InvoiceLayoutSpec.baseline(ty, InvoiceLayoutSpec.WHEN_SIZE, InvoiceLayoutSpec.WHEN_SIZE * 1.3f)
      cmds += PdfDrawCommand.TextCmd(
        text = "DATE",
        x = sx,
        y = bl,
        fontSize = InvoiceLayoutSpec.WHEN_SIZE,
        argb = ink,
        bold = true,
        weight = 700,
        fontFamily = DocFontFamily.BODY,
        letterSpacingEm = 0.22f,
      )
      cmds += PdfDrawCommand.TextCmd(
        text = input.dateLabel.uppercase(),
        x = sx + kW + 10f,
        y = bl,
        fontSize = InvoiceLayoutSpec.WHEN_SIZE,
        argb = strong,
        bold = true,
        weight = 700,
        fontFamily = DocFontFamily.BODY,
        letterSpacingEm = 0.22f,
      )
    }

    // Line-item panel
    cmds += PdfDrawCommand.RectCmd(
      x = pad,
      y = m.panelTop,
      width = innerW,
      height = m.panelH,
      fillArgb = alpha(WHITE, 0.72f),
      strokeArgb = alpha(strong, 0.22f),
      strokeWidth = 1f,
      cornerRadius = 20f,
    )
    var ry = m.panelTop + 1f
    laid.forEachIndexed { i, item ->
      val isLast = i == laid.lastIndex
      if (item.r.kind == InvoiceLayoutSpec.RowKind.TOTAL) {
        cmds += PdfDrawCommand.LineCmd(textLeft, ry, textRight, ry, alpha(strong, 0.30f), 1f)
      }
      var rowY = ry + 5f
      item.titleLines.forEach { ln ->
        cmds += PdfDrawCommand.TextCmd(
          text = ln,
          x = textLeft,
          y = rowY + InvoiceLayoutSpec.TITLE_SIZE * 1.05f,
          fontSize = InvoiceLayoutSpec.TITLE_SIZE,
          argb = item.titleColor,
          bold = true,
          weight = item.titleWeight,
        )
        rowY += InvoiceLayoutSpec.TITLE_LINE_HEIGHT
      }
      if (item.subLines.isNotEmpty()) {
        rowY += 1f
        item.subLines.forEach { ln ->
          cmds += PdfDrawCommand.TextCmd(
            text = ln,
            x = textLeft,
            y = rowY + InvoiceLayoutSpec.SUB_SIZE * 1.02f,
            fontSize = InvoiceLayoutSpec.SUB_SIZE,
            argb = strong,
            bold = false,
            weight = 500,
          )
          rowY += InvoiceLayoutSpec.SUB_LINE_HEIGHT
        }
      }
      val firstBl = ry + 5f + InvoiceLayoutSpec.TITLE_SIZE * 1.05f
      cmds += PdfDrawCommand.TextCmd(
        text = item.r.displayAmount,
        x = textRight,
        y = if (item.r.kind == InvoiceLayoutSpec.RowKind.TOTAL) firstBl else firstBl + 0.4f,
        fontSize = InvoiceLayoutSpec.AMOUNT_SIZE,
        argb = item.amountColor,
        bold = true,
        weight = 800,
        align = DocTextAlign.RIGHT,
        tabularNums = true,
      )
      ry += item.h
      if (!isLast && item.r.kind != InvoiceLayoutSpec.RowKind.TOTAL && laid[i + 1].r.kind != InvoiceLayoutSpec.RowKind.TOTAL) {
        cmds += PdfDrawCommand.LineCmd(
          x1 = textLeft,
          y1 = ry - 1f,
          x2 = textRight,
          y2 = ry - 1f,
          argb = alpha(strong, 0.26f),
          strokeWidth = 2f,
          dashOn = 0.01f,
          dashGap = 4f,
          roundCap = true,
        )
      }
    }

    // Due section + thank you + footer dot
    addCentered(
      text = input.dueLabel.uppercase(),
      baselineY = InvoiceLayoutSpec.baseline(m.dueKTop, InvoiceLayoutSpec.DUE_KEY_SIZE, InvoiceLayoutSpec.DUE_KEY_SIZE * 1.3f),
      family = DocFontFamily.BODY,
      size = InvoiceLayoutSpec.DUE_KEY_SIZE,
      argb = ink,
      weight = 700,
      trackingEm = 0.26f,
    )
    addCentered(
      text = input.dueText,
      baselineY = m.dueVTop + InvoiceLayoutSpec.DUE_VALUE_SIZE * 0.95f,
      family = DocFontFamily.CINZEL,
      size = InvoiceLayoutSpec.DUE_VALUE_SIZE,
      argb = if (input.dueNegative) ink else strong,
      weight = 600,
      trackingEm = 0.02f,
      shadowRadius = 15f,
      shadowArgb = alpha(accent, 0.25f),
    )
    addCentered(
      text = InvoiceLayoutSpec.THANK_YOU_TEXT,
      baselineY = InvoiceLayoutSpec.baseline(m.thanksTop, InvoiceLayoutSpec.THANKS_SIZE, InvoiceLayoutSpec.THANKS_SIZE * 1.3f),
      family = DocFontFamily.PLAYFAIR,
      size = InvoiceLayoutSpec.THANKS_SIZE,
      argb = strong,
      weight = 500,
      italic = true,
    )
    cmds += PdfDrawCommand.CircleCmd(w / 2f, m.footTop + 3f, 5f, alpha(accent, 0.14f))
    cmds += PdfDrawCommand.CircleCmd(w / 2f, m.footTop + 3f, 3f, ink)

    return PdfDocumentLayout(
      fileBaseName = input.fileBaseName,
      pages = listOf(
        PdfPageLayout(
          pageNumber = 1,
          width = w,
          height = m.totalH,
          commands = cmds,
        ),
      ),
    )
  }
}
