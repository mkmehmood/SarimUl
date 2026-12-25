package com.example.util.pdf

import com.example.util.format.SarimFormat
import com.example.util.format.rgbInt

/** Everything the statement/report PDF needs (shared across Android & Desktop). */
data class StatementPdfSpec(
  val fileBaseName: String,
  val title: String,
  val rangeLabel: String,
  val accent: Int,
  val infoLeft: List<Pair<String, String>>,
  val infoRight: List<Pair<String, String>> = emptyList(),
  /** "28 NOV 2026" shown as "Generated:" in the header. */
  val generated: String,
  /** "28 NOV 2026 at 11:13 PM" shown in the footer. */
  val footerStamp: String,
  val sectionLabel: String? = null,
  val columns: List<PdfColumn>,
  val rows: List<List<String>>,
  /** First row is the "Prior / Opening Balance" row: blue fill, and the head row takes the same blue. */
  val openingRow: Boolean = false,
  val totals: StatementTotals? = null,
  val emptyText: String = "No transactions recorded for this period.",
  val isUrduRtl: Boolean = false,
) {
  companion object {
    fun forStatement(
      spec: StatementSpec,
      fileBase: String,
      now: Long,
    ): StatementPdfSpec {
      val isEntity = spec.kind == StatementKind.ENTITY
      val accent = spec.accent ?: StatementLayout.accentRgb(spec.kind)
      val columns = StatementLayout.columnsFor(spec.kind)
      val rows = StatementLayout.rowsFor(spec)
      val generated = SarimFormat.formatDate(now)
      return StatementPdfSpec(
        fileBaseName = fileBase,
        title = spec.kind.pdfTitle,
        rangeLabel = spec.rangeLabel,
        accent = accent,
        infoLeft = spec.infoLeft.ifEmpty {
          listOfNotNull(
            "Name" to spec.name,
            spec.phone.takeIf { it.isNotBlank() }?.let { "Phone" to it },
          )
        },
        infoRight = spec.infoRight,
        generated = generated,
        footerStamp = "$generated at ${SarimFormat.formatClock(now)}",
        sectionLabel = if (isEntity) "PAYMENT TRANSACTIONS" else "INDIVIDUAL TRANSACTIONS",
        columns = columns,
        rows = rows,
        openingRow = spec.hasPrior,
        totals = spec.totals ?: StatementTotals(
          fill = 0xECFDF5,
          kv = spec.summary,
          closingKv = spec.closingLabel to spec.closingValue,
        ),
        emptyText = if (isEntity) {
          "No payment transactions recorded for this period."
        } else {
          "No sales recorded for this period."
        },
      )
    }

    fun forReport(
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
      accent: Int = rgbInt(40, 167, 69),
    ): StatementPdfSpec = StatementPdfSpec(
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
        fill = rgbInt(245, 247, 250),
        kv = summary.filter { it.second.isNotBlank() },
        closingKv = if (closingLabel.isNotBlank() || closingValue.isNotBlank()) {
          closingLabel to closingValue
        } else {
          null
        },
      ),
      emptyText = "No records for this period.",
    )

    fun forReport(spec: ReportSpec, generatedLabel: String): StatementPdfSpec =
      forReport(
        fileBaseName = spec.fileBase,
        kindTitle = spec.title,
        name = spec.name,
        phone = spec.phone,
        rangeLabel = spec.rangeLabel,
        generatedLabel = generatedLabel,
        columns = spec.columns,
        rows = spec.rows,
        summary = spec.summary,
        closingLabel = spec.closingLabel,
        closingValue = spec.closingValue,
        accent = spec.accent,
      )
  }
}

/**
 * Single source of truth for A4 statement and report PDF layout, line wrapping,
 * page breaks, totals box sizing, and draw commands across Android & Desktop.
 */
object StatementPdfLayoutBuilder {
  const val PAGE_W = 595f
  const val PAGE_H = 842f
  private const val MM = 72f / 25.4f
  private fun mm(v: Float): Float = v * MM

  private val GRID = rgbInt(180, 180, 180)
  private val INK = rgbInt(40, 40, 40)
  private val LABEL = rgbInt(80, 80, 80)
  private val BODY_DARK = rgbInt(68, 68, 68)
  private val OPEN_FILL = rgbInt(220, 235, 255)
  private val OPEN_INK = rgbInt(30, 80, 160)
  private val EMPTY_INK = rgbInt(150, 150, 150)
  private val FOOTER_INK = rgbInt(160, 160, 160)
  private val TITLE_INK = rgbInt(50, 50, 50)
  private const val WHITE = 0xFFFFFFFF.toInt()
  private const val BLACK = 0xFF000000.toInt()

