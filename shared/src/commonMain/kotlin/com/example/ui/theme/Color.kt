package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min

// Brand & Semantic Natural Botanical / Earth Palette
val DarkBackground = Color(0xFF0C1511) // Deep emerald-black
val DarkSurface = Color(0xFF141F19) // Forest tile surface
val DarkSurfaceElevated = Color(0xFF1B2A22) // Raised tile
val DarkTextPrimary = Color(0xFFF2F1EA) // Warm ivory
val DarkTextMuted = Color(0xFFAEBBB3) // Sage mist
val DarkBorder = Color(0xFF2B3A31) // Moss hairline
val DarkGreen = Color(0xFF6EE08A) // Fresh leaf
val DarkEmerald = Color(0xFF5DD6A8) // Mint emerald
val DarkAmber = Color(0xFFF5B83D) // Warm amber
val DarkRed = Color(0xFFFF8A7A) // Warm terracotta clay
val DarkPurple = Color(0xFFC7A8FF) // Soft plum
val DarkCyan = Color(0xFF5CD3E0) // River teal

val LightBackground = Color(0xFFECE9E1) // Soft stone
val LightSurface = Color(0xFFFFFFFF) // White tile
val LightSurfaceElevated = Color(0xFFF3F0E8) // Warm well
val LightTextPrimary = Color(0xFF12201A) // Deep emerald ink
val LightTextMuted = Color(0xFF56635C) // Sage grey
val LightBorder = Color(0xFFDDD9CE) // Stone hairline
val LightGreen = Color(0xFF1B6B3A) // Leaf green
val LightEmerald = Color(0xFF0F3D2E) // Brand emerald
val LightAmber = Color(0xFF8A4408) // Burnt amber
val LightRed = Color(0xFFB3261E) // Brick red
val LightPurple = Color(0xFF6B3FC4) // Plum
val LightCyan = Color(0xFF00596B) // Deep teal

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
  /** Brand lime: highlight tiles, primary buttons on emerald, active-nav pill. */
  val accent: Color = Color(0xFFC8F169),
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
  gradientStart = Color(0xFF5DD6A8),
  gradientEnd = Color(0xFFC8F169),
  cardGlow = Color(0x216EE08A),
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
  gradientStart = Color(0xFF0F3D2E),
  gradientEnd = Color(0xFF1B6B3A),
  cardGlow = Color(0x1A0F3D2E),
)

val LocalSarimPalette = staticCompositionLocalOf { DarkSarimPalette }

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
