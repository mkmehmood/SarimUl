package com.example

import com.example.data.remote.SarimIpLocationProvider
import com.example.security.SarimLockSecretCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SarimSharedUtilitiesTest {

  @Test
  fun lockSecretCodecRoundTripsAndBindsToUid() {
    val encoded = SarimLockSecretCodec.create("user-42", "S3cur3!Pass")
    assertNotNull(encoded)
    assertEquals(SarimLockSecretCodec.ALGO_PBKDF2_SHA512_V3, encoded.algo)
    assertTrue(SarimLockSecretCodec.verify(encoded, "user-42", "S3cur3!Pass"))
    assertFalse(SarimLockSecretCodec.verify(encoded, "user-42", "WrongPass"))
    assertFalse(SarimLockSecretCodec.verify(encoded, "other-user", "S3cur3!Pass"))
    assertNull(SarimLockSecretCodec.create("", "pass"))
    assertNull(SarimLockSecretCodec.create("u1", ""))
  }

  @Test
  fun ipLocationProviderParsesGeoNominatimAndFormatsTemplate() {
    val fix = SarimIpLocationProvider.parseIpGeoJson(
      """{"status":"success","lat":33.6844,"lon":73.0479,"city":"Islamabad","country":"Pakistan"}""",
    )
    assertNotNull(fix)
    assertEquals(33.6844, fix.latitude, 0.0001)
    assertEquals(73.0479, fix.longitude, 0.0001)
    assertEquals("Islamabad, Pakistan", fix.fallbackLabel)

    assertNull(SarimIpLocationProvider.parseIpGeoJson("""{"status":"fail"}"""))
    assertFalse(SarimIpLocationProvider.isValidCoordinatePair(0.0, 0.0))
    assertTrue(SarimIpLocationProvider.isValidCoordinatePair(33.6844, 73.0479))

    val addr = SarimIpLocationProvider.parseNominatimAddress(
      """{"address":{"suburb":"F-7","city":"Islamabad","country":"Pakistan"}}""",
    )
    assertEquals("F-7, Islamabad, Pakistan", addr)

    val url = SarimIpLocationProvider.formatTemplate(
      SarimIpLocationProvider.DEFAULT_NOMINATIM_TEMPLATE,
      "33.684400",
      "73.047900",
    )
    assertTrue(url.contains("lat=33.684400&lon=73.047900"))
  }
}
