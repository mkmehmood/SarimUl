package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.AppThemeMode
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
import com.example.ui.components.LocalSarimPhotoRenderer
import com.example.ui.components.SarimPhotoRenderer
import kotlin.concurrent.Volatile
import kotlin.math.max
import kotlin.math.min
import org.jetbrains.compose.resources.Font as ResFont

/**
 * Single source of truth for Sarim theme, dynamic color palettes, Material 3 color schemes,
 * typography, bundled fonts, corner shapes, layout spacing, hairlines, and overlay tokens.
 *
 * Edit seed colours, radii, spacing, or typography here to restyle Android, Desktop, and iOS.
 */

// ---------------------------------------------------------------------------
// 1. Seed & Brand Botanical / Earth Palette
// ---------------------------------------------------------------------------

val DarkBackground = Color(0xFF0F1411) // Deep forest basalt
val DarkSurface = Color(0xFF18201A) // Moss bark surface
val DarkSurfaceElevated = Color(0xFF232D25) // Sage slate elevated surface
val DarkTextPrimary = Color(0xFFFAF8F3) // Warm unbleached linen
val DarkTextMuted = Color(0xFFC4CDC0) // Sage mist muted text
val DarkBorder = Color(0xFF3D4A40) // Muted olive bark border
val DarkGreen = Color(0xFF4ADE80) // Sunlit meadow leaf
val DarkEmerald = Color(0xFF34D399) // Eucalyptus sage
val DarkAmber = Color(0xFFFBBF24) // Harvest honey wheat
val DarkRed = Color(0xFFFF8A7A) // Warm terracotta clay
val DarkPurple = Color(0xFFD0A8FF) // Soft wild mulberry
val DarkCyan = Color(0xFF5CE1E6) // Mineral river teal

val LightBackground = Color(0xFFFFFDF9) // Warm natural linen
val LightSurface = Color(0xFFF6F2EA) // Warm sandstone surface
val LightSurfaceElevated = Color(0xFFECE6DA) // Travertine clay elevated
val LightTextPrimary = Color(0xFF1B1F1A) // Deep loam ink
val LightTextMuted = Color(0xFF4B5146) // Olive stone muted text
val LightBorder = Color(0xFFD6CEBF) // Limestone hairline
val LightGreen = Color(0xFF006A23) // Deep forest leaf
val LightEmerald = Color(0xFF006748) // Pine moss
val LightAmber = Color(0xFF884D00) // Roasted ochre sienna
val LightRed = Color(0xFFB50C00) // Terracotta iron oxide
val LightPurple = Color(0xFF7100F2) // Wild mulberry plum
val LightCyan = Color(0xFF006478) // Deep river slate-teal

// Ink & contrast anchors
private val PureLight = Color(0xFFFFFFFF)
private val PureDark = Color(0xFF000000)
private val InkOnLightFill = Color(0xFF081C10)
private val InkOnDarkFill = Color(0xFFFAF7F2)

// Store fixed accents
val StoreZubairDark = DarkGreen
val StoreMahmoodDark = DarkPurple
val StoreAsaanDark = DarkCyan
val StoreZubairLight = LightGreen
val StoreMahmoodLight = LightPurple
val StoreAsaanLight = LightCyan

// Non-Compose Android notification accent ARGBs derived from the same seed palette.
object SarimNotificationColors {
  val CALL_ACCENT_ARGB: Int = lerp(LightEmerald, DarkEmerald, 0.20f).toArgb()
  val APPROVAL_ACCENT_ARGB: Int = lerp(LightAmber, DarkAmber, 0.50f).toArgb()
}

// Shared categorical palettes (charts & avatars)
private val DefaultChartAccents = listOf(
  Color(0xFF4CC38A), // emerald green
  Color(0xFF4DB6E8), // cyan sky
  Color(0xFFB583F0), // violet
  Color(0xFFF2B33D), // amber gold
  Color(0xFF2EC4B6), // teal
  Color(0xFFF08A4B), // warm coral
  Color(0xFF8DA2FB), // periwinkle
  Color(0xFFF0709C), // rose
)

