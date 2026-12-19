package com.example.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SarimUrlCodecTest {

  @Test
  fun encodeDecodeRoundTripHandlesSpacesUnicodeAndReservedChars() {
    val samples = listOf(
      "Khan Traders",
      "a+b=c&d/e?f#g",
      "گل و زبیر",
      "customer_123-abc.test",
    )
    for (s in samples) {
      assertEquals(s, SarimUrlCodec.decode(SarimUrlCodec.encode(s)))
      assertEquals(s, SarimUrlCodec.decode(SarimUrlCodec.encodeSegment(s)))
    }
    assertEquals("hello%20world", SarimUrlCodec.encodeSegment("hello world"))
    assertEquals("hello+world", SarimUrlCodec.encode("hello world"))
  }

  @Test
  fun uriParseAndResolveRejectControlCharacters() {
    val base = SarimUri.parse("https://example.com:8443/api/v1/items?ok=1#top")
    assertNotNull(base)
    assertEquals("https", base.scheme)
    assertEquals("example.com", base.host)
    assertEquals(8443, base.port)
    assertEquals("/api/v1/items", base.path)
    assertEquals("ok=1", base.rawQuery)
    assertEquals("top", base.fragment)

    val resolved = base.resolve("/download/app.apk")
    assertEquals("https://example.com:8443/download/app.apk", resolved?.raw)
    assertNull(SarimUri.parse("https://example.com/\ninjected"))
  }
}
