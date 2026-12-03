package com.example

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.example.ui.theme.DarkSarimPalette
import com.example.ui.theme.LightSarimPalette
import com.example.ui.theme.SarimPalette
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards WCAG AAA (7:1) for the palette's own colour values on every surface they are drawn on, in both themes. */
class SarimThemeContrastTest {
  private fun ratio(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
  }

  private fun check(name: String, p: SarimPalette, surfaceVariant: Color) {
    mapOf("green" to p.green, "emerald" to p.emerald, "amber" to p.amber, "red" to p.red, "purple" to p.purple, "cyan" to p.cyan)
      .forEach { (label, accent) ->
        mapOf(
          "background" to p.background,
          "surface" to p.surface,
          "elevated" to p.surfaceElevated,
          "tinted panel" to lerp(p.surfaceElevated, accent, 0.08f),
          "cost card" to lerp(p.surface, accent, 0.14f),
          "callout" to accent.copy(alpha = 0.08f).compositeOver(p.surface),
          "selected pill" to lerp(p.surfaceElevated, accent, 0.14f),
        ).forEach { (surfaceName, bg) ->
          val r = ratio(accent, bg)
          assertTrue("$name $label on $surfaceName = $r", r >= 7f)
        }
      }
    assertTrue("$name muted text on elevated", ratio(p.textMuted, p.surfaceElevated) >= 7f)
    assertTrue("$name muted text on surface variant", ratio(p.textMuted, surfaceVariant) >= 7f)
    assertTrue("$name primary text", ratio(p.textPrimary, p.surface) >= 7f)
  }

  @Test fun lightThemeColoursAreReadable() = check("light", LightSarimPalette, Color(0xFFDCE5DB))
  @Test fun darkThemeColoursAreReadable() = check("dark", DarkSarimPalette, Color(0xFF3F4943))
}