private val DefaultAvatarAccents = listOf(
  Color(0xFF3B8C66), // forest moss
  Color(0xFF2D868E), // mineral teal
  Color(0xFF7E5EA8), // wild plum
  Color(0xFFC7862D), // harvest honey
  Color(0xFFB55B67), // rosewood clay
  Color(0xFF4E7B9E), // slate river
  Color(0xFF4D8E78), // eucalyptus sage
  Color(0xFFC45B4D), // terracotta
)

// Gradient, overlay, map, and splash seed accents (keeps Section 2 purely semantic)
private val DarkGradientStart = Color(0xFF3FE0D0)
private val ToastUndoSeed = Color(0xFF0A84FF)
private val MapRouteSeed = Color(0xFF0284C7)
private val SplashNightGlowSeed = Color(0x4D6366F1)
private val SplashDawnGlowSeed = Color(0x57FBBF24)
private val SplashDayGlowSeed = Color(0x4210B981)
private val SplashDuskGlowSeed = Color(0x52FB923C)
private val SplashSecondaryEmeraldSeed = Color(0x1F10B981)
private val SplashSecondaryEmeraldStrongSeed = Color(0x2910B981)
private val SplashSecondaryTealSeed = Color(0x240891B2)
private val SplashSecondaryTealStrongSeed = Color(0x290891B2)
private val SplashMoonSeed = Color(0xFFE2E8F0)
private val SplashSunSeed = Color(0xFFF59E0B)
private val SplashDuskDotSeed = Color(0xFFF97316)

// Neutral mask colour for ImageVector path definitions (overridden at draw time by Icon tint).
val VectorMaskColor: Color = PureDark

// ---------------------------------------------------------------------------
// 2. Dynamic Semantic Palette & Material 3 Color Scheme Derivation
// ---------------------------------------------------------------------------

