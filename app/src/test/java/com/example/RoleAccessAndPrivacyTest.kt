package com.example

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.example.data.backup.IncomingBackup
import com.example.data.local.AppAccountEntity
import com.example.data.local.prefs.AppPrefs
import com.example.data.local.ApprovalRequestEntity
import com.example.data.local.DeletionTombstoneEntity
import com.example.data.local.FormulaEntity
import com.example.data.local.codec.JsonCodecs
import com.example.data.model.FormulaIngredient
import com.example.data.local.NdappOutboxEntity
import com.example.data.local.RawMaterialEntity
import com.example.data.local.StoreEntity
import com.example.data.local.prefs.UserPrefs
import com.example.data.model.AccountSessionInfo
import com.example.data.model.AppThemeMode
import com.example.data.model.HapticIntensity
import com.example.data.model.MainTab
import com.example.data.model.OverviewPanel
import com.example.data.model.RecycleBinScope
import com.example.data.model.SoundIntensity
import com.example.data.model.StandaloneScreen
import com.example.data.model.UserRole
import com.example.data.remote.sync.AdminAccountPrepareResult
import com.example.data.remote.sync.AdminPasswordUpdateResult
import com.example.data.remote.sync.CloudBackend
import com.example.data.remote.sync.LiveFirestoreDiagnostics
import com.example.data.remote.sync.PendingSubmitItem
import com.example.data.remote.sync.RealtimeSyncCallbacks
import com.example.data.remote.sync.RemoteActivityAlert
import com.example.data.remote.sync.SessionCheckResult
import com.example.data.remote.sync.SyncUser
import com.example.ui.screens.SettingsScreen
import com.example.ui.shell.SarimNavigationDrawerContent
import com.example.ui.tabs.FactoryTab
import com.example.ui.tabs.PaymentsTab
import com.example.ui.tabs.SalesTab
import com.example.ui.theme.SarimTheme
import com.example.viewmodel.SarimDependencies
import com.example.viewmodel.SarimPlatform
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RoleAccessAndPrivacyTest {

  @get:Rule
  val composeRule = createComposeRule()

  private val mainDispatcher = UnconfinedTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(mainDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun createViewModel(
    roles: List<String>,
    daoSetup: suspend (InMemorySarimDao) -> Unit = {},
  ): SarimViewModel = runBlocking {
    val dao = InMemorySarimDao()
    daoSetup(dao)
    val session = AccountSessionInfo(
      uid = "u_test",
      email = "test@sarim.test",
      name = "Tester",
      roles = roles,
      ownerUid = if ("admin" in roles) null else "u_admin",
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
      override val uid = "u_test"
      override val displayName = "Tester"
      override val email = "test@sarim.test"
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

    val vm = SarimViewModel(SarimDependencies(dao, prefs, cloud, platform))
    vm.dismissSplash()
    withTimeout(3_000L) {
      while (!vm.uiState.value.isAuthenticated || vm.uiState.value.showSplash) {
        delay(20L)
      }
    }
    vm
  }

  @Test
  fun settingsScreen_removesIconAttribution_andHidesAdminRowsForNonAdmins() {
    val repVm = createViewModel(listOf("rep"))
    composeRule.setContent {
      SarimTheme {
        SettingsScreen(state = repVm.uiState.value, viewModel = repVm)
      }
    }

    composeRule.onNodeWithText("Icons: Solar Icon Set by 480 Design (CC BY 4.0)").assertDoesNotExist()
    composeRule.onNodeWithTag("settings_backup_restore").assertDoesNotExist()
    composeRule.onNodeWithTag("settings_database_structure").assertDoesNotExist()
    composeRule.onNodeWithTag("settings_app_accounts").assertDoesNotExist()
    composeRule.onNodeWithTag("settings_store_manager").assertDoesNotExist()
    composeRule.onNodeWithTag("settings_close_financial_year").assertDoesNotExist()
    composeRule.onNodeWithTag("settings_zakat_calculator").assertDoesNotExist()
    composeRule.onNodeWithTag("settings_sync_data").assertExists()
    composeRule.onNodeWithTag("settings_recycle_bin").assertExists()
  }

  @Test
  fun settingsScreen_removesIconAttribution_andShowsAdminRowsForAdmin() {
    val adminVm = createViewModel(listOf("admin"))
    composeRule.setContent {
      SarimTheme {
        SettingsScreen(state = adminVm.uiState.value, viewModel = adminVm)
      }
    }

    composeRule.onNodeWithText("Icons: Solar Icon Set by 480 Design (CC BY 4.0)").assertDoesNotExist()
    composeRule.onNodeWithTag("settings_backup_restore").assertExists()
    composeRule.onNodeWithTag("settings_recycle_bin").assertExists()
    composeRule.onNodeWithTag("settings_database_structure").assertExists()
    composeRule.onNodeWithTag("settings_app_accounts").assertExists()
    composeRule.onNodeWithTag("settings_store_manager").assertExists()
    composeRule.onNodeWithTag("settings_close_financial_year").assertExists()
  }

  @Test
  fun navigationDrawer_hidesLogoutForNonAdmins_andShowsForAdmin() {
    val factoryState = SarimUiState(activeRoles = setOf(UserRole.FACTORY), activeTab = MainTab.FACTORY)
    composeRule.setContent {
      SarimTheme {
        SarimNavigationDrawerContent(
          state = factoryState,
          onSelectTab = {},
          onOpenRoute = {},
          onOpenStandalone = {},
          onLogout = {},
        )
      }
    }
    composeRule.onNodeWithTag("drawer_logout").assertDoesNotExist()
    composeRule.onNodeWithTag("drawer_settings").assertExists()
  }

  @Test
  fun navigationDrawer_showsLogoutForAdmin() {
    val adminState = SarimUiState(activeRoles = setOf(UserRole.ADMIN), activeTab = MainTab.OVERVIEW)
    composeRule.setContent {
      SarimTheme {
        SarimNavigationDrawerContent(
          state = adminState,
          onSelectTab = {},
          onOpenRoute = {},
          onOpenStandalone = {},
          onLogout = {},
        )
      }
    }
    composeRule.onNodeWithTag("drawer_logout").assertExists()
  }

  @Test
  fun factoryTab_hidesFormulaIngredientsAndCostsForNonAdminFactoryRole() {
    val mat = RawMaterialEntity(
      id = "mat_secret",
      name = "SecretAdditive",
      unitName = "Bag",
      conversionFactorKg = 25.0,
      stockKg = 100.0,
      avgCostPerKg = 500.0,
    )
    val formula = FormulaEntity(
      id = "form_1",
      name = "GoldMix",
      ingredientsJson = JsonCodecs.encodeIngredients(
        listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 10.0))
      ),
      additionalCostPerUnit = 50.0,
    )
    val store = StoreEntity(storeKey = "main", name = "MAIN", formulaId = formula.id, salePricePerKg = 350.0)
    val vm = createViewModel(listOf("factory")) { dao ->
      dao.upsertRawMaterial(mat)
      dao.upsertFormula(formula)
      dao.upsertStore(store)
    }
    runBlocking {
      withTimeout(3_000L) {
        while (vm.uiState.value.formulas.isEmpty() || vm.uiState.value.stores.isEmpty()) delay(20L)
      }
    }

    composeRule.setContent {
      SarimTheme {
        val state by vm.uiState.collectAsState()
        FactoryTab(state = state, viewModel = vm)
      }
    }
    composeRule.waitForIdle()

    composeRule.onNodeWithText("SecretAdditive", substring = true).assertDoesNotExist()
    composeRule.onNodeWithText("Total Cost", substring = true, ignoreCase = true).assertDoesNotExist()
    composeRule.onNodeWithText("Formula ingredients and cost details are hidden for your role.")
      .assertExists()
  }

  @Test
  fun factoryTab_showsFormulaIngredientsAndTotalCostForAdmin() {
    val mat = RawMaterialEntity(
      id = "mat_secret",
      name = "SecretAdditive",
      unitName = "Bag",
      conversionFactorKg = 25.0,
      stockKg = 100.0,
      avgCostPerKg = 500.0,
    )
    val formula = FormulaEntity(
      id = "form_1",
      name = "GoldMix",
      ingredientsJson = JsonCodecs.encodeIngredients(
        listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 10.0))
      ),
      additionalCostPerUnit = 50.0,
    )
    val store = StoreEntity(storeKey = "main", name = "MAIN", formulaId = formula.id, salePricePerKg = 350.0)
    val vm = createViewModel(listOf("admin")) { dao ->
      dao.upsertRawMaterial(mat)
      dao.upsertFormula(formula)
      dao.upsertStore(store)
    }
    runBlocking {
      withTimeout(3_000L) {
        while (vm.uiState.value.formulas.isEmpty() || vm.uiState.value.stores.isEmpty()) delay(20L)
      }
    }

    composeRule.setContent {
      SarimTheme {
        val state by vm.uiState.collectAsState()
        FactoryTab(state = state, viewModel = vm)
      }
    }
    composeRule.waitForIdle()

    assertTrue(
      composeRule.onAllNodesWithText("SecretAdditive", substring = true).fetchSemanticsNodes().isNotEmpty(),
    )
    assertTrue(
      composeRule.onAllNodesWithText("Total Cost", substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty(),
    )
  }

  @Test
  fun paymentsTab_showsAddEntityButtonForAdminInEntryCard() {
    val adminVm = createViewModel(listOf("admin"))
    composeRule.setContent {
      SarimTheme {
        PaymentsTab(state = adminVm.uiState.value, viewModel = adminVm)
      }
    }
    composeRule.onNodeWithTag("payments_add_entity_btn").assertIsDisplayed()
  }

  @Test
  fun salesTab_showsAddCustomerButtonForAdminInEntryCard() {
    val adminVm = createViewModel(listOf("admin"))
    composeRule.setContent {
      SarimTheme {
        SalesTab(state = adminVm.uiState.value, viewModel = adminVm)
      }
    }
    composeRule.onNodeWithTag("sales_add_customer_btn").assertIsDisplayed()
  }

  @Test
  fun viewModel_blocksAdminScreensAndBackupImportForRepAndFactory() {
    val repVm = createViewModel(listOf("rep"))
    listOf(
      StandaloneScreen.BackupRestore,
      StandaloneScreen.DatabaseStructure,
      StandaloneScreen.AppAccounts,
      StandaloneScreen.StoreManager,
      StandaloneScreen.CloseFinancialYear,
      StandaloneScreen.ZakatCalculator,
      StandaloneScreen.DailyLedger,
      StandaloneScreen.FormulaStore,
    ).forEach { blocked ->
      repVm.openStandalone(blocked)
      assertNull("Rep must not open $blocked", repVm.uiState.value.activeStandalone)
    }

    repVm.openStandalone(StandaloneScreen.RecycleBin)
    assertEquals(StandaloneScreen.RecycleBin, repVm.uiState.value.activeStandalone)

    repVm.openBackupImport(IncomingBackup(name = "test.gznd", bytes = ByteArray(4)))
    assertNotNull(repVm.uiState.value.activeDialog)
    assertEquals("Restore Not Available", repVm.uiState.value.activeDialog?.title)
  }

  @Test
  fun recycleBinScope_filtersTabsAndAdminOnlyFormulaOrMaterialEntities() {
    val factoryRoles = setOf(UserRole.FACTORY)
    assertTrue(RecycleBinScope.isRecordAllowed("Factory Tab", "FACTORY_BATCH", factoryRoles))
    assertFalse(RecycleBinScope.isRecordAllowed("Factory Tab", "MATERIAL", factoryRoles))
    assertFalse(RecycleBinScope.isRecordAllowed("Factory Tab", "PURCHASE_LOT", factoryRoles))
    assertFalse(RecycleBinScope.isRecordAllowed("Formula Store", "FORMULA", factoryRoles))
    assertFalse(RecycleBinScope.isRecordAllowed("Sales Tab", "SALE", factoryRoles))

    val adminRoles = setOf(UserRole.ADMIN)
    assertTrue(RecycleBinScope.isRecordAllowed("Factory Tab", "MATERIAL", adminRoles))
    assertTrue(RecycleBinScope.isRecordAllowed("Formula Store", "FORMULA", adminRoles))
    assertTrue(RecycleBinScope.isRecordAllowed("Sales Tab", "SALE", adminRoles))
  }
}
