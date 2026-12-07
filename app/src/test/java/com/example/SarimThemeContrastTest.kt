package com.example

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import com.example.ui.theme.DarkSarimPalette
import com.example.ui.theme.LightSarimPalette
import com.example.ui.theme.SarimPalette
import com.example.ui.theme.contrastRatio
import com.example.ui.theme.readableOn
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards WCAG AA (4.5:1) for accent text on the surfaces the UI actually draws it on, in both themes. */
class SarimThemeContrastTest {
  private fun accents(p: SarimPalette) = mapOf(
    "green" to p.green, "emerald" to p.emerald, "amber" to p.amber,
    "red" to p.red, "purple" to p.purple, "cyan" to p.cyan,
    "accentText" to p.accentText,
  )

  private fun check(name: String, p: SarimPalette) {
    accents(p).forEach { (label, accent) ->
      // Raw accent used directly as text on cards, elevated cards and tinted cost panels.
      val surfaces = mapOf(
        "background" to p.background,
        "surface" to p.surface,
        "elevated" to p.surfaceElevated,
        "tinted panel" to lerp(p.surfaceElevated, accent, 0.08f),
        "callout" to accent.copy(alpha = 0.10f).compositeOver(p.surface),
      )
      surfaces.forEach { (surfaceName, bg) ->
        val ratio = contrastRatio(accent, bg)
        assertTrue("$name $label on $surfaceName = $ratio", ratio >= 4.5f)
      }
      // Selected-pill text goes through readableOn and must always pass, whatever the accent.
      val pill = lerp(p.surfaceElevated, accent, 0.20f)
      val ratio = contrastRatio(accent.readableOn(pill), pill)
      assertTrue("$name $label on selected pill = $ratio", ratio >= 4.5f)
    }
    assertTrue("$name muted text", contrastRatio(p.textMuted, p.surfaceElevated) >= 4.5f)
    assertTrue("$name primary text", contrastRatio(p.textPrimary, p.surface) >= 7f)
    // Brand fill (orange) must carry its dark label, and the black/white "ink" button its own label.
    assertTrue("$name onAccent on accent", contrastRatio(p.onAccent, p.accent) >= 4.5f)
    assertTrue("$name onInk on ink", contrastRatio(p.onInk, p.ink) >= 7f)
  }

  @Test fun lightThemeAccentsAreReadable() = check("light", LightSarimPalette)
  @Test fun darkThemeAccentsAreReadable() = check("dark", DarkSarimPalette)

  @Test fun readableOnFixesArbitraryAccents() {
    listOf(Color(0xFFFFEB3B), Color(0xFF10B981), Color(0xFFEC4899), Color(0xFF3B82F6)).forEach { c ->
      listOf(LightSarimPalette.surfaceElevated, DarkSarimPalette.surfaceElevated).forEach { bg ->
        assertTrue(contrastRatio(c.readableOn(bg), bg) >= 4.5f)
      }
    }
  }
}