@Immutable
data class SarimPalette(
  val isDark: Boolean,
  val background: Color,
  val surface: Color,
  val surfaceElevated: Color,
  val textPrimary: Color,
  val textMuted: Color,
  val border: Color,
  val green: Color,
  val emerald: Color,
  val amber: Color,
  val red: Color,
  val purple: Color,
  val cyan: Color,
  val gradientStart: Color,
  val gradientEnd: Color,
  val cardGlow: Color,
  // Derived & semantic surface/overlay tokens (managed centrally; overridable per palette)
  val highlight: Color = PureLight,
  val shadow: Color = PureDark,
  val scrim: Color = lerp(background, PureDark, if (isDark) 0.55f else 0.15f),
  val dialogGradientTop: Color = if (isDark) lerp(surface, highlight, 0.06f) else surfaceElevated,
  val dialogGradientBottom: Color = if (isDark) lerp(background, PureDark, 0.28f) else surface,
  val dialogChipBackground: Color = if (isDark) lerp(surface, highlight, 0.10f) else lerp(background, textPrimary, 0.14f),
  val dialogGhostButtonBg: Color = if (isDark) lerp(surface, highlight, 0.16f) else textPrimary.copy(alpha = 0.09f),
  val dialogGhostButtonFg: Color = if (isDark) lerp(textPrimary, highlight, 0.10f) else textPrimary,
  val toastSurface: Color = if (isDark) lerp(background, PureDark, 0.92f) else surface,
  val toastContent: Color = if (isDark) PureLight else textPrimary,
  val toastBorder: Color = (if (isDark) PureLight else textPrimary).copy(alpha = 0.10f),
  val toastUndoAccent: Color = ToastUndoSeed,
  val mediaBackdrop: Color = PureDark,
  val mediaOverlayBg: Color = PureDark.copy(alpha = 0.58f),
  val mediaOverlayBgStrong: Color = PureDark.copy(alpha = 0.68f),
  val mediaOverlayFg: Color = PureLight,
  val mediaOverlayFgMuted: Color = PureLight.copy(alpha = 0.65f),
  val mediaGridLine: Color = PureLight.copy(alpha = 0.28f),
  val mediaShutterFlash: Color = PureLight.copy(alpha = 0.65f),
  val mediaShutterRing: Color = PureLight,
  val mapBackdrop: Color = lerp(background, lerp(background, green, 0.10f), 0.90f),
  val mapRouteLine: Color = MapRouteSeed,
  val mapPinHalo: Color = lerp(background, cyan, 0.08f),
  val mapPinRing: Color = PureLight,
  val mapControlBg: Color = lerp(background, surface, 0.45f),
  val mapControlFg: Color = textPrimary,
  val mapSubtleFg: Color = textMuted,
  val mapAttributionFg: Color = lerp(textPrimary, textMuted, 0.25f),
  val brandLogoBacking: Color = PureLight,
  val chartAccents: List<Color> = DefaultChartAccents,
  val avatarAccents: List<Color> = DefaultAvatarAccents,
  val splashNightGlow: Color = SplashNightGlowSeed,
  val splashDawnGlow: Color = SplashDawnGlowSeed,
  val splashDayGlow: Color = SplashDayGlowSeed,
  val splashDuskGlow: Color = SplashDuskGlowSeed,
  val splashSecondaryEmerald: Color = SplashSecondaryEmeraldSeed,
  val splashSecondaryEmeraldStrong: Color = SplashSecondaryEmeraldStrongSeed,
  val splashSecondaryTeal: Color = SplashSecondaryTealSeed,
  val splashSecondaryTealStrong: Color = SplashSecondaryTealStrongSeed,
  val splashMoon: Color = SplashMoonSeed,
  val splashSun: Color = SplashSunSeed,
  val splashDuskDot: Color = SplashDuskDotSeed,
  // Effect strengths that differ per theme. Screens read these instead of branching on isDark, so a theme switch
  // updates every glow, scrim and card gradient from this one place. Defaults are the dark theme; light overrides below.
  val cardGlowAlpha: Float = 0.20f,
  val screenGlowAlpha: Float = 0.16f,
  val dialogGlowAlpha: Float = 0.30f,
  val scrimAlpha: Float = 0.66f,
  val trackAlpha: Float = 0.28f,
  val softFillAlpha: Float = 0.16f,
  /** Share of the highlight colour mixed into the top of a card gradient. */
  val cardTopLift: Float = 0.045f,
  /** Share of the shadow colour mixed into the bottom of a card gradient (0 = flat bottom). */
  val cardBottomDeepen: Float = 0.25f,
  // Per-store accents, so store colours follow the active theme like every other colour.
  val storeZubair: Color = StoreZubairDark,
  val storeMahmood: Color = StoreMahmoodDark,
  val storeAsaan: Color = StoreAsaanDark,
)

val DarkSarimPalette = SarimPalette(
  isDark = true,
  background = DarkBackground,
  surface = DarkSurface,
  surfaceElevated = DarkSurfaceElevated,
  textPrimary = DarkTextPrimary,
  textMuted = DarkTextMuted,
  border = DarkBorder,
  green = DarkGreen,
  emerald = DarkEmerald,
  amber = DarkAmber,
  red = DarkRed,
  purple = DarkPurple,
  cyan = DarkCyan,
  gradientStart = DarkGradientStart,
  gradientEnd = DarkGreen,
  cardGlow = DarkGreen.copy(alpha = 0.13f),
)

