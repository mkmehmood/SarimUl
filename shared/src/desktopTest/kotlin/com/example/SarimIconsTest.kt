package com.example

import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import com.example.ui.components.SarimLayout
import com.example.ui.icons.SarimIconData
import com.example.ui.icons.SarimIconId
import com.example.ui.icons.sarimIconVector
import com.example.ui.theme.DarkSarimPalette
import com.example.ui.theme.LightSarimPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SarimIconsTest {
  @Test fun everyIconHasADrawing() {
    SarimIconId.entries.forEach { id ->
      assertTrue("no drawing for ${id.name}", SarimIconData.all[id.name]?.isNotEmpty() == true)
    }
  }

  @Test fun everyPathParses() {
    SarimIconData.all.forEach { (name, shapes) ->
      shapes.forEach { s -> assertTrue("$name: ${s.d}", PathParser().parsePathString(s.d).toNodes().isNotEmpty()) }
    }
  }

  @Test fun iconsBuildInBothThemesAndStates() {
    listOf(DarkSarimPalette, LightSarimPalette).forEach { p ->
      SarimIconId.entries.forEach { id ->
        listOf(true, false).forEach { selected ->
          val v = sarimIconVector(id, p, selected, null)
          assertEquals(36f, v.viewportWidth)
        }
      }
    }
  }

  @Test fun cardsAreAlwaysTheSameDistanceApart() {
    assertEquals(10.dp, SarimLayout.CardGap)
    assertEquals(SarimLayout.CardGap, SarimLayout.SectionGap)
  }
}
