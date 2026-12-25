package com.example

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.example.data.local.AppAccountEntity
import com.example.data.local.prefs.AppPrefs
import com.example.data.local.ApprovalRequestEntity
import com.example.data.local.DeletionTombstoneEntity
import com.example.data.local.FactoryBatchEntity
import com.example.data.local.FormulaEntity
import com.example.data.local.codec.JsonCodecs
import com.example.data.local.NdappOutboxEntity
import com.example.data.local.ProductionEntryEntity
import com.example.data.local.RawMaterialEntity
import com.example.data.local.StoreEntity
import com.example.data.local.prefs.UserPrefs
import com.example.data.model.AccountSessionInfo
import com.example.data.model.AppThemeMode
import com.example.data.model.FormulaIngredient
import com.example.data.model.HapticIntensity
import com.example.data.model.OverviewPanel
import com.example.data.model.SoundIntensity
import com.example.data.model.TimePeriod
import com.example.data.remote.sync.AdminAccountPrepareResult
import com.example.data.remote.sync.AdminPasswordUpdateResult
import com.example.data.remote.sync.CloudBackend
import com.example.data.remote.sync.LiveFirestoreDiagnostics
import com.example.data.remote.sync.PendingSubmitItem
import com.example.data.remote.sync.RealtimeSyncCallbacks
import com.example.data.remote.sync.RemoteActivityAlert
import com.example.data.remote.sync.SessionCheckResult
import com.example.data.remote.sync.SyncUser
import com.example.data.repository.FormulaCalculator
import com.example.data.repository.FormulaCostSummary
import com.example.data.repository.summary.SarimFactorySummary
import com.example.data.repository.SarimLinkEngine
import com.example.ui.tabs.FactoryTab
import com.example.ui.theme.SarimTheme
import com.example.util.format.SarimFormat
import com.example.viewmodel.SarimDependencies
import com.example.viewmodel.SarimPlatform
import com.example.viewmodel.SarimViewModel
import java.util.Calendar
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
class SarimFactorySummaryTest {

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