val LightSarimPalette = SarimPalette(
  isDark = false,
  background = LightBackground,
  surface = LightSurface,
  surfaceElevated = LightSurfaceElevated,
  textPrimary = LightTextPrimary,
  textMuted = LightTextMuted,
  border = LightBorder,
  green = LightGreen,
  emerald = LightEmerald,
  amber = LightAmber,
  red = LightRed,
  purple = LightPurple,
  cyan = LightCyan,
  gradientStart = LightCyan,
  gradientEnd = LightGreen,
  cardGlow = LightGreen.copy(alpha = 0.10f),
  cardGlowAlpha = 0.10f,
  screenGlowAlpha = 0.08f,
  dialogGlowAlpha = 0.14f,
  scrimAlpha = 0.42f,
  trackAlpha = 0.24f,
  softFillAlpha = 0.14f,
  cardTopLift = 0.35f,
  cardBottomDeepen = 0f,
  storeZubair = StoreZubairLight,
  storeMahmood = StoreMahmoodLight,
  storeAsaan = StoreAsaanLight,
)

val LocalSarimPalette = staticCompositionLocalOf { DarkSarimPalette }

/**
 * Derives every Material 3 tonal colour role dynamically from [palette] so stock M3 components
 * (navigation bar, dialogs, menus, pickers, switches, text fields) stay in sync with one seed.
 */
fun buildSarimColorScheme(palette: SarimPalette): ColorScheme {
  val isDark = palette.isDark
  val primaryContainer = lerp(palette.background, palette.green, if (isDark) 0.24f else 0.22f)
  val onPrimaryContainer = if (isDark) lerp(palette.green, palette.textPrimary, 0.62f) else lerp(palette.green, palette.textPrimary, 0.68f)
  val secondary = if (isDark) lerp(palette.textMuted, palette.green, 0.20f) else lerp(palette.textMuted, palette.green, 0.24f)
  val secondaryContainer = lerp(palette.surface, secondary, if (isDark) 0.16f else 0.18f)
  val onSecondaryContainer = lerp(palette.textPrimary, secondary, 0.20f)
  val tertiaryContainer = lerp(palette.background, palette.cyan, 0.22f)
  val onTertiaryContainer = if (isDark) lerp(palette.cyan, palette.textPrimary, 0.60f) else lerp(palette.cyan, palette.textPrimary, 0.65f)
  val errorContainer = lerp(palette.background, palette.red, if (isDark) 0.34f else 0.18f)
  val onErrorContainer = if (isDark) lerp(palette.red, palette.textPrimary, 0.68f) else lerp(palette.red, palette.textPrimary, 0.64f)
  val surfaceVariant = lerp(palette.surface, palette.border, if (isDark) 0.34f else 0.36f)
  val surfaceLowest = if (isDark) lerp(palette.background, palette.shadow, 0.40f) else lerp(palette.background, palette.highlight, 0.50f)
  val surfaceLow = if (isDark) lerp(palette.background, palette.surface, 0.35f) else palette.surface
  val surfaceHighest = lerp(palette.surfaceElevated, palette.border, if (isDark) 0.28f else 0.30f)
  val surfaceBright = if (isDark) lerp(palette.surfaceElevated, palette.highlight, 0.08f) else palette.background
  val surfaceDim = if (isDark) palette.background else lerp(palette.surfaceElevated, palette.border, 0.48f)
  val outline = lerp(palette.border, palette.textMuted, if (isDark) 0.46f else 0.38f)
  val inverseSurface = if (isDark) palette.textPrimary else lerp(palette.textPrimary, palette.surface, 0.08f)
  val inverseOnSurface = palette.surface

  return if (isDark) {
    darkColorScheme(
      primary = palette.green,
      onPrimary = contrastInkOn(palette.green),
      primaryContainer = primaryContainer,
      onPrimaryContainer = onPrimaryContainer,
      inversePrimary = LightGreen,
      secondary = secondary,
      onSecondary = contrastInkOn(secondary),
      secondaryContainer = secondaryContainer,
      onSecondaryContainer = onSecondaryContainer,
      tertiary = palette.cyan,
      onTertiary = contrastInkOn(palette.cyan),
      tertiaryContainer = tertiaryContainer,
      onTertiaryContainer = onTertiaryContainer,
      error = palette.red,
      onError = contrastInkOn(palette.red),
      errorContainer = errorContainer,
      onErrorContainer = onErrorContainer,
      background = palette.background,
      onBackground = palette.textPrimary,
      surface = palette.background,
      onSurface = palette.textPrimary,
      surfaceVariant = surfaceVariant,
      onSurfaceVariant = palette.textMuted,
      surfaceTint = palette.green,
      inverseSurface = inverseSurface,
      inverseOnSurface = inverseOnSurface,
      outline = outline,
      outlineVariant = palette.border,
      scrim = palette.scrim,
      surfaceBright = surfaceBright,
      surfaceDim = surfaceDim,
      surfaceContainerLowest = surfaceLowest,
      surfaceContainerLow = surfaceLow,
      surfaceContainer = palette.surface,
      surfaceContainerHigh = palette.surfaceElevated,
      surfaceContainerHighest = surfaceHighest,
    )
  } else {
    lightColorScheme(
      primary = palette.green,
      onPrimary = contrastInkOn(palette.green),
      primaryContainer = primaryContainer,
      onPrimaryContainer = onPrimaryContainer,
      inversePrimary = DarkGreen,
      secondary = secondary,
      onSecondary = contrastInkOn(secondary),
      secondaryContainer = secondaryContainer,
      onSecondaryContainer = onSecondaryContainer,
      tertiary = palette.cyan,
      onTertiary = contrastInkOn(palette.cyan),
      tertiaryContainer = tertiaryContainer,
      onTertiaryContainer = onTertiaryContainer,
      error = palette.red,
      onError = contrastInkOn(palette.red),
      errorContainer = errorContainer,
      onErrorContainer = onErrorContainer,
      background = palette.background,
      onBackground = palette.textPrimary,
      surface = palette.background,
      onSurface = palette.textPrimary,
      surfaceVariant = surfaceVariant,
      onSurfaceVariant = palette.textMuted,
      surfaceTint = palette.green,
      inverseSurface = inverseSurface,
      inverseOnSurface = inverseOnSurface,
      outline = outline,
      outlineVariant = palette.border,
      scrim = palette.scrim,
      surfaceBright = surfaceBright,
      surfaceDim = surfaceDim,
      surfaceContainerLowest = surfaceLowest,
      surfaceContainerLow = surfaceLow,
      surfaceContainer = palette.surface,
      surfaceContainerHigh = palette.surfaceElevated,
      surfaceContainerHighest = surfaceHighest,
    )
  }
}

