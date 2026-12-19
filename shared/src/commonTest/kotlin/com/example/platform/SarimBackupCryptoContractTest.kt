package com.example.platform

import com.example.data.backup.BackupCryptoException
import com.example.data.backup.SarimBackupCrypto
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SarimBackupCryptoContractTest {

  // Byte-for-byte copy of app/src/test/resources/legacy_v4_fixture.gznd (155 bytes)
  // so legacy decryption parity runs in commonTest on Android, Desktop, and iOS.
  private val legacyV4Fixture = byteArrayOf(
    71, 90, 78, 68, 95, 69, 78, 67, 95, 86, 52, 35, 72, 21, 2, -76, -120, 27, 21, -47, -52, 50,
    22, -8, 107, 25, -81, 83, 115, -23, -93, -60, -20, 46, -111, -19, -39, -35, 15, 0, -88, -76,
    20, -43, 122, -2, -122, -102, -116, 89, 67, -6, -30, 88, 58, -81, 8, 70, -94, 96, 34, -61,
    -61, 71, -11, 62, -57, 39, 56, -115, 14, 94, -125, 55, -78, -41, 36, 74, 74, -44, 3, 17, -30,
    -83, 101, 119, 62, -37, -12, -7, -49, -77, -123, 40, 9, 30, -63, 101, 38, 54, -23, -79, -33,
    116, 91, 29, 50, -128, -7, -33, -93, 53, -21, 99, 101, 112, 37, -121, 103, -23, 93, 57, 80,
    30, -49, 42, -108, -7, 31, -59, 54, 50, -26, -67, -68, 101, 126, 101, 36, 123, -81, -86, 71,
    -18, -15, 69, -55, 81, -54, -45, 92, -94, 106, -23, -15,
  )

  @Test
  fun decryptsLegacyV4FixtureIdenticallyAcrossTargets() {
    val plain = SarimBackupCrypto.decrypt(legacyV4Fixture, "Test@Example.com ", "pässword✓", "uid-123")
      .decodeToString()
    assertTrue(plain.contains("\"hello\":\"wörld\""))
    assertTrue(plain.contains("\"version\":4"))
  }

  @Test
  fun gzndV4HeaderAndRoundTripStayByteCompatible() {
    val salt = ByteArray(32) { (it + 1).toByte() }
    val iv = ByteArray(12) { (it + 0x20).toByte() }
    val payload = """{"version":4,"ok":true}""".encodeToByteArray()

    val encrypted = SarimBackupCrypto.encryptWith(payload, "Admin@Sarim.test", "secret123", "uid_1", salt, iv)
    assertTrue(SarimBackupCrypto.looksEncrypted(encrypted))
    assertEquals("GZND_ENC_V4", encrypted.copyOfRange(0, 11).decodeToString())
    assertEquals(11 + 32 + 32 + 12 + payload.size + 16, encrypted.size)

    // Case-insensitive + trimmed email must derive identical key.
    val decrypted = SarimBackupCrypto.decrypt(encrypted, "  admin@sarim.test ", "secret123", "uid_1")
    assertContentEquals(payload, decrypted)

    val wrongUser = assertFailsWith<BackupCryptoException> {
      SarimBackupCrypto.decrypt(encrypted, "admin@sarim.test", "secret123", "uid_2")
    }
    assertEquals("WRONG_ACCOUNT", wrongUser.code)

    val wrongPass = assertFailsWith<BackupCryptoException> {
      SarimBackupCrypto.decrypt(encrypted, "admin@sarim.test", "wrong", "uid_1")
    }
    assertEquals("WRONG_CREDENTIALS", wrongPass.code)

    assertFalse(SarimBackupCrypto.looksEncrypted("""{"plain":true}""".encodeToByteArray()))
  }
}