  private fun epochFor(year: Int, monthZeroBased: Int, day: Int): Long =
    Calendar.getInstance().apply {
      set(Calendar.YEAR, year)
      set(Calendar.MONTH, monthZeroBased)
      set(Calendar.DAY_OF_MONTH, day)
      set(Calendar.HOUR_OF_DAY, 10)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis

  private fun makeProdEntry(
    id: String,
    dateEpoch: Long,
    formulaId: String,
    formulaName: String,
    netWeightKg: Double,
    formulaUnitsUsed: Double,
    totalFormulaCost: Double,
    totalProfit: Double,
    formulaMaterialsJson: String = "[]",
    isReturn: Boolean = false,
    isDeleted: Boolean = false,
    costPerKg: Double = 0.0,
  ) = ProductionEntryEntity(
    id = id,
    dateEpoch = dateEpoch,
    storeKey = "main",
    storeName = "MAIN",
    formulaId = formulaId,
    formulaName = formulaName,
    grossWeightKg = netWeightKg + 2.0,
    containerWeightKg = 2.0,
    netWeightKg = netWeightKg,
    formulaUnitsUsed = formulaUnitsUsed,
    formulaUnitCost = if (formulaUnitsUsed > 0.0) totalFormulaCost / formulaUnitsUsed else 0.0,
    totalFormulaCost = totalFormulaCost,
    costPerKg = costPerKg,
    salePricePerKg = 500.0,
    profitPerKg = if (netWeightKg > 0.0) totalProfit / netWeightKg else 0.0,
    totalValue = netWeightKg * 500.0,
    totalProfit = totalProfit,
    dateStr = SarimFormat.dateInput(dateEpoch),
    formulaMaterialsJson = formulaMaterialsJson,
    isReturn = isReturn,
    isDeleted = isDeleted,
  )

  private fun makeBatch(
    id: String,
    dateEpoch: Long,
    formulaId: String,
    formulaName: String,
    unitsProduced: Double,
    totalCost: Double,
    additionalCost: Double = 0.0,
    materialsUsedJson: String = "[]",
    isDeleted: Boolean = false,
  ) = FactoryBatchEntity(
    id = id,
    dateEpoch = dateEpoch,
    formulaId = formulaId,
    formulaName = formulaName,
    unitsProduced = unitsProduced,
    rawUsedKg = unitsProduced * 10.0,
    outputKg = unitsProduced * 10.0,
    materialsCost = (totalCost - additionalCost).coerceAtLeast(0.0),
    additionalCost = additionalCost,
    totalCost = totalCost,
    costPerUnit = if (unitsProduced > 0.0) totalCost / unitsProduced else 0.0,
    dateStr = SarimFormat.dateInput(dateEpoch),
    materialsUsedJson = materialsUsedJson,
    isDeleted = isDeleted,
  )

  @Test
  fun computeUnitsAvailable_usesLivePoolsFrozenWeightsAndIgnoresReturnsAndDeleted() {
    val mat = RawMaterialEntity(id = "m1", name = "Resin", stockKg = 200.0, avgCostPerKg = 100.0)
    val formula = FormulaEntity(
      id = "f1",
      name = "Mix A",
      ingredientsJson = JsonCodecs.encodeIngredients(
        listOf(FormulaIngredient(refType = "MATERIAL", refId = "m1", refName = "Resin", qtyKg = 10.0))
      ),
      additionalCostPerUnit = 200.0,
      unitsAvailable = 999.0, // stale persisted value must be ignored in favor of pools
      unitsUsed = 888.0,
    )
    val summary = FormulaCalculator.computeFormulaSummary(
      formula,
      mapOf(formula.id to formula),
      mapOf(mat.id to mat),
    )
    val day = epochFor(2025, Calendar.MARCH, 10)
    val batches = listOf(
      makeBatch("fb1", day, "f1", "Mix A", unitsProduced = 10.0, totalCost = 12_000.0),
      makeBatch("fb_del", day, "f1", "Mix A", unitsProduced = 5.0, totalCost = 6_000.0, isDeleted = true),
    )
    val frozen = JsonCodecs.encodeFormulaMaterialsUsed(
      listOf(JsonCodecs.FormulaMaterialUsed(id = "m1", name = "Resin", quantity = 12.0, cost = 100.0))
    )
    val prod = listOf(
      makeProdEntry(
        id = "p1",
        dateEpoch = day,
        formulaId = "f1",
        formulaName = "Mix A",
        netWeightKg = 25.0,
        formulaUnitsUsed = 2.0,
        totalFormulaCost = 2_400.0,
        totalProfit = 1_500.0,
        formulaMaterialsJson = frozen,
      ),
      makeProdEntry(
        id = "p2",
        dateEpoch = day,
        formulaId = "f1",
        formulaName = "Mix A",
        netWeightKg = 15.0,
        formulaUnitsUsed = 1.0,
        totalFormulaCost = 1_200.0,
        totalProfit = 500.0,
      ),
      // Deleted & return entries must not count
      makeProdEntry("p_ret", day, "f1", "Mix A", 10.0, 1.0, 1_000.0, 200.0, isReturn = true),
      makeProdEntry("p_del", day, "f1", "Mix A", 10.0, 1.0, 1_000.0, 200.0, isDeleted = true),
    )
    val pools = SarimLinkEngine.computeUnitPools(batches, prod)
    val stats = SarimFactorySummary.computeUnitsAvailable(formula, summary, pools, prod)

    assertEquals(7.0, stats.availableUnits, 1e-6)
    assertEquals(3.0, stats.usedUnits, 1e-6)
    assertEquals(40.0, stats.outputQuantityKg, 1e-6)
    // p1 frozen 12kg * 2u = 24kg; p2 fallback 10kg * 1u = 10kg -> 34kg
    assertEquals(34.0, stats.rawMaterialsUsedKg, 1e-6)
    assertEquals(1_200.0, stats.costPerUnit, 1e-6)
    assertEquals(8_400.0, stats.totalCostValue, 1e-6)
    assertEquals(3_600.0, stats.materialsValue, 1e-6)
    assertEquals(2_000.0, stats.totalProfit, 1e-6)
    assertEquals(50.0, stats.profitPerKg, 1e-6)
  }

  @Test
  fun costPerUnit_fallsBackToWeightedBatchPoolHistoryWhenFormulaHasNoRecipe() {
    val noRecipeFormula = FormulaEntity(id = "f_empty", name = "Legacy", ingredientsJson = "[]")
    val day = epochFor(2025, Calendar.APRIL, 2)
    val batches = listOf(
      makeBatch("b1", day, "f_empty", "Legacy", unitsProduced = 2.0, totalCost = 2_000.0), // 1000/u
      makeBatch("b2", day, "f_empty", "Legacy", unitsProduced = 3.0, totalCost = 4_500.0), // 1500/u
    )
    val pools = SarimLinkEngine.computeUnitPools(batches, emptyList())
    val emptySummary = FormulaCostSummary(0.0, 0.0, 0.0, 0.0)

    val cpu = SarimFactorySummary.costPerUnit(noRecipeFormula, emptySummary, pools["f_empty"])
    // Weighted: (2000 + 4500) / 5 = 1300.0
    assertEquals(1_300.0, cpu, 1e-6)
  }

  @Test
  fun computePerformanceSummary_filtersByFormulaAndAnchorPeriodsAndExcludesMergedAdditionalCost() {
    val m1 = RawMaterialEntity(id = "m1", name = "Polymer", stockKg = 500.0, avgCostPerKg = 100.0)
    val m2 = RawMaterialEntity(id = "m2", name = "Filler", stockKg = 500.0, avgCostPerKg = 50.0)
    val f1 = FormulaEntity(
      id = "f1",
      name = "MainMix",
      ingredientsJson = JsonCodecs.encodeIngredients(
        listOf(
          FormulaIngredient(refType = "MATERIAL", refId = "m1", refName = "Polymer", qtyKg = 4.0),
          FormulaIngredient(refType = "MATERIAL", refId = "m2", refName = "Filler", qtyKg = 6.0),
        )
      ),
      additionalCostPerUnit = 100.0,
    )
    val f2 = FormulaEntity(id = "f2", name = "OtherMix", ingredientsJson = "[]")

    // 2024 is a leap year (366 days); February 2024 has 29 days.
    val feb10 = epochFor(2024, Calendar.FEBRUARY, 10)
    val feb15 = epochFor(2024, Calendar.FEBRUARY, 15)
    val feb16 = epochFor(2024, Calendar.FEBRUARY, 16)
    val jan05 = epochFor(2024, Calendar.JANUARY, 5)

    val batches = listOf(
      makeBatch("fb_f1_1", feb10, "f1", "MainMix", unitsProduced = 10.0, totalCost = 8_000.0, additionalCost = 290.0),
      // Merged opening balance batch contributes units to pool/available, NOT additionalCost to Cost/day
      makeBatch("fprod-merged-2023", feb15, "f1", "MainMix", unitsProduced = 5.0, totalCost = 4_000.0, additionalCost = 9_999.0),
      // Different formula must be excluded when formulaId = "f1"
      makeBatch("fb_f2", feb15, "f2", "OtherMix", unitsProduced = 20.0, totalCost = 10_000.0, additionalCost = 500.0),
    )

    val frozen = JsonCodecs.encodeFormulaMaterialsUsed(
      listOf(
        JsonCodecs.FormulaMaterialUsed(id = "m1", name = "Polymer", quantity = 4.0, cost = 100.0),
        JsonCodecs.FormulaMaterialUsed(id = "m2", name = "Filler", quantity = 6.0, cost = 50.0),
      )
    )
    val prod = listOf(
      makeProdEntry("p_feb10", feb10, "f1", "MainMix", netWeightKg = 20.0, formulaUnitsUsed = 2.0, totalFormulaCost = 1_600.0, totalProfit = 800.0, formulaMaterialsJson = frozen),
      makeProdEntry("p_feb15", feb15, "f1", "MainMix", netWeightKg = 30.0, formulaUnitsUsed = 3.0, totalFormulaCost = 2_400.0, totalProfit = 1_200.0, formulaMaterialsJson = frozen),
      makeProdEntry("p_jan05", jan05, "f1", "MainMix", netWeightKg = 10.0, formulaUnitsUsed = 1.0, totalFormulaCost = 800.0, totalProfit = 400.0, formulaMaterialsJson = frozen),
      makeProdEntry("p_other", feb15, "f2", "OtherMix", netWeightKg = 50.0, formulaUnitsUsed = 5.0, totalFormulaCost = 5_000.0, totalProfit = 9_000.0),
    )

    val formulas = listOf(f1, f2)
    val materials = listOf(m1, m2)
    val formulasMap = formulas.associateBy { it.id }
    val matsMap = materials.associateBy { it.id }
    val summaries = formulasMap.mapValues { FormulaCalculator.computeFormulaSummary(it.value, formulasMap, matsMap) }
    val pools = SarimLinkEngine.computeUnitPools(batches, prod)

    // MONTHLY anchored on Feb 16, 2024 (29 days in Feb 2024)
    val monthly = SarimFactorySummary.computePerformanceSummary(
      formulaId = "f1",
      period = TimePeriod.MONTHLY,
      anchorEpoch = feb16,
      factoryBatches = batches,
      productionEntries = prod,
      formulas = formulas,
      materials = materials,
      formulaSummaries = summaries,
      pools = pools,
    )
    assertEquals(2_000.0, monthly.totalProfit, 1e-6)
    assertEquals(40.0, monthly.avgProfitPerKg, 1e-6)
    // Available all-time for f1: (10 + 5) - (2 + 3 + 1) = 9
    assertEquals(9.0, monthly.availableUnits, 1e-6)
    assertEquals(5.0, monthly.usedUnits, 1e-6)
    // Cost/day: 290 / 29 = 10.0 (merged 9999 excluded)
    assertEquals(10.0, monthly.avgAdditionalCostPerDay, 1e-6)
    assertEquals(50.0, monthly.outputQuantityKg, 1e-6)
    assertEquals(50.0, monthly.rawUsedKg, 1e-6)
    assertEquals(800.0, monthly.costPerUnit, 1e-6)
    assertEquals(4_000.0, monthly.totalCost, 1e-6)
    assertEquals(4_000.0, monthly.materialsValue, 1e-6)
    // Breakdown descending by qtyKg: Filler (6*5=30kg @ 1500), Polymer (4*5=20kg @ 2000)
    assertEquals(2, monthly.rawBreakdown.size)
    assertEquals("Filler", monthly.rawBreakdown[0].name)
    assertEquals(30.0, monthly.rawBreakdown[0].qtyKg, 1e-6)
    assertEquals(1_500.0, monthly.rawBreakdown[0].cost, 1e-6)
    assertEquals("Polymer", monthly.rawBreakdown[1].name)
    assertEquals(20.0, monthly.rawBreakdown[1].qtyKg, 1e-6)
    assertEquals(2_000.0, monthly.rawBreakdown[1].cost, 1e-6)

    // WEEKLY anchored on Feb 16, 2024 (-6 days -> Feb 10..Feb 16 includes both feb10 and feb15)
    val weekly = SarimFactorySummary.computePerformanceSummary(
      formulaId = "f1",
      period = TimePeriod.WEEKLY,
      anchorEpoch = feb16,
      factoryBatches = batches,
      productionEntries = prod,
      formulas = formulas,
      materials = materials,
      formulaSummaries = summaries,
      pools = pools,
    )
    assertEquals(290.0 / 7.0, weekly.avgAdditionalCostPerDay, 1e-6)
    assertEquals(5.0, weekly.usedUnits, 1e-6)

    // YEARLY in leap year 2024 -> 366 days
    val yearly = SarimFactorySummary.computePerformanceSummary(
      formulaId = "f1",
      period = TimePeriod.YEARLY,
      anchorEpoch = feb16,
      factoryBatches = batches,
      productionEntries = prod,
      formulas = formulas,
      materials = materials,
      formulaSummaries = summaries,
      pools = pools,
    )
    assertEquals(290.0 / 366.0, yearly.avgAdditionalCostPerDay, 1e-6)
    assertEquals(6.0, yearly.usedUnits, 1e-6)

    // ALL_TIME spans Feb 10 to Feb 15 -> 6 inclusive days
    val allTime = SarimFactorySummary.computePerformanceSummary(
      formulaId = "f1",
      period = TimePeriod.ALL_TIME,
      anchorEpoch = feb16,
      factoryBatches = batches,
      productionEntries = prod,
      formulas = formulas,
      materials = materials,
      formulaSummaries = summaries,
      pools = pools,
    )
    assertEquals(290.0 / 6.0, allTime.avgAdditionalCostPerDay, 1e-4)
  }

  @Test
  fun naturalNameCompare_stockDisplayText_and_resolveBatchMaterialLines_matchExpected() {
    val sorted = listOf("Grade 10", "grade 2", "Grade 1").sortedWith { a, b ->
      SarimFactorySummary.naturalNameCompare(a, b)
    }
    assertEquals(listOf("Grade 1", "grade 2", "Grade 10"), sorted)

    val kgMat = RawMaterialEntity(id = "m1", name = "Oil", unitName = "kg", conversionFactorKg = 1.0, stockKg = 45.5, avgCostPerKg = 200.0)
    val bagMat = RawMaterialEntity(id = "m2", name = "Calcium", unitName = "bag", conversionFactorKg = 25.0, stockKg = 75.0, avgCostPerKg = 80.0)
    assertEquals("45.5 kg", SarimFactorySummary.stockDisplayText(kgMat))
    assertEquals("3 bag (75 kg)", SarimFactorySummary.stockDisplayText(bagMat))

    val formula = FormulaEntity(
      id = "f1",
      name = "Mix",
      ingredientsJson = JsonCodecs.encodeIngredients(
        listOf(FormulaIngredient(refType = "MATERIAL", refId = "m1", refName = "Oil", qtyKg = 2.0))
      ),
    )
    val batchNoFrozen = makeBatch("b1", epochFor(2025, Calendar.MAY, 1), "f1", "Mix", unitsProduced = 3.0, totalCost = 1_200.0, materialsUsedJson = "[]")
    val lines = SarimFactorySummary.resolveBatchMaterialLines(batchNoFrozen, listOf(formula), listOf(kgMat))
    assertEquals(1, lines.size)
    assertEquals("Oil", lines[0].name)
    assertEquals(6.0, lines[0].qtyKg, 1e-6)
    assertEquals(1_200.0, lines[0].cost, 1e-6)
  }

  private fun createAdminViewModel(daoSetup: suspend (InMemorySarimDao) -> Unit): SarimViewModel = runBlocking {
    val dao = InMemorySarimDao()
    daoSetup(dao)
    val session = AccountSessionInfo(
      uid = "u_admin",
      email = "admin@sarim.test",
      name = "Admin",
      roles = listOf("admin"),
      ownerUid = null,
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
      override suspend fun saveAccountSession(info: AccountSessionInfo) = Unit
      override suspend fun readCachedAccountSession() = session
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
      override val uid = "u_admin"
      override val displayName = "Admin"
      override val email = "admin@sarim.test"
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
      while (!vm.uiState.value.isAuthenticated || vm.uiState.value.showSplash) delay(20L)
    }
    vm
  }

  @Test
  fun factoryTab_rendersAlignedUnitsAvailableAndPerformanceSummarySections() {
    val today = System.currentTimeMillis()
    val mat = RawMaterialEntity(
      id = "mat_resin",
      name = "Resin Alpha",
      unitName = "kg",
      conversionFactorKg = 1.0,
      stockKg = 300.0,
      collectedKg = 350.0,
      avgCostPerKg = 100.0,
    )
    val formula = FormulaEntity(
      id = "f_alpha",
      name = "AlphaMix",
      ingredientsJson = JsonCodecs.encodeIngredients(
        listOf(FormulaIngredient(refType = "MATERIAL", refId = mat.id, refName = mat.name, qtyKg = 5.0))
      ),
      additionalCostPerUnit = 50.0,
    )
    val store = StoreEntity(storeKey = "main", name = "MAIN", formulaId = formula.id, salePricePerKg = 300.0)
    val batch = makeBatch("fb_today", today, formula.id, formula.name, unitsProduced = 4.0, totalCost = 2_200.0, additionalCost = 200.0)
    val frozen = JsonCodecs.encodeFormulaMaterialsUsed(
      listOf(JsonCodecs.FormulaMaterialUsed(id = mat.id, name = mat.name, quantity = 5.0, cost = 100.0))
    )
    val prod = makeProdEntry("p_today", today, formula.id, formula.name, netWeightKg = 10.0, formulaUnitsUsed = 2.0, totalFormulaCost = 1_100.0, totalProfit = 900.0, formulaMaterialsJson = frozen)

    val vm = createAdminViewModel { dao ->
      dao.upsertRawMaterial(mat)
      dao.upsertFormula(formula)
      dao.upsertStore(store)
      dao.upsertFactoryBatch(batch)
      dao.upsertProductionEntry(prod)
    }
    runBlocking {
      withTimeout(3_000L) {
        while (vm.uiState.value.productionEntries.isEmpty()) delay(20L)
      }
    }

    composeRule.setContent {
      SarimTheme {
        val state by vm.uiState.collectAsState()
        FactoryTab(state = state, viewModel = vm)
      }
    }
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("factory_list").performScrollToNode(hasTestTag("factory_summary_card"))
    assertTrue(composeRule.onAllNodesWithText("Units & Performance Summary").fetchSemanticsNodes().isNotEmpty())
    assertTrue(composeRule.onAllNodesWithText("TOTAL PROFIT").fetchSemanticsNodes().isNotEmpty())
    assertTrue(composeRule.onAllNodesWithText("AVAILABLE STOCK").fetchSemanticsNodes().isNotEmpty())
    assertTrue(composeRule.onAllNodesWithText("COST / DAY", ignoreCase = true).fetchSemanticsNodes().isNotEmpty())
    composeRule.onNodeWithTag("factory_list").performScrollToNode(hasTestTag("factory_raw_breakdown_btn"))
    composeRule.onNodeWithTag("factory_raw_breakdown_btn").performClick()
    composeRule.waitForIdle()
    assertTrue(composeRule.onAllNodesWithText("MATERIALS BREAKDOWN (1)").fetchSemanticsNodes().isNotEmpty())
    composeRule.onNodeWithTag("factory_list").performScrollToNode(hasText("10 kg · 1,000"))
    composeRule.onNodeWithText("10 kg · 1,000").assertExists()
  }
}
