package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.data.model.AppThemeMode
import com.example.ui.components.LocalSarimPhotoRenderer
import com.example.ui.components.SarimPhotoRenderer

/**
 * Material 3 Expressive color roles, seeded from the Sarim green. Every tonal role is defined so
 * stock M3 components (nav bar, dialogs, menus, pickers, switches) look correct without overrides.
 */
private val SarimDarkColorScheme = darkColorScheme(
  primary = DarkGreen,
  onPrimary = Color(0xFF052212),
  primaryContainer = Color(0xFF163D24),
  onPrimaryContainer = Color(0xFFC4F1CE),
  inversePrimary = LightGreen,
  secondary = Color(0xFFB3C7BA),
  onSecondary = Color(0xFF1B2B21),
  secondaryContainer = Color(0xFF1F2B24),
  onSecondaryContainer = Color(0xFFD7E8DD),
  tertiary = DarkCyan,
  onTertiary = Color(0xFF082A2E),
  tertiaryContainer = Color(0xFF153E44),
  onTertiaryContainer = Color(0xFFC4EFF4),
  error = DarkRed,
  onError = Color(0xFF3E120C),
  errorContainer = Color(0xFF66221B),
  onErrorContainer = Color(0xFFFFDAD4),
  background = DarkBackground,
  onBackground = DarkTextPrimary,
  surface = DarkSurface,
  onSurface = DarkTextPrimary,
  surfaceVariant = Color(0xFF232D27),
  onSurfaceVariant = DarkTextMuted,
  surfaceTint = DarkGreen,
  inverseSurface = DarkTextPrimary,
  inverseOnSurface = Color(0xFF141A17),
  outline = Color(0xFF6E7D74),
  outlineVariant = DarkBorder,
  scrim = Color(0xFF050806),
  surfaceBright = Color(0xFF29342D),
  surfaceDim = DarkBackground,
  surfaceContainerLowest = Color(0xFF090D0B),
  surfaceContainerLow = Color(0xFF121815),
  surfaceContainer = DarkSurface,
  surfaceContainerHigh = DarkSurfaceElevated,
  surfaceContainerHighest = Color(0xFF26312A),
)

private val SarimLightColorScheme = lightColorScheme(
  primary = LightGreen,
  onPrimary = Color.White,
  primaryContainer = Color(0xFFD3F2DE),
  onPrimaryContainer = Color(0xFF042B14),
  inversePrimary = DarkGreen,
  secondary = Color(0xFF475C4F),
  onSecondary = Color.White,
  secondaryContainer = Color(0xFFE4EFE8),
  onSecondaryContainer = Color(0xFF112319),
  tertiary = LightCyan,
  onTertiary = Color.White,
  tertiaryContainer = Color(0xFFD2EEF3),
  onTertiaryContainer = Color(0xFF042730),
  error = LightRed,
  onError = Color.White,
  errorContainer = Color(0xFFFADBD9),
  onErrorContainer = Color(0xFF440B0B),
  background = LightBackground,
  onBackground = LightTextPrimary,
  surface = LightSurface,
  onSurface = LightTextPrimary,
  surfaceVariant = Color(0xFFE5ECE7),
  onSurfaceVariant = LightTextMuted,
  surfaceTint = LightGreen,
  inverseSurface = Color(0xFF1F2722),
  inverseOnSurface = Color(0xFFF2F7F4),
  outline = Color(0xFF6E7E74),
  outlineVariant = LightBorder,
  scrim = Color(0xFF0E1410),
  surfaceBright = Color.White,
  surfaceDim = Color(0xFFE2EAE4),
  surfaceContainerLowest = Color.White,
  surfaceContainerLow = Color(0xFFFAFDFB),
  surfaceContainer = LightSurface,
  surfaceContainerHigh = LightSurfaceElevated,
  surfaceContainerHighest = Color(0xFFE4ECE7),
)

/** Expressive shape scale: rounder, fresher corners across every M3 component. */
val SarimShapes = Shapes(
  extraSmall = RoundedCornerShape(10.dp),
  small = RoundedCornerShape(14.dp),
  medium = RoundedCornerShape(20.dp),
  large = RoundedCornerShape(24.dp),
  largeIncreased = RoundedCornerShape(28.dp),
  extraLarge = RoundedCornerShape(32.dp),
  extraLargeIncreased = RoundedCornerShape(40.dp),
  extraExtraLarge = RoundedCornerShape(48.dp),
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SarimTheme(
  themeMode: AppThemeMode = AppThemeMode.LIGHT,
  photoRenderer: SarimPhotoRenderer? = null,
  content: @Composable () -> Unit,
) {
  val useDark = when (themeMode) {
    AppThemeMode.DARK -> true
    AppThemeMode.LIGHT -> false
    AppThemeMode.AUTO -> isSystemInDarkTheme()
  }
  val palette = if (useDark) DarkSarimPalette else LightSarimPalette
  val typography = remember { SarimTypography }
  val colorScheme = if (useDark) SarimDarkColorScheme else SarimLightColorScheme

  CompositionLocalProvider(
    LocalSarimPalette provides palette,
    LocalSarimPhotoRenderer provides photoRenderer,
  ) {
    MaterialExpressiveTheme(
      colorScheme = colorScheme,
      motionScheme = MotionScheme.expressive(),
      shapes = SarimShapes,
      typography = typography,
      content = content,
    )
  }
}
