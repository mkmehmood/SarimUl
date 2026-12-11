package com.example

import androidx.compose.ui.unit.dp
import com.example.ui.components.SarimLayout
import com.example.ui.theme.DarkSarimPalette
import com.example.ui.theme.LightSarimPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SarimLayoutTest {
  @Test fun cardsAreAlwaysTheSameDistanceApart() {
    assertEquals(10.dp, SarimLayout.CardGap)
    assertEquals(SarimLayout.CardGap, SarimLayout.SectionGap)
  }

  @Test fun paletteSemanticPropertiesContrastProperly() {
    listOf(DarkSarimPalette, LightSarimPalette).forEach { palette ->
      assertEquals(palette.textPrimary, palette.ink)
      assertEquals(palette.green, palette.accent)
      assertEquals(palette.green, palette.accentText)
      assertNotEquals(palette.ink, palette.onInk)
      assertNotEquals(palette.accent, palette.onAccent)
    }
  }
}
