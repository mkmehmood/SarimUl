package com.example.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SarimJsonTest {

  @Test
  fun objectRoundTripPreservesPrimitivesEscapesAndNestedStructures() {
    val obj = SarimJsonObject()
      .put("name", "Gull & \"Zubair\"\nLine2")
      .put("count", 42)
      .put("ratio", 1.25)
      .put("active", true)
      .put("empty", SarimJsonNull)
      .put("tags", SarimJsonArray().put("alpha").put(2).put(false))
      .put("nested", SarimJsonObject().put("k", "v"))

    val parsed = SarimJsonObject(obj.toString())
    assertEquals("Gull & \"Zubair\"\nLine2", parsed.optString("name"))
    assertEquals(42, parsed.optInt("count"))
    assertEquals(1.25, parsed.optDouble("ratio"))
    assertTrue(parsed.optBoolean("active"))
    assertTrue(parsed.isNull("empty"))
    assertEquals("alpha", parsed.optJSONArray("tags")?.optString(0))
    assertEquals(2, parsed.optJSONArray("tags")?.optInt(1))
    assertFalse(parsed.optJSONArray("tags")?.optBoolean(2) ?: true)
    assertEquals("v", parsed.optJSONObject("nested")?.optString("k"))
  }

  @Test
  fun unicodeEscapeAndMalformedInputHandled() {
    val parsed = SarimJsonObject("""{"sym":"\u0041\u0042"}""")
    assertEquals("AB", parsed.getString("sym"))
    assertFailsWith<SarimJsonException> {
      SarimJsonObject("{unterminated")
    }
  }
}
