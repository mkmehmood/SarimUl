package com.example.desktop

import com.example.security.SarimLockSecretCodec
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.Properties
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopSecurityHardeningTest {

  @Test
  fun `desktop prefs stores lock secret as pbkdf2 v2 and verifies passwords`() {
    val tempHome = createTempDirectory("sarim-prefs-v2").toFile()
    try {
      val prefs = DesktopPrefs(tempHome)
      prefs.saveLockSecret("uid-123", "MyStrongPass!9")
      assertTrue(prefs.hasLockSecret("uid-123"))
      assertTrue(prefs.verifyLockSecret("uid-123", "MyStrongPass!9"))
      assertFalse(prefs.verifyLockSecret("uid-123", "wrong-pass"))
      assertFalse(prefs.verifyLockSecret("other-uid", "MyStrongPass!9"))

      val stored = Properties().apply {
        File(tempHome, "prefs.properties").inputStream().use { load(it) }
      }
      assertEquals(SarimLockSecretCodec.ALGO_PBKDF2_SHA512_V3, stored.getProperty("lockSecretAlgo"))
      assertFalse(stored.getProperty("lockSecretHash").contains("MyStrongPass"))
    } finally {
      tempHome.deleteRecursively()
    }
  }

  @Test
  fun `desktop prefs upgrades legacy sha256 v1 hash to pbkdf2 v2 on successful verify`() {
    val tempHome = createTempDirectory("sarim-prefs-upgrade").toFile()
    try {
      val uid = "uid-legacy"
      val secret = "LegacyPass42"
      val salt = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16)
      val md = MessageDigest.getInstance("SHA-256").apply {
        update(salt)
        update(uid.toByteArray(Charsets.UTF_8))
        update(0)
        update(secret.toByteArray(Charsets.UTF_8))
      }
      val enc = Base64.getEncoder()
      val propsFile = File(tempHome, "prefs.properties")
      Properties().apply {
        setProperty("lockSecretUid", uid)
        setProperty("lockSecretSalt", enc.encodeToString(salt))
        setProperty("lockSecretHash", enc.encodeToString(md.digest()))
      }.also { p -> propsFile.outputStream().use { p.store(it, null) } }

      val prefs = DesktopPrefs(tempHome)
      assertTrue(prefs.verifyLockSecret(uid, secret))
      assertTrue(prefs.verifyLockSecret(uid, secret))

      val upgraded = Properties().apply { propsFile.inputStream().use { load(it) } }
      assertEquals(SarimLockSecretCodec.ALGO_PBKDF2_SHA512_V3, upgraded.getProperty("lockSecretAlgo"))
    } finally {
      tempHome.deleteRecursively()
    }
  }

  @Test
  fun `desktop integrity guard blocks packaged releases running with jdwp or javaagent`() {
    val cleanPackaged = DesktopIntegritySignals(
      isPackagedRelease = true,
      isTestRunner = false,
      jvmInputArgs = listOf("-Xmx512m", "-Dapp.home=/opt/sarim"),
    )
    assertTrue(DesktopIntegrityGuard.evaluatePolicy(cleanPackaged).isTrusted)

    val jdwpPackaged = cleanPackaged.copy(
      jvmInputArgs = listOf("-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=5005"),
    )
    val jdwpReport = DesktopIntegrityGuard.evaluatePolicy(jdwpPackaged)
    assertFalse(jdwpReport.isTrusted)
    assertTrue(jdwpReport.reasons.isNotEmpty())

    val agentPackaged = cleanPackaged.copy(
      jvmInputArgs = listOf("-javaagent:/tmp/patcher.jar"),
    )
    assertFalse(DesktopIntegrityGuard.evaluatePolicy(agentPackaged).isTrusted)

    val devRunWithDebugger = jdwpPackaged.copy(isPackagedRelease = false)
    assertTrue(DesktopIntegrityGuard.evaluatePolicy(devRunWithDebugger).isTrusted)

    val testRunWithAgent = agentPackaged.copy(isTestRunner = true)
    assertTrue(DesktopIntegrityGuard.evaluatePolicy(testRunWithAgent).isTrusted)
  }
}
