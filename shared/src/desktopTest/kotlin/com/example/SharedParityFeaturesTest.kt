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
import com.example.data.model.StandaloneScreen
import com.example.data.remote.sync.AdminAccountPrepareResult
import com.example.data.remote.sync.AdminPasswordUpdateResult
import com.example.data.remote.sync.CloudBackend
import com.example.data.remote.sync.LiveFirestoreDiagnostics
import com.example.data.remote.notifications.NotificationTarget
import com.example.data.remote.sync.PendingSubmitItem
import com.example.data.remote.sync.RealtimeSyncCallbacks
import com.example.data.remote.sync.RemoteActivityAlert
import com.example.data.remote.notifications.SarimPushNotifierClient
import com.example.data.remote.sync.SessionCheckResult
import com.example.data.remote.sync.SyncUser
import com.example.util.pdf.InvoiceLayoutSpec
import com.example.util.pdf.InvoiceLine
import com.example.util.feedback.SarimBatchedActionNotification
import com.example.util.feedback.SarimOwnActionBatcher
import com.example.util.SarimProductionCaptions
import com.example.viewmodel.SarimDependencies
import com.example.viewmodel.SarimPlatform
import com.example.viewmodel.SarimViewModel
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedParityFeaturesTest {

  @Test
  fun pushNotifierRetriesOn403AndEnforces15SecondThrottle() = runBlocking {
    var nowMs = 100_000L
    val recordedWaits = mutableListOf<Long>()
    val attempts = mutableListOf<Pair<String, String>>()
    val statuses = ArrayDeque(listOf(403, 403, 200, 200))

    val client = SarimPushNotifierClient(
      clockMs = { nowMs },
      sleepFn = { recordedWaits += it },
      postFn = { token, pid ->
        attempts += token to pid
        statuses.removeFirst()
      },
    )

    // Blank pendingId is a no-op
    client.notifyAdmins({ "tok" }, "   ")
    assertTrue(attempts.isEmpty())

    // Retries 403 -> 403 -> 200 with 3s and 8s waits
    client.notifyAdmins({ "tok1" }, "sales__s1")
    assertEquals(3, attempts.size)
    assertEquals(listOf(3_000L, 8_000L), recordedWaits)

    // Throttled within 15s window
    nowMs += 5_000L
    client.notifyAdmins({ "tok2" }, "sales__s2")
    assertEquals(3, attempts.size)

    // Allowed after 15s
    nowMs += 11_000L
    client.notifyAdmins({ "tok3" }, "sales__s3")
    assertEquals(4, attempts.size)
    assertEquals("tok3" to "sales__s3", attempts.last())
  }

  @Test
  fun ownActionBatcherEnforcesStartupMuteDedupeBatchingAndBurstLimit() {
    var nowMs = 1_000L
    val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
    val batches = mutableListOf<SarimBatchedActionNotification>()

    val batcher = SarimOwnActionBatcher(
      clockMs = { nowMs },
      scheduleFlush = { delayMs, flushFn ->
        scheduled += delayMs to flushFn
        AutoCloseable {}
      },
      onFlush = { batches += it },
    )

    // Muted during startup quiet window (< 4_000ms)
    nowMs = 2_500L
    batcher.notifyStatus("Sale saved")
    assertTrue(scheduled.isEmpty())

    // Beyond startup window: two distinct actions batch into one notification, duplicate dropped
    nowMs = 6_000L
    batcher.notifyStatus("Sale recorded")
    batcher.notifyStatus("Sale recorded") // deduped within 15s
    batcher.notifyStatus("Payment added", NotificationTarget("view", "tab:payments"))
    assertEquals(2, scheduled.size)
    scheduled.last().second.invoke()
    assertEquals(1, batches.size)
    assertEquals(2, batches[0].items.size)
    assertEquals("2 workspace actions completed", batches[0].title)
    assertNull(batches[0].singleTarget)

    // Burst limit: max 4 notifications per 30s window
    for (i in 1..5) {
      nowMs += 1_000L
      batcher.notifyStatus("Expense #$i saved")
      batcher.flush()
    }
    // 1 initial batch + 3 within burst window = 4 total; 5th suppressed
    assertEquals(4, batches.size)

    // Allowed again after 30s window passes
    nowMs += 35_000L
    batcher.notifyStatus("Ledger updated")
    batcher.flush()
    assertEquals(5, batches.size)
    assertEquals(NotificationTarget("view", "daily-ledger"), batches.last().singleTarget)
  }

  @Test
  fun invoiceLayoutSpecAndProductionCardStyleComputeDeterministicMetrics() {
    assertEquals(0.5f, InvoiceLayoutSpec.computeDialProgress(1000.0, 1000.0, 1000.0), 0.001f)
    assertEquals(1.0f, InvoiceLayoutSpec.computeDialProgress(0.0, 0.0, 0.0), 0.001f)

    val rows = InvoiceLayoutSpec.buildRows(
      previousBalance = "Rs 500",
      lines = listOf(InvoiceLine("Sale", "5 kg", "Rs 1,000", incoming = false)),
      totalLines = listOf(InvoiceLine("Received", "", "Rs 600", incoming = true)),
    )
    assertEquals(3, rows.size)
    assertEquals(InvoiceLayoutSpec.RowKind.PREVIOUS, rows[0].kind)
    assertEquals(InvoiceLayoutSpec.RowKind.NORMAL, rows[1].kind)
    assertEquals(InvoiceLayoutSpec.RowKind.TOTAL, rows[2].kind)

    val startPt = InvoiceLayoutSpec.dialMarkerPoint(0f)
    val endPt = InvoiceLayoutSpec.dialMarkerPoint(1f)
    assertEquals(26f, startPt.x, 0.05f)
    assertEquals(274f, endPt.x, 0.05f)

    val cardMetrics = SarimProductionCaptions.CardStyle.computeMetrics(2000, 1000)
    assertEquals(1280, cardMetrics.targetW)
    assertEquals(640, cardMetrics.targetH)
    val bandWithTotal = SarimProductionCaptions.CardStyle.computeBandHeight(cardMetrics, 1, 32, 40, hasTotal = true)
    val bandWithoutTotal = SarimProductionCaptions.CardStyle.computeBandHeight(cardMetrics, 1, 32, 40, hasTotal = false)
    assertTrue(bandWithTotal > bandWithoutTotal)
  }

  @Test
  fun lockedWorkerAccountCanOpenSoundHapticsAndSettingsInViewModel() = runBlocking {
    val dbFile = Files.createTempDirectory("sarim-locked-nav").resolve("db.sqlite").toFile()
    val db = Room.databaseBuilder<SarimDatabase>(name = dbFile.absolutePath)
      .setDriver(BundledSQLiteDriver())
      .setQueryCoroutineContext(Dispatchers.IO)
      .fallbackToDestructiveMigration(dropAllTables = true)
      .build()
    try {
      val session = AccountSessionInfo(
        uid = "u_sales_worker",
        email = "worker@sarim.test",
        name = "Worker",
        roles = listOf("sales"),
        ownerUid = "u_admin",
        approved = true,
      )
      val prefsFlow = MutableStateFlow(UserPrefs(cachedSessionJson = session.toJson()))
      val prefs = object : AppPrefs {
        override val prefsFlow: Flow<UserPrefs> = prefsFlow.asStateFlow()
        override suspend fun setLastSync(millis: Long) = Unit
        override suspend fun cycleTheme(current: AppThemeMode) = Unit
        override suspend fun setHaptic(intensity: HapticIntensity) = Unit
        override suspend fun setSound(intensity: SoundIntensity) = Unit
        override suspend fun setFingerprintLock(enabled: Boolean) = Unit
        override suspend fun setSavedEmail(email: String) = Unit
        override suspend fun setOverviewPanel(panel: OverviewPanel) = Unit
        override suspend fun setOfflineMode(active: Boolean) = Unit
        override suspend fun saveSnippets(list: List<String>) = Unit
        override suspend fun saveAccountSession(info: AccountSessionInfo) {
          prefsFlow.value = prefsFlow.value.copy(cachedSessionJson = info.toJson())
        }
        override suspend fun readCachedAccountSession() = AccountSessionInfo.fromJson(prefsFlow.value.cachedSessionJson)
        override suspend fun clearAccountSession() = Unit
        override suspend fun setSessionStartMillis(millis: Long) = Unit
        override suspend fun getSessionStartMillis() = 0L
        override suspend fun setLastHandledYearCloseSignal(ts: Long) = Unit
        override suspend fun getLastHandledYearCloseSignal() = 0L
      }
      val platform = object : SarimPlatform {
        override fun isNetworkConnected() = false
        override fun startNetworkMonitor(callback: () -> Unit) = AutoCloseable {}
        override fun setBackgroundSyncEnabled(enabled: Boolean) = Unit
        override fun showRemoteActivityNotifications(alerts: List<RemoteActivityAlert>) = Unit
        override fun notifyStatus(message: String) = Unit
        override fun notifyFailure(title: String, detail: String) = Unit
        override suspend fun currentLocationOrNull(): Pair<Double, Double>? = null
        override fun tapFeedback() = Unit
        override fun updateFeedbackSettings(haptic: HapticIntensity, sound: SoundIntensity) = Unit
        override fun release() = Unit
        override fun getFlag(key: String, default: Boolean) = default
        override fun setFlag(key: String, value: Boolean) = Unit
        override fun shareTextFile(fileName: String, mimeType: String, title: String, content: String) = false
      }
      val user = object : SyncUser {
        override val uid = "u_sales_worker"
        override val displayName = "Worker"
        override val email = "worker@sarim.test"
      }
      val cloud = object : CloudBackend {
        override var onQuotaEvent: ((Int, Int) -> Unit)? = null
        override fun currentSyncUser(): SyncUser = user
        override fun clearCachedWorkspace() = Unit
        override fun stopRealtimeListeners() = Unit
        override fun startRealtimeListeners(selfUid: String, wsUid: String, selfEmail: String, isAdmin: Boolean, isGated: Boolean, callbacks: RealtimeSyncCallbacks) = Unit
        override suspend fun checkUserApprovedAndLoadSession(user: SyncUser, isOnline: Boolean) = SessionCheckResult.Allowed(session)
        override suspend fun resolveWorkspaceRootUid() = "u_admin"
        override suspend fun pushCollectionBatch(collectionName: String, docs: List<Pair<String, Map<String, Any?>>>) = Result.success(0)
        override suspend fun pushSingletonDoc(collectionName: String, docId: String, data: Map<String, Any?>) = Result.success(Unit)
        override suspend fun fetchSingletonDoc(collectionName: String, docId: String) = Result.success(null)
        override suspend fun fetchCollectionDocs(collectionName: String) = Result.success(emptyList<Pair<String, Map<String, Any>>>())
        override suspend fun fetchSingleCloudDoc(collection: String, docId: String) = Result.success(null)
        override suspend fun commitCollectionChanges(collection: String, deleteIds: List<String>, writes: List<Map<String, Any?>>) = Result.success(0)
        override suspend fun pushDeletionTombstones(tombstones: List<DeletionTombstoneEntity>) = Result.success(0)
        override suspend fun purgeDeletionTombstones() = Result.success(0)
        override suspend fun emitSyncUpdate(collections: Collection<String>) = Unit
        override suspend fun submitPendingBatch(items: List<PendingSubmitItem>, whoUid: String, whoName: String, whoEmail: String) = Result.success(0)
        override suspend fun loadWorkspaceAccounts(wsUid: String) = Result.success(emptyList<AppAccountEntity>())
        override suspend fun fetchOwnPendingDocs(selfUid: String) = Result.success(emptyList<Pair<String, Map<String, Any>>>())
        override suspend fun drainOutboxOp(op: NdappOutboxEntity, isGated: Boolean, whoUid: String, whoName: String, whoEmail: String, isEdit: Boolean) = Result.success(Unit)
        override suspend fun discardApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String) = Result.success(0)
        override suspend fun commitApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String) = Result.success(0)
        override suspend fun deleteOwnPendingDoc(pendingId: String) = Unit
        override suspend fun verifyCurrentUserPassword(password: String) = Result.success(Unit)
        override suspend fun sendPasswordReset(email: String) = Result.success(Unit)
        override suspend fun verifyPasswordResetCode(code: String) = Result.success("")
        override suspend fun confirmPasswordReset(code: String, newPassword: String) = Result.success(Unit)
        override suspend fun registerPushToken() = Result.success(Unit)
        override suspend fun removePushToken() = Unit
        override suspend fun prepareAdminAccount(email: String, password: String, name: String, roles: List<String>, wsUid: String) = Result.failure<AdminAccountPrepareResult>(IllegalStateException())
        override suspend fun finalizeAdminAccount(uid: String, email: String, name: String, roles: List<String>, wsUid: String) = Result.failure<AppAccountEntity>(IllegalStateException())
        override suspend fun fetchLiveDatabaseDiagnostics(wsUid: String) = Result.success(LiveFirestoreDiagnostics(emptyMap(), emptyMap()))
        override suspend fun adminUpdateRegisteredAccountPassword(context: Any, credentialManager: Any, targetAcct: AppAccountEntity, currentPassword: String, newPassword: String) = AdminPasswordUpdateResult.Updated
        override suspend fun adminUpdateAccountRoles(targetAcct: AppAccountEntity, nextRoles: List<String>, wsUid: String) = Result.success(Unit)
        override suspend fun adminToggleAccountApproval(targetAcct: AppAccountEntity, newApproved: Boolean, wsUid: String) = Result.success(Unit)
        override suspend fun adminRemoveAccount(targetAcct: AppAccountEntity, wsUid: String) = Result.success(Unit)
      }

      val vm = SarimViewModel(SarimDependencies(db.dao(), prefs, cloud, platform))
      vm.dismissSplash()
      withTimeout(3_000L) {
        while (!vm.uiState.value.isAuthenticated || vm.uiState.value.showSplash) delay(20L)
      }
      assertTrue(vm.uiState.value.isLockedAccount)

      vm.openStandalone(StandaloneScreen.SoundHaptics)
      assertEquals(StandaloneScreen.SoundHaptics, vm.uiState.value.activeStandalone)

      vm.openStandalone(StandaloneScreen.Settings)
      assertEquals(StandaloneScreen.Settings, vm.uiState.value.activeStandalone)

      // Admin-only screen remains blocked
      vm.openStandalone(StandaloneScreen.AppAccounts)
      assertFalse(vm.uiState.value.activeStandalone is StandaloneScreen.AppAccounts)
    } finally {
      db.close()
    }
  }
}
