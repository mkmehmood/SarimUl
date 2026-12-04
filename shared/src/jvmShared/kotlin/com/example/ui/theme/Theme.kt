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
  primary = DarkAccentText,
  onPrimary = Color(0xFF2B1400),
  primaryContainer = Color(0xFF5A2D00),
  onPrimaryContainer = Color(0xFFFFDCC2),
  inversePrimary = LightAccentText,
  secondary = Color(0xFFC4C4CC),
  onSecondary = Color(0xFF2A2A30),
  secondaryContainer = Color(0xFF34343A),
  onSecondaryContainer = Color(0xFFE4E4EA),
  tertiary = DarkCyan,
  onTertiary = Color(0xFF00363D),
  tertiaryContainer = Color(0xFF004F58),
  onTertiaryContainer = Color(0xFFA6EEFF),
  error = DarkRed,
  onError = Color(0xFF690005),
  errorContainer = Color(0xFF93000A),
  onErrorContainer = Color(0xFFFFDAD6),
  background = DarkBackground,
  onBackground = DarkTextPrimary,
  surface = DarkBackground,
  onSurface = DarkTextPrimary,
  surfaceVariant = Color(0xFF3A3A40),
  onSurfaceVariant = DarkTextMuted,
  surfaceTint = DarkAccent,
  inverseSurface = DarkTextPrimary,
  inverseOnSurface = Color(0xFF2D2D31),
  outline = Color(0xFF8E8E98),
  outlineVariant = DarkBorder,
  scrim = Color(0xFF000000),
  surfaceBright = Color(0xFF38383E),
  surfaceDim = DarkBackground,
  surfaceContainerLowest = Color(0xFF09090B),
  surfaceContainerLow = Color(0xFF131316),
  surfaceContainer = DarkSurface,
  surfaceContainerHigh = DarkSurfaceElevated,
  surfaceContainerHighest = Color(0xFF2C2C31),
)

private val SarimLightColorScheme = lightColorScheme(
  primary = LightAccentText,
  onPrimary = Color.White,
  primaryContainer = Color(0xFFFFDCC2),
  onPrimaryContainer = Color(0xFF2E1500),
  inversePrimary = DarkAccentText,
  secondary = Color(0xFF5E5E68),
  onSecondary = Color.White,
  secondaryContainer = Color(0xFFE6E6EA),
  onSecondaryContainer = Color(0xFF1B1B1F),
  tertiary = Color(0xFF006874),
  onTertiary = Color.White,
  tertiaryContainer = Color(0xFFA6EEFF),
  onTertiaryContainer = Color(0xFF001F24),
  error = LightRed,
  onError = Color.White,
  errorContainer = Color(0xFFFFDAD6),
  onErrorContainer = Color(0xFF410002),
  background = LightBackground,
  onBackground = LightTextPrimary,
  surface = LightBackground,
  onSurface = LightTextPrimary,
  surfaceVariant = Color(0xFFE4E4E8),
  onSurfaceVariant = LightTextMuted,
  surfaceTint = LightAccent,
  inverseSurface = Color(0xFF2E2E32),
  inverseOnSurface = Color(0xFFF1F1F4),
  outline = Color(0xFF7A7A84),
  outlineVariant = LightBorder,
  scrim = Color(0xFF000000),
  surfaceBright = Color.White,
  surfaceDim = Color(0xFFDCDCE0),
  surfaceContainerLowest = Color.White,
  surfaceContainerLow = Color(0xFFF4F4F6),
  surfaceContainer = LightSurface,
  surfaceContainerHigh = LightSurfaceElevated,
  surfaceContainerHighest = Color(0xFFE9E9EC),
)

/** Expressive shape scale: rounder, more playful corners across every component. */
val SarimShapes = Shapes(
  extraSmall = RoundedCornerShape(8.dp),
  small = RoundedCornerShape(12.dp),
  medium = RoundedCornerShape(20.dp),
  large = RoundedCornerShape(28.dp),
  largeIncreased = RoundedCornerShape(32.dp),
  extraLarge = RoundedCornerShape(36.dp),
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
