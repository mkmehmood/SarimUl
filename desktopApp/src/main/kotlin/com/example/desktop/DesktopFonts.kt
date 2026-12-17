package com.example.desktop

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import com.example.ui.theme.SarimFonts
import java.awt.Font as AwtFont
import java.awt.font.TextAttribute
import java.io.ByteArrayInputStream

/**
 * Loads the bundled Sarim font TTFs into [SarimFonts] for Compose Desktop and
 * provides matching AWT [AwtFont] helpers for Graphics2D exports (invoices, statements, photos).
 */
object DesktopFonts {
  private val fontBytes = LinkedHashMap<String, ByteArray?>()
  private val awtBaseCache = LinkedHashMap<String, AwtFont>()

  private fun readFontBytes(name: String): ByteArray? = fontBytes.getOrPut(name) {
    val stream = DesktopFonts::class.java.getResourceAsStream("/fonts/$name")
      ?: Thread.currentThread().contextClassLoader.getResourceAsStream("fonts/$name")
    stream?.use { it.readBytes() }
  }

  private fun fontFamilyOrFallback(fileName: String, weights: List<FontWeight>, fallback: FontFamily): FontFamily {
    val bytes = readFontBytes(fileName) ?: return fallback
    return runCatching {
      FontFamily(
        weights.map { w ->
          Font(identity = "${fileName}_${w.weight}", data = bytes, weight = w)
        },
      )
    }.getOrDefault(fallback)
  }

  fun install() {
    SarimFonts.install(
      playfairDisplay = fontFamilyOrFallback(
        "playfair_display.ttf",
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold),
        FontFamily.Serif,
      ),
      cinzel = fontFamilyOrFallback(
        "cinzel.ttf",
        listOf(FontWeight.Normal, FontWeight.SemiBold, FontWeight.Bold),
        FontFamily.Serif,
      ),
      plusJakarta = fontFamilyOrFallback(
        "plus_jakarta_sans.ttf",
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold),
        FontFamily.SansSerif,
      ),
      manrope = fontFamilyOrFallback(
        "manrope.ttf",
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold),
        FontFamily.SansSerif,
      ),
      jetBrainsMono = fontFamilyOrFallback(
        "jetbrains_mono.ttf",
        listOf(FontWeight.Normal, FontWeight.Medium),
        FontFamily.Monospace,
      ),
      notoNastaliqUrdu = fontFamilyOrFallback(
        "noto_nastaliq_urdu.ttf",
        listOf(FontWeight.Normal),
        FontFamily.Default,
      ),
      fraunces = fontFamilyOrFallback(
        "fraunces_semibold.ttf",
        listOf(FontWeight.Normal, FontWeight.SemiBold),
        FontFamily.Serif,
      ),
      ibmPlexMono = mixedFamily(
        listOf(
          Triple("ibm_plex_mono_medium.ttf", FontWeight.Normal, 0),
          Triple("ibm_plex_mono_medium.ttf", FontWeight.Medium, 0),
          Triple("ibm_plex_mono_semibold.ttf", FontWeight.SemiBold, 0),
        ),
        FontFamily.Monospace,
      ),
    )
  }

  private fun mixedFamily(parts: List<Triple<String, FontWeight, Int>>, fallback: FontFamily): FontFamily =
    runCatching {
      FontFamily(
        parts.map { (file, w, _) ->
          val bytes = readFontBytes(file) ?: error("missing $file")
          Font(identity = "${file}_${w.weight}", data = bytes, weight = w)
        },
      )
    }.getOrDefault(fallback)

  private fun awtBase(fileName: String, fallbackFamily: String): AwtFont = awtBaseCache.getOrPut(fileName) {
    val bytes = readFontBytes(fileName)
    if (bytes != null) {
      runCatching {
        AwtFont.createFont(AwtFont.TRUETYPE_FONT, ByteArrayInputStream(bytes))
      }.getOrNull() ?: AwtFont(fallbackFamily, AwtFont.PLAIN, 14)
    } else {
      AwtFont(fallbackFamily, AwtFont.PLAIN, 14)
    }
  }

  fun plusJakarta(size: Float, bold: Boolean = false, tracking: Float = 0f): AwtFont =
    derive(awtBase("plus_jakarta_sans.ttf", AwtFont.SANS_SERIF), size, bold = bold, italic = false, tracking = tracking)

  fun cinzel(size: Float, bold: Boolean = true, tracking: Float = 0f): AwtFont =
    derive(awtBase("cinzel.ttf", AwtFont.SERIF), size, bold = bold, italic = false, tracking = tracking)

  fun playfairDisplay(size: Float, italic: Boolean = false, bold: Boolean = false, tracking: Float = 0f): AwtFont =
    derive(awtBase("playfair_display.ttf", AwtFont.SERIF), size, bold = bold, italic = italic, tracking = tracking)

  fun urdu(size: Float): AwtFont =
    derive(awtBase("noto_nastaliq_urdu.ttf", AwtFont.SANS_SERIF), size, bold = false, italic = false, tracking = 0f)

  private fun derive(base: AwtFont, size: Float, bold: Boolean, italic: Boolean, tracking: Float): AwtFont {
    val style = (if (bold) AwtFont.BOLD else AwtFont.PLAIN) or (if (italic) AwtFont.ITALIC else 0)
    val attrs = hashMapOf<TextAttribute, Any>(
      TextAttribute.SIZE to size,
      TextAttribute.WEIGHT to if (bold) TextAttribute.WEIGHT_BOLD else TextAttribute.WEIGHT_REGULAR,
    )
    if (italic) attrs[TextAttribute.POSTURE] = TextAttribute.POSTURE_OBLIQUE
    if (tracking != 0f) attrs[TextAttribute.TRACKING] = tracking
    return runCatching { base.deriveFont(attrs) }.getOrElse { base.deriveFont(style, size) }
  }
}
