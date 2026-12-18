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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.data.model.AppThemeMode
import com.example.ui.components.LocalSarimPhotoRenderer
import com.example.ui.components.SarimPhotoRenderer

/**
 * Material 3 Expressive color roles, seeded from the Sarim green. Every tonal role is defined so
 * stock M3 components (nav bar, dialogs, menus, pickers, switches) look correct without overrides.
 */
internal val SarimDarkColorScheme = darkColorScheme(
  primary = DarkGreen,
  onPrimary = Color(0xFF082212),
  primaryContainer = Color(0xFF194225),
  onPrimaryContainer = Color(0xFFBBEAC2),
  inversePrimary = LightGreen,
  secondary = Color(0xFFB3C7B3),
  onSecondary = Color(0xFF1D2E20),
  secondaryContainer = Color(0xFF213024),
  onSecondaryContainer = Color(0xFFD5E6D6),
  tertiary = DarkCyan,
  onTertiary = Color(0xFF0B2B28),
  tertiaryContainer = Color(0xFF194642),
  onTertiaryContainer = Color(0xFFBBEBE5),
  error = DarkRed,
  onError = Color(0xFF3E120C),
  errorContainer = Color(0xFF69241B),
  onErrorContainer = Color(0xFFFFDAD4),
  background = DarkBackground,
  onBackground = DarkTextPrimary,
  surface = DarkBackground,
  onSurface = DarkTextPrimary,
  surfaceVariant = Color(0xFF262D27),
  onSurfaceVariant = DarkTextMuted,
  surfaceTint = DarkGreen,
  inverseSurface = DarkTextPrimary,
  inverseOnSurface = Color(0xFF181D19),
  outline = Color(0xFF7B8477),
  outlineVariant = DarkBorder,
  scrim = Color(0xFF060806),
  surfaceBright = Color(0xFF2B332C),
  surfaceDim = DarkBackground,
  surfaceContainerLowest = Color(0xFF090C0A),
  surfaceContainerLow = Color(0xFF111612),
  surfaceContainer = DarkSurface,
  surfaceContainerHigh = DarkSurfaceElevated,
  surfaceContainerHighest = Color(0xFF273028),
)

internal val SarimLightColorScheme = lightColorScheme(
  primary = LightGreen,
  onPrimary = Color(0xFFFAF7F2),
  primaryContainer = Color(0xFFCDE8D1),
  onPrimaryContainer = Color(0xFF0C2A17),
  inversePrimary = DarkGreen,
  secondary = Color(0xFF4B5C4D),
  onSecondary = Color(0xFFFAF7F2),
  secondaryContainer = Color(0xFFDCE5D9),
  onSecondaryContainer = Color(0xFF142116),
  tertiary = LightCyan,
  onTertiary = Color(0xFFFAF7F2),
  tertiaryContainer = Color(0xFFC5E4E8),
  onTertiaryContainer = Color(0xFF08272D),
  error = LightRed,
  onError = Color(0xFFFAF7F2),
  errorContainer = Color(0xFFF6D9D5),
  onErrorContainer = Color(0xFF420E09),
  background = LightBackground,
  onBackground = LightTextPrimary,
  surface = LightBackground,
  onSurface = LightTextPrimary,
  surfaceVariant = Color(0xFFE0D9CC),
  onSurfaceVariant = LightTextMuted,
  surfaceTint = LightGreen,
  inverseSurface = Color(0xFF272B25),
  inverseOnSurface = Color(0xFFF3EFE7),
  outline = Color(0xFF757063),
  outlineVariant = LightBorder,
  scrim = Color(0xFF151814),
  surfaceBright = LightBackground,
  surfaceDim = Color(0xFFDCD4C6),
  surfaceContainerLowest = Color(0xFFFDFBF8),
  surfaceContainerLow = Color(0xFFF6F2EA),
  surfaceContainer = LightSurface,
  surfaceContainerHigh = LightSurfaceElevated,
  surfaceContainerHighest = Color(0xFFDDD5C7),
)

val DarkSarimPalette = SarimDarkColorScheme.toSarimPalette(true, DarkEmerald, DarkAmber, DarkPurple)
val LightSarimPalette = SarimLightColorScheme.toSarimPalette(false, LightEmerald, LightAmber, LightPurple)

val LocalSarimPalette = staticCompositionLocalOf { DarkSarimPalette }

/** Expressive shape scale: rounder, more playful corners across every component. */
val SarimShapes = Shapes(
  extraSmall = RoundedCornerShape(8.dp),
  small = RoundedCornerShape(12.dp),
  medium = RoundedCornerShape(16.dp),
  large = RoundedCornerShape(24.dp),
  largeIncreased = RoundedCornerShape(28.dp),
  extraLarge = RoundedCornerShape(32.dp),
  extraLargeIncreased = RoundedCornerShape(40.dp),
  extraExtraLarge = RoundedCornerShape(48.dp),
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SarimTheme(
  themeMode: AppThemeMode = AppThemeMode.DARK,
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