fun storeColorForKey(storeKey: String, palette: SarimPalette): Color =
  when (storeKey.lowercase()) {
    "zubair" -> palette.storeZubair
    "mahmood" -> palette.storeMahmood
    "asaan" -> palette.storeAsaan
    else -> {
      val choices = listOf(palette.cyan, palette.purple, palette.amber, palette.green)
      choices[(storeKey.hashCode() and 0x7fffffff) % choices.size]
    }
  }

/** Same colours for a plain dark / light choice (used where only the mode is known). */
fun storeColorForKey(storeKey: String, isDark: Boolean): Color =
  storeColorForKey(storeKey, if (isDark) DarkSarimPalette else LightSarimPalette)

fun avatarColorForName(name: String, palette: SarimPalette = DarkSarimPalette): Color {
  val colors = palette.avatarAccents
  val hash = name.trim().lowercase().hashCode()
  return colors[(hash and 0x7fffffff) % colors.size]
}

fun sarimChartAccent(index: Int, palette: SarimPalette = DarkSarimPalette): Color {
  val accents = palette.chartAccents
  return accents[((index % accents.size) + accents.size) % accents.size]
}

/** Thin edge drawn around dialog-style surfaces, derived from the active palette. */
@Composable
fun sarimHairline(alpha: Float = 0.10f): Color {
  val palette = LocalSarimPalette.current
  return (if (palette.isDark) palette.highlight else palette.textPrimary).copy(alpha = alpha)
}

