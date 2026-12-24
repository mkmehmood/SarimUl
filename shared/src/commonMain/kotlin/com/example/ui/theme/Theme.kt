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
  onPrimary = Color(0xFF000000),
  primaryContainer = Color(0xFF0B3D22),
  onPrimaryContainer = Color(0xFFB8FFD6),
  inversePrimary = LightGreen,
  secondary = Color(0xFFB3C7B3),
  onSecondary = Color(0xFF1D2E20),
  secondaryContainer = Color(0xFF242424),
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
  surfaceVariant = Color(0xFF262626),
  onSurfaceVariant = DarkTextMuted,
  surfaceTint = DarkGreen,
  inverseSurface = DarkTextPrimary,
  inverseOnSurface = Color(0xFF181D19),
  outline = Color(0xFF7A7A7A),
  outlineVariant = DarkBorder,
  scrim = Color(0xFF060806),
  surfaceBright = Color(0xFF2E2E2E),
  surfaceDim = DarkBackground,
  surfaceContainerLowest = Color(0xFF0A0A0A),
  surfaceContainerLow = Color(0xFF141414),
  surfaceContainer = DarkSurface,
  surfaceContainerHigh = DarkSurfaceElevated,
  surfaceContainerHighest = Color(0xFF2A2A2A),
)

private val SarimLightColorScheme = lightColorScheme(
  primary = LightGreen,
  onPrimary = Color(0xFFFFFFFF),
  primaryContainer = Color(0xFFC8F7DA),
  onPrimaryContainer = Color(0xFF0C2A17),
  inversePrimary = DarkGreen,
  secondary = Color(0xFF4B5C4D),
  onSecondary = Color(0xFFFFFFFF),
  secondaryContainer = Color(0xFFE8E8E8),
  onSecondaryContainer = Color(0xFF142116),
  tertiary = LightCyan,
  onTertiary = Color(0xFFFFFFFF),
  tertiaryContainer = Color(0xFFC5E4E8),
  onTertiaryContainer = Color(0xFF08272D),
  error = LightRed,
  onError = Color(0xFFFFFFFF),
  errorContainer = Color(0xFFF6D9D5),
  onErrorContainer = Color(0xFF420E09),
  background = LightBackground,
  onBackground = LightTextPrimary,
  surface = LightBackground,
  onSurface = LightTextPrimary,
  surfaceVariant = Color(0xFFE6E6E6),
  onSurfaceVariant = LightTextMuted,
  surfaceTint = LightGreen,
  inverseSurface = Color(0xFF272B25),
  inverseOnSurface = Color(0xFFF3EFE7),
  outline = Color(0xFF737373),
  outlineVariant = LightBorder,
  scrim = Color(0xFF151814),
  surfaceBright = LightBackground,
  surfaceDim = Color(0xFFDADADA),
  surfaceContainerLowest = Color(0xFFFFFFFF),
  surfaceContainerLow = Color(0xFFF8F8F8),
  surfaceContainer = LightSurface,
  surfaceContainerHigh = LightSurfaceElevated,
  surfaceContainerHighest = Color(0xFFE2E2E2),
)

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
  InstallSharedSarimFonts()
  val useDark = when (themeMode) {
    AppThemeMode.DARK -> true
    AppThemeMode.LIGHT -> false
    AppThemeMode.AUTO -> isSystemInDarkTheme()
  }
  val palette = if (useDark) DarkSarimPalette else LightSarimPalette
  val typography = remember(SarimFonts.plusJakarta, SarimFonts.playfairDisplay, SarimFonts.cinzel) { SarimTypography }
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
