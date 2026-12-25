package com.example

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.example.data.local.AppAccountEntity
import com.example.data.local.prefs.AppPrefs
import com.example.data.local.ApprovalRequestEntity
import com.example.data.local.CustomerEntity
import com.example.data.local.DeletionTombstoneEntity
import com.example.data.local.NdappOutboxEntity
import com.example.data.local.SarimDatabase
import com.example.data.local.PaymentEntityRecord
import com.example.data.local.RawMaterialEntity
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
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.data.remote.sync.SessionCheckResult
import com.example.data.remote.sync.SyncUser
import com.example.data.repository.SarimSyncAndBackupRepository
import com.example.viewmodel.SarimDependencies
import com.example.viewmodel.SarimPlatform
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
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
import java.nio.file.Files

class AuthSessionAndSyncFreshnessTest {

  private class InMemoryPrefs(initial: UserPrefs = UserPrefs()) : AppPrefs {
    private val flow = MutableStateFlow(initial)
    override val prefsFlow: Flow<UserPrefs> = flow.asStateFlow()

    override suspend fun setLastSync(millis: Long) {
      flow.value = flow.value.copy(lastSyncMillis = millis)
    }
    override suspend fun cycleTheme(current: AppThemeMode) = Unit
    override suspend fun setHaptic(intensity: HapticIntensity) = Unit
    override suspend fun setSound(intensity: SoundIntensity) = Unit
    override suspend fun setFingerprintLock(enabled: Boolean) {
      flow.value = flow.value.copy(fingerprintLockEnabled = enabled)
    }
    override suspend fun setSavedEmail(email: String) {
      flow.value = flow.value.copy(savedEmail = email)
    }
    override suspend fun setOverviewPanel(panel: OverviewPanel) = Unit
    override suspend fun setOfflineMode(active: Boolean) {
      flow.value = flow.value.copy(offlineModeActive = active)
    }
    override suspend fun saveSnippets(list: List<String>) = Unit
    override suspend fun saveAccountSession(info: AccountSessionInfo) {
      flow.value = flow.value.copy(cachedSessionJson = info.toJson(), savedEmail = info.email)
    }
    override suspend fun readCachedAccountSession(): AccountSessionInfo? =
      AccountSessionInfo.fromJson(flow.value.cachedSessionJson)
    override suspend fun clearAccountSession() {
      flow.value = flow.value.copy(cachedSessionJson = "", offlineModeActive = false, sessionStartMillis = 0L)
    }
    override suspend fun setSessionStartMillis(millis: Long) {
      flow.value = flow.value.copy(sessionStartMillis = millis)
    }
    override suspend fun getSessionStartMillis(): Long = flow.value.sessionStartMillis
    override suspend fun setLastHandledYearCloseSignal(ts: Long) {
      flow.value = flow.value.copy(lastHandledYearCloseSignal = ts)
    }
    override suspend fun getLastHandledYearCloseSignal(): Long = flow.value.lastHandledYearCloseSignal
  }

  private class FakePlatform(var online: Boolean = true) : SarimPlatform {
    override fun isNetworkConnected(): Boolean = online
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

