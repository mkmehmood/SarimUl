package com.example.util.pdf

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import com.example.util.format.rgbInt

/**
 * Shared day-invoice PNG layout specification, dial geometry, palette, and typography metrics
 * used by both Android [StatementShare] and Desktop [com.example.desktop.DesktopPlatform].
 */
object InvoiceLayoutSpec {
  const val CANVAS_WIDTH = 420f
  const val SCALE = 2f
  const val PAD = 16f
  const val INNER_WIDTH = CANVAS_WIDTH - 2f * PAD
  const val ROW_PAD_X = 16f
  const val TEXT_LEFT = PAD + 1f + ROW_PAD_X
  const val TEXT_RIGHT = CANVAS_WIDTH - PAD - 1f - ROW_PAD_X
  const val DIAL_MAX_WIDTH = 330f

  const val BRAND_TITLE = "GULL AND ZUBAIR"
  const val BRAND_TAGLINE = "NASWAR DEALERS"
  const val THANK_YOU_TEXT = "Thank you for your business"

  const val BRAND_SIZE = 21.6f
  const val TAG_SIZE = 10.88f
  const val GREET_SIZE = 10.24f
  const val NAME_SIZE = 22.8f
  const val PHONE_SIZE = 11.84f
  const val WHEN_SIZE = 10.88f
  const val TITLE_SIZE = 13f
  const val SUB_SIZE = 11f
  const val AMOUNT_SIZE = 13.5f
  const val DUE_KEY_SIZE = 10.24f
  const val DUE_VALUE_SIZE = 38f
  const val THANKS_SIZE = 15.2f

  const val TITLE_LINE_HEIGHT = TITLE_SIZE * 1.3f
  const val SUB_LINE_HEIGHT = SUB_SIZE * 1.3f

  val COLOR_INK = rgbInt(5, 150, 105)
  val COLOR_STRONG = rgbInt(0, 0, 0)
  val COLOR_DANGER = rgbInt(220, 38, 38)
  val COLOR_ACCENT = rgbInt(16, 185, 129)
  val COLOR_CYAN = rgbInt(8, 145, 178)
  val COLOR_AMBER = rgbInt(245, 158, 11)

  enum class RowKind { NORMAL, PREVIOUS, TOTAL }

  data class RowSpec(
    val title: String,
    val sub: String,
    val amount: String,
    val kind: RowKind,
    val incoming: Boolean,
  ) {
    val displayAmount: String get() = amount
  }

  data class DialPoint(val x: Float, val y: Float)

  data class VerticalMetrics(
    val dialW: Float,
    val dialH: Float,
    val dialContent: Float,
    val greetH: Float,
    val nameH: Float,
    val phoneH: Float,
    val brandH: Float,
    val tagH: Float,
    val panelH: Float,
    val logoTop: Float,
    val brandTop: Float,
    val tagTop: Float,
    val ruleTop: Float,
    val dialTop: Float,
    val panelTop: Float,
    val dueKTop: Float,
    val dueVTop: Float,
    val thanksTop: Float,
    val footTop: Float,
    val totalH: Float,
  )

