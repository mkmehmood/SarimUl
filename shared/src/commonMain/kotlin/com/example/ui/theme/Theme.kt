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
 * Material 3 Expressive color roles, seeded from the approved Bento design (deep emerald, soft stone, lime accent). Every tonal role is defined so
 * stock M3 components (nav bar, dialogs, menus, pickers, switches) look correct without overrides.
 */
private val SarimDarkColorScheme = darkColorScheme(
  primary = Color(0xFFC8F169),
  onPrimary = Color(0xFF12201A),
  primaryContainer = Color(0xFF1F4A38),
  onPrimaryContainer = Color(0xFFD9F5C3),
  inversePrimary = LightEmerald,
  secondary = Color(0xFFB7C7BC),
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
  surfaceVariant = Color(0xFF223127),
  onSurfaceVariant = DarkTextMuted,
  surfaceTint = Color(0xFFC8F169),
  inverseSurface = DarkTextPrimary,
  inverseOnSurface = Color(0xFF12201A),
  outline = Color(0xFF6F8076),
  outlineVariant = DarkBorder,
  scrim = Color(0xFF060806),
  surfaceBright = Color(0xFF27382D),
  surfaceDim = DarkBackground,
  surfaceContainerLowest = Color(0xFF080F0B),
  surfaceContainerLow = Color(0xFF101A15),
  surfaceContainer = DarkSurface,
  surfaceContainerHigh = DarkSurfaceElevated,
  surfaceContainerHighest = Color(0xFF243428),
)

private val SarimLightColorScheme = lightColorScheme(
  primary = LightEmerald,
  onPrimary = Color(0xFFC8F169),
  primaryContainer = Color(0xFFC8F169),
  onPrimaryContainer = Color(0xFF12201A),
  inversePrimary = Color(0xFFC8F169),
  secondary = Color(0xFF4F5F56),
  onSecondary = Color(0xFFFAF7F2),
  secondaryContainer = Color(0xFFDDE5DC),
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
  surfaceVariant = Color(0xFFE2DED3),
  onSurfaceVariant = LightTextMuted,
  surfaceTint = LightEmerald,
  inverseSurface = Color(0xFF12201A),
  inverseOnSurface = Color(0xFFF3EFE7),
  outline = Color(0xFF7A8278),
  outlineVariant = LightBorder,
  scrim = Color(0xFF151814),
  surfaceBright = LightSurface,
  surfaceDim = Color(0xFFDCD8CD),
  surfaceContainerLowest = Color(0xFFFFFFFF),
  surfaceContainerLow = Color(0xFFF7F5EF),
  surfaceContainer = LightSurface,
  surfaceContainerHigh = LightSurfaceElevated,
  surfaceContainerHighest = Color(0xFFE6E2D8),
)

/** Expressive shape scale: rounder, more playful corners across every component. */
val SarimShapes = Shapes(
  extraSmall = RoundedCornerShape(8.dp),
  small = RoundedCornerShape(12.dp),
  medium = RoundedCornerShape(16.dp),
  large = RoundedCornerShape(26.dp),
  largeIncreased = RoundedCornerShape(30.dp),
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
