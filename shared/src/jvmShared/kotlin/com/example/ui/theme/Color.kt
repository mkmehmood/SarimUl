package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min

// Crisp Compose Material 3 Botanical Palette (Daylight-first lightness & obsidian slate dark mode)
val DarkBackground = Color(0xFF0D1210) // Deep obsidian botanical canvas
val DarkSurface = Color(0xFF151C18) // Clean charcoal card surface
val DarkSurfaceElevated = Color(0xFF1E2722) // Tonal slate elevated surface
val DarkTextPrimary = Color(0xFFF5F8F6) // Crisp daylight white ink
val DarkTextMuted = Color(0xFFB7C4BC) // Cool mist muted text
val DarkBorder = Color(0xFF2E3B33) // Subtle slate hairline
val DarkGreen = Color(0xFF4ADE80) // Fresh meadow emerald
val DarkEmerald = Color(0xFF34D399) // Jade mint
val DarkAmber = Color(0xFFFBBF24) // Warm honey amber
val DarkRed = Color(0xFFFF8A7A) // Coral terracotta
val DarkPurple = Color(0xFFD0A8FF) // Soft iris violet
val DarkCyan = Color(0xFF5CE1E6) // Lagoon teal

val LightBackground = Color(0xFFF6F9F7) // Airy daylight mist canvas
val LightSurface = Color(0xFFFFFFFF) // Pure crisp white card surface
val LightSurfaceElevated = Color(0xFFEFF4F1) // Fresh mint-tinted elevated container
val LightTextPrimary = Color(0xFF0F1714) // Crisp slate obsidian ink
val LightTextMuted = Color(0xFF47574E) // Cool botanical slate muted text
val LightBorder = Color(0xFFD5E1DA) // Soft sage hairline
val LightGreen = Color(0xFF006B2E) // Fresh forest emerald
val LightEmerald = Color(0xFF00684D) // Deep jade
val LightAmber = Color(0xFF8C4C00) // Warm roasted amber
val LightRed = Color(0xFFB31919) // Crisp coral crimson
val LightPurple = Color(0xFF6B21A8) // Vibrant iris plum
val LightCyan = Color(0xFF00627A) // Fresh lagoon teal

// Store fixed colours
val StoreZubairDark = DarkGreen
val StoreMahmoodDark = DarkPurple
val StoreAsaanDark = DarkCyan
val StoreZubairLight = LightGreen
val StoreMahmoodLight = LightPurple
val StoreAsaanLight = LightCyan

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
  gradientStart = Color(0xFF3FE0D0),
  gradientEnd = Color(0xFF4ADE80),
  cardGlow = Color(0x214ADE80),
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
  gradientStart = Color(0xFF00627A),
  gradientEnd = Color(0xFF006B2E),
  cardGlow = Color(0x14006B2E),
)

val LocalSarimPalette = staticCompositionLocalOf { LightSarimPalette }

fun storeColorForKey(storeKey: String, isDark: Boolean): Color {
  return when (storeKey.lowercase()) {
    "zubair" -> if (isDark) StoreZubairDark else StoreZubairLight
    "mahmood" -> if (isDark) StoreMahmoodDark else StoreMahmoodLight
    "asaan" -> if (isDark) StoreAsaanDark else StoreAsaanLight
    else -> {
      val palette = if (isDark) listOf(DarkCyan, DarkPurple, DarkAmber, DarkGreen) else listOf(LightCyan, LightPurple, LightAmber, LightGreen)
      palette[(storeKey.hashCode() and 0x7fffffff) % palette.size]
    }
  }
}

fun avatarColorForName(name: String): Color {
  val colors = listOf(
    Color(0xFF3B8C66), // forest moss
    Color(0xFF2D868E), // mineral teal
    Color(0xFF7E5EA8), // wild plum
    Color(0xFFC7862D), // harvest honey
    Color(0xFFB55B67), // rosewood clay
    Color(0xFF4E7B9E), // slate river
    Color(0xFF4D8E78), // eucalyptus sage
    Color(0xFFC45B4D), // terracotta
  )
  val hash = name.trim().lowercase().hashCode()
  return colors[(hash and 0x7fffffff) % colors.size]
}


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
  if (background.luminance() > 0.30f) Color(0xFF081C10) else Color(0xFFFAF7F2)

/**
 * Returns this colour nudged toward black (on light backgrounds) or white (on dark backgrounds) just far
 * enough to reach [minRatio] contrast against [background]. Keeps the hue so accents stay recognisable,
 * and guarantees readable text for any accent (store colours, avatar colours, tone colours).
 */
fun Color.readableOn(background: Color, minRatio: Float = 4.5f): Color {
  val bg = if (background.alpha < 1f) background.compositeOver(Color.White) else background
  if (contrastRatio(this, bg) >= minRatio) return this
  val target = if (bg.luminance() > 0.4f) Color.Black else Color.White
  var step = 1
  while (step <= 20) {
    val candidate = lerp(this, target, step / 20f)
    if (contrastRatio(candidate, bg) >= minRatio) return candidate
    step++
  }
  return target
}