  fun rgbInt(r: Int, g: Int, b: Int): Int =
    (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

  fun withAlpha(argb: Int, alphaFraction: Float): Int {
    val a = (alphaFraction * 255f).roundToInt().coerceIn(0, 255)
    return (a shl 24) or (argb and 0x00FFFFFF)
  }

  fun buildRows(
    previousBalance: String?,
    lines: List<InvoiceLine>,
    totalLines: List<InvoiceLine>,
  ): List<RowSpec> = buildList {
    if (previousBalance != null) add(RowSpec("Previous balance", "", previousBalance, RowKind.PREVIOUS, false))
    lines.forEach { add(RowSpec(it.title, it.sub, it.amount, RowKind.NORMAL, it.incoming)) }
    totalLines.forEach { add(RowSpec(it.title, it.sub, it.amount, RowKind.TOTAL, false)) }
  }

  fun buildRows(data: DayInvoiceData): List<RowSpec> =
    buildRows(data.previous, data.lines, data.totals)

  fun computeDialProgress(opening: Double, sold: Double, got: Double): Float {
    val owed = max(0.0, opening) + sold
    return if (owed > 0.005) (got / owed).coerceIn(0.0, 1.0).toFloat() else 1f
  }

  fun dialMarkerPoint(progress: Float): DialPoint {
    val p = progress.coerceIn(0f, 1f)
    return DialPoint(
      x = 150f - 124f * cos(PI * p).toFloat(),
      y = 150f - 124f * sin(PI * p).toFloat(),
    )
  }

  fun rowHeight(titleLineCount: Int, subLineCount: Int): Float =
    5f + titleLineCount * TITLE_LINE_HEIGHT + (if (subLineCount > 0) 1f + subLineCount * SUB_LINE_HEIGHT else 0f) + 5f

  fun baseline(top: Float, size: Float, lineHeight: Float): Float =
    top + (lineHeight - size * 1.3f) / 2f + size * 1.02f

  fun wrapWords(
    text: String,
    maxPx: Float,
    measureWidth: (String) -> Float,
  ): List<String> {
    val out = mutableListOf<String>()
    for (para in text.split('\n')) {
      if (para.isBlank()) {
        out += ""
        continue
      }
      var line = ""
      for (word in para.trim().split(' ')) {
        val trial = if (line.isEmpty()) word else "$line $word"
        if (measureWidth(trial) <= maxPx) {
          line = trial
          continue
        }
        if (line.isNotEmpty()) {
          out += line
        }
        var w = word
        while (measureWidth(w) > maxPx && w.length > 1) {
          var n = w.length
          while (n > 1 && measureWidth(w.substring(0, n)) > maxPx) n--
          out += w.substring(0, n)
          w = w.substring(n)
        }
        line = w
      }
      out += line
    }
    return out.ifEmpty { listOf("") }
  }

  fun computeVerticalMetrics(
    logoH: Float,
    nameLineCount: Int,
    hasPhone: Boolean,
    rowHeights: List<Float>,
  ): VerticalMetrics {
    val greetH = GREET_SIZE * 1.3f
    val nameH = nameLineCount * NAME_SIZE * 1.12f
    val phoneH = if (hasPhone) 2f + PHONE_SIZE * 1.3f else 0f
    val whenH = 5f + WHEN_SIZE * 1.3f
    val dialContent = greetH + 2f + nameH + phoneH + whenH + 3f
    val dialH = max(84f, dialContent)
    val dialW = min(INNER_WIDTH, DIAL_MAX_WIDTH)

    val brandH = BRAND_SIZE * 1.3f
    val tagH = TAG_SIZE * 1.3f
    val panelH = 2f + rowHeights.sum()

    var y = 14f
    val logoTop = y
    y += logoH
    val brandTop = y + 7f
    val tagTop = brandTop + brandH + 1f
    val ruleTop = tagTop + tagH + 6f
    y = ruleTop + 1f
    val dialTop = y + 5f
    y = dialTop + dialH
    val panelTop = y
    y += panelH
    val dueKTop = y + 9f
    val dueVTop = dueKTop + DUE_KEY_SIZE * 1.3f + 2f
    val thanksTop = dueVTop + DUE_VALUE_SIZE * 1.08f + 7f
    val footTop = thanksTop + THANKS_SIZE * 1.3f + 6f
    val totalH = footTop + 18f

    return VerticalMetrics(
      dialW = dialW,
      dialH = dialH,
      dialContent = dialContent,
      greetH = greetH,
      nameH = nameH,
      phoneH = phoneH,
      brandH = brandH,
      tagH = tagH,
      panelH = panelH,
      logoTop = logoTop,
      brandTop = brandTop,
      tagTop = tagTop,
      ruleTop = ruleTop,
      dialTop = dialTop,
      panelTop = panelTop,
      dueKTop = dueKTop,
      dueVTop = dueVTop,
      thanksTop = thanksTop,
      footTop = footTop,
      totalH = totalH,
    )
  }
}
