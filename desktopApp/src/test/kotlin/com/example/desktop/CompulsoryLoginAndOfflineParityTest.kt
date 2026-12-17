package com.example.desktop

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.CreationExtras
import kotlin.reflect.KClass
import com.example.data.local.AppAccountEntity
import com.example.data.local.ApprovalRequestEntity
import com.example.data.local.DeletionTombstoneEntity
import com.example.data.local.DesktopDatabase
import com.example.data.local.NdappOutboxEntity
import com.example.data.model.AccountSessionInfo
import com.example.data.remote.AdminAccountPrepareResult
import com.example.data.remote.AdminPasswordUpdateResult
import com.example.data.remote.CloudBackend
import com.example.data.remote.LiveFirestoreDiagnostics
import com.example.data.remote.PendingSubmitItem
import com.example.data.remote.RealtimeSyncCallbacks
import com.example.data.remote.SessionCheckResult
import com.example.data.remote.SyncUser
import com.example.viewmodel.SarimDependencies
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CompulsoryLoginAndOfflineParityTest {

  private val mainDispatcher = UnconfinedTestDispatcher()
  private lateinit var store: ViewModelStore

  @BeforeTest
  fun setUp() {
    Dispatchers.setMain(mainDispatcher)
    store = ViewModelStore()
  }

  @AfterTest
  fun tearDown() {
    store.clear()
    Dispatchers.resetMain()
  }

  private class FakeCloudBackend(
    var user: SyncUser? = null,
    var checkHandler: suspend (SyncUser, Boolean) -> SessionCheckResult = { _, _ -> SessionCheckResult.OfflineFallback },
  ) : CloudBackend {
    override var onQuotaEvent: ((reads: Int, writes: Int) -> Unit)? = null
    var startRealtimeCalls = 0
    var stopRealtimeCalls = 0
    val drainedOutbox = mutableListOf<NdappOutboxEntity>()

    override fun currentSyncUser(): SyncUser? = user
    override fun clearCachedWorkspace() {}
    override fun stopRealtimeListeners() {
      stopRealtimeCalls++
    }

    override fun startRealtimeListeners(
      selfUid: String,
      wsUid: String,
      selfEmail: String,
      isAdmin: Boolean,
      isGated: Boolean,
      callbacks: RealtimeSyncCallbacks,
    ) {
      startRealtimeCalls++
    }

    override suspend fun checkUserApprovedAndLoadSession(user: SyncUser, isOnline: Boolean): SessionCheckResult =
      checkHandler(user, isOnline)

    override suspend fun resolveWorkspaceRootUid(): String = user?.uid ?: "u1"
    override suspend fun pushCollectionBatch(collectionName: String, docs: List<Pair<String, Map<String, Any?>>>) = Result.success(0)
    override suspend fun pushSingletonDoc(collectionName: String, docId: String, data: Map<String, Any?>) = Result.success(Unit)
    override suspend fun fetchSingletonDoc(collectionName: String, docId: String): Result<Map<String, Any>?> = Result.success(null)
    override suspend fun fetchCollectionDocs(collectionName: String): Result<List<Pair<String, Map<String, Any>>>> = Result.success(emptyList())
    override suspend fun fetchSingleCloudDoc(collection: String, docId: String): Result<Map<String, Any>?> = Result.success(null)
    override suspend fun commitCollectionChanges(collection: String, deleteIds: List<String>, writes: List<Map<String, Any?>>) = Result.success(0)
    override suspend fun pushDeletionTombstones(tombstones: List<DeletionTombstoneEntity>) = Result.success(0)
    override suspend fun purgeDeletionTombstones() = Result.success(0)
    override suspend fun emitSyncUpdate(collections: Collection<String>) {}
    override suspend fun submitPendingBatch(items: List<PendingSubmitItem>, whoUid: String, whoName: String, whoEmail: String) = Result.success(0)
    override suspend fun loadWorkspaceAccounts(wsUid: String) = Result.success(emptyList<AppAccountEntity>())
    override suspend fun fetchOwnPendingDocs(selfUid: String) = Result.success(emptyList<Pair<String, Map<String, Any>>>())
    override suspend fun drainOutboxOp(
      op: NdappOutboxEntity,
      isGated: Boolean,
      whoUid: String,
      whoName: String,
      whoEmail: String,
      isEdit: Boolean,
    ): Result<Unit> {
      drainedOutbox += op
      return Result.success(Unit)
    }

    override suspend fun discardApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String) = Result.success(0)
    override suspend fun commitApprovalsBatch(items: List<ApprovalRequestEntity>, deciderUid: String, deciderName: String) = Result.success(0)
    override suspend fun deleteOwnPendingDoc(pendingId: String) {}
    override suspend fun verifyCurrentUserPassword(password: String) = Result.success(Unit)
    override suspend fun sendPasswordReset(email: String) = Result.success(Unit)
    override suspend fun verifyPasswordResetCode(code: String) = Result.success("user@example.com")
    override suspend fun confirmPasswordReset(code: String, newPassword: String) = Result.success(Unit)
    override suspend fun registerPushToken() = Result.success(Unit)
    override suspend fun removePushToken() {}
    override suspend fun prepareAdminAccount(email: String, password: String, name: String, roles: List<String>, wsUid: String) =
      Result.success(AdminAccountPrepareResult.Ready("u2", email, name, roles))

    override suspend fun finalizeAdminAccount(uid: String, email: String, name: String, roles: List<String>, wsUid: String) =
      Result.failure<AppAccountEntity>(IllegalStateException("unused"))

    override suspend fun fetchLiveDatabaseDiagnostics(wsUid: String) =
      Result.success(LiveFirestoreDiagnostics(emptyMap(), emptyMap()))

    override suspend fun adminUpdateRegisteredAccountPassword(
      context: Any,
      credentialManager: Any,
      targetAcct: AppAccountEntity,
      currentPassword: String,
      newPassword: String,
    ) = AdminPasswordUpdateResult.Updated

    override suspend fun adminUpdateAccountRoles(targetAcct: AppAccountEntity, nextRoles: List<String>, wsUid: String) = Result.success(Unit)
    override suspend fun adminToggleAccountApproval(targetAcct: AppAccountEntity, newApproved: Boolean, wsUid: String) = Result.success(Unit)
    override suspend fun adminRemoveAccount(targetAcct: AppAccountEntity, wsUid: String) = Result.success(Unit)
  }

  private fun createViewModel(
    online: () -> Boolean,
    cloud: FakeCloudBackend,
    prefsSetup: suspend (DesktopPrefs) -> Unit = {},
  ): Triple<SarimViewModel, DesktopPrefs, DesktopPlatform> = runBlocking {
    val home = Files.createTempDirectory("sarim-vm-test").toFile()
    val dao = DesktopDatabase.getInstance(home.resolve("test.sqlite")).dao()
    val prefs = DesktopPrefs(home)
    prefsSetup(prefs)
    val platform = DesktopPlatform(home = home, connectivityProbe = online)
    val vm = ViewModelProvider.create(
      store,
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras): T =
          SarimViewModel(SarimDependencies(dao = dao, prefs = prefs, cloud = cloud, platform = platform)) as T
      },
    )[SarimViewModel::class]
    Triple(vm, prefs, platform)
  }

  @Test
  fun compulsoryInitialLogin_blocksEntryWhenSignedOutEvenIfStaleOfflineFlagExists() = runBlocking {
    val cloud = FakeCloudBackend(user = null)
    val (vm, _, platform) = createViewModel(
      online = { false },
      cloud = cloud,
      prefsSetup = { it.setOfflineMode(true) },
    )

    vm.dismissSplash()
    kotlinx.coroutines.withTimeout(3000L) {
      while (vm.uiState.value.showSplash || vm.uiState.value.prefs.offlineModeActive) {
        kotlinx.coroutines.delay(20L)
      }
    }
    val st = vm.uiState.value
    assertFalse(st.showSplash)
    assertFalse(st.isAuthenticated, "Signed-out app must land on Login screen, never bypass into workspace")
    assertFalse(st.isOfflineSession)
    assertFalse(st.prefs.offlineModeActive, "Stale offlineModeActive flag must be cleared when signed out")
    platform.release()
  }

  @Test
  fun postLoginOfflineLaunch_allowsLocalWorkAndReconnectVerifiesAndSyncs() = runBlocking {
    var online = false
    val persistedUser = DesktopSyncUser(uid = "uid_dealer", displayName = "Dealer", email = "dealer@sarim.test")
    val cachedSession = AccountSessionInfo(
      uid = "uid_dealer",
      email = "dealer@sarim.test",
      name = "Dealer",
      roles = listOf("admin"),
      ownerUid = null,
      legacy = false,
      approved = true,
    )
    val cloud = FakeCloudBackend(
      user = persistedUser,
      checkHandler = { u, isOnline ->
        if (!isOnline) SessionCheckResult.OfflineFallback
        else SessionCheckResult.Allowed(cachedSession.copy(uid = u.uid))
      },
    )

    val (vm, _, platform) = createViewModel(
      online = { online },
      cloud = cloud,
      prefsSetup = { it.saveAccountSession(cachedSession) },
    )

    // Cold start offline with previously signed-in user
    vm.dismissSplash()
    vm.onFirebaseAuthChanged(persistedUser)
    kotlinx.coroutines.withTimeout(3000L) {
      while (vm.uiState.value.showSplash || !vm.uiState.value.isAuthenticated) {
        kotlinx.coroutines.delay(20L)
      }
    }

    val offlineState = vm.uiState.value
    assertTrue(offlineState.isAuthenticated, "Previously logged-in user must retain workspace access while offline")
    assertFalse(offlineState.isOfflineSession)
    assertFalse(offlineState.isOnline)
    assertEquals(0, cloud.startRealtimeCalls)

    // User creates a customer + cash sale while offline -> saves locally and queues into outbox
    vm.repository.saveCustomer(
      editingId = null,
      name = "Offline Customer",
      phone = "03001234567",
      address = "Main Bazaar",
      oldDebit = 0.0,
      customSalePrice = null,
      ledgerPage = "",
      photoUri = "",
      isRepCustomer = false,
      repName = "Direct",
    )
    vm.repository.saveSaleOrCollection(
      editingId = null,
      dateEpoch = System.currentTimeMillis(),
      mode = "SALE",
      customerName = "Offline Customer",
      newCustomerPhone = "03001234567",
      repName = "Direct",
      store = null,
      quantityKg = 10.0,
      costPerKg = 100.0,
      paymentType = "CASH",
      amountReceived = 1000.0,
      expiredQtyKg = 0.0,
      returnedQtyKg = 0.0,
      addToLedger = false,
      isRepSale = false,
      notes = "",
    )
    kotlinx.coroutines.withTimeout(3000L) {
      while (vm.uiState.value.customers.none { it.name == "Offline Customer" } || vm.uiState.value.pendingSyncCount < 1) {
        kotlinx.coroutines.delay(20L)
      }
    }
    val afterCreate = vm.uiState.value
    assertTrue(afterCreate.customers.any { it.name == "Offline Customer" })
    assertTrue(afterCreate.pendingSyncCount >= 1, "Offline write should enqueue into ndapp_outbox")

    // Internet reconnects -> resume / reconnect check verifies approval, starts realtime listeners, drains outbox
    online = true
    platform.refreshConnectivity()
    vm.onAppResumed()
    kotlinx.coroutines.withTimeout(3000L) {
      while (cloud.startRealtimeCalls < 1 || cloud.drainedOutbox.isEmpty()) {
        kotlinx.coroutines.delay(20L)
      }
    }

    val onlineState = vm.uiState.value
    assertTrue(onlineState.isOnline)
    assertEquals(1, cloud.startRealtimeCalls, "Reconnect should start realtime listeners for verified session")
    assertTrue(cloud.drainedOutbox.isNotEmpty(), "Pending offline writes must drain on reconnect")

    // Explicit sign-out returns to Login screen
    vm.onFirebaseAuthChanged(null)
    assertFalse(vm.uiState.value.isAuthenticated)
    platform.release()
  }
}
