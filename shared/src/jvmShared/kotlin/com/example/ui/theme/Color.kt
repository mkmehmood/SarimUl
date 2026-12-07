package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min

// Brand & Semantic Palette (from Sarim App UI Spec Section 3.1)
val DarkBackground = Color(0xFF0E0E10)
val DarkSurface = Color(0xFF18181B)
val DarkSurfaceElevated = Color(0xFF222226)
val DarkTextPrimary = Color(0xFFF2F2F4)
val DarkTextMuted = Color(0xFFB4B4BD)
val DarkBorder = Color(0xFF34343A) // subtle outline variant
val DarkGreen = Color(0xFF4ADE80)
val DarkEmerald = Color(0xFF34D399)
val DarkAmber = Color(0xFFFBBF24)
val DarkRed = Color(0xFFF87171)
val DarkPurple = Color(0xFFC084FC)
val DarkCyan = Color(0xFF67E8F9)

val LightBackground = Color(0xFFEFEFF1)
val LightSurface = Color(0xFFF7F7F8)
val LightSurfaceElevated = Color(0xFFFFFFFF)
val LightTextPrimary = Color(0xFF0B0B0D)
val LightTextMuted = Color(0xFF5E5E68)
val LightBorder = Color(0xFFE2E2E6)
val LightGreen = Color(0xFF046D4F)
val LightEmerald = Color(0xFF065F46)
val LightAmber = Color(0xFF92400E)
val LightRed = Color(0xFFB91C1C)
val LightPurple = Color(0xFF6D28D9)
val LightCyan = Color(0xFF0D6882)

// Brand accent (soft-UI orange) and "ink" (the high-contrast pill / FAB colour).
// accent = fills; accentText = orange that is AA-readable as text/icons on the surfaces.
val DarkAccent = Color(0xFFF5973F)
val DarkAccentText = Color(0xFFFFA24D)
val DarkOnAccent = Color(0xFF241100)
val DarkInk = Color(0xFFF2F2F4)
val DarkOnInk = Color(0xFF0E0E10)
val LightAccent = Color(0xFFF28A2E)
val LightAccentText = Color(0xFF9A4A08)
val LightOnAccent = Color(0xFF1B0D00)
val LightInk = Color(0xFF0B0B0D)
val LightOnInk = Color(0xFFFFFFFF)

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
  val accent: Color,
  val accentText: Color,
  val onAccent: Color,
  val ink: Color,
  val onInk: Color,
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
  gradientStart = Color(0xFFFFB066),
  gradientEnd = Color(0xFFF5973F),
  cardGlow = Color(0x14F5973F),
  accent = DarkAccent,
  accentText = DarkAccentText,
  onAccent = DarkOnAccent,
  ink = DarkInk,
  onInk = DarkOnInk,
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
  gradientStart = Color(0xFFF59E3C),
  gradientEnd = Color(0xFFE8731A),
  cardGlow = Color(0x14F28A2E),
  accent = LightAccent,
  accentText = LightAccentText,
  onAccent = LightOnAccent,
  ink = LightInk,
  onInk = LightOnInk,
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
    Color(0xFF10B981),
    Color(0xFF06B6D4),
    Color(0xFF8B5CF6),
    Color(0xFFF59E0B),
    Color(0xFFEC4899),
    Color(0xFF3B82F6),
    Color(0xFF14B8A6),
    Color(0xFFEF4444),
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
