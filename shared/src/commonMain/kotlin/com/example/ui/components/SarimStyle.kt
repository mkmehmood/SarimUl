package com.example.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalSarimPalette
import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp

/** Corner sizes of the dialog design, shared by the whole app. */
object SarimShapes {
  val Card = RoundedCornerShape(24.dp)
  val Panel = RoundedCornerShape(20.dp)
  val Tile = RoundedCornerShape(16.dp)
  val Small = RoundedCornerShape(12.dp)
  val Pill = RoundedCornerShape(50)
}

/** The thin edge drawn around dialog-style surfaces. */
@Composable
fun sarimHairline(alpha: Float = 0.10f): Color {
  val palette = LocalSarimPalette.current
  return (if (palette.isDark) Color.White else palette.textPrimary).copy(alpha = alpha)
}

/** The dialog surface: a soft vertical gradient with a tone-coloured glow in the top-left corner. */
@Composable
fun Modifier.sarimDialogLook(
  base: Color,
  shape: Shape,
  glow: Color = LocalSarimPalette.current.green,
  glowStrength: Float = 1f,
): Modifier {
  val dark = LocalSarimPalette.current.isDark
  if (base.alpha == 0f) return clip(shape)
  val lift = Color.White.copy(alpha = base.alpha)
  val shade = Color.Black.copy(alpha = base.alpha)
  return clip(shape)
    .background(
      Brush.verticalGradient(
        if (dark) listOf(lerp(base, lift, 0.045f), lerp(base, shade, 0.25f))
        else listOf(lerp(base, lift, 0.35f), base),
      ),
    )
    .drawBehind {
      drawRect(
        brush = Brush.radialGradient(
          colors = listOf(glow.copy(alpha = (if (dark) 0.20f else 0.10f) * glowStrength), Color.Transparent),
          center = Offset(size.width * 0.06f, size.height * 0.08f),
          radius = size.width.coerceAtLeast(1f) * 0.85f,
        ),
      )
    }
}

/**
 * The dialog surface for inputs, pickers, menus and toggles: the same gradient and shape, with only a faint trace of the
 * corner glow so controls stay calm and the text inside them reads cleanly.
 */
@Composable
fun Modifier.sarimFieldLook(base: Color, shape: Shape): Modifier = sarimDialogLook(base, shape, glowStrength = 0.15f)