/** Soft tonal surface tint used across elevated panels and action buttons. */
@Composable
fun sarimTonalOverlay(darkAlpha: Float = 0.08f, lightAlpha: Float = 0.05f): Color {
  val palette = LocalSarimPalette.current
  return if (palette.isDark) palette.highlight.copy(alpha = darkAlpha) else palette.textPrimary.copy(alpha = lightAlpha)
}

/** Soft shadow colour derived from the active palette. */
@Composable
fun sarimShadowColor(alpha: Float = 0.50f): Color = LocalSarimPalette.current.shadow.copy(alpha = alpha)

/** WCAG 2.x contrast ratio between two opaque colours (1.0 = identical, 21.0 = black on white). */
fun contrastRatio(a: Color, b: Color): Float {
  val la = a.luminance()
  val lb = b.luminance()
  return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
}

/**
 * Returns deep forest ink on light fills and warm parchment on dark fills so text/icons on
 * gradient badges, pills, and solid accent buttons remain high-contrast in both light & dark modes.
 */
fun contrastInkOn(background: Color): Color =
  if (background.luminance() > 0.30f) InkOnLightFill else InkOnDarkFill

/**
 * Returns this colour nudged toward black (on light backgrounds) or white (on dark backgrounds) just far
 * enough to reach [minRatio] contrast against [background]. Keeps the hue so accents stay recognisable,
 * and guarantees readable text for any accent (store colours, avatar colours, tone colours).
 */
fun Color.readableOn(background: Color, minRatio: Float = 4.5f): Color {
  val bg = if (background.alpha < 1f) background.compositeOver(PureLight) else background
  if (contrastRatio(this, bg) >= minRatio) return this
  val target = if (bg.luminance() > 0.4f) PureDark else PureLight
  var step = 1
  while (step <= 20) {
    val candidate = lerp(this, target, step / 20f)
    if (contrastRatio(candidate, bg) >= minRatio) return candidate
    step++
  }
  return target
}

// ---------------------------------------------------------------------------
// 3. Fonts & Typography
// ---------------------------------------------------------------------------

/**
 * Font families loaded directly from Compose Multiplatform resources (`composeResources/font`)
 * so Android, Desktop, and iOS share identical bundled typography with zero platform font setup.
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

val TabularNumberStyle: TextStyle
  get() = TextStyle(
    fontFamily = ManropeFontFamily,
    fontFeatureSettings = "tnum",
  )

/** Shared display heading style backed by [PlayfairDisplayFontFamily]. */
fun sarimDisplayHeadingStyle(fontSizeSp: Int, color: Color): TextStyle = TextStyle(
  fontFamily = PlayfairDisplayFontFamily,
  fontWeight = FontWeight.Bold,
  fontSize = fontSizeSp.sp,
  color = color,
)

/** Shared text-field input style backed by the active palette and tabular numerals. */
fun sarimFieldTextStyle(
  isNumeric: Boolean,
  fontSize: TextUnit,
  color: Color,
): TextStyle = TextStyle(
  fontFamily = if (isNumeric) ManropeFontFamily else PlusJakartaFontFamily,
  fontFeatureSettings = "tnum",
  fontSize = fontSize,
  fontWeight = FontWeight.SemiBold,
  color = color,
)

/** Shared micro-label style (e.g., dial markers & captions). */
fun sarimScaledLabelStyle(
  fontSize: TextUnit,
  letterSpacing: TextUnit,
  fontWeight: FontWeight = FontWeight.Bold,
): TextStyle = TextStyle(
  fontFamily = PlusJakartaFontFamily,
  fontWeight = fontWeight,
  fontSize = fontSize,
  letterSpacing = letterSpacing,
)

