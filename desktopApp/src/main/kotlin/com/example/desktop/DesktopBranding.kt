package com.example.desktop

import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import com.example.ui.components.SarimPlatformUiHooks
import com.example.ui.theme.SarimFonts
import javax.imageio.ImageIO

/**
 * Brand assets for desktop. The font TTFs and `brand_logo.jpg` are NOT duplicated: `build.gradle.kts`
 * copies them from `app/src/main/res` into this module's resources, so Android and Desktop render
 * the same typography and logo from one source of truth.
 */
private fun resourceBytes(path: String): ByteArray? = runCatching {
  Thread.currentThread().contextClassLoader.getResourceAsStream(path)?.use { it.readBytes() }
}.getOrNull()

private fun family(file: String, vararg weights: FontWeight, fallback: FontFamily): FontFamily {
  val data = resourceBytes("fonts/$file") ?: return fallback
  return runCatching {
    FontFamily(weights.map { w -> Font(identity = "$file-${w.weight}", data = data, weight = w) })
  }.getOrDefault(fallback)
}

/** Installs the same bundled fonts the Android app uses; falls back to system fonts if one is missing. */
fun installDesktopFonts() {
  SarimFonts.install(
    playfairDisplay = family("playfair_display.ttf", FontWeight.Normal, FontWeight.SemiBold, FontWeight.Bold, fallback = FontFamily.Serif),
    cinzel = family("cinzel.ttf", FontWeight.Normal, FontWeight.SemiBold, FontWeight.Bold, fallback = FontFamily.Serif),
    plusJakarta = family("plus_jakarta_sans.ttf", FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, fallback = FontFamily.SansSerif),
    manrope = family("manrope.ttf", FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, fallback = FontFamily.SansSerif),
    jetBrainsMono = family("jetbrains_mono.ttf", FontWeight.Normal, FontWeight.Medium, fallback = FontFamily.Monospace),
    notoNastaliqUrdu = family("noto_nastaliq_urdu.ttf", FontWeight.Normal, fallback = FontFamily.Default),
  )
}

/** Shows the same brand logo on the shared AuthScreen that Android shows. */
fun installDesktopBrandLogo() {
  val bitmap = resourceBytes("brand_logo.jpg")
    ?.let { bytes -> runCatching { ImageIO.read(bytes.inputStream()).toComposeImageBitmap() }.getOrNull() }
    ?: return
  SarimPlatformUiHooks.brandLogo = { modifier ->
    Image(
      bitmap = bitmap,
      contentDescription = "Gull And Zubair Naswar Dealers",
      contentScale = ContentScale.Fit,
      modifier = modifier,
    )
  }
}
