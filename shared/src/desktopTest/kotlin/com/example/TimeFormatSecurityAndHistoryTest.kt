package com.example

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.example.data.local.AppAccountEntity
import com.example.data.local.prefs.AppPrefs
import com.example.data.local.ApprovalRequestEntity
import com.example.data.local.DeletionTombstoneEntity
import com.example.data.local.NdappOutboxEntity
import com.example.data.local.SarimDatabase
import com.example.data.local.prefs.UserPrefs
import com.example.data.model.AccountSessionInfo
import com.example.data.model.AppThemeMode
import com.example.data.model.HapticIntensity
import com.example.data.model.OverviewPanel
import com.example.data.model.SoundIntensity
import com.example.data.remote.sync.AdminAccountPrepareResult
import com.example.data.remote.sync.AdminPasswordUpdateResult
import com.example.data.remote.sync.CloudBackend
import com.example.data.remote.sync.LiveFirestoreDiagnostics
import com.example.data.remote.sync.PendingSubmitItem
import com.example.data.remote.sync.RealtimeSyncCallbacks
import com.example.data.remote.sync.RemoteActivityAlert
import com.example.data.remote.sync.SessionCheckResult
import com.example.data.remote.sync.SyncUser
import com.example.util.security.AppLockGuard
import com.example.util.format.SarimFormat
import com.example.viewmodel.SarimDependencies
import com.example.viewmodel.SarimPlatform
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import java.io.File
import java.nio.file.Files
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeFormatSecurityAndHistoryTest {

  private class InMemoryPrefs(initial: UserPrefs) : AppPrefs {
    private val flow = MutableStateFlow(initial)
    override val prefsFlow: Flow<UserPrefs> = flow.asStateFlow()
    override suspend fun setLastSync(millis: Long) { flow.value = flow.value.copy(lastSyncMillis = millis) }
    override suspend fun cycleTheme(current: AppThemeMode) = Unit
    override suspend fun setHaptic(intensity: HapticIntensity) = Unit
    override suspend fun setSound(intensity: SoundIntensity) = Unit
    override suspend fun setFingerprintLock(enabled: Boolean) {
      flow.value = flow.value.copy(fingerprintLockEnabled = enabled)
    }
    override suspend fun setSavedEmail(email: String) { flow.value = flow.value.copy(savedEmail = email) }
    override suspend fun setOverviewPanel(panel: OverviewPanel) = Unit
    override suspend fun setOfflineMode(active: Boolean) { flow.value = flow.value.copy(offlineModeActive = active) }
    override suspend fun saveSnippets(list: List<String>) = Unit
    override suspend fun saveAccountSession(info: AccountSessionInfo) {
      flow.value = flow.value.copy(cachedSessionJson = info.toJson(), savedEmail = info.email)
    }
    override suspend fun readCachedAccountSession(): AccountSessionInfo? =
      AccountSessionInfo.fromJson(flow.value.cachedSessionJson)
    override suspend fun clearAccountSession() {
      flow.value = flow.value.copy(cachedSessionJson = "", offlineModeActive = false, sessionStartMillis = 0L)
    }
    override suspend fun setSessionStartMillis(millis: Long) { flow.value = flow.value.copy(sessionStartMillis = millis) }
    override suspend fun getSessionStartMillis(): Long = flow.value.sessionStartMillis
    override suspend fun setLastHandledYearCloseSignal(ts: Long) {
      flow.value = flow.value.copy(lastHandledYearCloseSignal = ts)
    }
    override suspend fun getLastHandledYearCloseSignal(): Long = flow.value.lastHandledYearCloseSignal
  }

  private class FakePlatform : SarimPlatform {
    override fun isNetworkConnected(): Boolean = true
    override fun startNetworkMonitor(callback: () -> Unit): AutoCloseable = AutoCloseable {}
    override fun setBackgroundSyncEnabled(enabled: Boolean) = Unit
    override fun showRemoteActivityNotifications(alerts: List<RemoteActivityAlert>) = Unit
    override fun notifyStatus(message: String) = Unit
    override fun notifyFailure(title: String, detail: String) = Unit
    override suspend fun currentLocationOrNull(): Pair<Double, Double>? = null
    override fun tapFeedback() = Unit
    override fun updateFeedbackSettings(haptic: HapticIntensity, sound: SoundIntensity) = Unit
    override fun release() = Unit
    override fun getFlag(key: String, default: Boolean): Boolean = default
    override fun setFlag(key: String, value: Boolean) = Unit
    override fun shareTextFile(fileName: String, mimeType: String, title: String, content: String): Boolean = false
  }

  private class FakeCloud(private val user: SyncUser?) : CloudBackend {
    override var onQuotaEvent: ((reads: Int, writes: Int) -> Unit)? = null
    override fun clearCachedWorkspace() = Unit
    override fun stopRealtimeListeners() = Unit
    override fun startRealtimeListeners(
      selfUid: String,
      wsUid: String,
      selfEmail: String,
      isAdmin: Boolean,
      isGated: Boolean,
      callbacks: RealtimeSyncCallbacks,
    ) = Unit
    override suspend fun checkUserApprovedAndLoadSession(user: SyncUser, isOnline: Boolean): SessionCheckResult =
      SessionCheckResult.OfflineFallback
    override suspend fun verifyCurrentUserPassword(password: String): Result<Unit> = Result.success(Unit)
    override suspend fun sendPasswordReset(email: String): Result<Unit> = Result.success(Unit)
    override suspend fun verifyPasswordResetCode(code: String): Result<String> = Result.success("")
    override suspend fun confirmPasswordReset(code: String, newPassword: String): Result<Unit> = Result.success(Unit)
    override suspend fun registerPushToken(): Result<Unit> = Result.success(Unit)
    override suspend fun removePushToken() = Unit
    override suspend fun prepareAdminAccount(
      email: String,
      password: String,
      name: String,
      roles: List<String>,
      wsUid: String,
    ): Result<AdminAccountPrepareResult> = Result.failure(UnsupportedOperationException())
    override suspend fun finalizeAdminAccount(
      uid: String,
      email: String,
      name: String,
      roles: List<String>,
      wsUid: String,
    ): Result<AppAccountEntity> = Result.failure(UnsupportedOperationException())
    override suspend fun fetchLiveDatabaseDiagnostics(wsUid: String): Result<LiveFirestoreDiagnostics> =
      Result.success(LiveFirestoreDiagnostics(emptyMap(), emptyMap()))
    override suspend fun adminUpdateRegisteredAccountPassword(
      context: Any,
      credentialManager: Any,
      targetAcct: AppAccountEntity,
      currentPassword: String,
      newPassword: String,
    ): AdminPasswordUpdateResult = AdminPasswordUpdateResult.Failure("Unsupported")
    override suspend fun adminUpdateAccountRoles(targetAcct: AppAccountEntity, nextRoles: List<String>, wsUid: String): Result<Unit> =
      Result.success(Unit)
    override suspend fun adminToggleAccountApproval(targetAcct: AppAccountEntity, newApproved: Boolean, wsUid: String): Result<Unit> =
      Result.success(Unit)
    override suspend fun adminRemoveAccount(targetAcct: AppAccountEntity, wsUid: String): Result<Unit> =
      Result.success(Unit)
    override fun currentSyncUser(): SyncUser? = user
    override suspend fun resolveWorkspaceRootUid(): String = user?.uid ?: ""
    override suspend fun pushCollectionBatch(collectionName: String, docs: List<Pair<String, Map<String, Any?>>>): Result<Int> =
      Result.success(0)
    override suspend fun pushSingletonDoc(collectionName: String, docId: String, data: Map<String, Any?>): Result<Unit> =
      Result.success(Unit)
    override suspend fun fetchSingletonDoc(collectionName: String, docId: String): Result<Map<String, Any>?> =
      Result.success(null)
    override suspend fun fetchCollectionDocs(collectionName: String): Result<List<Pair<String, Map<String, Any>>>> =
      Result.success(emptyList())
    override suspend fun fetchSingleCloudDoc(collection: String, docId: String): Result<Map<String, Any>?> =
      Result.success(null)
    override suspend fun commitCollectionChanges(
      collection: String,
      deleteIds: List<String>,
      writes: List<Map<String, Any?>>,
    ): Result<Int> = Result.success(0)
    override suspend fun pushDeletionTombstones(tombstones: List<DeletionTombstoneEntity>): Result<Int> = Result.success(0)
    override suspend fun purgeDeletionTombstones(): Result<Int> = Result.success(0)
    override suspend fun emitSyncUpdate(collections: Collection<String>) = Unit
    override suspend fun submitPendingBatch(
      items: List<PendingSubmitItem>,
      whoUid: String,
      whoName: String,
      whoEmail: String,
    ): Result<Int> = Result.success(0)
    override suspend fun loadWorkspaceAccounts(wsUid: String): Result<List<AppAccountEntity>> = Result.success(emptyList())
    override suspend fun fetchOwnPendingDocs(selfUid: String): Result<List<Pair<String, Map<String, Any>>>> =
      Result.success(emptyList())
    override suspend fun drainOutboxOp(
      op: NdappOutboxEntity,
      isGated: Boolean,
      whoUid: String,
      whoName: String,
      whoEmail: String,
      isEdit: Boolean,
    ): Result<Unit> = Result.success(Unit)
    override suspend fun discardApprovalsBatch(
      items: List<ApprovalRequestEntity>,
      deciderUid: String,
      deciderName: String,
    ): Result<Int> = Result.success(0)
    override suspend fun commitApprovalsBatch(
      items: List<ApprovalRequestEntity>,
      deciderUid: String,
      deciderName: String,
    ): Result<Int> = Result.success(0)
    override suspend fun deleteOwnPendingDoc(pendingId: String) = Unit
  }

  private fun repoFile(relative: String): File {
    var dir: File? = File("").absoluteFile
    while (dir != null) {
      val f = File(dir, relative)
      if (f.exists()) return f
      dir = dir.parentFile
    }
    throw AssertionError("Path not found: $relative")
  }

  private suspend fun awaitState(vm: SarimViewModel, predicate: (SarimUiState) -> Boolean): SarimUiState =
    withTimeout(5_000L) {
      while (!predicate(vm.uiState.value)) delay(20L)
      vm.uiState.value
    }

  @Test
  fun formatTimeAndDisplayTime_use12HourFormat() {
    val afternoon = Calendar.getInstance().apply {
      set(2026, Calendar.MAY, 12, 16, 7, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val midnight = Calendar.getInstance().apply {
      set(2026, Calendar.MAY, 12, 0, 5, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    assertEquals("04:07 PM", SarimFormat.formatTime(afternoon))
    assertEquals("04:07 PM", SarimFormat.formatClock(afternoon))
    assertEquals("12:05 AM", SarimFormat.formatTime(midnight))

    assertEquals("02:30 PM", SarimFormat.formatDisplayTime("14:30"))
    assertEquals("12:05 AM", SarimFormat.formatDisplayTime("00:05"))
    assertEquals("11:59 PM", SarimFormat.formatDisplayTime("23:59:10"))
    assertEquals("02:15 PM", SarimFormat.formatDisplayTime("2:15 pm"))
    assertEquals("04:07 PM", SarimFormat.formatDisplayTime("", afternoon))
  }

  @Test
  fun biometricLock_hasZeroGraceWindowOnColdStartAndBackgroundResume() = runBlocking {
    val dbFile = Files.createTempDirectory("sarim-lock-sec-test").resolve("db.sqlite").toFile()
    val db = Room.databaseBuilder<SarimDatabase>(name = dbFile.absolutePath)
      .setDriver(BundledSQLiteDriver())
      .setQueryCoroutineContext(Dispatchers.IO)
      .fallbackToDestructiveMigration(dropAllTables = true)
      .build()
    try {
      AppLockGuard.consumeIfSuppressed(System.currentTimeMillis() + 1_000_000L)
      val session = AccountSessionInfo(
        uid = "uid_admin",
        email = "admin@sarim.test",
        name = "Admin",
        roles = listOf("admin"),
        approved = true,
      )
      val prefs = InMemoryPrefs(
        UserPrefs(
          fingerprintLockEnabled = true,
          cachedSessionJson = session.toJson(),
          savedEmail = session.email,
        ),
      )
      val testUser = object : SyncUser {
        override val uid: String = "uid_admin"
        override val displayName: String = "Admin"
        override val email: String = "admin@sarim.test"
      }
      val cloud = FakeCloud(testUser)
      val vm = SarimViewModel(SarimDependencies(db.dao(), prefs, cloud, FakePlatform()))

      // Wait for prefs emission so fingerprintLockEnabled = true is in uiState before dismissing splash
      awaitState(vm) { it.prefs.fingerprintLockEnabled }
      // Even if the app was backgrounded 1 second ago, cold start must STILL lock.
      vm.offerLastBackgrounded(System.currentTimeMillis() - 1_000L)
      vm.dismissSplash()
      val unlockedSplash = awaitState(vm) { !it.showSplash }
      assertTrue(unlockedSplash.isAuthenticated)
      assertTrue("Cold start must enforce biometric lock without grace bypass", unlockedSplash.isLockedByFingerprint)

      vm.unlockFingerprint()
      assertFalse(vm.uiState.value.isLockedByFingerprint)

      // Leaving the app without AppLockGuard must immediately lock and remain locked upon resume.
      vm.onAppBackgrounded(isChangingConfigurations = false)
      assertTrue("App must lock immediately upon entering background", vm.uiState.value.isLockedByFingerprint)
      vm.onAppResumed()
      assertTrue("App must stay locked after resuming from background", vm.uiState.value.isLockedByFingerprint)

      // Explicit in-app picker/share exemption still works when active.
      vm.unlockFingerprint()
      AppLockGuard.suppressFor(30_000L)
      vm.onAppBackgrounded(isChangingConfigurations = false)
      assertFalse(vm.uiState.value.isLockedByFingerprint)
      vm.onAppResumed()
      assertFalse(vm.uiState.value.isLockedByFingerprint)
    } finally {
      AppLockGuard.consumeIfSuppressed(System.currentTimeMillis() + 1_000_000L)
      db.close()
    }
  }

  @Test
  fun screenshotsAllowedAndBiometricHardeningContractsHold() {
    val mainActivity = repoFile("app/src/main/java/com/example/MainActivity.kt").readText()
    assertTrue("MainActivity should explicitly clear FLAG_SECURE", mainActivity.contains("clearFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
    assertFalse("MainActivity must not set FLAG_SECURE so screenshots stay enabled", mainActivity.contains("addFlags(WindowManager.LayoutParams.FLAG_SECURE)"))

    val hooks = repoFile("app/src/main/java/com/example/ui/components/AndroidPlatformUiHooks.kt").readText()
    assertFalse("Biometric unlock must fail closed when UNAVAILABLE", hooks.contains("UNAVAILABLE -> currentOnUnlocked()"))

    val appUnlock = repoFile("app/src/main/java/com/example/platform/AppUnlock.kt").readText()
    assertFalse("AppUnlock must not use weak biometrics", appUnlock.contains("BIOMETRIC_WEAK"))
    assertTrue("AppUnlock must require strong biometrics", appUnlock.contains("BIOMETRIC_STRONG"))
    assertTrue("AppUnlock must bind CryptoObject verification", appUnlock.contains("BiometricPrompt.CryptoObject"))
    assertTrue("AppUnlock must require explicit confirmation", appUnlock.contains("setConfirmationRequired(true)"))
  }

  @Test
  fun everyHistoryRecordDisplayPassesCreationTime() {
    val uiDir = repoFile("shared/src/commonMain/kotlin/com/example/ui")
    val kotlinFiles = uiDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    val missing = mutableListOf<String>()
    for (file in kotlinFiles) {
      val src = file.readText()
      var from = 0
      while (true) {
        val start = src.indexOf("HistoryRecordDisplay(", from)
        if (start < 0) break
        var i = start + "HistoryRecordDisplay(".length
        var depth = 1
        while (i < src.length && depth > 0) {
          when (src[i]) {
            '(' -> depth++
            ')' -> depth--
          }
          i++
        }
        val call = src.substring(start, i)
        if (!Regex("""\bcreatedTimeText\s*=""").containsMatchIn(call)) {
          missing += "${file.name}: ${call.take(120)}"
        }
        from = i
      }
    }
    assertTrue("All HistoryRecordDisplay calls should pass createdTimeText, missing:\n${missing.joinToString("\n")}", missing.isEmpty())
  }
}