val SarimTypography: Typography
  get() = Typography(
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

// ---------------------------------------------------------------------------
// 4. Layout Spacing, Corner Shapes & Material 3 Shape Scale
// ---------------------------------------------------------------------------

object SarimLayout {
  val ScreenHorizontal = 6.dp
  val ScreenVertical = 8.dp
  val ScreenPadding = PaddingValues(horizontal = ScreenHorizontal, vertical = ScreenVertical)
  /** The one gap between consecutive cards, sections and history groups, on every screen. */
  val CardGap = 10.dp
  val SectionGap = CardGap
  val CardCorner = 24.dp
  val CardHorizontalPadding = 12.dp
}

/** Shared corner shapes used across cards, panels, dialogs, sheets, menus, pills, and overlays. */
object SarimShapes {
  val Micro = RoundedCornerShape(2.dp)
  val XSmall = RoundedCornerShape(8.dp)
  val Compact = RoundedCornerShape(10.dp)
  val Small = RoundedCornerShape(12.dp)
  val Medium = RoundedCornerShape(14.dp)
  val IconTile = RoundedCornerShape(15.dp)
  val Tile = RoundedCornerShape(16.dp)
  val Panel = RoundedCornerShape(20.dp)
  val Card = RoundedCornerShape(SarimLayout.CardCorner)
  val Emphasis = RoundedCornerShape(26.dp)
  val Toast = RoundedCornerShape(28.dp)
  val Dialog = RoundedCornerShape(30.dp)
  val Track = RoundedCornerShape(30.dp)
  val Pill = RoundedCornerShape(50)
  val Sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
  val TopBar = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)
  val Drawer = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp)
  val LedgerCard = RoundedCornerShape(topStart = 10.dp, topEnd = 26.dp, bottomEnd = 26.dp, bottomStart = 10.dp)
  val MapAttribution = RoundedCornerShape(topStart = 10.dp)

  fun dynamic(corner: Dp): RoundedCornerShape = RoundedCornerShape(corner)
  fun vertical(top: Dp, bottom: Dp): RoundedCornerShape =
    RoundedCornerShape(topStart = top, topEnd = top, bottomEnd = bottom, bottomStart = bottom)
}

/** Expressive Material 3 shape scale supplied to [MaterialExpressiveTheme]. */
val SarimMaterialShapes = Shapes(
  extraSmall = SarimShapes.XSmall,
  small = SarimShapes.Small,
  medium = SarimShapes.Tile,
  large = SarimShapes.Card,
  largeIncreased = SarimShapes.Toast,
  extraLarge = RoundedCornerShape(32.dp),
  extraLargeIncreased = RoundedCornerShape(40.dp),
  extraExtraLarge = RoundedCornerShape(48.dp),
)

// ---------------------------------------------------------------------------
// 5. Theme Entry Point
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SarimTheme(
  themeMode: AppThemeMode = AppThemeMode.DARK,
  paletteOverride: SarimPalette? = null,
  photoRenderer: SarimPhotoRenderer? = null,
  content: @Composable () -> Unit,
) {
  InstallSharedSarimFonts()
  val useDark = when (themeMode) {
    AppThemeMode.DARK -> true
    AppThemeMode.LIGHT -> false
    AppThemeMode.AUTO -> isSystemInDarkTheme()
  }
  val palette = paletteOverride ?: if (useDark) DarkSarimPalette else LightSarimPalette
  val colorScheme = remember(palette) { buildSarimColorScheme(palette) }
  val typography = remember(SarimFonts.plusJakarta, SarimFonts.playfairDisplay, SarimFonts.cinzel) { SarimTypography }

  CompositionLocalProvider(
    LocalSarimPalette provides palette,
    LocalSarimPhotoRenderer provides photoRenderer,
  ) {
    MaterialExpressiveTheme(
      colorScheme = colorScheme,
      motionScheme = MotionScheme.expressive(),
      shapes = SarimMaterialShapes,
      typography = typography,
      content = content,
    )
  }
}
