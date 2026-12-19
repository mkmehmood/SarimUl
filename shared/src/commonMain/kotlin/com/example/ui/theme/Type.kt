package com.example.ui.theme

import kotlin.concurrent.Volatile

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Font families are supplied by the platform. Android installs the bundled TTFs from `res/font`
 * at startup ([SarimFonts.install]); desktop (and anything before install) falls back to system
 * fonts, so the shared UI never references Android `R` resources.
 */
object SarimFonts {
  @Volatile var playfairDisplay: FontFamily = FontFamily.Serif
  @Volatile var cinzel: FontFamily = FontFamily.Serif
  @Volatile var plusJakarta: FontFamily = FontFamily.SansSerif
  @Volatile var manrope: FontFamily = FontFamily.SansSerif
  @Volatile var jetBrainsMono: FontFamily = FontFamily.Monospace
  @Volatile var notoNastaliqUrdu: FontFamily = FontFamily.Default
  @Volatile var fraunces: FontFamily = FontFamily.Serif
  @Volatile var ibmPlexMono: FontFamily = FontFamily.Monospace

  fun install(
    playfairDisplay: FontFamily,
    cinzel: FontFamily,
    plusJakarta: FontFamily,
    manrope: FontFamily,
    jetBrainsMono: FontFamily,
    notoNastaliqUrdu: FontFamily,
    fraunces: FontFamily = this.fraunces,
    ibmPlexMono: FontFamily = this.ibmPlexMono,
  ) {
    this.playfairDisplay = playfairDisplay
    this.cinzel = cinzel
    this.plusJakarta = plusJakarta
    this.manrope = manrope
    this.jetBrainsMono = jetBrainsMono
    this.notoNastaliqUrdu = notoNastaliqUrdu
    this.fraunces = fraunces
    this.ibmPlexMono = ibmPlexMono
  }
}

val PlayfairDisplayFontFamily: FontFamily get() = SarimFonts.playfairDisplay
val CinzelFontFamily: FontFamily get() = SarimFonts.cinzel
val PlusJakartaFontFamily: FontFamily get() = SarimFonts.plusJakarta
val ManropeFontFamily: FontFamily get() = SarimFonts.manrope
val JetBrainsMonoFontFamily: FontFamily get() = SarimFonts.jetBrainsMono
val NotoNastaliqUrduFontFamily: FontFamily get() = SarimFonts.notoNastaliqUrdu
val FrauncesFontFamily: FontFamily get() = SarimFonts.fraunces
val IbmPlexMonoFontFamily: FontFamily get() = SarimFonts.ibmPlexMono

val TabularNumberStyle: TextStyle get() = TextStyle(
  fontFamily = ManropeFontFamily,
  fontFeatureSettings = "tnum",
)

val SarimTypography: Typography get() = Typography(
  displayLarge = TextStyle(
    fontFamily = PlayfairDisplayFontFamily,
    fontWeight = FontWeight.Bold,
    fontSize = 34.sp,
    lineHeight = 40.sp,
  ),
  displayMedium = TextStyle(
    fontFamily = PlayfairDisplayFontFamily,
    fontWeight = FontWeight.Bold,
    fontSize = 26.sp,
    lineHeight = 32.sp,
  ),
  displaySmall = TextStyle(
    fontFamily = PlayfairDisplayFontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = 22.sp,
    lineHeight = 28.sp,
  ),
  headlineLarge = TextStyle(
    fontFamily = PlusJakartaFontFamily,
    fontWeight = FontWeight.Bold,
    fontSize = 24.sp,
    lineHeight = 30.sp,
  ),
  headlineMedium = TextStyle(
    fontFamily = CinzelFontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = 20.sp,
    lineHeight = 26.sp,
    letterSpacing = 1.2.sp,
  ),
  headlineSmall = TextStyle(
    fontFamily = PlusJakartaFontFamily,
    fontWeight = FontWeight.Bold,
    fontSize = 19.sp,
    lineHeight = 24.sp,
  ),
  titleLarge = TextStyle(
    fontFamily = PlusJakartaFontFamily,
    fontWeight = FontWeight.Bold,
    fontSize = 18.sp,
    lineHeight = 24.sp,
  ),
  titleMedium = TextStyle(
    fontFamily = PlusJakartaFontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = 15.sp,
    lineHeight = 20.sp,
  ),
  titleSmall = TextStyle(
    fontFamily = PlusJakartaFontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = 13.5.sp,
    lineHeight = 18.sp,
  ),
  bodyLarge = TextStyle(
    fontFamily = PlusJakartaFontFamily,
    fontWeight = FontWeight.Normal,
    fontSize = 15.sp,
    lineHeight = 22.sp,
  ),
  bodyMedium = TextStyle(
    fontFamily = PlusJakartaFontFamily,
    fontWeight = FontWeight.Normal,
    fontSize = 13.sp,
    lineHeight = 18.sp,
  ),
  bodySmall = TextStyle(
    fontFamily = PlusJakartaFontFamily,
    fontWeight = FontWeight.Normal,
    fontSize = 11.5.sp,
    lineHeight = 16.sp,
  ),
  labelLarge = TextStyle(
    fontFamily = PlusJakartaFontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = 13.sp,
    lineHeight = 18.sp,
  ),
  labelMedium = TextStyle(
    fontFamily = PlusJakartaFontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = 11.5.sp,
    lineHeight = 16.sp,
    letterSpacing = 0.4.sp,
  ),
  labelSmall = TextStyle(
    fontFamily = PlusJakartaFontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = 10.5.sp,
    lineHeight = 14.sp,
    letterSpacing = 0.8.sp,
  ),
)
