package com.example.util.pdf

import kotlin.math.max
import kotlin.math.roundToInt

enum class DocTextAlign { LEFT, CENTER, RIGHT }

enum class DocFontFamily { BODY, CINZEL, PLAYFAIR, URDU }

enum class DocImageId { BRAND_LOGO }

/**
 * Platform-neutral drawing primitives emitted by shared PDF and invoice layout builders.
 * Both Android (`Canvas` / `PdfDocument`) and Desktop (`Graphics2D` / `DesktopPdfWriter`)
 * execute these commands directly without duplicating any coordinate or pagination math.
 */
sealed interface PdfDrawCommand {
  data class RectCmd(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val fillArgb: Int? = null,
    val strokeArgb: Int? = null,
    val strokeWidth: Float = 0f,
    val cornerRadius: Float = 0f,
  ) : PdfDrawCommand

  data class LineCmd(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val argb: Int,
    val strokeWidth: Float,
    val dashOn: Float = 0f,
    val dashGap: Float = 0f,
    val roundCap: Boolean = false,
  ) : PdfDrawCommand

  data class CircleCmd(
    val cx: Float,
    val cy: Float,
    val radius: Float,
    val fillArgb: Int,
  ) : PdfDrawCommand

  data class TextCmd(
    val text: String,
    val x: Float,
    val y: Float,
    val fontSize: Float,
    val argb: Int,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val weight: Int = if (bold) 700 else 400,
    val align: DocTextAlign = DocTextAlign.LEFT,
    val fontFamily: DocFontFamily = DocFontFamily.BODY,
    val letterSpacingEm: Float = 0f,
    val shadowRadius: Float = 0f,
    val shadowArgb: Int? = null,
    val tabularNums: Boolean = false,
  ) : PdfDrawCommand

  data class ImageCmd(
    val imageId: DocImageId,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val cornerRadius: Float = 0f,
    val borderArgb: Int? = null,
    val borderWidth: Float = 0f,
    val ringArgb: Int? = null,
    val ringWidth: Float = 0f,
    val shadowRadius: Float = 0f,
    val shadowOffsetY: Float = 0f,
    val shadowArgb: Int? = null,
  ) : PdfDrawCommand

  data class RadialWashCmd(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val cx: Float,
    val cy: Float,
    val radius: Float,
    val colors: IntArray,
    val stops: FloatArray,
  ) : PdfDrawCommand

  data class LinearGradientRectCmd(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val colors: IntArray,
    val stops: FloatArray,
  ) : PdfDrawCommand

  data class DialArcCmd(
    val clipX: Float,
    val clipY: Float,
    val clipW: Float,
    val clipH: Float,
    val arcLeft: Float,
    val arcTop: Float,
    val arcSize: Float,
    val fadeTopY: Float,
    val fadeBottomY: Float,
    val trackArgb: Int,
    val trackWidth: Float,
    val trackDashOn: Float,
    val trackDashGap: Float,
    val progress: Float,
    val showProgress: Boolean,
    val fillArgb: Int,
    val fillWidth: Float,
  ) : PdfDrawCommand
}

data class PdfPageLayout(
  val pageNumber: Int,
  val width: Float,
  val height: Float,
  val commands: List<PdfDrawCommand>,
) {
  fun textContent(): List<String> =
    commands.filterIsInstance<PdfDrawCommand.TextCmd>().map { it.text }
}

data class PdfDocumentLayout(
  val fileBaseName: String,
  val pages: List<PdfPageLayout>,
) {
  val pageCount: Int get() = pages.size

  fun pageTexts(): List<List<String>> = pages.map { it.textContent() }
}

/** Measures rendered string width in PDF/logical coordinate units for wrapping and fitting. */
fun interface DocTextMeasurer {
  fun measureText(
    text: String,
    fontFamily: DocFontFamily,
    fontSize: Float,
    bold: Boolean,
    italic: Boolean,
    weight: Int,
    letterSpacingEm: Float,
  ): Float
}

/** Deterministic fallback measurer used when no platform font context is supplied (e.g. pure unit tests). */
object DefaultDocTextMeasurer : DocTextMeasurer {
  override fun measureText(
    text: String,
    fontFamily: DocFontFamily,
    fontSize: Float,
    bold: Boolean,
    italic: Boolean,
    weight: Int,
    letterSpacingEm: Float,
  ): Float {
    if (text.isEmpty()) return 0f
    val familyScale = when (fontFamily) {
      DocFontFamily.CINZEL -> 0.62f
      DocFontFamily.PLAYFAIR -> 0.52f
      DocFontFamily.URDU -> 0.56f
      DocFontFamily.BODY -> if (bold || weight >= 600) 0.51f else 0.48f
    }
    val trackingPx = letterSpacingEm * fontSize * max(0, text.length - 1)
    var sum = 0f
    for (ch in text) {
      val w = when {
        ch == ' ' -> 0.25f
        ch in "ilIjtf.,:;|!()'" -> 0.27f
        ch in "mwMW@" -> 0.76f
        ch.isUpperCase() -> 0.64f
        ch.isDigit() -> 0.53f
        else -> 0.49f
      }
      sum += w * fontSize * (familyScale / 0.50f)
    }
    return sum + trackingPx
  }
}

object DocDrawHelpers {
  fun hasArabicOrUrdu(text: String): Boolean =
    text.any { it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' || it in '\uFB50'..'\uFDFF' || it in '\uFE70'..'\uFEFF' }

  fun ensureOpaqueArgb(color: Int): Int =
    if ((color ushr 24) == 0) (color or (0xFF shl 24)) else color

  fun withAlpha(argb: Int, alphaFraction: Float): Int {
    val a = (alphaFraction * 255f).roundToInt().coerceIn(0, 255)
    return (a shl 24) or (argb and 0x00FFFFFF)
  }

  fun wrapWords(
    text: String,
    maxW: Float,
    measure: (String) -> Float,
  ): List<String> {
    val out = mutableListOf<String>()
    for (para in text.split('\n')) {
      if (para.isBlank()) {
        out += ""
        continue
      }
      var line = ""
      for (word in para.trim().split(' ')) {
        val cand = if (line.isEmpty()) word else "$line $word"
        if (measure(cand) <= maxW) {
          line = cand
          continue
        }
        if (line.isNotEmpty()) out += line
        var w = word
        while (measure(w) > maxW && w.length > 1) {
          var n = w.length
          while (n > 1 && measure(w.substring(0, n)) > maxW) n--
          out += w.substring(0, n)
          w = w.substring(n)
        }
        line = w
      }
      out += line
    }
    return out.ifEmpty { listOf("") }
  }

  fun fitText(
    text: String,
    maxW: Float,
    measure: (String) -> Float,
  ): String {
    if (measure(text) <= maxW) return text
    var t = text
    while (t.length > 1 && measure("$t\u2026") > maxW) t = t.dropLast(1)
    return "$t\u2026"
  }
}
