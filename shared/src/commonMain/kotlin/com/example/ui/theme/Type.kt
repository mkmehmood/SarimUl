package com.example.ui.theme

import kotlin.concurrent.Volatile

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.shared.resources.Res
import com.example.shared.resources.cinzel
import com.example.shared.resources.fraunces_semibold
import com.example.shared.resources.ibm_plex_mono_medium
import com.example.shared.resources.ibm_plex_mono_semibold
import com.example.shared.resources.jetbrains_mono
import com.example.shared.resources.manrope
import com.example.shared.resources.noto_nastaliq_urdu
import com.example.shared.resources.playfair_display
import com.example.shared.resources.plus_jakarta_sans
import org.jetbrains.compose.resources.Font as ResFont

/**
 * Font families loaded directly from Compose Multiplatform resources (`composeResources/font`)
 * so Android, Desktop, and iOS share identical bundled typography with zero platform font setup.
 * Platforms may still call [SarimFonts.install] in non-Compose tests or before composition starts.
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

/** Loads the 9 bundled TTFs from Compose Multiplatform resources into [SarimFonts]. */
@Composable
fun InstallSharedSarimFonts() {
  val playfair = FontFamily(
    ResFont(Res.font.playfair_display, FontWeight.Normal),
    ResFont(Res.font.playfair_display, FontWeight.SemiBold),
    ResFont(Res.font.playfair_display, FontWeight.Bold),
  )
  val cinzel = FontFamily(
    ResFont(Res.font.cinzel, FontWeight.Normal),
    ResFont(Res.font.cinzel, FontWeight.SemiBold),
    ResFont(Res.font.cinzel, FontWeight.Bold),
  )
  val plusJakarta = FontFamily(
    ResFont(Res.font.plus_jakarta_sans, FontWeight.Normal),
    ResFont(Res.font.plus_jakarta_sans, FontWeight.Medium),
    ResFont(Res.font.plus_jakarta_sans, FontWeight.SemiBold),
    ResFont(Res.font.plus_jakarta_sans, FontWeight.Bold),
  )
  val manrope = FontFamily(
    ResFont(Res.font.manrope, FontWeight.Normal),
    ResFont(Res.font.manrope, FontWeight.Medium),
    ResFont(Res.font.manrope, FontWeight.SemiBold),
    ResFont(Res.font.manrope, FontWeight.Bold),
  )
  val jetBrains = FontFamily(
    ResFont(Res.font.jetbrains_mono, FontWeight.Normal),
    ResFont(Res.font.jetbrains_mono, FontWeight.Medium),
  )
  val urdu = FontFamily(ResFont(Res.font.noto_nastaliq_urdu, FontWeight.Normal))
  val fraunces = FontFamily(
    ResFont(Res.font.fraunces_semibold, FontWeight.Normal),
    ResFont(Res.font.fraunces_semibold, FontWeight.SemiBold),
  )
  val ibmPlex = FontFamily(
    ResFont(Res.font.ibm_plex_mono_medium, FontWeight.Normal),
    ResFont(Res.font.ibm_plex_mono_medium, FontWeight.Medium),
    ResFont(Res.font.ibm_plex_mono_semibold, FontWeight.SemiBold),
  )
  SarimFonts.install(
    playfairDisplay = playfair,
    cinzel = cinzel,
    plusJakarta = plusJakarta,
    manrope = manrope,
    jetBrainsMono = jetBrains,
    notoNastaliqUrdu = urdu,
    fraunces = fraunces,
    ibmPlexMono = ibmPlex,
  )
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
