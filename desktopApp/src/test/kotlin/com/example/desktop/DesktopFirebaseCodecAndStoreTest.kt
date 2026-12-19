package com.example.desktop

import com.example.data.remote.SarimFirestoreValueCodec
import com.example.data.remote.SarimServerTimestamp
import com.example.data.remote.SarimTimestampValue
import com.example.data.remote.SessionCheckResult
import com.example.util.SarimFormat
import com.example.util.StatementKind
import com.example.util.StatementLine
import com.example.util.StatementTextBuilder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopFirebaseCodecAndStoreTest {

  @Test
  fun loadsBundledGoogleServicesJson() {
    val cfg = DesktopFirebaseConfig.load()
    assertTrue(cfg.isConfigured, "Desktop must load Firebase project config from google-services.json")
    assertEquals("calculator-fabd3", cfg.projectId)
    assertTrue(cfg.apiKey.isNotBlank(), "API key must be loaded from google-services.json")
  }

  @Test
  fun desktopPrefsPersistsFingerprintLockAndSaltedOfflineSecret() = runBlocking {
    val dir = Files.createTempDirectory("sarim-prefs-lock").toFile()
    val prefs = DesktopPrefs(dir)
    assertFalse(prefs.prefsFlow.first().fingerprintLockEnabled)
    assertFalse(prefs.hasLockSecret("u1"))

    prefs.setFingerprintLock(true)
    prefs.saveLockSecret("u1", "StrongPass!99")

    val reloaded = DesktopPrefs(dir)
    assertTrue(reloaded.prefsFlow.first().fingerprintLockEnabled)
    assertTrue(reloaded.hasLockSecret("u1"))
    assertTrue(reloaded.verifyLockSecret("u1", "StrongPass!99"))
    assertFalse(reloaded.verifyLockSecret("u1", "WrongPass"))
    assertFalse(reloaded.verifyLockSecret("u2", "StrongPass!99"))

    reloaded.clearAccountSession()
    assertFalse(reloaded.hasLockSecret("u1"))
    assertFalse(DesktopPrefs(dir).hasLockSecret("u1"))
  }

  @Test
  fun firestoreValueCodecEncodesDeletesTransformsAndDecodesTimestamps() {
    val payload = linkedMapOf<String, Any?>(
      "name" to "Khan Traders",
      "amount" to 1250.5,
      "count" to 7,
      "approved" to true,
      "deletedField" to null,
      "updatedAt" to SarimServerTimestamp,
      "expiresAt" to SarimTimestampValue(1_735_689_600_000L),
      "lastWrite" to mapOf(
        "ts" to SarimServerTimestamp,
        "collections" to listOf("sales", "rep"),
      ),
    )

    val write = SarimFirestoreValueCodec.buildCommitWrite(
      fullDocName = "projects/gull-and-zubair-3207d/databases/(default)/documents/users/u1/sales/s1",
      data = payload,
      merge = true,
    )

    val updateDoc = write.getJSONObject("update")
    val fields = updateDoc.getJSONObject("fields")
    assertEquals("Khan Traders", fields.getJSONObject("name").getString("stringValue"))
    assertEquals(1250.5, fields.getJSONObject("amount").optDouble("doubleValue"))
    assertEquals("7", fields.getJSONObject("count").getString("integerValue"))
    assertTrue(fields.getJSONObject("approved").getBoolean("booleanValue"))
    assertFalse(fields.has("deletedField"), "Deleted fields must be omitted from write fields and included in updateMask")
    assertEquals("2025-01-01T00:00:00.000Z", fields.getJSONObject("expiresAt").getString("timestampValue"))

    val maskPaths = write.getJSONObject("updateMask").getJSONArray("fieldPaths")
    val maskList = List(maskPaths.length()) { maskPaths.optString(it) }
    assertTrue("deletedField" in maskList)
    assertTrue("lastWrite.collections" in maskList)
    assertFalse("updatedAt" in maskList, "ServerTimestamp transform fields must not be inside updateMask")
    assertFalse("lastWrite.ts" in maskList)

    val transforms = write.getJSONArray("updateTransforms")
    val transformFields = List(transforms.length()) { transforms.optJSONObject(it)?.optString("fieldPath") }
    assertTrue("updatedAt" in transformFields)
    assertTrue("lastWrite.ts" in transformFields)

    val decoded = SarimFirestoreValueCodec.decodeDocument(updateDoc)
    assertEquals("s1", decoded.first)
    assertEquals(1_735_689_600_000L, decoded.second["expiresAt"])
    assertEquals("Khan Traders", decoded.second["name"])

    val lw = decoded.second["lastWrite"] as? Map<*, *>
    assertNotNull(lw)
    assertEquals(listOf("sales", "rep"), lw["collections"])
  }

  @Test
  fun desktopPlatformConnectivityMonitorFiresOnOfflineToOnlineTransition() {
    val home = Files.createTempDirectory("sarim-platform-net").toFile()
    var online = false
    val platform = DesktopPlatform(home = home, connectivityProbe = { online })
    assertFalse(platform.isNetworkConnected())

    var transitions = 0
    val sub = platform.startNetworkMonitor { transitions++ }

    online = true
    assertTrue(platform.refreshConnectivity())
    assertEquals(1, transitions)

    assertTrue(platform.refreshConnectivity())
    assertEquals(1, transitions)

    sub.close()
    platform.release()
  }

  @Test
  fun desktopFirebaseCloudBackendReturnsOfflineFallbackWhenOffline() = kotlinx.coroutines.test.runTest {
    val home = Files.createTempDirectory("sarim-cloud-offline").toFile()
    val cloud = DesktopFirebaseCloudBackend(home = home)
    assertTrue(cloud.isFirebaseConfigured)
    assertNull(cloud.currentSyncUser())

    val fakeUser = DesktopSyncUser(uid = "u1", displayName = "Dealer", email = "dealer@test.com")
    val result = cloud.checkUserApprovedAndLoadSession(fakeUser, isOnline = false)
    assertEquals(SessionCheckResult.OfflineFallback, result)
  }

  @Test
  fun statementTextBuilderProducesUrduRtlStatementMatchingAndroid() {
    val text = StatementTextBuilder.buildStatementText(
      kind = StatementKind.CUSTOMER,
      name = "Ali Traders",
      phone = "03001234567",
      dateLabel = SarimFormat.formatDate(1_735_689_600_000L),
      rangeLabel = "All Time",
      lines = listOf(
        StatementLine(
          date = "01 JAN 2025",
          type = "CASH",
          details = "5 kg @ Rs 500",
          debit = "Rs 2,500",
          credit = "Rs 2,500",
          balance = "SETTLED",
        ),
      ),
      closing = "SETTLED",
    )
    assertTrue(text.contains("گل اینڈ زبیر نسوار ڈیلرز"))
    assertTrue(text.contains("کسٹمر اکاؤنٹ اسٹیٹمنٹ"))
    assertTrue(text.contains("حساب صاف"))
  }
}