  private class CellStyle(val size: Float, val bold: Boolean, val argb: Int, val fillArgb: Int?)

  fun build(
    spec: StatementPdfSpec,
    measurer: DocTextMeasurer = DefaultDocTextMeasurer,
  ): PdfDocumentLayout {
    val rtl = spec.isUrduRtl
    val bodyFamily = if (rtl) DocFontFamily.URDU else DocFontFamily.BODY
    val accentArgb = DocDrawHelpers.ensureOpaqueArgb(spec.accent)
    val padH = mm(2.5f)
    val padV = mm(if (rtl) 3.4f else 2.5f)
    val lineSpacing = if (rtl) 1.68f else 1.15f
    val marginX = mm(14f)
    val availW = PAGE_W - 2f * marginX
    val rawW = spec.columns.map { it.width }
    val scale = if (rawW.sum() > availW && rawW.sum() > 0f) availW / rawW.sum() else 1f
    val colW = rawW.map { it * scale }
    val tableW = colW.sum()

    fun measure(
      text: String,
      size: Float,
      bold: Boolean = false,
      family: DocFontFamily = bodyFamily,
    ): Float = measurer.measureText(
      text = text,
      fontFamily = family,
      fontSize = size,
      bold = bold,
      italic = false,
      weight = if (bold) 700 else 400,
      letterSpacingEm = 0f,
    )

    fun fit(
      text: String,
      size: Float,
      maxW: Float,
      bold: Boolean = false,
      family: DocFontFamily = bodyFamily,
    ): String = DocDrawHelpers.fitText(text, maxW) { measure(it, size, bold, family) }

    fun wrap(text: String, size: Float, bold: Boolean, maxW: Float): List<String> =
      DocDrawHelpers.wrapWords(text, maxW.coerceAtLeast(12f)) { measure(it, size, bold, bodyFamily) }

    fun bodyStyle(rowIdx: Int, ci: Int, text: String): CellStyle {
      val col = spec.columns[ci]
      if (spec.openingRow && rowIdx == 0) return CellStyle(8f, true, OPEN_INK, OPEN_FILL)
      val rawColor = col.colorFor?.invoke(text) ?: col.color
      val argb = if (rawColor != null) DocDrawHelpers.ensureOpaqueArgb(rawColor) else INK
      return CellStyle(if (rtl) 8.5f else 7.5f, col.bold, argb, null)
    }

    val headStyle = if (spec.openingRow) {
      CellStyle(8f, true, OPEN_INK, OPEN_FILL)
    } else {
      CellStyle(if (rtl) 9.5f else 8.5f, true, WHITE, accentArgb)
    }

    fun heightFor(lines: Int, size: Float): Float = lines * size * lineSpacing + 2f * padV

    val headLines = spec.columns.mapIndexed { i, c ->
      wrap(c.title, headStyle.size, headStyle.bold, colW[i] - 2f * padH)
    }
    val headH = headLines.maxOfOrNull { heightFor(it.size, headStyle.size) } ?: heightFor(1, headStyle.size)

    val rowLines = spec.rows.mapIndexed { ri, row ->
      spec.columns.indices.map { ci ->
        val text = row.getOrElse(ci) { "" }
        val st = bodyStyle(ri, ci, text)
        wrap(text, st.size, st.bold, colW[ci] - 2f * padH)
      }
    }
    val rowH = spec.rows.indices.map { ri ->
      val size = bodyStyle(ri, 0, "").size
      rowLines[ri].maxOfOrNull { heightFor(it.size, size) } ?: heightFor(1, size)
    }

    // ---- pass 1: pagination & summary box placement ----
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
    val summaryRowStep = if (rtl) 21f else 15f
    val boxH = when {
      totals == null -> 0f
      totals.kv.isNotEmpty() -> mm(4f) + totals.kv.size * summaryRowStep + (if (totals.closingKv != null) (if (rtl) 32f else 26f) else 6f)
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

    // ---- pass 2: emit platform-neutral draw commands ----
    val pages = pageRanges.mapIndexed { pi, range ->
      val cmds = mutableListOf<PdfDrawCommand>()
      var ty: Float

      if (pi == 0) {
        // Banner
        cmds += PdfDrawCommand.RectCmd(0f, 0f, PAGE_W, mm(22f), fillArgb = accentArgb)
        cmds += PdfDrawCommand.ImageCmd(DocImageId.BRAND_LOGO, mm(6f), mm(2.5f), mm(23.72f), mm(17f))
        if (rtl) {
          cmds += PdfDrawCommand.TextCmd(
            text = "گل اینڈ زبیر نسوار ڈیلرز",
            x = PAGE_W / 2f,
            y = mm(9.5f) + 5f,
            fontSize = 15f,
            argb = WHITE,
            bold = true,
            align = DocTextAlign.CENTER,
            fontFamily = DocFontFamily.URDU,
          )
          cmds += PdfDrawCommand.TextCmd(
            text = "نسوار مینوفیکچررز اینڈ ڈیلرز",
            x = PAGE_W / 2f,
            y = mm(17f) + 3f,
            fontSize = 9.5f,
            argb = WHITE,
            bold = false,
            align = DocTextAlign.CENTER,
            fontFamily = DocFontFamily.URDU,
          )
          cmds += PdfDrawCommand.TextCmd(
            text = fit("${spec.title} \u00B7 ${spec.rangeLabel}", 12.5f, PAGE_W - 2f * marginX, bold = true),
            x = PAGE_W / 2f,
            y = mm(30f) + 4f,
            fontSize = 12.5f,
            argb = TITLE_INK,
            bold = true,
            align = DocTextAlign.CENTER,
            fontFamily = DocFontFamily.URDU,
          )
        } else {
          cmds += PdfDrawCommand.TextCmd(
            text = "GULL AND ZUBAIR NASWAR DEALERS",
            x = PAGE_W / 2f,
            y = mm(10f) + 5f,
            fontSize = 15f,
            argb = WHITE,
            bold = true,
            align = DocTextAlign.CENTER,
            fontFamily = DocFontFamily.CINZEL,
          )
          cmds += PdfDrawCommand.TextCmd(
            text = "Naswar Manufacturers & Dealers",
            x = PAGE_W / 2f,
            y = mm(17f) + 3f,
            fontSize = 9f,
            argb = WHITE,
            bold = false,
            align = DocTextAlign.CENTER,
          )
          cmds += PdfDrawCommand.TextCmd(
            text = fit("${spec.title} \u00B7 ${spec.rangeLabel}", 12f, PAGE_W - 2f * marginX, bold = true),
            x = PAGE_W / 2f,
            y = mm(30f) + 4f,
            fontSize = 12f,
            argb = TITLE_INK,
            bold = true,
            align = DocTextAlign.CENTER,
          )
        }

        val left = spec.infoLeft
        val genLabel = if (rtl) "تاریخِ اجراء" else "Generated"
        val right = spec.infoRight + (genLabel to spec.generated)
        val infoY = mm(38f)
        if (rtl) {
          // RTL layout: right column sits on the right half (key right-aligned at PAGE_W - marginX),
          // left column sits on the left half (key right-aligned at PAGE_W / 2f - mm(6f)).
          val rightAnchor = PAGE_W - marginX
          val leftAnchor = PAGE_W / 2f - mm(6f)
          val rightOff = maxOf(mm(24f), (right.maxOfOrNull { measure("${it.first}:", 9.5f, bold = true) } ?: 0f) + mm(4f))
          val leftOff = maxOf(mm(24f), (left.maxOfOrNull { measure("${it.first}:", 9.5f, bold = true) } ?: 0f) + mm(4f))
          right.forEachIndexed { i, (k, v) ->
            val by = infoY + i * mm(5.6f) + 6f
            cmds += PdfDrawCommand.TextCmd("$k:", rightAnchor, by, 9.5f, LABEL, bold = true, align = DocTextAlign.RIGHT, fontFamily = bodyFamily)
            cmds += PdfDrawCommand.TextCmd(
              text = fit(v, 9.5f, (PAGE_W / 2f) - rightOff - mm(4f)),
              x = rightAnchor - rightOff,
              y = by,
              fontSize = 9.5f,
              argb = LABEL,
              bold = false,
              align = DocTextAlign.RIGHT,
              fontFamily = bodyFamily,
            )
          }
          left.forEachIndexed { i, (k, v) ->
            val by = infoY + i * mm(5.6f) + 6f
            cmds += PdfDrawCommand.TextCmd("$k:", leftAnchor, by, 9.5f, LABEL, bold = true, align = DocTextAlign.RIGHT, fontFamily = bodyFamily)
            cmds += PdfDrawCommand.TextCmd(
              text = fit(v, 9.5f, leftAnchor - leftOff - marginX),
              x = leftAnchor - leftOff,
              y = by,
              fontSize = 9.5f,
              argb = LABEL,
              bold = false,
              align = DocTextAlign.RIGHT,
              fontFamily = bodyFamily,
            )
          }
        } else {
          val leftOff = maxOf(mm(22f), (left.maxOfOrNull { measure("${it.first}:", 9f, bold = true) } ?: 0f) + mm(4f))
          val rightOff = maxOf(mm(22f), right.maxOf { measure("${it.first}:", 9f, bold = true) } + mm(4f))
          left.forEachIndexed { i, (k, v) ->
            val by = infoY + i * mm(5f) + 6f
            cmds += PdfDrawCommand.TextCmd("$k:", marginX, by, 9f, LABEL, bold = true)
            cmds += PdfDrawCommand.TextCmd(
              text = fit(v, 9f, PAGE_W / 2f - mm(4f) - (marginX + leftOff)),
              x = marginX + leftOff,
              y = by,
              fontSize = 9f,
              argb = LABEL,
              bold = false,
            )
          }
          right.forEachIndexed { i, (k, v) ->
            val by = infoY + i * mm(5f) + 6f
            cmds += PdfDrawCommand.TextCmd("$k:", PAGE_W / 2f, by, 9f, LABEL, bold = true)
            cmds += PdfDrawCommand.TextCmd(
              text = fit(v, 9f, PAGE_W - marginX - (PAGE_W / 2f + rightOff)),
              x = PAGE_W / 2f + rightOff,
              y = by,
              fontSize = 9f,
              argb = LABEL,
              bold = false,
            )
          }
        }
        cmds += PdfDrawCommand.LineCmd(marginX, mm(56f), PAGE_W - marginX, mm(56f), accentArgb, mm(0.5f))
        spec.sectionLabel?.let { label ->
          cmds += PdfDrawCommand.TextCmd(
            text = label,
            x = if (rtl) PAGE_W - marginX else marginX,
            y = mm(61f) + 3f,
            fontSize = if (rtl) 9.5f else 8.5f,
            argb = accentArgb,
            bold = true,
            align = if (rtl) DocTextAlign.RIGHT else DocTextAlign.LEFT,
            fontFamily = bodyFamily,
          )
        }
        ty = firstStart
      } else {
        ty = nextStart
      }

      if (spec.rows.isEmpty() && pi == 0) {
        cmds += PdfDrawCommand.TextCmd(
          text = spec.emptyText,
          x = PAGE_W / 2f,
          y = firstStart + mm(10f),
          fontSize = 10f,
          argb = EMPTY_INK,
          align = DocTextAlign.CENTER,
          fontFamily = bodyFamily,
        )
      } else if (range.count() > 0) {
        val gridStroke = mm(0.15f)
        fun drawRow(cells: List<List<String>>, styles: (Int) -> CellStyle, h: Float, isHead: Boolean) {
          var x = marginX
          spec.columns.forEachIndexed { ci, col ->
            val st = styles(ci)
            val w = colW[ci]
            cmds += PdfDrawCommand.RectCmd(
              x = x,
              y = ty,
              width = w,
              height = h,
              fillArgb = st.fillArgb,
              strokeArgb = GRID,
              strokeWidth = gridStroke,
            )
            val align = when {
              isHead || col.center -> DocTextAlign.CENTER
              col.right -> DocTextAlign.RIGHT
              else -> DocTextAlign.LEFT
            }
            val tx = when (align) {
              DocTextAlign.CENTER -> x + w / 2f
              DocTextAlign.RIGHT -> x + w - padH
              DocTextAlign.LEFT -> x + padH
            }
            cells[ci].forEachIndexed { li, line ->
              cmds += PdfDrawCommand.TextCmd(
                text = line,
                x = tx,
                y = ty + padV + li * st.size * lineSpacing + st.size * (if (rtl) 0.95f else 0.85f),
                fontSize = st.size,
                argb = st.argb,
                bold = st.bold,
                align = align,
                fontFamily = bodyFamily,
              )
            }
            x += w
          }
          ty += h
        }
        drawRow(headLines, { headStyle }, headH, true)
        range.forEach { ri ->
          drawRow(
            cells = rowLines[ri],
            styles = { ci -> bodyStyle(ri, ci, spec.rows[ri].getOrElse(ci) { "" }) },
            h = rowH[ri],
            isHead = false,
          )
        }
      }

      if (totals != null && pi == summaryPage) {
        val top = summaryTop
        cmds += PdfDrawCommand.RectCmd(
          x = marginX,
          y = top,
          width = PAGE_W - 2f * marginX,
          height = boxH,
          fillArgb = DocDrawHelpers.ensureOpaqueArgb(totals.fill),
          strokeArgb = accentArgb,
          strokeWidth = mm(0.3f),
          cornerRadius = mm(2f),
        )
        if (totals.kv.isNotEmpty()) {
          var sy = top + mm(4f) + (if (rtl) 10f else 8f)
          totals.kv.forEach { (k, v) ->
            if (rtl) {
              cmds += PdfDrawCommand.TextCmd(
                text = fit(k, 9.5f, tableW * 0.62f, bold = false),
                x = PAGE_W - marginX - 10f,
                y = sy,
                fontSize = 9.5f,
                argb = BODY_DARK,
                bold = false,
                align = DocTextAlign.RIGHT,
                fontFamily = bodyFamily,
              )
              cmds += PdfDrawCommand.TextCmd(
                text = v,
                x = marginX + 10f,
                y = sy,
                fontSize = 9.5f,
                argb = BLACK,
                bold = true,
                align = DocTextAlign.LEFT,
                fontFamily = bodyFamily,
              )
            } else {
              cmds += PdfDrawCommand.TextCmd(
                text = fit(k, 8.5f, tableW * 0.62f, bold = false),
                x = marginX + 10f,
                y = sy,
                fontSize = 8.5f,
                argb = BODY_DARK,
                bold = false,
              )
              cmds += PdfDrawCommand.TextCmd(
                text = v,
                x = PAGE_W - marginX - 10f,
                y = sy,
                fontSize = 8.5f,
                argb = BLACK,
                bold = true,
                align = DocTextAlign.RIGHT,
              )
            }
            sy += summaryRowStep
          }
          totals.closingKv?.let { (k, v) ->
            if (rtl) {
              cmds += PdfDrawCommand.TextCmd(
                text = k,
                x = PAGE_W - marginX - 10f,
                y = sy + 10f,
                fontSize = 11f,
                argb = accentArgb,
                bold = true,
                align = DocTextAlign.RIGHT,
                fontFamily = bodyFamily,
              )
              cmds += PdfDrawCommand.TextCmd(
                text = v,
                x = marginX + 10f,
                y = sy + 10f,
                fontSize = 11f,
                argb = accentArgb,
                bold = true,
                align = DocTextAlign.LEFT,
                fontFamily = bodyFamily,
              )
            } else {
              cmds += PdfDrawCommand.TextCmd(k, marginX + 10f, sy + 8f, 10f, accentArgb, bold = true)
              cmds += PdfDrawCommand.TextCmd(
                text = v,
                x = PAGE_W - marginX - 10f,
                y = sy + 8f,
                fontSize = 10f,
                argb = accentArgb,
                bold = true,
                align = DocTextAlign.RIGHT,
              )
            }
          }
        } else {
          fun center(t: SummaryText?, cx: Float, by: Float, bold: Boolean = false) {
            if (t == null || t.text.isBlank()) return
            cmds += PdfDrawCommand.TextCmd(
              text = t.text,
              x = cx,
              y = by,
              fontSize = 8f,
              argb = DocDrawHelpers.ensureOpaqueArgb(t.color),
              bold = bold,
              align = DocTextAlign.CENTER,
            )
          }
          val hasTop = totals.top != null
          center(totals.top, PAGE_W / 2f, top + mm(7f) + 3f)
          val rowY = top + mm(if (hasTop) 15f else 8f) + 3f
          center(totals.left, PAGE_W / 4f, rowY)
          center(totals.right, PAGE_W * 3f / 4f, rowY)
          center(totals.closing, PAGE_W / 2f, top + mm(if (hasTop) 23f else 15f) + 3f, bold = true)
        }
      }

      cmds += PdfDrawCommand.TextCmd(
        text = if (rtl) "صفحہ ${pi + 1} از ${pageRanges.size}" else "Page ${pi + 1} of ${pageRanges.size}",
        x = PAGE_W / 2f,
        y = mm(286f),
        fontSize = if (rtl) 7.5f else 7f,
        argb = FOOTER_INK,
        align = DocTextAlign.CENTER,
        fontFamily = bodyFamily,
      )
      cmds += PdfDrawCommand.TextCmd(
        text = if (rtl) "تیار کردہ: ${spec.footerStamp} | گل اینڈ زبیر نسوار ڈیلرز" else "Generated on ${spec.footerStamp} | GULL AND ZUBAIR NASWAR DEALERS",
        x = PAGE_W / 2f,
        y = mm(291f),
        fontSize = if (rtl) 7.5f else 7f,
        argb = FOOTER_INK,
        align = DocTextAlign.CENTER,
        fontFamily = bodyFamily,
      )

      PdfPageLayout(
        pageNumber = pi + 1,
        width = PAGE_W,
        height = PAGE_H,
        commands = cmds,
      )
    }

    return PdfDocumentLayout(fileBaseName = spec.fileBaseName, pages = pages)
  }
}
