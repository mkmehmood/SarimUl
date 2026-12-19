package com.example.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PlatformTimeIsoTest {

  @Test
  fun parseIsoInstantHandlesUtcOffsetsAndFractions() {
    val base = PlatformTime.parseIsoInstant("2026-05-10T12:30:45Z")
    assertNotNull(base)
    assertEquals("2026-05-10T12:30:45.000Z", PlatformTime.utcIsoString(base))

    assertEquals(base + 250L, PlatformTime.parseIsoInstant("2026-05-10T12:30:45.25Z"))
    assertEquals(base + 123L, PlatformTime.parseIsoInstant("2026-05-10T12:30:45.123456Z"))
    assertEquals(base, PlatformTime.parseIsoInstant("2026-05-10T17:30:45+05:00"))
    assertEquals(base, PlatformTime.parseIsoInstant("2026-05-10T08:00:45-0430"))
    assertNull(PlatformTime.parseIsoInstant("2026-13-10T12:30:45Z"))
    assertNull(PlatformTime.parseIsoInstant("not-a-date"))
  }
}
