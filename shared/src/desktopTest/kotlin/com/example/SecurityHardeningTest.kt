package com.example

import com.example.util.AppUpdateLogic
import com.example.util.OwnerFilePermissions
import com.example.util.security.SafeExternalUrls
import com.example.util.security.SafeFileNames
import com.example.util.resolveInsideDir
import com.example.util.security.SecretObfuscator
import com.example.util.security.SensitiveRedactor
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityHardeningTest {

  @Test
  fun safeFileNamesRejectTraversalSeparatorsAndNullBytes() {
    val root = createTempDirectory("sarim-safe-dir").toFile()
    try {
      val ok = SafeFileNames.resolveInsideDir(root, "invoice_2026-01.pdf")
      assertTrue(ok.canonicalPath.startsWith(root.canonicalPath + File.separator))

      assertThrows(IllegalArgumentException::class.java) { SafeFileNames.resolveInsideDir(root, "../secret.txt") }
      assertThrows(IllegalArgumentException::class.java) { SafeFileNames.resolveInsideDir(root, "sub/file.txt") }
      assertThrows(IllegalArgumentException::class.java) { SafeFileNames.resolveInsideDir(root, "sub\\file.txt") }
      assertThrows(IllegalArgumentException::class.java) { SafeFileNames.resolveInsideDir(root, "bad\u0000name.txt") }
      assertThrows(IllegalArgumentException::class.java) { SafeFileNames.resolveInsideDir(root, "..") }

      val sanitized = SafeFileNames.sanitizeFileName("../../evil/path:name?.pdf")
      assertFalse(sanitized.contains('/'))
      assertFalse(sanitized.contains('\\'))
      assertFalse(sanitized.contains(".."))
      assertEquals(root.canonicalFile, SafeFileNames.resolveInsideDir(root, sanitized).parentFile.canonicalFile)
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun safeExternalUrlsAllowHttpsHttpTelMailtoAndBlockDangerousSchemes() {
    assertNotNull(SafeExternalUrls.parseSafeExternalUri("https://wa.me/923001234567"))
    assertNotNull(SafeExternalUrls.parseSafeExternalUri("http://example.com/report"))
    assertNotNull(SafeExternalUrls.parseSafeExternalUri("tel:+923001234567"))
    assertNotNull(SafeExternalUrls.parseSafeExternalUri("mailto:owner@example.com"))

    assertNull(SafeExternalUrls.parseSafeExternalUri("javascript:alert(1)"))
    assertNull(SafeExternalUrls.parseSafeExternalUri("file:///etc/passwd"))
    assertNull(SafeExternalUrls.parseSafeExternalUri("content://com.example/db"))
    assertNull(SafeExternalUrls.parseSafeExternalUri("intent://scan/#Intent;end"))
    assertNull(SafeExternalUrls.parseSafeExternalUri("https://example.com/\ninjected"))
    assertNull(SafeExternalUrls.parseSafeExternalUri(""))
  }

  @Test
  fun httpsTransportHelperRejectsCleartextExceptExplicitLoopback() {
    assertTrue(SafeExternalUrls.isHttpsOrLocalTest("https://firestore.googleapis.com/v1/projects"))
    assertFalse(SafeExternalUrls.isHttpsOrLocalTest("http://firestore.googleapis.com/v1/projects"))
    assertFalse(SafeExternalUrls.isHttpsOrLocalTest("http://127.0.0.1:8080/test", allowLoopbackHttp = false))
    assertTrue(SafeExternalUrls.isHttpsOrLocalTest("http://127.0.0.1:8080/test", allowLoopbackHttp = true))
    assertTrue(SafeExternalUrls.isHttpsOrLocalTest("http://localhost:9090/test", allowLoopbackHttp = true))
    assertFalse(SafeExternalUrls.isHttpsOrLocalTest("http://192.168.1.50:9090/test", allowLoopbackHttp = true))
  }

  @Test
  fun appUpdateLogicEnforcesHttpsAndSafeFilenames() {
    assertTrue(AppUpdateLogic.isSafeUpdateUrl("https://api.github.com/repos/mkmehmood/SarimUl/releases/latest"))
    assertFalse(AppUpdateLogic.isSafeUpdateUrl("http://api.github.com/repos/mkmehmood/SarimUl/releases/latest"))
    assertFalse(AppUpdateLogic.isSafeUpdateUrl("file:///tmp/update.apk"))

    assertTrue(AppUpdateLogic.shouldSendToken("https://api.github.com/repos/mkmehmood/SarimUl/releases"))
    assertFalse(AppUpdateLogic.shouldSendToken("http://api.github.com/repos/mkmehmood/SarimUl/releases"))
    assertFalse(AppUpdateLogic.shouldSendToken("https://objects.githubusercontent.com/some-asset"))

    assertTrue(AppUpdateLogic.isSafeAssetFileName("GullZubair-Sarim-release.apk"))
    assertFalse(AppUpdateLogic.isSafeAssetFileName("../../malicious.apk"))
  }

  @Test
  fun sensitiveRedactorMasksEmailsUidsBearerHeadersAndQueryKeys() {
    assertEquals("o***@example.com", SensitiveRedactor.redactEmail("owner.sarim@example.com"))
    assertEquals("***", SensitiveRedactor.redactEmail("short"))
    assertEquals("abc…xyz", SensitiveRedactor.redactUid("abcdef123456xyz"))
    assertEquals("***", SensitiveRedactor.redactUid("u12"))

    val msg = "Auth failed for admin@sarim.pk using Bearer eyJhbGciOi.secret.sig at https://x.test/a?key=AIzaSySecret123&token=tok999"
    val sanitized = SensitiveRedactor.sanitizeLogMessage(msg)
    assertFalse("admin@sarim.pk" in sanitized)
    assertFalse("eyJhbGciOi" in sanitized)
    assertFalse("AIzaSySecret123" in sanitized)
    assertFalse("tok999" in sanitized)
    assertTrue("[REDACTED]" in sanitized)
  }

  @Test
  fun secretObfuscatorRoundtripsUtf8StringsDeterministically() {
    val secret = "com.gullzubair.sarim"
    val (masked, key) = SecretObfuscator.encode(secret, seed = 0x5A17_2026L)
    assertEquals(secret, SecretObfuscator.decode(masked, key))
    assertEquals("", SecretObfuscator.decode(intArrayOf(), intArrayOf()))
    assertEquals("", SecretObfuscator.decode(masked, intArrayOf(1)))
  }

  @Test
  fun ownerFilePermissionsLockDownDirectoryAndFileToOwnerOnly() {
    val root = createTempDirectory("sarim-perms").toFile()
    try {
      val subDir = File(root, "vault")
      OwnerFilePermissions.restrictDir(subDir)
      val file = File(subDir, "session.properties").apply { writeText("uid=test") }
      OwnerFilePermissions.restrictFile(file)

      val filePerms = Files.getPosixFilePermissions(file.toPath())
      assertFalse(PosixFilePermission.GROUP_READ in filePerms)
      assertFalse(PosixFilePermission.GROUP_WRITE in filePerms)
      assertFalse(PosixFilePermission.OTHERS_READ in filePerms)
      assertFalse(PosixFilePermission.OTHERS_WRITE in filePerms)
      assertTrue(PosixFilePermission.OWNER_READ in filePerms)
      assertTrue(PosixFilePermission.OWNER_WRITE in filePerms)

      val dirPerms = Files.getPosixFilePermissions(subDir.toPath())
      assertFalse(PosixFilePermission.OTHERS_READ in dirPerms)
      assertFalse(PosixFilePermission.OTHERS_EXECUTE in dirPerms)
      assertTrue(PosixFilePermission.OWNER_READ in dirPerms)
      assertTrue(PosixFilePermission.OWNER_EXECUTE in dirPerms)
    } finally {
      root.deleteRecursively()
    }
  }
}