  private open class FakeCloud(
    var user: SyncUser? = null,
    var sessionResult: SessionCheckResult = SessionCheckResult.OfflineFallback,
  ) : CloudBackend {
    override var onQuotaEvent: ((reads: Int, writes: Int) -> Unit)? = null
    var realtimeStartCount = 0

    override fun clearCachedWorkspace() = Unit
    override fun stopRealtimeListeners() = Unit
    override fun startRealtimeListeners(
      selfUid: String,
      wsUid: String,
      selfEmail: String,
      isAdmin: Boolean,
      isGated: Boolean,
      callbacks: RealtimeSyncCallbacks,
    ) {
      realtimeStartCount++
    }
    override suspend fun checkUserApprovedAndLoadSession(user: SyncUser, isOnline: Boolean): SessionCheckResult = sessionResult
    override suspend fun verifyCurrentUserPassword(password: String): Result<Unit> = Result.success(Unit)
    override suspend fun sendPasswordReset(email: String): Result<Unit> = Result.success(Unit)
    override suspend fun verifyPasswordResetCode(code: String): Result<String> = Result.success("user@example.com")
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
      Result.success(docs.size)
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

  private fun openTestDb(prefix: String): SarimDatabase {
    val dbFile = Files.createTempDirectory(prefix).resolve("db.sqlite").toFile()
    return Room.databaseBuilder<SarimDatabase>(name = dbFile.absolutePath)
      .setDriver(BundledSQLiteDriver())
      .setQueryCoroutineContext(Dispatchers.IO)
      .fallbackToDestructiveMigration(dropAllTables = true)
      .build()
  }

  private suspend fun awaitCondition(vm: SarimViewModel, predicate: (SarimUiState) -> Boolean): SarimUiState =
    withTimeout(5_000L) {
      while (!predicate(vm.uiState.value)) {
        delay(20L)
      }
      vm.uiState.value
    }

  @Test
  fun compulsoryInitialLogin_blocksUnauthenticatedAndOfflineBypass() = runBlocking {
    val db = openTestDb("sarim-auth-test-1")
    try {
      val dao = db.dao()
      val prefs = InMemoryPrefs(UserPrefs(offlineModeActive = true))
      val platform = FakePlatform(online = false)
      val cloud = FakeCloud(user = null)
      val vm = SarimViewModel(SarimDependencies(dao, prefs, cloud, platform))

      vm.dismissSplash()
      val afterSplash = awaitCondition(vm) { !it.showSplash }
      assertFalse(afterSplash.isAuthenticated)

      vm.enterOfflineSession("bypass@example.com")
      val afterAttempt = awaitCondition(vm) { !it.authErrorMessage.isNullOrBlank() }
      assertFalse(afterAttempt.isAuthenticated)
      assertTrue(afterAttempt.authErrorMessage!!.contains("Initial login"))
    } finally {
      db.close()
    }
  }

  @Test
  fun cachedSessionAllowsOfflineEntryOnlyForPriorApprovedLoginAndClearedOnLogout() = runBlocking {
    val db = openTestDb("sarim-auth-test-2")
    try {
      val dao = db.dao()
      val validSession = AccountSessionInfo(
        uid = "u_admin_1",
        email = "admin@sarim.test",
        name = "Admin",
        roles = listOf("admin"),
        approved = true,
      )
      val prefs = InMemoryPrefs(UserPrefs(cachedSessionJson = validSession.toJson()))
      val platform = FakePlatform(online = false)
      val cloud = FakeCloud(user = null)
      val vm = SarimViewModel(SarimDependencies(dao, prefs, cloud, platform))

      vm.dismissSplash()
      val offlineEntered = awaitCondition(vm) { !it.showSplash && it.isAuthenticated }
      assertTrue(offlineEntered.isOfflineSession)
      assertEquals("u_admin_1", offlineEntered.currentUid)

      var signedOutCalled = false
      vm.logout { signedOutCalled = true }
      val dialogState = awaitCondition(vm) { it.activeDialog != null }
      dialogState.activeDialog!!.onConfirm("")
      val afterLogout = awaitCondition(vm) { !it.isAuthenticated }
      assertTrue(signedOutCalled)
      assertFalse(afterLogout.isOfflineSession)
      assertEquals(null, prefs.readCachedAccountSession())
    } finally {
      db.close()
    }
  }

  @Test
  fun logoutDialogAppearsImmediatelyWithoutWaitingForNetworkSync() = runBlocking {
    val db = openTestDb("sarim-logout-fast-test")
    try {
      val dao = db.dao()
      val validSession = AccountSessionInfo(
        uid = "u_admin_fast",
        email = "admin@sarim.test",
        name = "Admin Fast",
        roles = listOf("admin"),
        approved = true,
      )
      val prefs = InMemoryPrefs(UserPrefs(cachedSessionJson = validSession.toJson()))
      val platform = FakePlatform(online = true)
      val fakeUser = object : SyncUser {
        override val uid: String = "u_admin_fast"
        override val displayName: String = "Admin Fast"
        override val email: String = "admin@sarim.test"
      }
      val cloud = object : FakeCloud(
        user = fakeUser,
        sessionResult = SessionCheckResult.Allowed(validSession),
      ) {
        override suspend fun fetchCollectionDocs(collectionName: String): Result<List<Pair<String, Map<String, Any>>>> {
          delay(15_000L)
          return Result.success(emptyList())
        }
      }
      val vm = SarimViewModel(SarimDependencies(dao, prefs, cloud, platform))
      vm.dismissSplash()
      awaitCondition(vm) { !it.showSplash && it.isAuthenticated && !it.isOfflineSession }

      vm.logout {}
      val dialogNow = vm.uiState.value.activeDialog
      assertEquals("Logout", dialogNow?.title)
    } finally {
      db.close()
    }
  }

  @Test
  fun fullPullSnapshotPrunesDeletedInventoryCustomersClientsAndEntitiesFromRoom() = runBlocking {
    val db = openTestDb("sarim-prune-test")
    try {
      val dao = db.dao()
      val prefs = InMemoryPrefs()
      val cloud = FakeCloud()
      val repo = SarimSyncAndBackupRepository(dao, cloud, prefs)

      dao.upsertRawMaterial(RawMaterialEntity(id = "mat_keep", name = "Keep Mat", syncPending = false))
      dao.upsertRawMaterial(RawMaterialEntity(id = "mat_stale", name = "Stale Mat", syncPending = false))
      dao.upsertRawMaterial(RawMaterialEntity(id = "mat_pending", name = "Pending Mat", syncPending = true))

      dao.upsertCustomer(CustomerEntity(id = "cust_keep", name = "Keep Cust", isRepCustomer = false, syncPending = false))
      dao.upsertCustomer(CustomerEntity(id = "cust_stale", name = "Stale Cust", isRepCustomer = false, syncPending = false))
      dao.upsertCustomer(CustomerEntity(id = "rep_stale", name = "Stale Client", isRepCustomer = true, syncPending = false))

      dao.upsertPaymentEntity(PaymentEntityRecord(id = "ent_keep", name = "Keep Bank", syncPending = false))
      dao.upsertPaymentEntity(PaymentEntityRecord(id = "ent_stale", name = "Stale Bank", syncPending = false))

      repo.applyRemoteRecordSnapshot(
        collection = SarimFirestoreSchema.COL_INVENTORY,
        docs = listOf(
          "mat_keep" to mapOf(
            "id" to "mat_keep",
            "name" to "Keep Mat",
            "quantity" to 10.0,
            "cost" to 100.0,
            "isPurchaseLot" to false,
            "updatedAt" to 2_000L,
          ),
        ),
        removedIds = emptyList(),
        isFullPull = true,
      )
      repo.applyRemoteRecordSnapshot(
        collection = SarimFirestoreSchema.COL_CUSTOMERS,
        docs = listOf(
          "cust_keep" to mapOf(
            "id" to "cust_keep",
            "name" to "Keep Cust",
            "updatedAt" to 2_000L,
          ),
        ),
        removedIds = emptyList(),
        isFullPull = true,
      )
      repo.applyRemoteRecordSnapshot(
        collection = SarimFirestoreSchema.COL_CLIENTS,
        docs = emptyList(),
        removedIds = emptyList(),
        isFullPull = true,
      )
      repo.applyRemoteRecordSnapshot(
        collection = SarimFirestoreSchema.COL_ENTITIES,
        docs = listOf(
          "ent_keep" to mapOf(
            "id" to "ent_keep",
            "name" to "Keep Bank",
            "type" to "payee",
            "updatedAt" to 2_000L,
          ),
        ),
        removedIds = emptyList(),
        isFullPull = true,
      )

      assertEquals(setOf("mat_keep", "mat_pending"), dao.getAllRawMaterials().map { it.id }.toSet())
      assertEquals(listOf("cust_keep"), dao.getAllCustomers().map { it.id })
      assertEquals(listOf("ent_keep"), dao.getAllPaymentEntities().map { it.id })
    } finally {
      db.close()
    }
  }
}
