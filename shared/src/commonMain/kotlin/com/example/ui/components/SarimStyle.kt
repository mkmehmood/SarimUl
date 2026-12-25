package com.example.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalSarimPalette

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
