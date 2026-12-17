package com.example

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.example.data.local.AppAccountEntity
import com.example.data.local.AppPrefs
import com.example.data.local.ApprovalRequestEntity
import com.example.data.local.CalculatorSettlementEntity
import com.example.data.local.DeletionTombstoneEntity
import com.example.data.local.NdappOutboxEntity
import com.example.data.local.PaymentEntityRecord
import com.example.data.local.PaymentTransactionEntity
import com.example.data.local.RawMaterialEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.local.UserPrefs
import com.example.data.model.AccountSessionInfo
import com.example.data.model.AppThemeMode
import com.example.data.model.HapticIntensity
import com.example.data.model.OverviewPanel
import com.example.data.model.SoundIntensity
import com.example.data.model.TimePeriod
import com.example.data.remote.AdminAccountPrepareResult
import com.example.data.remote.AdminPasswordUpdateResult
import com.example.data.remote.CloudBackend
import com.example.data.remote.LiveFirestoreDiagnostics
import com.example.data.remote.PendingSubmitItem
import com.example.data.remote.RealtimeSyncCallbacks
import com.example.data.remote.RemoteActivityAlert
import com.example.data.remote.SessionCheckResult
import com.example.data.remote.SyncUser
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimPaymentsSummary
import com.example.ui.tabs.PaymentsTab
import com.example.ui.theme.SarimTheme
import com.example.viewmodel.SarimDependencies
import com.example.viewmodel.SarimPlatform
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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SarimPaymentsDashboardTest {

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

  private fun settlement(
    at: Long,
    issued: Double,
    recovered: Double,
    receivedCash: Double = 0.0,
  ) = CalculatorSettlementEntity(
    repName = "Rep 1",
    fromDateEpoch = at,
    toDateEpoch = at,
    dateEpoch = at,
    totalSoldKg = 10.0,
    returnedKg = 0.0,
    expiredKg = 0.0,
    sharedDeductionKg = 0.0,
    netSoldKg = 10.0,
    creditSalesQty = 0.0,
    commissionPerUnit = 0.0,
    commissionPaid = 0.0,
    recoveredCredit = recovered,
    fieldExpenses = 0.0,
    receivedCash = receivedCash,
    expectedCash = receivedCash,
    status = "OK",
    statusDiff = 0.0,
    grossCommission = 0.0,
    commissionPayable = 0.0,
    totalCost = 0.0,
    grossRevenue = 0.0,
    netProfit = 0.0,
    creditIssuedValue = issued,
  )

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
  fun outstandingCredits_exposesUnclampedRawCalculatorCreditsAndClampedEconomicHealthCredits() {
    val day = 1_700_000_000_000L
    val sales = listOf(
      SaleTransactionEntity(
        dateEpoch = day,
        mode = "COLLECTION",
        customerId = "c1",
        customerName = "Ali",
        totalValue = 500.0,
        paymentType = "COLLECTION",
      ),
    )
    val settlements = listOf(
      settlement(day, issued = 100.0, recovered = 400.0), // net -300 in window
    )
    val credits = SarimLinkEngine.computeOutstandingCredits(sales, settlements)
    assertEquals(-500.0, credits.salesTabCredits, 0.001)
    assertEquals(0.0, credits.calculatorCredits, 0.001)
    assertEquals(-300.0, credits.rawCalculatorCredits, 0.001)
    assertEquals(-500.0, credits.total, 0.001)
    assertEquals(-800.0, credits.rawTotal, 0.001)
  }

  @Test
  fun paymentsSummary_computesEconomicHealthRatiosAndFormatsSignedNegatives() {
    val cash = SarimLinkEngine.CashInHandBreakdown(
      salesCash = 2_000.0,
      collectionsCash = 0.0,
      moneyOutCash = 0.0,
      calcCash = 1_500.0,
      paymentInCash = 500.0,
      paymentOutCash = 1_000.0,
      expensesCash = 8_000.0,
      factoryAdditionalCost = 0.0,
      netCash = -5_000.0,
      productionValue = 0.0,
      returnedStockValue = 0.0,
      soldStockValue = 0.0,
    )
    val credits = SarimLinkEngine.OutstandingCredits(
      salesTabCredits = -400.0,
      calculatorCredits = 0.0,
      rawCalculatorCredits = -250.0,
    )
    val summary = SarimPaymentsSummary.computeHealthSummary(
      cashBreakdown = cash,
      credits = credits,
      rawInventoryValue = 12_000.0,
      formulaUnitsInventoryValue = 3_000.0,
      supplierPayables = 4_000.0,
      entityPayables = 1_000.0,
    )

    assertEquals(3_500.0, summary.operatingCashFlow, 0.001)
    assertEquals(-5_000.0, summary.cashInHand, 0.001)
    assertEquals(9_600.0, summary.totalCurrentAssets, 0.001)
    assertEquals(5_000.0, summary.totalCurrentLiabilities, 0.001)
    assertEquals(4_600.0, summary.netWorkingCapital, 0.001)
    assertEquals(1.92, summary.currentRatio ?: -1.0, 0.001)
    assertEquals(-1.08, summary.quickRatio ?: 0.0, 0.001)
    assertEquals(-1.0, summary.cashRatio ?: 0.0, 0.001)
    assertEquals(-650.0, summary.trackerTotalCredits, 0.001)

    assertEquals("-5,000", SarimPaymentsSummary.formatHealthAmount(summary.cashInHand))
    assertEquals("-650", SarimPaymentsSummary.formatHealthAmount(summary.trackerTotalCredits))
    assertEquals("0", SarimPaymentsSummary.formatHealthAmount(-0.001))
    assertEquals("••••", SarimPaymentsSummary.formatHealthAmount(-5000.0, hideMoney = true))
    assertEquals("N/A", SarimPaymentsSummary.formatRatio(null))

    val allTime = SarimPaymentsSummary.cashTrackerWindow(TimePeriod.ALL_TIME, 1_700_000_000_000L)
    assertEquals(0L, allTime.first)
    assertEquals(Long.MAX_VALUE, allTime.second)
  }

  @Test
  fun paymentsTab_syncsEconomicHealthAndOutstandingCreditsAcrossPeriodToggle() {
    val now = System.currentTimeMillis()
    val tenDaysAgo = now - 10L * 24L * 60L * 60L * 1000L
    val vm = createViewModel(listOf("admin")) { dao ->
      dao.upsertRawMaterial(
        RawMaterialEntity(
          id = "m1",
          name = "Powder",
          stockKg = 10.0,
          avgCostPerKg = 100.0,
        )
      )
      dao.upsertPaymentEntity(PaymentEntityRecord(id = "e1", name = "Supplier Co"))
      dao.upsertPaymentTransaction(
        PaymentTransactionEntity(
          id = "tx_today",
          dateEpoch = now,
          type = "PAYMENT_IN",
          entityOrExpenseName = "Supplier Co",
          entityId = "e1",
          amount = 5_000.0,
        )
      )
      dao.upsertSale(
        SaleTransactionEntity(
          id = "sale_today",
          dateEpoch = now,
          mode = "SALE",
          customerId = "c1",
          customerName = "Ali",
          totalValue = 1_200.0,
          paymentType = "CREDIT",
          partialPaymentReceived = 200.0, // +1,000 today credit
        )
      )
      dao.upsertSale(
        SaleTransactionEntity(
          id = "sale_old",
          dateEpoch = tenDaysAgo,
          mode = "SALE",
          customerId = "c2",
          customerName = "Bilal",
          totalValue = 4_000.0,
          paymentType = "CREDIT", // +4,000 older credit (excluded from Daily, included in All Times)
        )
      )
      dao.upsertSettlement(
        settlement(at = now, issued = 300.0, recovered = 500.0, receivedCash = 1_000.0), // -200 today raw calc credit
      )
      dao.upsertSettlement(
        settlement(at = tenDaysAgo, issued = 2_000.0, recovered = 0.0, receivedCash = 500.0),
      )
    }
    runBlocking {
      withTimeout(3_000L) {
        while (vm.uiState.value.snapshot == null || vm.uiState.value.sales.size < 2) delay(20L)
      }
    }

    composeRule.setContent {
      SarimTheme {
        val state by vm.uiState.collectAsState()
        PaymentsTab(state = state, viewModel = vm)
      }
    }
    composeRule.waitForIdle()

    // Scroll to Economic Health Dashboard (starts in Daily mode)
    composeRule.onNodeWithTag("payments_list").performScrollToNode(hasTestTag("econ_health_card"))
    composeRule.onNodeWithText("ECONOMIC HEALTH DASHBOARD").assertIsDisplayed()
    composeRule.onNodeWithTag("econ_health_direct_credits").assertTextEquals("1,000")
    composeRule.onNodeWithTag("econ_health_rep_credits").assertTextEquals("0")
    composeRule.onNodeWithTag("econ_health_total_receivables").assertTextEquals("1,000")
    composeRule.onNodeWithTag("econ_health_operating_cash_flow").assertTextEquals("-200")

    // Scroll to Cash In Hand Tracker & TOTAL OUTSTANDING CREDITS (still Daily -> raw calc = -200, total = 800)
    // The tracker card is taller than the test viewport, so check its header first, then scroll to the credits box.
    composeRule.onNodeWithTag("payments_list").performScrollToNode(hasTestTag("cash_in_hand_tracker_card"))
    composeRule.onNodeWithText("CASH IN HAND TRACKER").assertIsDisplayed()
    composeRule.onNodeWithTag("payments_list").performScrollToNode(hasTestTag("outstanding_credits_card"))
    composeRule.onNodeWithText("TOTAL OUTSTANDING CREDITS").assertIsDisplayed()
    composeRule.onNodeWithText("Credits awaiting collection").assertIsDisplayed()
    composeRule.onNodeWithTag("tracker_sales_credits").assertTextEquals("1,000")
    composeRule.onNodeWithTag("tracker_calc_credits").assertTextEquals("-200")
    composeRule.onNodeWithTag("tracker_total_credits").assertTextEquals("800")

    // Switch to All Times on Cash In Hand Tracker -> updates BOTH Economic Health & Outstanding Credits
    // The toggle sits at the top of the tall tracker card, so bring it on screen before clicking.
    composeRule.onNodeWithTag("payments_list").performScrollToNode(hasTestTag("cash_in_hand_tracker_card"))
    composeRule.onNodeWithTag("cash_tracker_all_times").performSemanticsAction(SemanticsActions.OnClick)
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("payments_list").performScrollToNode(hasTestTag("outstanding_credits_card"))
    composeRule.onNodeWithTag("tracker_sales_credits").assertTextEquals("5,000")
    composeRule.onNodeWithTag("tracker_calc_credits").assertTextEquals("1,800")
    composeRule.onNodeWithTag("tracker_total_credits").assertTextEquals("6,800")

    composeRule.onNodeWithTag("payments_list").performScrollToNode(hasTestTag("econ_health_card"))
    composeRule.onNodeWithTag("econ_health_direct_credits").assertTextEquals("5,000")
    composeRule.onNodeWithTag("econ_health_rep_credits").assertTextEquals("1,800")
    composeRule.onNodeWithTag("econ_health_total_receivables").assertTextEquals("6,800")
    composeRule.onNodeWithTag("econ_health_operating_cash_flow").assertTextEquals("-3,700")
  }

  @Test
  fun paymentsTab_hidesEconomicHealthAndCashTrackerForNonAdmin() {
    val repVm = createViewModel(listOf("rep"))
    runBlocking {
      withTimeout(3_000L) {
        while (repVm.uiState.value.snapshot == null) delay(20L)
      }
    }
    composeRule.setContent {
      SarimTheme {
        val state by repVm.uiState.collectAsState()
        PaymentsTab(state = state, viewModel = repVm)
      }
    }
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("econ_health_card").assertDoesNotExist()
    composeRule.onNodeWithTag("cash_in_hand_tracker_card").assertDoesNotExist()
    assertNull(repVm.uiState.value.activeDialog)
  }
}
