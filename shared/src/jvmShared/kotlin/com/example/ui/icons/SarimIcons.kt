package com.example.ui.icons

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.SarimPalette

/** The web app's two-tone icons (same drawings), recoloured from the Android theme. */
enum class SarimIconId {
  Overview, Production, Sales, Calculator, Factory, Payments, RepSales,
  Approvals, DailyLedger, StockTransfer, PaymentTransfer,
  AddEntity, RawMaterials, FormulaStore, Settings, Logout,
  Sync, Backup, RecycleBin, DbStructure, Theme, Startup, Fingerprint,
  AppAccounts, StoreManager, CloseFinancialYear, Batching, Formula,
}

/**
 * Draws one web icon. [selected] fills the soft shapes more strongly (the Android "filled" state);
 * [accent] swaps both tones for one colour, e.g. red for Logout.
 */
@Composable
fun SarimIcon(
  id: SarimIconId,
  modifier: Modifier = Modifier,
  size: Dp = 24.dp,
  selected: Boolean = false,
  accent: Color? = null,
  contentDescription: String? = null,
) {
  val palette = LocalSarimPalette.current
  val vector = remember(id, palette, selected, accent) { sarimIconVector(id, palette, selected, accent) }
  Icon(vector, contentDescription = contentDescription, modifier = modifier.size(size), tint = Color.Unspecified)
}

internal fun sarimIconVector(id: SarimIconId, palette: SarimPalette, selected: Boolean, accent: Color?): ImageVector {
  val shapes = SarimIconData.all.getValue(id.name)
  val main = accent ?: palette.green
  val second = accent ?: palette.amber
  fun tone(token: Char): Color? = when (token) {
    'A' -> main
    'G' -> second
    'D' -> palette.red
    'T' -> palette.textPrimary
    else -> null
  }
  return ImageVector.Builder(
    name = "Sarim${id.name}",
    defaultWidth = 24.dp, defaultHeight = 24.dp,
    viewportWidth = 36f, viewportHeight = 36f,
  ).apply {
    shapes.forEach { s ->
      val fillColor = tone(s.fill)
      val strokeColor = tone(s.stroke)
      if (fillColor == null && strokeColor == null) return@forEach
      // Solid shapes stay solid; the soft tinted ones get stronger when selected.
      val fillAlpha = if (s.fillAlpha >= 0.99f) 1f else (s.fillAlpha * (if (selected) 1.9f else 1.25f)).coerceAtMost(0.8f)
      addPath(
        pathData = PathParser().parsePathString(s.d).toNodes(),
        fill = fillColor?.let { SolidColor(it) },
        fillAlpha = fillAlpha,
        stroke = strokeColor?.let { SolidColor(it) },
        strokeAlpha = s.strokeAlpha,
        // Drawn at 24dp from a 36 unit box, so strokes are widened a little to stay crisp on phone screens.
        strokeLineWidth = s.strokeWidth * 1.2f,
        strokeLineCap = when (s.cap) { 'R' -> StrokeCap.Round; 'S' -> StrokeCap.Square; else -> StrokeCap.Butt },
        strokeLineJoin = when (s.join) { 'R' -> StrokeJoin.Round; 'V' -> StrokeJoin.Bevel; else -> StrokeJoin.Miter },
      )
    }
  }.build()
}
