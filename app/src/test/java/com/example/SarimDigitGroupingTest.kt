package com.example

import androidx.compose.ui.text.AnnotatedString
import com.example.ui.components.SouthAsianDigitsTransformation
import org.junit.Assert.assertEquals
import org.junit.Test

class SarimDigitGroupingTest {
  private fun show(raw: String) = SouthAsianDigitsTransformation.filter(AnnotatedString(raw))

  @Test
  fun groupsDigitsThePakistaniWay() {
    assertEquals("150", show("150").text.text)
    assertEquals("1,500", show("1500").text.text)
    assertEquals("1,50,399", show("150399").text.text)
    assertEquals("14,09,764", show("1409764").text.text)
    assertEquals("1,50,399.5", show("150399.5").text.text)
  }

  @Test
  fun cursorOffsetsRoundTrip() {
    val t = show("150399")
    for (i in 0..6) assertEquals(i, t.offsetMapping.transformedToOriginal(t.offsetMapping.originalToTransformed(i)))
    assertEquals(8, t.offsetMapping.originalToTransformed(6))
  }
}
