package com.example

import androidx.compose.ui.unit.dp
import com.example.ui.components.SarimLayout
import org.junit.Assert.assertEquals
import org.junit.Test

class SarimLayoutTest {
  @Test fun cardsAreAlwaysTheSameDistanceApart() {
    assertEquals(10.dp, SarimLayout.CardGap)
    assertEquals(SarimLayout.CardGap, SarimLayout.SectionGap)
  }
}
