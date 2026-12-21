package com.example.viewmodel

import kotlin.concurrent.Volatile

import com.example.platform.epochMillis

import com.example.data.repository.ZakatPayment
import com.example.data.repository.ZakatPeriod
import com.example.data.repository.ZakatBook
import kotlinx.coroutines.sync.Mutex
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ai.BuyerForecast
import com.example.data.ai.AppAlert
import com.example.data.ai.AuditReport
import com.example.data.ai.BuyerInsight
import com.example.data.ai.BuyerInsightsRunner
import com.example.data.local.*
import com.example.data.backup.BackupPreview
import com.example.data.backup.CloseYearResult
import com.example.data.backup.RestoreSummary
import com.example.data.backup.SarimBackupService
import com.example.data.model.*
import com.example.data.remote.*
import com.example.data.repository.*
import com.example.ui.navigation.SarimNavAction
import com.example.ui.navigation.SarimRoute
import com.example.util.AppDialogRequest
import com.example.util.DialogCheckbox
import com.example.util.DialogTone
import com.example.util.SarimFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class SarimUiState(
  val showSplash: Boolean = true,
  val isAuthenticated: Boolean = false,
  val isOfflineSession: Boolean = false,
  val isLockedByFingerprint: Boolean = false,
  val currentUid: String = "",
  val workspaceOwnerUid: String? = null,
  val isLegacyAccount: Boolean = false,
  val sessionStartMillis: Long = 0L,
  val authErrorMessage: String? = null,
  /** Set while the in-app "set a new password" dialog (opened from a reset email link) is showing. */
  val passwordReset: PasswordResetUi? = null,
  val signedInDisplayName: String = "GULL AND ZUBAIR",
  val signedInEmail: String = "",
  val activeRoles: Set<UserRole> = setOf(UserRole.ADMIN),
  val activeTab: MainTab = MainTab.OVERVIEW,
  val activeRoute: String = SarimRoute.Dashboard.route,
  val activeStandalone: StandaloneScreen? = null,
  val prefs: UserPrefs = UserPrefs(),
  val isOnline: Boolean = true,
  val pendingSyncCount: Int = 0,
  /** Uploads that exhausted their retries ("Failed Uploads"). */
  val failedOps: List<FailedOp> = emptyList(),
  val showFailedOps: Boolean = false,
  val isSyncing: Boolean = false,
  val isAccountActionBusy: Boolean = false,
  val overviewRange: OverviewRange = OverviewRange.M6,
  val salesReps: List<String> = emptyList(),
  val operatingCategories: List<String> = DEFAULT_OPERATING_CATEGORIES,
  val fieldExpenseCategories: List<String> = DEFAULT_FIELD_EXPENSE_CATEGORIES,
  val commissionCategories: List<String> = DEFAULT_COMMISSION_CATEGORIES,
  val snapshot: BusinessSnapshot? = null,
  val stores: List<StoreEntity> = emptyList(),
  val defaultStoreKey: String = "",
  val rawMaterials: List<RawMaterialEntity> = emptyList(),
  val purchases: List<RawMaterialPurchaseEntity> = emptyList(),
  val formulas: List<FormulaEntity> = emptyList(),
  val factoryBatches: List<FactoryBatchEntity> = emptyList(),
  val productionEntries: List<ProductionEntryEntity> = emptyList(),
  val customers: List<CustomerEntity> = emptyList(),
  val sales: List<SaleTransactionEntity> = emptyList(),
  val paymentEntities: List<PaymentEntityRecord> = emptyList(),
  val paymentTransactions: List<PaymentTransactionEntity> = emptyList(),
  val expenses: List<ExpenseRecordEntity> = emptyList(),
  val dailyLedger: List<DailyLedgerEntity> = emptyList(),
  val settlements: List<CalculatorSettlementEntity> = emptyList(),
  val stockTransfers: List<StockTransferEntity> = emptyList(),
  val paymentTransfers: List<PaymentTransferEntity> = emptyList(),
  val mixCalcs: List<SavedMixCalcEntity> = emptyList(),
  val approvals: List<ApprovalRequestEntity> = emptyList(),
  val accounts: List<AppAccountEntity> = emptyList(),
  val recycleBinItems: List<RecycleBinRecord> = emptyList(),
  val dbStructure: List<CollectionStats> = emptyList(),
  val dbStructureSnapshot: DatabaseStructureSnapshot? = null,
  val returnLogs: List<ReturnLogEntity> = emptyList(),
  val currentLocalDayEpoch: Long = SarimFormat.startOfDay(epochMillis()),
  val activeDialog: AppDialogRequest? = null,
  val photoViewerUris: List<String> = emptyList(),
  val photoViewerIndex: Int = 0,
  val pendingRecordFocus: PendingRecordFocus? = null,
  /** Payment the Payments tab should load into its edit form (Edit from the entity screen). */
  val pendingPaymentEditId: String? = null,
  /** Entity pre-selected when opening Payments tab from an empty Entity Details card. */
  val pendingPreselectedEntityId: String? = null,
  /** Transfer the Payment Transfer screen should load into its edit form. */
  val pendingTransferEditId: String? = null,
  /** Sale / collection / return the Sales or Rep tab should load into its edit form (Edit from the customer screen). */
  val pendingSaleEdit: PendingSaleEdit? = null,
  val statusMessage: String? = null,
  val lastUpdatedMillis: Long = epochMillis(),
  /** On-device buyer-behaviour model output (admin only). */
  val buyerInsights: List<BuyerInsight> = emptyList(),
  val buyerForecasts: List<BuyerForecast> = emptyList(),
  /** What the model has learned so far, one line for the Overview card. */
  val buyerModelSummary: String = "",
  /** Whether device notifications for buyer insights are on (default on). */
  val buyerAlertsOn: Boolean = true,
  /** Whole-app business trends from the on-device engine (admin only). */
  val businessInsights: List<AppAlert> = emptyList(),
  /** Latest data-audit result over every record type (admin only); null until the first run. */
  val auditReport: AuditReport? = null,
  /** Zakat periods with their calculator inputs and paid-Zakat history. */
  val zakatBook: ZakatBook = ZakatBook(),
) {
  val isAdmin: Boolean get() = UserRole.ADMIN in activeRoles

  /** True when the account is a pure Rep session (mode "rep"): Rep screens stay as-is, admin view is hidden. */
  val isRepMode: Boolean
    get() = RolesHelper.deriveSession(RolesHelper.fromUserRoleSet(activeRoles)).mode == "rep"

  /** Admin View card on the Rep tab: never shown in rep mode. */
  val showRepAdminView: Boolean get() = isAdmin && !isRepMode

  /**
   * Locked-down account: non-admin and not a Rep. Only the entry card of the
   * assigned tab plus Settings/personalization remain visible.
   */
  val isLockedAccount: Boolean get() = !isAdmin && UserRole.REP !in activeRoles
  val isGatedSession: Boolean
    get() = !isOfflineSession && currentUid.isNotBlank() && !isAdmin && !workspaceOwnerUid.isNullOrBlank()
  val hideMoneyFigures: Boolean
    get() = RolesHelper.rolesRestrictMoney(RolesHelper.fromUserRoleSet(activeRoles))
  val hideFormulaIngredients: Boolean
    get() = RolesHelper.rolesRestrictFormulaIngredients(RolesHelper.fromUserRoleSet(activeRoles))

  fun visibleTabs(): List<MainTab> {
    if (isAdmin) return MainTab.entries
    val tabs = RolesHelper.tabsForRoles(RolesHelper.fromUserRoleSet(activeRoles))
    return tabs.ifEmpty { listOf(MainTab.OVERVIEW) }
  }
}

/** What the "Share invoice after saving" tick box asks for. */
data class ShareAfterSave(val kind: com.example.util.StatementKind, val name: String, val dateEpoch: Long)

/** A day invoice waiting for its save to land before it is rendered and shared. */
data class PendingInvoiceShare(val kind: com.example.util.StatementKind, val name: String, val dayKey: String, val requestedAt: Long)

/** A sale-type record to open in edit mode on the Sales (admin) or Rep Sales tab. */
data class PendingSaleEdit(val id: String, val isRep: Boolean)

/** Target record to expand, scroll to, and open after tapping a notification. */
data class PendingRecordFocus(
  val targetKey: String,
  val recordId: String,
  val nonce: Long = epochMillis(),
)

/** Stage of the password reset opened from an email link. */
enum class PasswordResetStage { VERIFYING, READY, SAVING, DONE, ERROR }

data class PasswordResetUi(
  val code: String,
  val email: String = "",
  val stage: PasswordResetStage = PasswordResetStage.VERIFYING,
  val message: String = "",
)

class SarimViewModel(val deps: SarimDependencies) : ViewModel() {
  private val dao = deps.dao
  private var lastUnitsSig = Long.MIN_VALUE
  private val safeReader = SafeSqliteCacheReader(dao)
  val appPrefs: AppPrefs = deps.prefs
  val cloud: CloudBackend = deps.cloud
  val platform: SarimPlatform = deps.platform
  val uuidRegistry = UuidSyncRegistry(RoomKvStorePersistence(dao, safeReader))
  val repository = SarimRepository(dao, safeReader, uuidRegistry)
  val syncRepo = SarimSyncAndBackupRepository(dao, cloud, appPrefs, safeReader, uuidRegistry)

  private val _uiState = MutableStateFlow(SarimUiState())
  val uiState: StateFlow<SarimUiState> = _uiState.asStateFlow()

  private val _pendingInvoiceShare = MutableStateFlow<PendingInvoiceShare?>(null)
  val pendingInvoiceShare: StateFlow<PendingInvoiceShare?> = _pendingInvoiceShare.asStateFlow()
  fun clearPendingInvoiceShare() { _pendingInvoiceShare.value = null }

  private val _navActions = MutableSharedFlow<SarimNavAction>(extraBufferCapacity = 32)
  val navActions: SharedFlow<SarimNavAction> = _navActions.asSharedFlow()

  @Volatile private var deviceId: String = ""
  @Volatile private var lastLiveDiagnostics: LiveFirestoreDiagnostics? = null
  private var currentFirebaseUser: SyncUser? = cloud.currentSyncUser()
  private var lastInitialSyncedUid: String? = null
  private var activeListenerKey: String? = null
  @Volatile private var sessionVerifiedOnline: Boolean = false
  @Volatile private var lastFreshPullAt: Long = 0L
  private var pingPullJob: Job? = null
  private var logoutPrepJob: Job? = null
  private var diagnosticsJob: Job? = null
  @Volatile private var diagnosticsPending: Boolean = false
  @Volatile private var diagnosticsPendingCloud: Boolean = false
  private var onSignOutCallback: (() -> Unit)? = null

  private val realtimeCallbacks = object : RealtimeSyncCallbacks {
    override fun getSessionStartMillis(): Long = _uiState.value.sessionStartMillis
    override fun isCurrentlyOnline(): Boolean = isNetworkConnected()

    override fun onForceSignOut(reason: String) {
      viewModelScope.launch {
        performForcedSignOut(reason)
      }
    }

    override fun onSessionDocChanged(info: AccountSessionInfo) {
      viewModelScope.launch {
        applyLiveSessionUpdate(info)
      }
    }

    override fun onRemotePing(collections: List<String>) {
      pingPullJob?.cancel()
      pingPullJob = viewModelScope.launch {
        delay(450L)
        if (!isNetworkConnected()) return@launch
        val st = _uiState.value
        if (!st.isAuthenticated || st.isOfflineSession) return@launch
        val targets = collections.map { it.trim() }.filter { it.isNotEmpty() }.toSet().takeIf { it.isNotEmpty() }
        syncRepo.syncWithFirestore(
          isGated = st.isGatedSession,
          session = currentSessionInfo(),
          targetCollections = targets,
        )
        if (targets == null || targets.any {
            it in setOf(
              SarimFirestoreSchema.COL_SALES,
              SarimFirestoreSchema.COL_REP,
              SarimFirestoreSchema.COL_TRANSACTIONS,
              SarimFirestoreSchema.COL_CALCULATOR,
              SarimFirestoreSchema.COL_DAILY_LEDGER,
            )
          }
        ) {
          runCatching { repository.syncLedgerFromTabs() }
        }
        refreshDiagnostics()
      }
    }

    override fun onAdminPendingSnapshot(items: List<ApprovalRequestEntity>) {
      viewModelScope.launch {
        runCatching {
          syncRepo.replaceAdminPendingFromSnapshot(items)
          refreshDiagnostics()
        }
      }
    }

    override fun onOwnPendingResolved(item: ApprovalRequestEntity) {
      viewModelScope.launch {
        runCatching {
          syncRepo.handleOwnPendingResolved(item)
          val verb = if (item.status == "APPROVED") "approved" else "discarded"
          val detail = item.targetSummary.ifBlank { item.category }
          postStatus("Admin $verb your $detail")
          refreshDiagnostics()
        }
      }
    }

    override fun onSettingsConfigDoc(doc: Map<String, Any>) {
      viewModelScope.launch {
        runCatching {
          syncRepo.applyRemoteSettingsConfigDoc(doc)
          refreshDiagnostics()
        }
      }
    }

    override fun onTeamDoc(doc: Map<String, Any>) {
      viewModelScope.launch {
        runCatching {
          syncRepo.applyRemoteTeamDoc(doc)
          refreshDiagnostics()
        }
      }
    }

    override fun onYearCloseSignal(doc: Map<String, Any>) {
      viewModelScope.launch {
        val sigType = doc["type"]?.toString()?.trim().orEmpty()
        if (sigType.isNotEmpty() && sigType !in setOf("close", "restore", "fyClose")) return@launch
        val triggeredAt = if (doc["triggeredAt"] != null) SarimFirestoreSchema.parseEpoch(doc["triggeredAt"]) else 0L
        val triggeredBy = doc["triggeredBy"]?.toString().orEmpty()
        val lastHandled = runCatching { appPrefs.getLastHandledYearCloseSignal() }.getOrDefault(0L)
        if (triggeredAt > lastHandled && triggeredBy != deviceId) {
          runCatching { appPrefs.setLastHandledYearCloseSignal(triggeredAt) }
          val msg = if (sigType == "restore") {
            "Backup was restored on another device. Syncing fresh cloud state..."
          } else {
            "Financial year was closed on another device. Syncing fresh opening balances..."
          }
          postStatus(msg)
          val st = _uiState.value
          uuidRegistry.setNewDeviceRestore(true)
          try {
            runCatching {
              syncRepo.wipeAllLocalWorkspaceData()
              deviceId = uuidRegistry.loadOrInitDeviceId(st.sessionStartMillis.takeIf { it > 0L })
              repository.initDefaults()
              if (isNetworkConnected() && st.isAuthenticated && !st.isOfflineSession) {
                syncRepo.syncWithFirestore(isGated = st.isGatedSession, session = currentSessionInfo())
                runCatching { repository.syncLedgerFromTabs() }
              }
              refreshDiagnostics()
            }
          } finally {
            uuidRegistry.setNewDeviceRestore(false)
          }
        }
      }
    }

    override fun onStoresDoc(doc: Map<String, Any>) {
      viewModelScope.launch {
        runCatching {
          syncRepo.applyRemoteStoresDoc(doc)
          refreshDiagnostics()
        }
      }
    }

    override fun onFormulasDoc(doc: Map<String, Any>) {
      viewModelScope.launch {
        runCatching {
          syncRepo.applyRemoteFormulasDoc(doc)
          refreshDiagnostics()
        }
      }
    }

    override fun onDailyLedgerDoc(doc: Map<String, Any>) {
      viewModelScope.launch {
        runCatching {
          val beforeIds = syncRepo.captureActivityBaseline()
          syncRepo.applyRemoteDailyLedgerDoc(doc)
          syncRepo.dispatchRemoteAlerts(
            beforeKnownIds = beforeIds,
            afterRecords = mapOf("daily_ledger" to RemoteActivityPlanner.mapLedgerDocEntries(doc)),
          )
          repository.syncLedgerFromTabs()
          refreshDiagnostics()
        }
      }
    }

    override fun onCategoryDoc(colKey: String, doc: Map<String, Any>) {
      viewModelScope.launch {
        runCatching {
          syncRepo.applyRemoteCategoryDoc(colKey, doc)
        }
      }
    }

    override fun onDeletionsSnapshot(upserts: List<Pair<String, Map<String, Any>>>, removedIds: List<String>) {
      viewModelScope.launch {
        runCatching {
          syncRepo.applyRemoteDeletionsSnapshot(upserts, removedIds)
          refreshDiagnostics()
        }
      }
    }

    override fun onPhotosSnapshot(upserts: List<Pair<String, Map<String, Any>>>) {
      viewModelScope.launch {
        runCatching {
          syncRepo.applyRemotePhotosSnapshot(upserts)
          refreshDiagnostics()
        }
      }
    }

    override fun onRecordCollectionSnapshot(
      collection: String,
      docs: List<Pair<String, Map<String, Any>>>,
      removedIds: List<String>,
    ) {
      viewModelScope.launch {
        runCatching {
          val beforeIds = if (collection in RemoteActivityPlanner.REMOTE_KEYS) {
            syncRepo.captureActivityBaseline()
          } else emptyMap()
          syncRepo.applyRemoteRecordSnapshot(collection, docs, removedIds, isFullPull = false)
          if (beforeIds.isNotEmpty()) {
            syncRepo.dispatchRemoteAlerts(
              beforeKnownIds = beforeIds,
              afterRecords = mapOf(collection to docs.map { (id, m) -> RemoteActivityPlanner.mapRawDoc(collection, id, m) }),
            )
          }
          if (collection in setOf(
              SarimFirestoreSchema.COL_SALES,
              SarimFirestoreSchema.COL_REP,
              SarimFirestoreSchema.COL_TRANSACTIONS,
              SarimFirestoreSchema.COL_CALCULATOR,
            )
          ) {
            repository.syncLedgerFromTabs()
          }
          refreshDiagnostics()
        }
      }
    }
  }

  init {
    com.example.util.PhotoResolver.lookup = { key -> repository.photoData(key) }
    startAutoSync()
    cloud.onQuotaEvent = { reads, writes ->
      viewModelScope.launch {
        if (reads > 0) uuidRegistry.trackFirestoreRead(reads)
        if (writes > 0) uuidRegistry.trackFirestoreWrite(writes)
      }
    }
    syncRepo.onRemoteActivityAlerts = { alerts -> platform.showRemoteActivityNotifications(alerts) }
    viewModelScope.launch {
      try {
        uuidRegistry.loadAll()
        deviceId = uuidRegistry.loadOrInitDeviceId()
        repository.initDefaults()
        runCatching { syncRepo.purgeExpiredDeletesNow() }
        refreshDiagnostics()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        postStatus(e.message ?: "Failed to initialize local workspace")
      }
    }
    observeAllData()
    observeSupplierEntityGaps()
    viewModelScope.launch {
      repository.localTxEvents.collect { event -> runCatching { platform.notifyLocalTransaction(event) } }
    }
    startBuyerInsights()
  }

  // ---------------------------------------------------------------- on-device buyer insights

  private fun startBuyerInsights() {
    val on = platform.getFlag(BuyerInsightsRunner.FLAG_ALERTS, true)
    _uiState.update { it.copy(buyerAlertsOn = on) }
    platform.setBuyerInsightsBackgroundEnabled(on)
    // Re-learn a few seconds after the ledger changes (new sale, collection, sync), and every 30 min while open.
    viewModelScope.launch {
      _uiState
        .map { Triple(it.sales, it.customers, it.isAdmin && it.isAuthenticated) }
        .distinctUntilChanged()
        .collectLatest { (_, customers, eligible) ->
          if (!eligible || customers.isEmpty()) {
            _uiState.update { st -> if (st.buyerInsights.isEmpty() && st.buyerForecasts.isEmpty() && st.businessInsights.isEmpty() && st.auditReport == null) st else st.copy(buyerInsights = emptyList(), buyerForecasts = emptyList(), buyerModelSummary = "", businessInsights = emptyList(), auditReport = null) }
            return@collectLatest
          }
          delay(4_000L)
          refreshBuyerInsights()
        }
    }
    viewModelScope.launch {
      while (true) {
        delay(30 * 60_000L)
        refreshBuyerInsights()
      }
    }
  }

  private suspend fun refreshBuyerInsights() {
    val st = _uiState.value
    if (!st.isAdmin || !st.isAuthenticated || st.customers.isEmpty()) return
    val hour = com.example.platform.PlatformTime.calendarParts(epochMillis()).hour24
    val allowNotify = st.buyerAlertsOn && !BuyerInsightsRunner.isQuietHour(hour)
    val result = try {
      withContext(Dispatchers.Default) { BuyerInsightsRunner(dao).run(allowNotify = allowNotify) }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      return
    }
    _uiState.update {
      it.copy(
        buyerInsights = result.analysis.insights,
        buyerForecasts = result.analysis.forecasts,
        buyerModelSummary = result.analysis.summary,
        businessInsights = result.business,
        auditReport = result.audit ?: it.auditReport,
      )
    }
    if (!result.plan.isEmpty) runCatching { platform.showBuyerInsightNotifications(result.plan) }
    if (!result.appPlan.isEmpty) runCatching { platform.showAppAlertNotifications(result.appPlan) }
  }

  /** Turns buyer-insight device notifications on or off (the model keeps learning either way). */
  fun setBuyerAlertsEnabled(on: Boolean) {
    platform.setFlag(BuyerInsightsRunner.FLAG_ALERTS, on)
    platform.setBuyerInsightsBackgroundEnabled(on)
    _uiState.update { it.copy(buyerAlertsOn = on) }
  }

  /** Opens the customer behind a buyer insight (rep customers have their own screen). */
  fun openBuyerInsightCustomer(customerId: String) {
    val c = _uiState.value.customers.firstOrNull { !it.isDeleted && it.id == customerId } ?: return
    openStandalone(if (c.isRepCustomer) StandaloneScreen.RepCustomerDetails(c.id) else StandaloneScreen.CustomerDetails(c.id))
  }

  override fun onCleared() {
    super.onCleared()
    stopAutoSync()
    pingPullJob?.cancel()
    cloud.stopRealtimeListeners()
    platform.release()
  }

  fun registerSignOutHandler(handler: () -> Unit) {
    onSignOutCallback = handler
  }

  fun clearAuthError() {
    _uiState.update { it.copy(authErrorMessage = null) }
  }

  private fun isNetworkConnected(): Boolean = platform.isNetworkConnected()

  private fun currentSessionInfo(): AccountSessionInfo? {
    val st = _uiState.value
    if (st.currentUid.isBlank()) return null
    return AccountSessionInfo(
      uid = st.currentUid,
      email = st.signedInEmail,
      name = st.signedInDisplayName,
      roles = RolesHelper.fromUserRoleSet(st.activeRoles),
      ownerUid = st.workspaceOwnerUid,
      legacy = st.isLegacyAccount,
      approved = true,
      ts = st.sessionStartMillis,
    )
  }

  private fun workspaceRootUid(): String {
    val st = _uiState.value
    return st.workspaceOwnerUid?.takeIf { it.isNotBlank() }
      ?: st.currentUid.takeIf { it.isNotBlank() }
      ?: cloud.currentSyncUser()?.uid.orEmpty()
  }

  private fun observeAllData() {
    val group1 = combine(
      repository.stores,
      repository.rawMaterials,
      repository.purchases,
      repository.formulas,
      repository.factoryBatches,
    ) { stores, mats, purchases, formulas, batches ->
      Tuple5(stores, mats, purchases, formulas, batches)
    }

    val group2 = combine(
      repository.productionEntries,
      repository.customers,
      repository.sales,
      repository.paymentEntities,
      repository.paymentTransactions,
    ) { prod, custs, sales, entities, payTx ->
      Tuple5(prod, custs, sales, entities, payTx)
    }

    val group3 = combine(
      repository.dailyLedger,
      repository.settlements,
      repository.stockTransfers,
      repository.paymentTransfers,
      repository.mixCalcs,
    ) { ledger, settlements, stockTx, payTx, mix ->
      Tuple5(ledger, settlements, stockTx, payTx, mix)
    }

    val group4 = combine(
      repository.approvals,
      repository.accounts,
      appPrefs.prefsFlow,
      _uiState.map { it.overviewRange }.distinctUntilChanged(),
      combine(repository.categoryAndRepKv, repository.returns, repository.expenses) { catKvs, rets, exps -> Triple(catKvs, rets, exps) },
    ) { approvals, accounts, prefs, range, catReturnsExpenses ->
      Tuple5(approvals, accounts, prefs, range, catReturnsExpenses)
    }

    viewModelScope.launch {
      // Cache derived slices by input reference identity so unrelated emissions
      // (e.g. toggling prefs, changing overviewRange, or updating approvals)
      // never recompute customer debt, entity balances, metrics, or DB scans.
      var prevHaptic: com.example.data.model.HapticIntensity? = null
      var prevSound: com.example.data.model.SoundIntensity? = null

      var prevCatKv: List<com.example.data.local.KvStoreEntity>? = null
      var prevCatPay: List<PaymentTransactionEntity>? = null
      var prevCatExp: List<ExpenseRecordEntity>? = null
      var prevCatSettle: List<CalculatorSettlementEntity>? = null
      var cachedOpCats: List<String> = emptyList()
      var cachedFieldCats: List<String> = emptyList()
      var cachedCommCats: List<String> = emptyList()
      var cachedStoredReps: List<String> = emptyList()
      var cachedKvMap: Map<String, com.example.data.local.KvStoreEntity> = emptyMap()

      var prevCustIn: List<CustomerEntity>? = null
      var prevCustSales: List<SaleTransactionEntity>? = null
      var prevCustSettle: List<CalculatorSettlementEntity>? = null
      var cachedLiveCustomers: List<CustomerEntity> = emptyList()

      var prevEntIn: List<PaymentEntityRecord>? = null
      var prevEntMats: List<RawMaterialEntity>? = null
      var prevEntLots: List<RawMaterialPurchaseEntity>? = null
      var prevEntPay: List<PaymentTransactionEntity>? = null
      var prevEntTransfers: List<PaymentTransferEntity>? = null
      var cachedLiveEntities: List<PaymentEntityRecord> = emptyList()

      var prevSnapStores: List<StoreEntity>? = null
      var prevSnapMats: List<RawMaterialEntity>? = null
      var prevSnapFormulas: List<FormulaEntity>? = null
      var prevSnapProd: List<ProductionEntryEntity>? = null
      var prevSnapSales: List<SaleTransactionEntity>? = null
      var prevSnapCusts: List<CustomerEntity>? = null
      var prevSnapEnts: List<PaymentEntityRecord>? = null
      var prevSnapPay: List<PaymentTransactionEntity>? = null
      var prevSnapLedger: List<DailyLedgerEntity>? = null
      var prevSnapSettle: List<CalculatorSettlementEntity>? = null
      var prevSnapStockTx: List<StockTransferEntity>? = null
      var prevSnapAccounts: List<AppAccountEntity>? = null
      var prevSnapMonths: Int = Int.MIN_VALUE
      var prevSnapBatches: List<FactoryBatchEntity>? = null
      var prevSnapReps: List<String>? = null
      var prevSnapExp: List<ExpenseRecordEntity>? = null
      var prevSnapLots: List<RawMaterialPurchaseEntity>? = null
      var cachedSnap: BusinessSnapshot? = null

      var prevDiagG1: Any? = null
      var prevDiagG2: Any? = null
      var prevDiagG3: Any? = null
      var prevDiagApprovals: List<ApprovalRequestEntity>? = null
      var prevDiagAccounts: List<AppAccountEntity>? = null
      var prevDiagExp: List<ExpenseRecordEntity>? = null
      var prevDiagReturns: List<ReturnLogEntity>? = null
      var prevDiagLive: LiveFirestoreDiagnostics? = null
      var cachedPending = 0
      var cachedFailed: List<FailedOp> = emptyList()
      var cachedBin: List<RecycleBinRecord> = emptyList()
      var cachedStructSnap: DatabaseStructureSnapshot? = null
      var cachedStruct: List<CollectionStats> = emptyList()

      var prevUnitsBatches: List<FactoryBatchEntity>? = null
      var prevUnitsProd: List<ProductionEntryEntity>? = null
      var prevUnitsFormulas: List<FormulaEntity>? = null
      var cachedUnitsSig = Long.MIN_VALUE

      // Room emits once per table, so right after launch (and after every sync pull) the combine below fires many
      // times in a row. `conflate()` keeps only the newest set of rows while the heavy derivation is running, so the
      // derivation runs once per burst instead of once per table and the UI is not rebuilt for each intermediate state.
      combine(group1, group2, group3, group4) { g1, g2, g3, g4 -> Tuple4(g1, g2, g3, g4) }
        .conflate()
        .map { (g1, g2, g3, g4) ->
        val prefs = g4.c
        if (prefs.hapticIntensity != prevHaptic || prefs.soundIntensity != prevSound) {
          prevHaptic = prefs.hapticIntensity
          prevSound = prefs.soundIntensity
          platform.updateFeedbackSettings(prefs.hapticIntensity, prefs.soundIntensity)
        }
        val catKv = g4.e.first
        val returnLogs = g4.e.second
        val expenses = g4.e.third
        if (catKv !== prevCatKv) {
          cachedKvMap = catKv.associateBy { it.userKey }
          cachedStoredReps = JsonCodecs.decodeNamedStrings(cachedKvMap["reps"]?.value ?: "[]")
            .distinctBy { it.uppercase() }
        }
        if (catKv !== prevCatKv || g2.e !== prevCatPay || expenses !== prevCatExp || g3.b !== prevCatSettle) {
          prevCatKv = catKv
          prevCatPay = g2.e
          prevCatExp = expenses
          prevCatSettle = g3.b
          cachedOpCats = (DEFAULT_OPERATING_CATEGORIES + com.example.data.repository.OperatingCategoriesHelper.liveOnly(
            categories = JsonCodecs.decodeNamedStrings(cachedKvMap["categories"]?.value ?: "[]", excludeCashFlowTypes = true),
            payments = g2.e,
            expenses = expenses,
          ))
            .map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }
          cachedFieldCats = (DEFAULT_FIELD_EXPENSE_CATEGORIES + OperatingCategoriesHelper.liveSettlementCategoriesOnly(
            categories = JsonCodecs.decodeNamedStrings(cachedKvMap["field_expense_categories"]?.value ?: "[]"),
            settlements = g3.b,
            isFieldExpense = true,
          ))
            .map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }
          cachedCommCats = (DEFAULT_COMMISSION_CATEGORIES + OperatingCategoriesHelper.liveSettlementCategoriesOnly(
            categories = JsonCodecs.decodeNamedStrings(cachedKvMap["commission_categories"]?.value ?: "[]"),
            settlements = g3.b,
            isFieldExpense = false,
          ))
            .map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }
        }
        // One source of truth: every screen/report/metric reads debt computed from live transactions.
        if (g2.b !== prevCustIn || g2.c !== prevCustSales || g3.b !== prevCustSettle) {
          prevCustIn = g2.b
          prevCustSales = g2.c
          prevCustSettle = g3.b
          cachedLiveCustomers = SarimLinkEngine.withLiveDebt(g2.b, g2.c, g3.b)
        }
        val liveCustomers = cachedLiveCustomers
        // Same for entities: every entity balance is derived locally from payments, pending purchase lots,
        // vendor distributions, and single-doc payment transfers on each render.
        if (g2.d !== prevEntIn || g1.b !== prevEntMats || g1.c !== prevEntLots || g2.e !== prevEntPay || g3.d !== prevEntTransfers) {
          prevEntIn = g2.d
          prevEntMats = g1.b
          prevEntLots = g1.c
          prevEntPay = g2.e
          prevEntTransfers = g3.d
          cachedLiveEntities = SarimLinkEngine.withLiveEntityBalances(
            entities = g2.d,
            materials = g1.b,
            lots = g1.c,
            payments = g2.e,
            paymentTransfers = g3.d,
          )
        }
        val liveEntities = cachedLiveEntities
        val overviewMonths = g4.d.months
        val existingSnap = cachedSnap
        val snap = if (
          existingSnap != null &&
          g1.a === prevSnapStores &&
          g1.b === prevSnapMats &&
          g1.d === prevSnapFormulas &&
          g2.a === prevSnapProd &&
          g2.c === prevSnapSales &&
          liveCustomers === prevSnapCusts &&
          liveEntities === prevSnapEnts &&
          g2.e === prevSnapPay &&
          g3.a === prevSnapLedger &&
          g3.b === prevSnapSettle &&
          g3.c === prevSnapStockTx &&
          g4.b === prevSnapAccounts &&
          overviewMonths == prevSnapMonths &&
          g1.e === prevSnapBatches &&
          cachedStoredReps === prevSnapReps &&
          expenses === prevSnapExp &&
          g1.c === prevSnapLots
        ) {
          existingSnap
        } else {
          prevSnapStores = g1.a
          prevSnapMats = g1.b
          prevSnapFormulas = g1.d
          prevSnapProd = g2.a
          prevSnapSales = g2.c
          prevSnapCusts = liveCustomers
          prevSnapEnts = liveEntities
          prevSnapPay = g2.e
          prevSnapLedger = g3.a
          prevSnapSettle = g3.b
          prevSnapStockTx = g3.c
          prevSnapAccounts = g4.b
          prevSnapMonths = overviewMonths
          prevSnapBatches = g1.e
          prevSnapReps = cachedStoredReps
          prevSnapExp = expenses
          prevSnapLots = g1.c
          SarimMetricsEngine.compute(
            stores = g1.a,
            materials = g1.b,
            formulas = g1.d,
            production = g2.a,
            sales = g2.c,
            customers = liveCustomers,
            entities = liveEntities,
            payments = g2.e,
            ledger = g3.a,
            settlements = g3.b,
            stockTransfers = g3.c,
            accounts = g4.b,
            overviewMonths = overviewMonths,
            factoryBatches = g1.e,
            storedReps = cachedStoredReps,
            expenses = expenses,
            purchases = g1.c,
          ).also { cachedSnap = it }
        }
        val liveDiag = lastLiveDiagnostics
        if (
          prevDiagG1 !== g1 ||
          prevDiagG2 !== g2 ||
          prevDiagG3 !== g3 ||
          prevDiagApprovals !== g4.a ||
          prevDiagAccounts !== g4.b ||
          prevDiagExp !== expenses ||
          prevDiagReturns !== returnLogs ||
          prevDiagLive !== liveDiag
        ) {
          prevDiagG1 = g1
          prevDiagG2 = g2
          prevDiagG3 = g3
          prevDiagApprovals = g4.a
          prevDiagAccounts = g4.b
          prevDiagExp = expenses
          prevDiagReturns = returnLogs
          prevDiagLive = liveDiag
          cachedPending = runCatching { syncRepo.countPendingSync() }.getOrDefault(0)
          cachedFailed = runCatching { syncRepo.failedOps.list() }.getOrDefault(emptyList())
          cachedBin = runCatching { syncRepo.getRecycleBinItems() }.getOrDefault(emptyList())
          cachedStructSnap = runCatching { syncRepo.getDatabaseStructureSnapshot(liveDiag) }.getOrNull()
          cachedStruct = cachedStructSnap?.collections ?: runCatching { syncRepo.getDatabaseStructure(liveDiag) }.getOrDefault(emptyList())
        }

        ObservedDataBundle(
          prefs = prefs,
          isOnline = isNetworkConnected(),
          pendingSyncCount = cachedPending,
          failedOps = cachedFailed,
          salesReps = snap.repsList,
          operatingCategories = cachedOpCats,
          fieldExpenseCategories = cachedFieldCats,
          commissionCategories = cachedCommCats,
          snapshot = snap,
          stores = g1.a,
          defaultStoreKey = cachedKvMap["default_store_key"]?.value.orEmpty(),
          rawMaterials = g1.b,
          purchases = g1.c,
          formulas = g1.d,
          factoryBatches = g1.e,
          productionEntries = g2.a,
          customers = liveCustomers,
          sales = g2.c,
          paymentEntities = liveEntities,
          paymentTransactions = g2.e,
          expenses = expenses,
          dailyLedger = g3.a,
          settlements = g3.b,
          stockTransfers = g3.c,
          paymentTransfers = g3.d,
          mixCalcs = g3.e,
          approvals = g4.a,
          accounts = g4.b,
          recycleBinItems = cachedBin,
          dbStructure = cachedStruct,
          dbStructureSnapshot = cachedStructSnap,
          returnLogs = returnLogs,
          lastUpdatedMillis = epochMillis(),
        )
      }
        // Hash the row lists here, on the background dispatcher, instead of on the main thread in `collect`.
        .map { bundle ->
          if (bundle.factoryBatches !== prevUnitsBatches ||
            bundle.productionEntries !== prevUnitsProd ||
            bundle.formulas !== prevUnitsFormulas
          ) {
            prevUnitsBatches = bundle.factoryBatches
            prevUnitsProd = bundle.productionEntries
            prevUnitsFormulas = bundle.formulas
            cachedUnitsSig = bundle.factoryBatches.sumOf { (it.id.hashCode() + it.unitsProduced.hashCode() + (if (it.isDeleted) 7 else 0)).toLong() } +
              bundle.productionEntries.sumOf { (it.id.hashCode() + it.formulaUnitsUsed.hashCode() + (if (it.isDeleted || it.isReturn) 11 else 0)).toLong() } +
              bundle.formulas.sumOf { (it.id.hashCode() + it.unitsAvailable.hashCode() + it.unitsUsed.hashCode()).toLong() }
          }
          bundle to cachedUnitsSig
        }
        .flowOn(Dispatchers.Default)
        .catch { err ->
          if (err is CancellationException) throw err
          postStatus(err.message ?: "Error refreshing business data")
        }
        .collect { (bundle, unitsSig) ->
          // Formula units are derived from batches + production, so re-derive them
          // whenever either list (or the stored numbers) changes. A no-op when nothing differs.
          if (unitsSig != lastUnitsSig) {
            lastUnitsSig = unitsSig
            viewModelScope.launch(com.example.platform.sarimIoDispatcher) {
              runCatching { repository.reconcileFormulaUnits() }
            }
          }
          _uiState.update { current ->
            current.copy(
              prefs = bundle.prefs,
              isOnline = bundle.isOnline,
              pendingSyncCount = bundle.pendingSyncCount,
              failedOps = bundle.failedOps,
              showFailedOps = current.showFailedOps && bundle.failedOps.isNotEmpty(),
              salesReps = bundle.salesReps,
              operatingCategories = bundle.operatingCategories,
              fieldExpenseCategories = bundle.fieldExpenseCategories,
              commissionCategories = bundle.commissionCategories,
              snapshot = bundle.snapshot,
              stores = bundle.stores,
              defaultStoreKey = bundle.defaultStoreKey,
              rawMaterials = bundle.rawMaterials,
              purchases = bundle.purchases,
              formulas = bundle.formulas,
              factoryBatches = bundle.factoryBatches,
              productionEntries = bundle.productionEntries,
              customers = bundle.customers,
              sales = bundle.sales,
              paymentEntities = bundle.paymentEntities,
              paymentTransactions = bundle.paymentTransactions,
              expenses = bundle.expenses,
              dailyLedger = bundle.dailyLedger,
              settlements = bundle.settlements,
              stockTransfers = bundle.stockTransfers,
              paymentTransfers = bundle.paymentTransfers,
              mixCalcs = bundle.mixCalcs,
              approvals = bundle.approvals,
              accounts = bundle.accounts,
              recycleBinItems = bundle.recycleBinItems,
              dbStructure = bundle.dbStructure,
              dbStructureSnapshot = bundle.dbStructureSnapshot,
              returnLogs = bundle.returnLogs,
              lastUpdatedMillis = bundle.lastUpdatedMillis,
            )
          }
        }
    }
  }

  /**
   * True when the cold-start splash should itself be the lock screen: the fingerprint lock is on and there is a
   * saved session to protect. The splash then waits for the unlock instead of finishing and being shown a second
   * time as a lock overlay.
   */
  fun coldStartLockActive(): Boolean {
    val p = _uiState.value.prefs
    return p.fingerprintLockEnabled && (cloud.currentSyncUser() != null || p.cachedSessionJson.isNotBlank())
  }

  /** [alreadyUnlocked]: the user just passed the lock on the splash itself, so do not lock again. */
  fun dismissSplash(alreadyUnlocked: Boolean = false) {
    viewModelScope.launch {
      val user = cloud.currentSyncUser()
      val cached = appPrefs.readCachedAccountSession()
      val hasValidCached = cached != null && cached.uid.isNotBlank() && cached.approved
      val online = isNetworkConnected()
      // Compulsory initial login: only allow entering without a live auth user when there is
      // already an approved prior login session and we are offline / hit an auth problem.
      val canEnterWorkspace = user != null || (hasValidCached && !online)
      val prefs = _uiState.value.prefs
      if (!canEnterWorkspace && prefs.offlineModeActive) {
        runCatching { appPrefs.setOfflineMode(false) }
      }
      val lockNeeded = prefs.fingerprintLockEnabled && canEnterWorkspace && !alreadyUnlocked
      val cachedRoles = if (canEnterWorkspace) {
        cached?.let { RolesHelper.toUserRoleSet(it.roles, it.legacy) } ?: setOf(UserRole.ADMIN)
      } else {
        setOf(UserRole.ADMIN)
      }
      SarimUuid.currentAppMode = SarimUuid.deriveAppMode(RolesHelper.fromUserRoleSet(cachedRoles))
      SarimUuid.assignedManagerName = if (canEnterWorkspace) {
        cached?.takeIf { !it.legacy }?.name?.trim()?.takeIf { it.isNotBlank() }
      } else {
        null
      }
      if (deviceId.isBlank()) {
        deviceId = uuidRegistry.loadOrInitDeviceId(cached?.ts)
      }
      val display = if (canEnterWorkspace) {
        (cached?.name?.takeIf { it.isNotBlank() }
          ?: user?.displayName
          ?: user?.email?.substringBefore("@")
          ?: "GULL AND ZUBAIR").uppercase()
      } else {
        "GULL AND ZUBAIR"
      }
      _uiState.update { current ->
        val allowedTabs = current.copy(activeRoles = cachedRoles).visibleTabs()
        val nextTab = if (current.activeTab in allowedTabs) current.activeTab else allowedTabs.first()
        current.copy(
          showSplash = false,
          isOnline = online,
          isAuthenticated = canEnterWorkspace,
          isOfflineSession = canEnterWorkspace && user == null,
          isLockedByFingerprint = lockNeeded,
          currentUid = if (canEnterWorkspace) (user?.uid ?: cached?.uid.orEmpty()) else "",
          workspaceOwnerUid = if (canEnterWorkspace) cached?.ownerUid else null,
          isLegacyAccount = if (canEnterWorkspace) (cached?.legacy ?: false) else false,
          activeRoles = cachedRoles,
          activeTab = nextTab,
          activeRoute = if (current.activeStandalone == null) SarimRoute.routeForTab(nextTab) else current.activeRoute,
          signedInDisplayName = display,
          signedInEmail = if (canEnterWorkspace) (user?.email ?: cached?.email ?: prefs.savedEmail) else prefs.savedEmail,
        )
      }
    }
  }

  private suspend fun handleSessionDenied(reason: String) {
    sessionVerifiedOnline = false
    cloud.stopRealtimeListeners()
    cloud.clearCachedWorkspace()
    activeListenerKey = null
    lastInitialSyncedUid = null
    runCatching { appPrefs.clearAccountSession() }
    _uiState.update {
      it.copy(
        isAuthenticated = false,
        isOfflineSession = false,
        currentUid = "",
        workspaceOwnerUid = null,
        activeStandalone = null,
        authErrorMessage = reason,
      )
    }
    runCatching { onSignOutCallback?.invoke() }
  }

  fun onFirebaseAuthChanged(user: SyncUser?) {
    currentFirebaseUser = user
    platform.setBackgroundSyncEnabled(user != null)
    if (user == null) {
      sessionVerifiedOnline = false
      lastInitialSyncedUid = null
      activeListenerKey = null
      cloud.stopRealtimeListeners()
      cloud.clearCachedWorkspace()
      if (!_uiState.value.isOfflineSession && _uiState.value.isAuthenticated) {
        _uiState.update {
          it.copy(
            isAuthenticated = false,
            currentUid = "",
            workspaceOwnerUid = null,
            activeStandalone = null,
          )
        }
      }
      return
    }

    viewModelScope.launch {
      val result = cloud.checkUserApprovedAndLoadSession(user, isNetworkConnected())
      when (result) {
        is SessionCheckResult.Allowed -> {
          applyApprovedSession(user, result.session)
        }
        is SessionCheckResult.Denied -> {
          handleSessionDenied(result.reason)
        }
        SessionCheckResult.OfflineFallback -> {
          restoreSessionOfflineFallback(user)
        }
      }
    }
  }

  private suspend fun applyApprovedSession(user: SyncUser, info: AccountSessionInfo) {
    sessionVerifiedOnline = true
    val existingStart = runCatching { appPrefs.getSessionStartMillis() }.getOrDefault(0L)
    val startMs = if (existingStart > 0L) existingStart else epochMillis()
    runCatching {
      appPrefs.saveAccountSession(info)
      appPrefs.setOfflineMode(false)
      if (existingStart <= 0L) appPrefs.setSessionStartMillis(startMs)
    }

    val roles = RolesHelper.toUserRoleSet(info.roles, info.legacy)
    SarimUuid.currentAppMode = SarimUuid.deriveAppMode(RolesHelper.fromUserRoleSet(roles))
    SarimUuid.assignedManagerName = info.takeIf { !it.legacy }?.name?.trim()?.takeIf { it.isNotBlank() }
    deviceId = uuidRegistry.loadOrInitDeviceId(startMs)
    val display = info.name.ifBlank { user.email?.substringBefore("@") ?: "GULL AND ZUBAIR" }.uppercase()
    _uiState.update { current ->
      val allowedTabs = current.copy(activeRoles = roles).visibleTabs()
      val nextTab = if (current.activeTab in allowedTabs) current.activeTab else allowedTabs.first()
      current.copy(
        isOnline = isNetworkConnected(),
        isAuthenticated = true,
        isOfflineSession = false,
        currentUid = info.uid,
        workspaceOwnerUid = info.ownerUid,
        isLegacyAccount = info.legacy,
        sessionStartMillis = startMs,
        authErrorMessage = null,
        signedInDisplayName = display,
        signedInEmail = info.email.ifBlank { user.email.orEmpty() },
        activeRoles = roles,
        activeTab = nextTab,
        activeRoute = if (current.activeStandalone == null) SarimRoute.routeForTab(nextTab) else current.activeRoute,
      )
    }

    ensureRealtimeListenersForSession(info)
    if (UserRole.ADMIN in roles && isNetworkConnected()) {
      refreshAccounts()
    }
    if (lastInitialSyncedUid != user.uid && isNetworkConnected()) {
      lastInitialSyncedUid = user.uid
      syncDataSilently()
    }
  }

  private suspend fun restoreSessionOfflineFallback(user: SyncUser) {
    sessionVerifiedOnline = false
    val email = (user.email ?: "").trim().lowercase()
    val cached = appPrefs.readCachedAccountSession()
    if (cached != null && !cached.approved && (cached.uid == user.uid || cached.email.equals(email, ignoreCase = true))) {
      runCatching { appPrefs.clearAccountSession() }
      _uiState.update {
        it.copy(
          isAuthenticated = false,
          isOfflineSession = false,
          currentUid = "",
          authErrorMessage = "Access denied. Your account has been suspended. Contact the administrator.",
        )
      }
      runCatching { onSignOutCallback?.invoke() }
      return
    }

    val info = if (cached != null && (cached.uid == user.uid || cached.email.equals(email, ignoreCase = true))) {
      cached
    } else {
      val localAcct = _uiState.value.accounts.firstOrNull {
        it.uid == user.uid || (email.isNotBlank() && it.email.equals(email, ignoreCase = true))
      }
      if (localAcct != null && !localAcct.approved) {
        _uiState.update {
          it.copy(
            isAuthenticated = false,
            authErrorMessage = "Access denied. Your account has been suspended. Contact the administrator.",
          )
        }
        runCatching { onSignOutCallback?.invoke() }
        return
      }
      val parsedRoles = localAcct?.let { RolesHelper.parseRolesCsv(it.rolesCsv) } ?: listOf("admin")
      AccountSessionInfo(
        uid = user.uid,
        email = email,
        name = localAcct?.name ?: user.displayName ?: email.substringBefore("@").ifBlank { "GULL AND ZUBAIR" },
        roles = parsedRoles,
        ownerUid = localAcct?.ownerUid?.takeIf { it.isNotBlank() },
        legacy = localAcct == null,
        approved = true,
      )
    }

    val roles = RolesHelper.toUserRoleSet(info.roles, info.legacy)
    val startMs = runCatching { appPrefs.getSessionStartMillis() }.getOrDefault(0L).takeIf { it > 0L }
      ?: epochMillis()
    SarimUuid.currentAppMode = SarimUuid.deriveAppMode(RolesHelper.fromUserRoleSet(roles))
    SarimUuid.assignedManagerName = info.takeIf { !it.legacy }?.name?.trim()?.takeIf { it.isNotBlank() }
    deviceId = uuidRegistry.loadOrInitDeviceId(startMs)
    _uiState.update { current ->
      val allowedTabs = current.copy(activeRoles = roles).visibleTabs()
      val nextTab = if (current.activeTab in allowedTabs) current.activeTab else allowedTabs.first()
      current.copy(
        isOnline = isNetworkConnected(),
        isAuthenticated = true,
        isOfflineSession = false,
        currentUid = info.uid,
        workspaceOwnerUid = info.ownerUid,
        isLegacyAccount = info.legacy,
        sessionStartMillis = startMs,
        authErrorMessage = null,
        signedInDisplayName = info.name.uppercase(),
        signedInEmail = email,
        activeRoles = roles,
        activeTab = nextTab,
        activeRoute = if (current.activeStandalone == null) SarimRoute.routeForTab(nextTab) else current.activeRoute,
      )
    }
  }

  private fun ensureRealtimeListenersForSession(info: AccountSessionInfo) {
    val wsUid = info.ownerUid?.takeIf { it.isNotBlank() } ?: info.uid
    val derived = RolesHelper.deriveSession(if (info.legacy && info.roles.isEmpty()) listOf("admin") else info.roles)
    val isAdmin = derived.mode == "admin"
    val isGated = !isAdmin && !info.ownerUid.isNullOrBlank()
    val key = "${info.uid}|$wsUid|$isAdmin|$isGated"
    if (activeListenerKey == key) return
    activeListenerKey = key
    cloud.startRealtimeListeners(
      selfUid = info.uid,
      wsUid = wsUid,
      selfEmail = info.email,
      isAdmin = isAdmin,
      isGated = isGated,
      callbacks = realtimeCallbacks,
    )
  }

  private suspend fun applyLiveSessionUpdate(info: AccountSessionInfo) {
    val prev = _uiState.value
    if (prev.currentUid != info.uid) return
    val nextRoles = RolesHelper.toUserRoleSet(info.roles, info.legacy)
    val rolesChanged = nextRoles != prev.activeRoles
    SarimUuid.currentAppMode = SarimUuid.deriveAppMode(RolesHelper.fromUserRoleSet(nextRoles))
    SarimUuid.assignedManagerName = info.takeIf { !it.legacy }?.name?.trim()?.takeIf { it.isNotBlank() }
    runCatching { appPrefs.saveAccountSession(info) }
    val nextDisplay = info.name.ifBlank { prev.signedInDisplayName }.uppercase()
    _uiState.update { current ->
      val allowedTabs = current.copy(activeRoles = nextRoles).visibleTabs()
      val nextTab = if (current.activeTab in allowedTabs) current.activeTab else allowedTabs.first()
      current.copy(
        activeRoles = nextRoles,
        workspaceOwnerUid = info.ownerUid,
        isLegacyAccount = info.legacy,
        signedInDisplayName = nextDisplay,
        activeTab = nextTab,
        activeRoute = if (current.activeStandalone == null) SarimRoute.routeForTab(nextTab) else current.activeRoute,
      )
    }
    ensureRealtimeListenersForSession(info)
    if (rolesChanged) {
      val label = RolesHelper.roleNames(if (info.legacy && info.roles.isEmpty()) listOf("admin") else info.roles)
      postStatus("Your roles were updated: $label")
      if (UserRole.ADMIN in nextRoles) {
        refreshAccounts()
      }
      syncDataSilently()
    }
  }

  private suspend fun performForcedSignOut(reason: String) {
    pingPullJob?.cancel()
    sessionVerifiedOnline = false
    cloud.stopRealtimeListeners()
    cloud.clearCachedWorkspace()
    activeListenerKey = null
    lastInitialSyncedUid = null
    lastLiveDiagnostics = null
    SarimUuid.currentAppMode = SarimUuid.MODE_ADMIN
    SarimUuid.assignedManagerName = null
    runCatching { appPrefs.clearAccountSession() }
    runCatching { syncRepo.wipeAllLocalWorkspaceData() }
    runCatching { uuidRegistry.clearDeviceIdStorage() }
    deviceId = runCatching { uuidRegistry.loadOrInitDeviceId() }.getOrDefault("")
    runCatching { repository.initDefaults() }
    _uiState.update {
      SarimUiState(
        showSplash = false,
        isAuthenticated = false,
        authErrorMessage = reason,
        prefs = it.prefs.copy(offlineModeActive = false, cachedSessionJson = "", sessionStartMillis = 0L),
      )
    }
    runCatching { onSignOutCallback?.invoke() }
  }

  /**
   * Cached offline fallback is permitted ONLY when an approved prior login session already exists.
   * Unauthenticated callers cannot bypass initial login.
   */
  fun enterOfflineSession(emailHint: String) {
    viewModelScope.launch {
      val cached = appPrefs.readCachedAccountSession()
      val hasValidCached = cached != null && cached.uid.isNotBlank() && cached.approved
      if (!hasValidCached) {
        runCatching { appPrefs.setOfflineMode(false) }
        _uiState.update {
          it.copy(
            isAuthenticated = false,
            isOfflineSession = false,
            authErrorMessage = "Initial login is required before opening the workspace.",
          )
        }
        return@launch
      }
      val resolved = cached
      val roles = RolesHelper.toUserRoleSet(resolved.roles, resolved.legacy)
      SarimUuid.currentAppMode = SarimUuid.deriveAppMode(RolesHelper.fromUserRoleSet(roles))
      SarimUuid.assignedManagerName = resolved.takeIf { !it.legacy }?.name?.trim()?.takeIf { it.isNotBlank() }
      sessionVerifiedOnline = false
      if (deviceId.isBlank()) {
        deviceId = runCatching { uuidRegistry.loadOrInitDeviceId(resolved.ts) }.getOrDefault("")
      }
      repository.initDefaults()
      val cleanEmail = resolved.email.ifBlank { emailHint.trim().lowercase() }
      val display = resolved.name.ifBlank { cleanEmail.substringBefore("@").ifBlank { "GULL AND ZUBAIR" } }.uppercase()
      _uiState.update {
        val allowedTabs = it.copy(activeRoles = roles).visibleTabs()
        val nextTab = if (it.activeTab in allowedTabs) it.activeTab else allowedTabs.first()
        it.copy(
          isOnline = isNetworkConnected(),
          isAuthenticated = true,
          isOfflineSession = cloud.currentSyncUser() == null,
          isLockedByFingerprint = false,
          currentUid = resolved.uid,
          workspaceOwnerUid = resolved.ownerUid,
          isLegacyAccount = resolved.legacy,
          signedInDisplayName = display,
          signedInEmail = cleanEmail,
          activeRoles = roles,
          activeTab = nextTab,
          activeRoute = if (it.activeStandalone == null) SarimRoute.routeForTab(nextTab) else it.activeRoute,
        )
      }
    }
  }

  /** Admin devices register for approval alerts once notifications are allowed. */
  fun registerPush() {
    val st = _uiState.value
    if (!st.isAuthenticated || !st.isAdmin || st.isOfflineSession || !isNetworkConnected()) return
    viewModelScope.launch { runCatching { cloud.registerPushToken() } }
  }

  private var wasBackgroundedForLock: Boolean = false
  private var backgroundedAtMs: Long = 0L

  /** Tap on an approval alert. */
  fun openApprovalsFromPush() {
    if (_uiState.value.isAdmin) openStandalone(StandaloneScreen.Approvals)
  }

  fun consumePendingRecordFocus() {
    _uiState.update { it.copy(pendingRecordFocus = null) }
  }

  /** From the entity overlay: switch to Payments and open the entry in edit mode. */
  fun requestPaymentEdit(txId: String) {
    selectTab(MainTab.PAYMENTS, clearSubScreens = true)
    _uiState.update { it.copy(pendingPaymentEditId = txId) }
  }

  /** Open Payment Transfer focused on this transfer and loaded into edit mode. */
  fun openTransferForEdit(transferId: String) {
    _uiState.update {
      it.copy(
        pendingRecordFocus = PendingRecordFocus("payment_transfer", transferId),
        pendingTransferEditId = transferId,
      )
    }
    openStandalone(StandaloneScreen.PaymentTransfer, replaceCurrent = true)
  }

  fun consumeTransferEditRequest() {
    _uiState.update { it.copy(pendingTransferEditId = null) }
  }

  /** Customer screen "Edit": switch to the Sales / Rep tab and open the record in its edit form. */
  fun requestSaleEdit(saleId: String, isRep: Boolean) {
    selectTab(if (isRep) MainTab.REP_SALES else MainTab.SALES, clearSubScreens = true)
    _uiState.update { it.copy(pendingSaleEdit = PendingSaleEdit(saleId, isRep)) }
  }

  fun consumeSaleEditRequest() {
    _uiState.update { it.copy(pendingSaleEdit = null) }
  }

  fun consumePaymentEditRequest() {
    _uiState.update { it.copy(pendingPaymentEditId = null) }
  }

  /** Jump to Payments tab and pre-select this entity for a new payment. */
  fun openEntityPaymentFromDetails(entityId: String) {
    selectTab(MainTab.PAYMENTS, clearSubScreens = true)
    _uiState.update { it.copy(pendingPreselectedEntityId = entityId, pendingPaymentEditId = null) }
  }

  fun consumePreselectedEntityRequest() {
    _uiState.update { it.copy(pendingPreselectedEntityId = null) }
  }

  /**
   * Runs [onFound] as soon as [found] is true for the UI state. Right after a cold start (for example from the call
   * summary's "Open account") the ledger lists may still be loading, so wait a few seconds for the record instead of
   * giving up at once and dropping the person on the wrong screen.
   */
  private fun openWhenLoaded(found: (SarimUiState) -> Boolean, onFound: () -> Unit, onMissing: () -> Unit) {
    if (found(_uiState.value)) {
      onFound()
      return
    }
    viewModelScope.launch {
      val ready = withTimeoutOrNull(6_000L) { _uiState.first { found(it) } }
      if (ready != null) onFound() else onMissing()
    }
  }

  fun openNotificationTarget(target: com.example.data.remote.NotificationTarget) {
    // The person asked for this exact screen, so a queued "restore where I was" must not replace it afterwards.
    _pendingRestore.value = null
    val st = _uiState.value
    when (target.k) {
      "view" -> when (target.id) {
        "approvals" -> openApprovalsFromPush()
        "recycle-bin" -> openStandalone(StandaloneScreen.RecycleBin)
        "store-manager" -> openStandalone(StandaloneScreen.StoreManager)
        "formula-store" -> openStandalone(StandaloneScreen.FormulaStore)
        "daily-ledger" -> openRoute(SarimRoute.Ledger)
        "tab:sales" -> selectTab(MainTab.SALES)
        "tab:rep" -> selectTab(MainTab.REP_SALES)
        "tab:prod" -> selectTab(MainTab.PRODUCTION)
        "tab:calc" -> selectTab(MainTab.CALCULATOR)
        "tab:factory" -> selectTab(MainTab.FACTORY)
        "tab:payments" -> selectTab(MainTab.PAYMENTS)
      }
      "sales", "rep" -> {
        val isRep = target.k == "rep"
        val sale = st.sales.firstOrNull { !it.isDeleted && it.id == target.id }
        if (sale != null && sale.customerId.isNotBlank()) {
          _uiState.update { it.copy(pendingRecordFocus = PendingRecordFocus(target.k, target.id)) }
          openStandalone(
            if (isRep) StandaloneScreen.RepCustomerDetails(sale.customerId)
            else StandaloneScreen.CustomerDetails(sale.customerId)
          )
        } else {
          selectTab(if (isRep) MainTab.REP_SALES else MainTab.SALES)
          if (sale == null) postStatus("That transaction is not available locally yet.")
        }
      }
      "entity" -> openWhenLoaded(
        found = { s -> s.paymentEntities.any { !it.isDeleted && it.id == target.id } },
        onFound = { openStandalone(StandaloneScreen.EntityDetails(target.id)) },
        onMissing = { postStatus("That entity is not available locally yet.") },
      )
      "customer" -> openWhenLoaded(
        found = { s -> s.customers.any { !it.isDeleted && it.id == target.id } },
        onFound = { openBuyerInsightCustomer(target.id) },
        onMissing = { postStatus("That customer is not available locally yet.") },
      )
      "clients" -> openWhenLoaded(
        found = { s -> s.customers.any { !it.isDeleted && it.isRepCustomer && it.id == target.id } },
        onFound = { openStandalone(StandaloneScreen.RepCustomerDetails(target.id)) },
        onMissing = { selectTab(MainTab.REP_SALES) },
      )
      "transactions" -> {
        val transfer = st.paymentTransfers.firstOrNull {
          !it.isDeleted && (it.id == target.id || it.outDocId == target.id || it.inDocId == target.id)
        }
        if (transfer != null) {
          _uiState.update { it.copy(pendingRecordFocus = PendingRecordFocus("payment_transfer", transfer.id)) }
          openStandalone(StandaloneScreen.PaymentTransfer)
        } else {
          val tx = st.paymentTransactions.firstOrNull { !it.isDeleted && it.id == target.id }
          if (tx != null && !tx.entityId.isNullOrBlank()) {
            _uiState.update { it.copy(pendingRecordFocus = PendingRecordFocus("transactions", tx.id)) }
            openStandalone(StandaloneScreen.EntityDetails(tx.entityId!!))
          } else {
            selectTab(MainTab.PAYMENTS)
          }
        }
      }
      "expenses" -> {
        val tx = st.paymentTransactions.firstOrNull {
          !it.isDeleted && (it.expenseId == target.id || it.id == target.id)
        }
        if (tx != null) {
          if (tx.type == "EXPENSE") {
            _uiState.update { it.copy(pendingRecordFocus = PendingRecordFocus("expenses", tx.id)) }
            openStandalone(StandaloneScreen.ExpenseDetails(tx.entityOrExpenseName))
          } else if (!tx.entityId.isNullOrBlank()) {
            _uiState.update { it.copy(pendingRecordFocus = PendingRecordFocus("transactions", tx.id)) }
            openStandalone(StandaloneScreen.EntityDetails(tx.entityId!!))
          } else {
            selectTab(MainTab.PAYMENTS)
          }
        } else {
          selectTab(MainTab.PAYMENTS)
        }
      }
      "production" -> {
        val transfer = st.stockTransfers.firstOrNull {
          !it.isDeleted && (it.id == target.id || it.outDocId == target.id || it.inDocId == target.id)
        }
        if (transfer != null) {
          _uiState.update { it.copy(pendingRecordFocus = PendingRecordFocus("stock_transfer", transfer.id)) }
          openStandalone(StandaloneScreen.StockTransfer)
        } else {
          _uiState.update { it.copy(pendingRecordFocus = PendingRecordFocus("production", target.id)) }
          selectTab(MainTab.PRODUCTION)
        }
      }
      "factory" -> {
        _uiState.update { it.copy(pendingRecordFocus = PendingRecordFocus("factory", target.id)) }
        selectTab(MainTab.FACTORY)
      }
      "calculator" -> {
        _uiState.update { it.copy(pendingRecordFocus = PendingRecordFocus("calculator", target.id)) }
        selectTab(MainTab.CALCULATOR)
      }
      "daily_ledger" -> {
        _uiState.update { it.copy(pendingRecordFocus = PendingRecordFocus("daily_ledger", target.id)) }
        openRoute(SarimRoute.Ledger)
      }
    }
  }

  // ---- limited navigation memory (restore the open tab/detail screen after Android reclaims the app)
  private val _pendingRestore = MutableStateFlow<String?>(null)
  val pendingRestore: StateFlow<String?> = _pendingRestore.asStateFlow()
  private var navMemoryOffered = false
  private var lastBackgroundedAtMs = 0L

  /** When the app was last sent to the background (persisted by the host), so a cold start inside the grace window skips the lock. */
  fun offerLastBackgrounded(atMs: Long) {
    lastBackgroundedAtMs = atMs
  }

  /** Offer a remembered location once per process; ignored on later calls (rotation keeps the live state). */
  fun offerNavMemory(raw: String?) {
    if (navMemoryOffered) return
    navMemoryOffered = true
    if (!raw.isNullOrBlank()) _pendingRestore.value = raw
  }

  /** Apply the queued location. Called by the shell once it is composed and the app is unlocked. */
  fun applyPendingNavRestore() {
    val raw = _pendingRestore.value ?: return
    _pendingRestore.value = null
    val st = _uiState.value
    if (!st.isAuthenticated || st.showSplash || st.isLockedByFingerprint) return
    when (val target = com.example.ui.navigation.NavMemory.decode(raw)) {
      is com.example.ui.navigation.NavMemory.Target.Tab -> if (target.tab != st.activeTab || st.activeStandalone != null) selectTab(target.tab)
      is com.example.ui.navigation.NavMemory.Target.Screen -> if (st.activeStandalone != target.screen) openStandalone(target.screen)
      null -> Unit
    }
  }

  fun unlockFingerprint() {
    wasBackgroundedForLock = false
    _uiState.update { it.copy(isLockedByFingerprint = false) }
  }

  fun onAppForegroundChanged(foreground: Boolean) {
    platform.onForegroundChanged(foreground)
  }

  fun onAppBackgrounded(isChangingConfigurations: Boolean) {
    if (isChangingConfigurations) return
    // Leaving the app: upload anything still pending as soon as a connection exists (no-op when nothing is pending).
    platform.enqueueBackgroundSync()
    val st = _uiState.value
    if (!st.isAuthenticated || st.showSplash) return
    if (com.example.util.AppLockGuard.isSuppressed()) {
      wasBackgroundedForLock = false
      return
    }
    if (st.prefs.fingerprintLockEnabled) {
      wasBackgroundedForLock = true
      backgroundedAtMs = epochMillis()
      if (!st.isLockedByFingerprint) {
        _uiState.update { it.copy(isLockedByFingerprint = true) }
      }
    }
  }

  private var balancesRebuilt = false

  private companion object NavLockConfig {
    /** Re-lock immediately whenever the app leaves the foreground without any grace window. */
    const val LOCK_GRACE_MS: Long = 0L
  }

  fun onAppResumed() {
    checkDateRollover()
    val onlineNow = isNetworkConnected()
    _uiState.update { if (it.isOnline != onlineNow) it.copy(isOnline = onlineNow) else it }
    if (onlineNow) {
      viewModelScope.launch { reverifyAndRefreshFromFirestore(minPullIntervalMs = 15_000L) }
    } else {
      autoSyncPending()
    }
    val st0 = _uiState.value
    if (!balancesRebuilt && st0.isAuthenticated && !st0.showSplash) {
      balancesRebuilt = true
      viewModelScope.launch { runCatching { repository.rebuildCustomerBalances() } }
    }
    val suppressed = com.example.util.AppLockGuard.consumeIfSuppressed()
    val st = _uiState.value
    if (suppressed) {
      wasBackgroundedForLock = false
      return
    }
    if (wasBackgroundedForLock) {
      wasBackgroundedForLock = false
      val awayMs = epochMillis() - backgroundedAtMs
      if (LOCK_GRACE_MS > 0L && awayMs < LOCK_GRACE_MS) return
      if (st.prefs.fingerprintLockEnabled && st.isAuthenticated && !st.showSplash && !st.isLockedByFingerprint) {
        _uiState.update { it.copy(isLockedByFingerprint = true) }
      }
    }
  }

  fun logout(onPerformFirebaseSignOut: () -> Unit) {
    logoutPrepJob?.cancel()
    val st = _uiState.value
    val onlineNow = isNetworkConnected()
    val initialPending = st.pendingSyncCount
    val initialOffline = !st.isOfflineSession && st.isAuthenticated && !onlineNow

    fun buildLogoutDialog(pending: Int, offline: Boolean): AppDialogRequest {
      val body = when {
        pending > 0 -> "$pending local change(s) have not been synced to the cloud yet. Signing out will clear local workspace data on this device. Sign out anyway?"
        offline -> "You are currently offline so cloud sync could not verify pending changes. Signing out will clear local workspace data. Sign out anyway?"
        else -> "Are you sure you want to sign out of ${st.signedInDisplayName}?"
      }
      return AppDialogRequest(
        title = "Logout",
        body = body,
        tone = if (pending > 0 || offline) DialogTone.WARNING else DialogTone.CONFIRM,
        confirmLabel = "Logout",
        onConfirm = {
          logoutPrepJob?.cancel()
          logoutPrepJob = null
          viewModelScope.launch {
            withTimeoutOrNull(2_500L) { runCatching { cloud.removePushToken() } }
            pingPullJob?.cancel()
            sessionVerifiedOnline = false
            cloud.stopRealtimeListeners()
            cloud.clearCachedWorkspace()
            activeListenerKey = null
            lastInitialSyncedUid = null
            lastLiveDiagnostics = null
            SarimUuid.currentAppMode = SarimUuid.MODE_ADMIN
            SarimUuid.assignedManagerName = null
            runCatching { appPrefs.clearAccountSession() }
            runCatching { syncRepo.wipeAllLocalWorkspaceData() }
            runCatching { uuidRegistry.clearDeviceIdStorage() }
            deviceId = runCatching { uuidRegistry.loadOrInitDeviceId() }.getOrDefault("")
            runCatching { repository.initDefaults() }
            runCatching { onPerformFirebaseSignOut() }
            _uiState.update { current ->
              SarimUiState(
                showSplash = false,
                isAuthenticated = false,
                prefs = current.prefs.copy(offlineModeActive = false, cachedSessionJson = "", sessionStartMillis = 0L),
              )
            }
          }
        },
      )
    }

    val shownDialog = buildLogoutDialog(initialPending, initialOffline)
    showDialog(shownDialog)

    logoutPrepJob = viewModelScope.launch {
      var pending = runCatching { syncRepo.countPendingSync() }.getOrDefault(initialPending)
      var syncIncompleteOffline = initialOffline
      if (pending > 0 && !st.isOfflineSession && st.isAuthenticated && isNetworkConnected()) {
        val synced = withTimeoutOrNull(8_000L) {
          syncRepo.syncWithFirestore(isGated = st.isGatedSession, session = currentSessionInfo())
        }
        if (synced == null || synced.isFailure) {
          syncIncompleteOffline = true
        }
        pending = runCatching { syncRepo.countPendingSync() }.getOrDefault(pending)
      }
      if (pending != initialPending || syncIncompleteOffline != initialOffline) {
        val updated = buildLogoutDialog(pending, syncIncompleteOffline)
        _uiState.update { cur ->
          if (cur.activeDialog === shownDialog) cur.copy(activeDialog = updated) else cur
        }
      }
    }
  }

  // =====================================================================
  // App Accounts Management (mirrors app-accounts.screen.html)
  // =====================================================================

  fun refreshAccounts() {
    val wsUid = workspaceRootUid()
    if (wsUid.isBlank() || !_uiState.value.isAdmin || !isNetworkConnected()) return
    viewModelScope.launch {
      cloud.loadWorkspaceAccounts(wsUid).getOrNull()?.let { list ->
        syncRepo.replaceAccountsFromCloud(list)
        refreshDiagnostics()
      }
    }
  }

  fun submitNewAccount(
    email: String,
    password: String,
    name: String,
    roles: Set<UserRole>,
    onClearForm: () -> Unit,
  ) {
    if (!_uiState.value.isAdmin) {
      postStatus("Only admins can manage accounts")
      return
    }
    if (!isNetworkConnected()) {
      showDialog(AppDialogRequest("Offline", "Internet connection is required to add or link accounts.", tone = DialogTone.WARNING, cancelLabel = null))
      return
    }
    val wsUid = workspaceRootUid()
    if (wsUid.isBlank()) return
    val roleKeys = RolesHelper.fromUserRoleSet(roles)
    if (roleKeys.isEmpty()) {
      showDialog(AppDialogRequest("Role Required", "Pick at least one role for this account.", tone = DialogTone.ERROR, cancelLabel = null))
      return
    }

    viewModelScope.launch {
      _uiState.update { it.copy(isAccountActionBusy = true) }
      try {
        val prepRes = cloud.prepareAdminAccount(email, password, name, roleKeys, wsUid)
        prepRes.fold(
          onSuccess = { prep ->
            when (prep) {
              is AdminAccountPrepareResult.Blocked -> {
                showDialog(AppDialogRequest(prep.title, prep.message, tone = DialogTone.ERROR, cancelLabel = null))
              }
              is AdminAccountPrepareResult.NeedsAdoptConfirm -> {
                showDialog(
                  AppDialogRequest(
                    title = "Existing Login Found",
                    body = "The email ${prep.email} already has a login. Add it to this workspace with roles: ${RolesHelper.roleNames(prep.roles)}?",
                    tone = DialogTone.CONFIRM,
                    confirmLabel = "Add to Workspace",
                    onConfirm = {
                      viewModelScope.launch {
                        finalizeAccountAndSync(prep.uid, prep.email, prep.name, prep.roles, wsUid, onClearForm)
                      }
                    },
                  )
                )
              }
              is AdminAccountPrepareResult.Ready -> {
                finalizeAccountAndSync(prep.uid, prep.email, prep.name, prep.roles, wsUid, onClearForm)
              }
            }
          },
          onFailure = { err ->
            showDialog(AppDialogRequest("Add Account Failed", err.message ?: "Unable to add account.", tone = DialogTone.ERROR, cancelLabel = null))
          },
        )
      } finally {
        _uiState.update { it.copy(isAccountActionBusy = false) }
      }
    }
  }

  private suspend fun finalizeAccountAndSync(
    uid: String,
    email: String,
    name: String,
    roles: List<String>,
    wsUid: String,
    onClearForm: () -> Unit,
  ) {
    _uiState.update { it.copy(isAccountActionBusy = true) }
    try {
      val res = cloud.finalizeAdminAccount(uid, email, name, roles, wsUid)
      res.fold(
        onSuccess = { acct ->
          repository.upsertLocalAppAccount(acct)
          if ("rep" in roles) {
            repository.ensureRepInList(acct.name)
            syncRepo.syncWithFirestore(isGated = false, session = currentSessionInfo())
          }
          refreshAccounts()
          refreshDiagnostics()
          onClearForm()
          postStatus("Added account (${acct.email})")
        },
        onFailure = { err ->
          showDialog(AppDialogRequest("Save Account Failed", err.message ?: "Unable to save account.", tone = DialogTone.ERROR, cancelLabel = null))
        },
      )
    } finally {
      _uiState.update { it.copy(isAccountActionBusy = false) }
    }
  }

  fun toggleAccountRole(acct: AppAccountEntity, roleKey: String) {
    if (!_uiState.value.isAdmin) return
    if (!isNetworkConnected()) {
      showDialog(AppDialogRequest("No Internet", "Internet connection is required to change roles.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
      return
    }
    val targetUid = acct.uid.ifBlank { acct.id }
    val wsUid = workspaceRootUid()
    val currentRoles = RolesHelper.parseRolesCsv(acct.rolesCsv)
    val afterRoles = RolesHelper.toggleRole(currentRoles, roleKey)
    val isSelf = targetUid == _uiState.value.currentUid

    if ((isSelf || targetUid == wsUid) && "admin" !in afterRoles) {
      showDialog(
        AppDialogRequest(
          title = "Admin Role Required",
          body = if (targetUid == wsUid && !isSelf) {
            "The workspace owner's Admin role cannot be removed."
          } else {
            "You cannot remove your own Admin role while signed in."
          },
          tone = DialogTone.WARNING,
          cancelLabel = null,
        )
      )
      return
    }

    viewModelScope.launch {
      val removingRep = roleKey == "rep" && "rep" !in afterRoles
      val plan = if (removingRep) {
        val st = _uiState.value
        repository.repRemovalPlan(
          name = acct.name,
          repsList = st.salesReps,
          sales = st.sales,
          customers = st.customers,
          transactions = st.paymentTransactions,
        )
      } else null

      val copy = RolesHelper.describeRoleChange(acct.name, isSelf, roleKey, afterRoles)
      val extraNote = if (plan != null && plan.blocked) {
        "\n\nNote: ${acct.name} has ${plan.count} existing sales/client record(s), so their name will remain in historical dropdowns."
      } else ""

      showDialog(
        AppDialogRequest(
          title = copy.title,
          body = copy.message + extraNote,
          tone = if (copy.danger) DialogTone.PERMANENT else DialogTone.CONFIRM,
          confirmLabel = copy.confirmText,
          onConfirm = {
          viewModelScope.launch {
            _uiState.update { it.copy(isAccountActionBusy = true) }
            try {
              val res = cloud.adminUpdateAccountRoles(acct, afterRoles, wsUid)
              res.fold(
                onSuccess = {
                  val updated = acct.copy(
                    rolesCsv = afterRoles.joinToString(",") { it.uppercase() },
                    syncPending = false,
                  )
                  repository.upsertLocalAppAccount(updated)
                  if ("rep" in afterRoles) {
                    repository.ensureRepInList(acct.name)
                    syncRepo.syncWithFirestore(isGated = false, session = currentSessionInfo())
                  } else if (plan != null && plan.remove) {
                    repository.dropRepFromList(acct.name)
                    syncRepo.syncWithFirestore(isGated = false, session = currentSessionInfo())
                  }
                  if (isSelf) {
                    val updatedSession = currentSessionInfo()?.copy(roles = afterRoles, legacy = false)
                    if (updatedSession != null) applyLiveSessionUpdate(updatedSession)
                  }
                  refreshAccounts()
                  postStatus("Updated roles for ${acct.name}")
                },
                onFailure = { err ->
                  showDialog(AppDialogRequest("Role Update Failed", err.message ?: "Unable to update roles.", tone = DialogTone.ERROR, cancelLabel = null))
                },
              )
            } finally {
              _uiState.update { it.copy(isAccountActionBusy = false) }
            }
          }
          },
        )
      )
    }
  }

  fun toggleAccountSuspension(acct: AppAccountEntity) {
    if (!_uiState.value.isAdmin) return
    if (!isNetworkConnected()) {
      showDialog(AppDialogRequest("No Internet", "Internet connection is required to change account status.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
      return
    }
    val wsUid = workspaceRootUid()
    val targetUid = acct.uid.ifBlank { acct.id }
    if (targetUid == wsUid || targetUid == _uiState.value.currentUid) {
      showDialog(AppDialogRequest("Action Blocked", "You cannot suspend the workspace owner or your active account.", tone = DialogTone.WARNING, cancelLabel = null))
      return
    }
    val nextApproved = !acct.approved
    showDialog(
      AppDialogRequest(
        title = if (nextApproved) "Reinstate Account" else "Suspend Account",
        body = if (nextApproved) {
          "Restore sign-in access for ${acct.name} (${acct.email})?"
        } else {
          "Suspend ${acct.name} (${acct.email})? They will be signed out immediately and blocked until reinstated."
        },
        tone = if (nextApproved) DialogTone.CONFIRM else DialogTone.PERMANENT,
        confirmLabel = if (nextApproved) "Reinstate" else "Suspend",
        onConfirm = {
          viewModelScope.launch {
            _uiState.update { it.copy(isAccountActionBusy = true) }
            try {
              cloud.adminToggleAccountApproval(acct, nextApproved, wsUid).fold(
                onSuccess = {
                  repository.upsertLocalAppAccount(acct.copy(approved = nextApproved, syncPending = false))
                  refreshAccounts()
                  postStatus(if (nextApproved) "Reinstated ${acct.name}" else "Suspended ${acct.name}")
                },
                onFailure = { err ->
                  showDialog(AppDialogRequest("Update Failed", err.message ?: "Unable to update status.", tone = DialogTone.ERROR, cancelLabel = null))
                },
              )
            } finally {
              _uiState.update { it.copy(isAccountActionBusy = false) }
            }
          }
        },
      )
    )
  }

  fun removeAccount(acct: AppAccountEntity) {
    if (!_uiState.value.isAdmin) return
    if (!isNetworkConnected()) {
      showDialog(AppDialogRequest("No Internet", "Internet connection is required to remove accounts.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
      return
    }
    val wsUid = workspaceRootUid()
    val targetUid = acct.uid.ifBlank { acct.id }
    if (targetUid == wsUid || targetUid == _uiState.value.currentUid) {
      showDialog(AppDialogRequest("Action Blocked", "You cannot remove the workspace owner or your active account.", tone = DialogTone.WARNING, cancelLabel = null))
      return
    }
    viewModelScope.launch {
      val st = _uiState.value
      val plan = repository.repRemovalPlan(
        name = acct.name,
        repsList = st.salesReps,
        sales = st.sales,
        customers = st.customers,
        transactions = st.paymentTransactions,
      )
      val note = if (plan.blocked) {
        "\n\nExisting historical records (${plan.count}) for ${acct.name} remain preserved."
      } else ""

      showDialog(
        AppDialogRequest(
          title = "Remove Account",
          body = "Permanently remove ${acct.name} (${acct.email}) from this workspace?$note",
          tone = DialogTone.PERMANENT,
          confirmLabel = "Remove",
          onConfirm = {
          viewModelScope.launch {
            _uiState.update { it.copy(isAccountActionBusy = true) }
            try {
              cloud.adminRemoveAccount(acct, wsUid).fold(
                onSuccess = {
                  repository.deleteLocalAppAccount(acct.id)
                  if (plan.remove) {
                    repository.dropRepFromList(acct.name)
                    syncRepo.syncWithFirestore(isGated = false, session = currentSessionInfo())
                  }
                  refreshAccounts()
                  postStatus("Removed ${acct.name}")
                },
                onFailure = { err ->
                  showDialog(AppDialogRequest("Remove Account Failed", err.message ?: "Unable to remove account.", tone = DialogTone.ERROR, cancelLabel = null))
                },
              )
            } finally {
              _uiState.update { it.copy(isAccountActionBusy = false) }
            }
          }
          },
        )
      )
    }
  }

  // =====================================================================
  // Pending Approvals & Financial Year Close Broadcast
  // =====================================================================

  suspend fun resolveApproval(req: ApprovalRequestEntity, approved: Boolean) {
    resolveApprovals(listOf(req), approved)
  }

  suspend fun resolveApprovals(reqs: List<ApprovalRequestEntity>, approved: Boolean) {
    if (!isNetworkConnected()) {
      showDialog(AppDialogRequest("No Internet", "Internet is required to approve or discard actions.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
      throw IllegalStateException("Internet is required to approve or discard actions.")
    }
    val st = _uiState.value
    val res = syncRepo.resolveApprovals(
      items = reqs,
      approved = approved,
      deciderUid = st.currentUid,
      deciderName = st.signedInDisplayName,
    )
    if (res.isFailure) {
      throw res.exceptionOrNull() ?: IllegalStateException("Failed to resolve approval request(s).")
    }
    refreshDiagnostics()
  }

  val backupService = SarimBackupService(syncRepo, repository, dao, cloud)

  /** (email, uid) the encrypted backups are tied to. */
  fun backupIdentity(): Pair<String, String> = _uiState.value.signedInEmail to _uiState.value.currentUid

  private fun cloudAvailable(): Boolean = !_uiState.value.isOfflineSession && isNetworkConnected()

  private suspend fun broadcastYearSignal(type: String) {
    val now = epochMillis()
    val st = _uiState.value
    val activeDevId = deviceId.ifBlank { uuidRegistry.loadOrInitDeviceId() }.also { deviceId = it }
    val (fyCount, _, _) = repository.readYearCloseMeta()
    runCatching { appPrefs.setLastHandledYearCloseSignal(now) }
    cloud.pushSingletonDoc(
      SarimFirestoreSchema.COL_SETTINGS,
      "yearCloseSignal",
      SarimFirestoreSchema.yearCloseSignalPayload(type = type, triggeredAt = now, triggeredBy = activeDevId, fyCloseCount = fyCount),
    )
    syncRepo.syncWithFirestore(isGated = st.isGatedSession, session = currentSessionInfo())
  }

  /**
   * Close Financial Year: encrypted backup, merge into opening balances, cloud update, broadcast.
   * [onCloudWarning] is called when the cloud could not be fully brought along (offline, upload failed, or the
   * cross-device signal failed); the close itself is still complete on this device.
   */
  suspend fun closeFinancialYearSecure(
    password: String,
    onStage: (String, Float) -> Unit,
    onBackupReady: suspend (ByteArray) -> Unit,
    onCloudWarning: () -> Unit = {},
    onBackupFailed: suspend (Throwable) -> Boolean = { false },
    onModuleDone: (String, Int, Int) -> Unit = { _, _, _ -> },
  ): CloseYearResult {
    val (email, uid) = backupIdentity()
    val online = cloudAvailable()
    if (online) {
      // Push everything to the cloud first, so the cloud copy is a backup of the pre-close data too.
      // Not fatal when it fails (it warns and carries on; the encrypted local backup still gets written).
      onStage("Uploading cloud backup…", 0.03f)
      val uploaded = try {
        syncRepo.syncWithFirestore(isGated = _uiState.value.isGatedSession, session = currentSessionInfo()).isSuccess
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        false
      }
      if (!uploaded) onCloudWarning()
    } else {
      onCloudWarning()
    }
    val result = backupService.closeFinancialYear(email, password, uid, online, onStage, onBackupReady, onBackupFailed, onModuleDone)
    if (online) {
      // "Failed to write cross-device signal (non-fatal)". The data is already closed, so never report a failure here.
      try {
        broadcastYearSignal("close")
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        onCloudWarning()
      }
    }
    refreshDiagnostics()
    return result
  }

  private val closeYearLock = com.example.platform.SarimLock()
  private var closeYearRunningFlag = false
  private val _closeYear = MutableStateFlow(CloseYearUiState())
  val closeYear: StateFlow<CloseYearUiState> = _closeYear.asStateFlow()

  /**
   * "Backup Failed" confirm: the encrypted backup could not be made. Nothing has changed yet, so the safe
   * answer (also used if the dialog is dismissed or left unanswered for two minutes) is to abort.
   */
  private suspend fun confirmCloseWithoutBackup(error: Throwable): Boolean {
    _closeYear.value = _closeYear.value.copy(stage = "Backup could not be completed", progress = 0.05f)
    val answer = kotlinx.coroutines.CompletableDeferred<Boolean>()
    showDialog(
      AppDialogRequest(
        title = "Backup Failed",
        body = "Backup could not be completed (${error.message ?: "unknown error"}).\n\nDo you want to proceed with closing the financial year anyway?\n\n⚠ This is irreversible — proceed only if you have an existing backup.",
        tone = DialogTone.PERMANENT,
        confirmLabel = "Proceed Anyway",
        cancelLabel = "Abort",
        onConfirm = { answer.complete(true) },
        onCancel = { answer.complete(false) },
      ),
    )
    return kotlinx.coroutines.withTimeoutOrNull(120_000L) { answer.await() } ?: false
  }

  /** The per-module compaction preview. */
  suspend fun previewCloseYear(): com.example.data.backup.CloseYearSummary = backupService.previewCloseYear()

  fun clearCloseYearError() {
    if (_closeYear.value.error != null && !_closeYear.value.running) _closeYear.value = _closeYear.value.copy(error = null, wrongPassword = false)
  }

  /** Leave the finished (or failed) close behind so the next visit starts from the preview again. */
  fun resetCloseYear() {
    val running = com.example.platform.sarimSynchronized(closeYearLock) { closeYearRunningFlag }
    if (!running) _closeYear.value = CloseYearUiState()
  }

  /**
   * Runs in the ViewModel so leaving the screen
   * cannot cancel it halfway; a second start while one is running is refused.
   */
  fun startCloseFinancialYear(password: String, persistBackup: suspend (String, ByteArray) -> Result<String>) {
    val acquired = com.example.platform.sarimSynchronized(closeYearLock) {
      if (closeYearRunningFlag) false else { closeYearRunningFlag = true; true }
    }
    if (!acquired) return
    _closeYear.value = CloseYearUiState(running = true, stage = "Verifying password…", progress = 0.01f)
    viewModelScope.launch {
      try {
        val check = verifyPasswordForSensitiveAction(password)
        if (check.isFailure) {
          _closeYear.value = CloseYearUiState(
            error = check.exceptionOrNull()?.message ?: "Incorrect password — please try again.",
            wrongPassword = true,
          )
          return@launch
        }
        var cloudSyncIncomplete = false
        val result = closeFinancialYearSecure(
          password = password,
          onCloudWarning = { cloudSyncIncomplete = true },
          onStage = { text, p -> _closeYear.value = _closeYear.value.copy(stage = text, progress = p) },
          onBackupFailed = { err -> confirmCloseWithoutBackup(err) },
          onModuleDone = { collection, merged, removed ->
            _closeYear.value = _closeYear.value.copy(liveRows = _closeYear.value.liveRows + (collection to CloseYearLiveRow(merged, removed)))
          },
          onBackupReady = { bytes ->
            val now = epochMillis()
            val name = "NaswarDealers_YearClose_${SarimFormat.dateInput(now)}_${now % 100000}.gznd"
            _closeYear.value = _closeYear.value.copy(backupName = name, backupBytes = bytes)
            persistBackup(name, bytes).onSuccess { path -> _closeYear.value = _closeYear.value.copy(autoSavedPath = path) }
          },
        )
        val (count, _, lastDate) = repository.readYearCloseMeta()
        _closeYear.value = _closeYear.value.copy(
          running = false,
          stage = "Done",
          progress = 1f,
          result = result,
          closeCount = count.coerceAtLeast(1),
          closedDate = lastDate ?: SarimFormat.dateInput(epochMillis()),
          cloudSyncIncomplete = cloudSyncIncomplete,
        )
        // Device notification: 'Financial year closed'.
        platform.notifyStatus("Financial year closed. The year-end close finished. Balances were carried forward and old records were merged.")
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        _closeYear.value = CloseYearUiState(error = e.message ?: "Unable to close the financial year.")
      } finally {
        com.example.platform.sarimSynchronized(closeYearLock) { closeYearRunningFlag = false }
        if (_closeYear.value.running) _closeYear.value = _closeYear.value.copy(running = false)
      }
    }
  }

  suspend fun restoreMergeSecure(preview: BackupPreview): RestoreSummary {
    val summary = backupService.applyMergeRestore(preview)
    refreshDiagnostics()
    return summary
  }

  suspend fun restoreYearCloseSecure(preview: BackupPreview, honourDeletions: Boolean): RestoreSummary {
    val online = cloudAvailable()
    val summary = backupService.applyYearCloseRestore(preview, honourDeletions, online)
    if (online) broadcastYearSignal("restore")
    refreshDiagnostics()
    return summary
  }

  // =====================================================================
  // Navigation, Preferences & Diagnostics
  // =====================================================================

  fun redactMoney(shown: String, hiddenFallback: String = "••••"): String =
    if (_uiState.value.hideMoneyFigures) hiddenFallback else shown

  fun requestCancelEdit(hasChanges: Boolean = true, onDiscard: () -> Unit) {
    if (!hasChanges) {
      onDiscard()
      return
    }
    showDialog(
      AppDialogRequest(
        title = "Discard Changes?",
        body = "You have unsaved edits. Discard your changes and exit edit mode?",
        tone = DialogTone.WARNING,
        confirmLabel = "Discard",
        cancelLabel = "Keep Editing",
        onConfirm = { _ -> onDiscard() },
      )
    )
  }

  /**
   * "Save / Update / Send for Approval" confirmation.
   * Call after validation; [onConfirm] runs only when the person confirms.
   */
  fun confirmSave(
    label: String,
    details: List<Pair<String, String>> = emptyList(),
    isUpdate: Boolean = false,
    verb: String = "Save",
    warning: String? = null,
    shareAfterSave: ShareAfterSave? = null,
    partialUpdate: Boolean = false,
    onConfirm: () -> Unit,
  ) {
    val gated = _uiState.value.isGatedSession
    val v = if (isUpdate) "Update" else verb
    val title = if (gated) "${if (isUpdate) "Send Update for" else "Send for"} Approval: $label?" else "$v $label?"
    val confirmWord = when {
      gated -> if (isUpdate) "Send Update for Approval" else "Send for Approval"
      warning != null -> "$v Anyway"
      else -> v
    }
    val lines = details.mapNotNull { (k, value) ->
      val t = value.replace(Regex("\\s+"), " ").trim()
      if (t.isEmpty()) null else "$k: ${if (t.length > 44) t.take(43) + "…" else t}"
    }
    val tail = when {
      gated -> "The admin must approve it before it becomes part of the shared records."
      isUpdate && partialUpdate -> "Only the listed changed fields will be updated."
      isUpdate -> "The existing record will be replaced."
      lines.isEmpty() -> "Please review the details before continuing."
      else -> ""
    }
    val body = buildString {
      append(lines.joinToString("\n"))
      if (tail.isNotEmpty()) { if (isNotEmpty()) append("\n\n"); append(tail) }
      if (warning != null) { if (isNotEmpty()) append("\n\n"); append("Warning: $warning") }
    }
    platform.tapFeedback()
    showDialog(
      AppDialogRequest(
        title = title,
        body = body,
        tone = if (warning != null || isUpdate) DialogTone.WARNING else DialogTone.CONFIRM,
        confirmLabel = confirmWord,
        onConfirm = { onConfirm() },
        // A gated session only sends the entry for approval, so there is nothing to invoice yet.
        checkbox = if (shareAfterSave != null && !gated) DialogCheckbox(
          label = "Share invoice after saving",
          checked = platform.getFlag("shareInvoiceAfterSave", false),
          confirmLabelWhenChecked = "$confirmWord & Share",
          onChanged = { on ->
            platform.setFlag("shareInvoiceAfterSave", on)
            _pendingInvoiceShare.value = if (on) {
              PendingInvoiceShare(shareAfterSave.kind, shareAfterSave.name.trim(), SarimFormat.dateInput(shareAfterSave.dateEpoch), epochMillis())
            } else null
          },
        ) else null,
      )
    )
  }

  private val _incomingBackup = MutableStateFlow<com.example.data.backup.IncomingBackup?>(null)
  /** A `.gznd` file opened from outside the app; consumed by the Backup & Restore screen. */
  val incomingBackup: StateFlow<com.example.data.backup.IncomingBackup?> = _incomingBackup

  /** Called once the session is ready: jump to Backup & Restore and start the restore flow. */
  fun openBackupImport(file: com.example.data.backup.IncomingBackup) {
    if (!_uiState.value.isAdmin) {
      showDialog(AppDialogRequest("Restore Not Available", "Your account can't restore backups.", tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
      return
    }
    _incomingBackup.value = file
    openStandalone(StandaloneScreen.BackupRestore)
  }

  fun consumeIncomingBackup(): com.example.data.backup.IncomingBackup? {
    val file = _incomingBackup.value
    _incomingBackup.value = null
    return file
  }

  fun selectTab(tab: MainTab, clearSubScreens: Boolean = false) {
    platform.tapFeedback()
    val targetRoute = SarimRoute.routeForTab(tab)
    _uiState.update { it.copy(activeTab = tab, activeRoute = targetRoute, activeStandalone = null) }
    _navActions.tryEmit(SarimNavAction.Navigate(targetRoute, popUpToStart = true, clearSubScreens = clearSubScreens))
  }

  fun openRoute(route: SarimRoute) {
    val st = _uiState.value
    val allowedNonAdminRoute = route == SarimRoute.Settings ||
      route == SarimRoute.SoundHaptics ||
      route == SarimRoute.RecycleBin ||
      SarimRoute.tabForRoute(route.route) in st.visibleTabs()
    if (!st.isAdmin && !allowedNonAdminRoute) {
      postStatus("This section is locked for your account")
      return
    }
    platform.tapFeedback()
    val matchedTab = SarimRoute.tabForRoute(route.route)
    _uiState.update {
      it.copy(
        activeTab = matchedTab ?: it.activeTab,
        activeRoute = route.route,
        activeStandalone = if (route == SarimRoute.Ledger) StandaloneScreen.DailyLedger else null,
      )
    }
    _navActions.tryEmit(SarimNavAction.Navigate(route.route, popUpToStart = route.isPrimaryDestination))
  }

  fun openStandalone(screen: StandaloneScreen, replaceCurrent: Boolean = false) {
    val st = _uiState.value
    // Non-admin accounts can only open Settings, Sound & Haptics, role-scoped Recycle Bin,
    // rep customer screens (for Rep), or NEW entity/customer entry from Payments/Sales.
    val nonAdminAllowed = when (screen) {
      StandaloneScreen.Settings,
      StandaloneScreen.SoundHaptics,
      StandaloneScreen.RecycleBin -> true
      is StandaloneScreen.AddEntity -> screen.entityId == null && UserRole.PAYMENTS in st.activeRoles
      is StandaloneScreen.CustomerEdit -> screen.customerId == null && UserRole.SALES in st.activeRoles
      is StandaloneScreen.RepCustomerDetails,
      is StandaloneScreen.RepCustomerEdit -> UserRole.REP in st.activeRoles
      else -> false
    }
    if (!st.isAdmin && !nonAdminAllowed) {
      postStatus("Not available for your account")
      return
    }
    val missingId = when (screen) {
      is StandaloneScreen.CustomerDetails -> screen.customerId.isBlank()
      is StandaloneScreen.RepCustomerDetails -> screen.customerId.isBlank()
      is StandaloneScreen.EntityDetails -> screen.entityId.isBlank()
      is StandaloneScreen.ExpenseDetails -> screen.expenseName.isBlank()
      else -> false
    }
    if (missingId) {
      postStatus("Record details are unavailable")
      return
    }
    platform.tapFeedback()
    val targetRoute = SarimRoute.routeForStandalone(screen)
    _uiState.update { it.copy(activeStandalone = screen, activeRoute = targetRoute) }
    _navActions.tryEmit(SarimNavAction.Navigate(targetRoute, popUpToStart = false, clearSubScreens = replaceCurrent))
  }

  fun closeStandalone() {
    platform.tapFeedback()
    _uiState.update { it.copy(activeStandalone = null) }
    _navActions.tryEmit(SarimNavAction.PopBack)
  }

  fun onNavRouteChanged(route: String?) {
    if (route.isNullOrBlank()) return
    val tab = SarimRoute.tabForRoute(route)
    _uiState.update { current ->
      current.copy(
        activeRoute = route,
        activeTab = tab ?: current.activeTab,
        activeStandalone = when {
          tab != null -> null
          route == SarimRoute.Ledger.route -> StandaloneScreen.DailyLedger
          else -> current.activeStandalone
        },
      )
    }
  }

  fun setOverviewRange(range: OverviewRange) {
    platform.tapFeedback()
    _uiState.update { it.copy(overviewRange = range) }
  }

  fun setOverviewPanel(panel: OverviewPanel) {
    platform.tapFeedback()
    viewModelScope.launch { runCatching { appPrefs.setOverviewPanel(panel) } }
  }

  fun cycleTheme() {
    platform.tapFeedback()
    viewModelScope.launch { runCatching { appPrefs.cycleTheme(_uiState.value.prefs.themeMode) } }
  }

  fun toggleFingerprintLock() {
    platform.tapFeedback()
    val currentlyEnabled = _uiState.value.prefs.fingerprintLockEnabled
    if (currentlyEnabled) {
      showDialog(
        AppDialogRequest(
          title = "Remove Biometric Lock",
          body = "Remove the fingerprint lock from this app?\n• Anyone with access to this device can open the app without biometric verification\n• To re-enable, tap Enable Fingerprint Lock in Settings again\nYour data will not be affected.",
          tone = DialogTone.PERMANENT,
          confirmLabel = "Remove Lock",
          onConfirm = {
            viewModelScope.launch { runCatching { appPrefs.setFingerprintLock(false) } }
          },
        )
      )
    } else {
      viewModelScope.launch {
        runCatching { appPrefs.setFingerprintLock(true) }
        postStatus("Biometric Lock Enabled")
      }
    }
  }

  fun setHapticIntensity(intensity: HapticIntensity) {
    viewModelScope.launch { runCatching { appPrefs.setHaptic(intensity) } }
  }

  fun setSoundIntensity(intensity: SoundIntensity) {
    viewModelScope.launch { runCatching { appPrefs.setSound(intensity) } }
  }

  fun showDialog(req: AppDialogRequest) {
    _uiState.update { it.copy(activeDialog = req) }
  }

  /**
   * Closes the dialog. When [expected] is given, only that dialog is closed: a button handler that
   * opens the next dialog (password prompt after a choice, etc.) must not have it wiped by the
   * original dialog's own dismiss that runs right after the handler.
   */
  fun dismissDialog(expected: AppDialogRequest? = null) {
    _uiState.update {
      if (expected != null && it.activeDialog !== expected) it else it.copy(activeDialog = null)
    }
  }

  fun openPhotoViewer(uris: List<String>, startIndex: Int = 0) {
    if (uris.isEmpty()) return
    _uiState.update { it.copy(photoViewerUris = uris, photoViewerIndex = startIndex.coerceIn(0, uris.lastIndex)) }
  }

  fun closePhotoViewer() {
    _uiState.update { it.copy(photoViewerUris = emptyList(), photoViewerIndex = 0) }
  }

  /** In-app toasts, delivered one by one in the order they were posted. Never conflated. */
  private val toastChannel = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
  val toasts: Flow<String> = toastChannel.receiveAsFlow()

  /**
   * Toast routing, one surface per action: a save / delete / update confirmation becomes a single
   * device notification (no snackbar); everything else is an in-app snackbar only and is never mirrored to the
   * device. If the device notification cannot be delivered the snackbar is the fallback, so nothing is silent.
   */
  fun postStatus(msg: String) {
    val delivered = runCatching { platform.deliverActionNotification(msg) }.getOrDefault(false)
    if (!delivered) toastChannel.trySend(msg)
  }

  fun launchSafely(
    errorTitle: String = "Operation Failed",
    successMessage: String? = null,
    onSuccess: (() -> Unit)? = null,
    onError: (() -> Unit)? = null,
    block: suspend () -> Unit,
  ) {
    viewModelScope.launch {
      try {
        block()
        if (!successMessage.isNullOrBlank()) {
          postStatus(successMessage)
        }
        onSuccess?.invoke()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        onError?.invoke()
        runCatching { platform.notifyFailure(errorTitle, e.message.orEmpty()) }
        showDialog(
          AppDialogRequest(
            title = errorTitle,
            body = e.message ?: "An unexpected error occurred. Your changes were not saved.",
            confirmLabel = "OK",
            cancelLabel = null,
          )
        )
      }
    }
  }

  private fun syncDataSilently() {
    viewModelScope.launch {
      _uiState.update { it.copy(isSyncing = true) }
      try {
        val st = _uiState.value
        val res = syncRepo.syncWithFirestore(isGated = st.isGatedSession, session = currentSessionInfo())
        if (res.isSuccess) {
          lastFreshPullAt = epochMillis()
        }
        runCatching { repository.syncLedgerFromTabs() }
        refreshDiagnostics()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // Silent initial background sync keeps local workspace active without blocking UI.
      } finally {
        _uiState.update { it.copy(isSyncing = false) }
      }
    }
  }


  // ---- Automatic background sync of pending local changes (silent: no dialogs) ----
  private val autoSyncMutex = kotlinx.coroutines.sync.Mutex()
  private var autoSyncJob: Job? = null
  private var autoSyncNetMonitor: AutoCloseable? = null

  private suspend fun reverifyAndRefreshFromFirestore(minPullIntervalMs: Long) {
    val online = isNetworkConnected()
    _uiState.update { if (it.isOnline != online) it.copy(isOnline = online) else it }
    if (!online) return
    val st = _uiState.value
    if (!st.isAuthenticated || (st.showSplash && !headlessRefresh)) return

    val user = currentFirebaseUser ?: cloud.currentSyncUser()
    if (user == null) {
      // Auth token/session disappeared; now that network is online, require clean sign-in.
      if (st.isOfflineSession) {
        _uiState.update {
          it.copy(
            isAuthenticated = false,
            isOfflineSession = false,
            authErrorMessage = "Session expired. Please sign in to continue syncing.",
          )
        }
      }
      return
    }

    if (!sessionVerifiedOnline || st.isOfflineSession) {
      when (val res = cloud.checkUserApprovedAndLoadSession(user, true)) {
        is SessionCheckResult.Allowed -> applyApprovedSession(user, res.session)
        is SessionCheckResult.Denied -> {
          handleSessionDenied(res.reason)
          return
        }
        SessionCheckResult.OfflineFallback -> return
      }
    } else {
      currentSessionInfo()?.let { ensureRealtimeListenersForSession(it) }
    }

    val after = _uiState.value
    if (after.isAuthenticated && !after.isOfflineSession && !after.isSyncing) {
      val pending = runCatching { syncRepo.countPendingSync() }.getOrDefault(0)
      if (pending > 0) {
        autoSyncPending()
      } else if (epochMillis() - lastFreshPullAt >= minPullIntervalMs) {
        syncDataSilently()
      }
    }
  }

  /** True only during [runBackgroundRefresh]: lets sync run behind the splash/lock screen, which stays untouched. */
  @kotlin.concurrent.Volatile private var headlessRefresh = false

  /**
   * One headless pass for OS background wake-ups (iOS BGAppRefreshTask): wait briefly for the saved sign-in, push pending
   * changes, pull fresh data and re-learn buyer insights (which posts local alerts). Never unlocks the app or touches the UI.
   */
  fun runBackgroundRefresh(onDone: () -> Unit) {
    viewModelScope.launch {
      headlessRefresh = true
      try {
        var waited = 0
        while (!_uiState.value.isAuthenticated && waited < 40) { delay(250L); waited++ }
        val st = _uiState.value
        if (st.isAuthenticated && !st.isOfflineSession && isNetworkConnected()) {
          autoSyncPending()?.join()
          reverifyAndRefreshFromFirestore(minPullIntervalMs = 0L)
          refreshBuyerInsights()
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // best effort; the next wake-up or app open retries
      } finally {
        headlessRefresh = false
        onDone()
      }
    }
  }

  /** Pushes pending local changes when signed in and online. Never shows dialogs; failures retry on the next tick. */
  private fun autoSyncPending(): kotlinx.coroutines.Job? {
    val st0 = _uiState.value
    if (!st0.isAuthenticated || st0.isOfflineSession || (st0.showSplash && !headlessRefresh) || st0.isSyncing) return null
    if (!isNetworkConnected()) return null
    if (!autoSyncMutex.tryLock()) return null
    return viewModelScope.launch {
      try {
        val pending = runCatching { syncRepo.countPendingSync() }.getOrDefault(0)
        if (pending <= 0) {
          _uiState.update { if (it.pendingSyncCount != 0) it.copy(pendingSyncCount = 0) else it }
          return@launch
        }
        val st = _uiState.value
        val result = syncRepo.syncWithFirestore(isGated = st.isGatedSession, session = currentSessionInfo())
        if (result.isSuccess) {
          lastFreshPullAt = epochMillis()
          runCatching { repository.syncLedgerFromTabs() }
        }
        refreshDiagnostics()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // retried automatically on the next tick / network change / resume
      } finally {
        autoSyncMutex.unlock()
      }
    }
  }

  private fun startAutoSync() {
    autoSyncJob?.cancel()
    autoSyncJob = viewModelScope.launch {
      // Re-check every 20s: covers changes saved while online and retries after failures.
      while (true) {
        delay(20_000L)
        val onlineNow = isNetworkConnected()
        _uiState.update { if (it.isOnline != onlineNow) it.copy(isOnline = onlineNow) else it }
        if (onlineNow) {
          reverifyAndRefreshFromFirestore(minPullIntervalMs = 60_000L)
        }
        val st = _uiState.value
        if (!balancesRebuilt && st.isAuthenticated && !st.showSplash && !st.isSyncing) {
          balancesRebuilt = true
          runCatching { repository.rebuildCustomerBalances() }
        }
      }
    }
    // Sync right away when pending changes appear or the connection returns.
    viewModelScope.launch {
      _uiState
        .map { it.pendingSyncCount > 0 && it.isAuthenticated && !it.isOfflineSession }
        .distinctUntilChanged()
        .filter { it }
        .collect { delay(1_500L); autoSyncPending() }
    }
    autoSyncNetMonitor = runCatching {
      platform.startNetworkMonitor {
        viewModelScope.launch {
          delay(500L)
          reverifyAndRefreshFromFirestore(minPullIntervalMs = 5_000L)
        }
      }
    }.getOrNull()
  }

  private fun stopAutoSync() {
    autoSyncJob?.cancel()
    runCatching { autoSyncNetMonitor?.close(); autoSyncNetMonitor = null }
  }

  fun syncDataNow() {
    if (!isNetworkConnected() && !_uiState.value.isOfflineSession) {
      showDialog(
        AppDialogRequest(
          title = "No Internet",
          body = "Internet connection is required to sync with cloud. Your changes remain saved locally.",
          tone = DialogTone.WARNING,
          confirmLabel = "OK",
          cancelLabel = null,
        )
      )
      return
    }
    viewModelScope.launch {
      _uiState.update { it.copy(isSyncing = true) }
      try {
        val st = _uiState.value
        val result = syncRepo.syncWithFirestore(isGated = st.isGatedSession, session = currentSessionInfo())
        result.fold(
          onSuccess = { count ->
            lastFreshPullAt = epochMillis()
            runCatching { repository.syncLedgerFromTabs() }
            refreshDiagnostics()
            showDialog(
              AppDialogRequest(
                title = "Sync Complete",
                body = when {
                  st.isGatedSession && count > 0 -> "Submitted $count request(s) for admin approval and refreshed cloud data."
                  count > 0 -> "Synced $count pending record(s) to cloud."
                  else -> "All records are up to date."
                },
                confirmLabel = "Done",
                cancelLabel = null,
              )
            )
          },
          onFailure = { err ->
            showDialog(
              AppDialogRequest(
                title = "Sync Failed",
                body = err.message ?: "Unable to sync right now. Changes remain saved locally.",
                confirmLabel = "OK",
                cancelLabel = null,
              )
            )
          }
        )
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        showDialog(
          AppDialogRequest(
            title = "Sync Failed",
            body = e.message ?: "Unable to sync right now.",
            confirmLabel = "OK",
            cancelLabel = null,
          )
        )
      } finally {
        _uiState.update { it.copy(isSyncing = false) }
      }
    }
  }

  fun openFailedOps() {
    if (_uiState.value.failedOps.isNotEmpty()) _uiState.update { it.copy(showFailedOps = true) }
  }

  fun closeFailedOps() {
    _uiState.update { it.copy(showFailedOps = false) }
  }

  private fun reloadFailedOps(message: String? = null) {
    viewModelScope.launch {
      val failed = runCatching { syncRepo.failedOps.list() }.getOrDefault(emptyList())
      val pending = runCatching { syncRepo.countPendingSync() }.getOrDefault(0)
      _uiState.update { it.copy(failedOps = failed, pendingSyncCount = pending, showFailedOps = it.showFailedOps && failed.isNotEmpty()) }
      message?.let { postStatus(it) }
    }
  }

  fun retryFailedOp(id: String) {
    viewModelScope.launch {
      val ok = runCatching { syncRepo.failedOps.retry(id) }.getOrDefault(false)
      reloadFailedOps(if (ok) "Operation re-queued for upload" else null)
      if (ok && isNetworkConnected() && !_uiState.value.isOfflineSession) syncDataNow()
    }
  }

  fun dismissFailedOp(id: String) {
    viewModelScope.launch {
      runCatching { syncRepo.failedOps.dismiss(id) }
      reloadFailedOps("Failed operation dismissed")
    }
  }

  fun dismissAllFailedOps() {
    viewModelScope.launch {
      runCatching { syncRepo.failedOps.dismissAll() }
      reloadFailedOps("All failed operations cleared")
    }
  }

  /** Writes the failed operations as JSON and opens the share sheet ("Export JSON"). */
  fun exportFailedOps() {
    viewModelScope.launch {
      val json = runCatching { syncRepo.failedOps.exportJson() }.getOrNull()
      if (json.isNullOrBlank() || json == "[]") {
        postStatus("No failed operations to export")
        return@launch
      }
      val name = "failed_operations_${SarimFormat.dateInput(epochMillis())}.json"
      if (!platform.shareTextFile(name, "application/json", "Failed operations", json)) {
        postStatus("Unable to export failed operations")
      }
    }
  }

  fun refreshDiagnostics(includeCloudDiagnostics: Boolean = false) {
    diagnosticsPending = true
    if (includeCloudDiagnostics) diagnosticsPendingCloud = true
    if (diagnosticsJob?.isActive == true) return
    diagnosticsJob = viewModelScope.launch(com.example.platform.sarimIoDispatcher) {
      while (diagnosticsPending) {
        val checkCloud = diagnosticsPendingCloud
        diagnosticsPending = false
        diagnosticsPendingCloud = false
        try {
          val online = isNetworkConnected()
          if (checkCloud && online && !_uiState.value.isOfflineSession) {
            val wsUid = workspaceRootUid()
            if (wsUid.isNotBlank()) {
              cloud.fetchLiveDatabaseDiagnostics(wsUid).getOrNull()?.let { live ->
                lastLiveDiagnostics = live
              }
            }
          }
          val pending = syncRepo.countPendingSync()
          val failed = runCatching { syncRepo.failedOps.list() }.getOrDefault(emptyList())
          val bin = syncRepo.getRecycleBinItems()
          val structSnap = syncRepo.getDatabaseStructureSnapshot(lastLiveDiagnostics)
          _uiState.update {
            it.copy(
              isOnline = online,
              pendingSyncCount = pending,
              failedOps = failed,
              showFailedOps = it.showFailedOps && failed.isNotEmpty(),
              recycleBinItems = bin,
              dbStructure = structSnap.collections,
              dbStructureSnapshot = structSnap,
            )
          }
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
        }
      }
    }
  }

  suspend fun resolveLedgerTarget(
    type: String,
    scope: String,
    party: String,
    category: String,
    overrideChoice: String? = null,
  ): SarimLinkEngine.LedgerLinkTarget = repository.resolveLedgerTargetForInput(
    type = type,
    scope = scope,
    party = party,
    category = category,
    overrideChoice = overrideChoice,
  )

  suspend fun verifyPasswordForSensitiveAction(password: String): Result<Unit> =
    syncRepo.run { cloud.verifyCurrentUserPassword(password) }

  fun updateRegisteredAccountPassword(
    context: Any,
    credentialManager: Any,
    acct: AppAccountEntity,
    currentPassword: String,
    newPassword: String,
    onDismissDialog: () -> Unit = {},
    onInlineError: (String) -> Unit = {},
  ) {
    if (!_uiState.value.isAdmin) return
    if (!isNetworkConnected()) {
      showDialog(AppDialogRequest("No Internet", "Internet connection is required to update account passwords.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
      return
    }
    viewModelScope.launch {
      _uiState.update { it.copy(isAccountActionBusy = true) }
      try {
        when (
          val res = cloud.adminUpdateRegisteredAccountPassword(
            context = context,
            credentialManager = credentialManager,
            targetAcct = acct,
            currentPassword = currentPassword,
            newPassword = newPassword,
          )
        ) {
          is AdminPasswordUpdateResult.Updated -> {
            onDismissDialog()
            showDialog(
              AppDialogRequest(
                title = "Password Updated",
                body = "Login password updated for ${acct.name.ifBlank { acct.email }} (${acct.email}). Both Email & Password and Google Sign-In open this account.",
                tone = DialogTone.SUCCESS,
                confirmLabel = "OK",
                cancelLabel = null,
              )
            )
          }
          is AdminPasswordUpdateResult.NeedsResetEmail -> {
            onDismissDialog()
            showDialog(
              AppDialogRequest(
                title = "Send Password Reset Email?",
                body = res.message,
                tone = DialogTone.WARNING,
                confirmLabel = "Send Reset Email",
                onConfirm = { sendAccountPasswordReset(acct) },
              )
            )
          }
          is AdminPasswordUpdateResult.Failure -> {
            onInlineError(res.message)
          }
        }
      } finally {
        _uiState.update { it.copy(isAccountActionBusy = false) }
      }
    }
  }

  // ---- Password reset opened from the email link (App Link) ----

  fun onPasswordResetLink(url: String) {
    val link = com.example.util.PasswordResetLinks.parse(url) ?: return
    _uiState.update { it.copy(passwordReset = PasswordResetUi(code = link.oobCode)) }
    viewModelScope.launch {
      cloud.verifyPasswordResetCode(link.oobCode).fold(
        onSuccess = { email ->
          _uiState.update { st ->
            st.copy(passwordReset = st.passwordReset?.copy(email = email, stage = PasswordResetStage.READY, message = ""))
          }
        },
        onFailure = { err ->
          _uiState.update { st ->
            st.copy(passwordReset = st.passwordReset?.copy(stage = PasswordResetStage.ERROR, message = err.message ?: "This reset link is not valid."))
          }
        },
      )
    }
  }

  fun submitPasswordReset(newPassword: String, confirmPassword: String) {
    val cur = _uiState.value.passwordReset ?: return
    if (cur.stage == PasswordResetStage.SAVING) return
    val problem = when {
      newPassword.length < 6 -> "Password must be at least 6 characters."
      newPassword != confirmPassword -> "The two passwords do not match."
      else -> null
    }
    if (problem != null) {
      _uiState.update { it.copy(passwordReset = cur.copy(stage = PasswordResetStage.READY, message = problem)) }
      return
    }
    _uiState.update { it.copy(passwordReset = cur.copy(stage = PasswordResetStage.SAVING, message = "")) }
    viewModelScope.launch {
      cloud.confirmPasswordReset(cur.code, newPassword).fold(
        onSuccess = {
          _uiState.update { st ->
            st.copy(passwordReset = st.passwordReset?.copy(stage = PasswordResetStage.DONE, message = "Your password was updated. Sign in with your new password."))
          }
        },
        onFailure = { err ->
          val msg = err.message ?: "Could not update the password."
          val expired = msg.contains("expired", true) || msg.contains("invalid", true)
          _uiState.update { st ->
            st.copy(passwordReset = st.passwordReset?.copy(stage = if (expired) PasswordResetStage.ERROR else PasswordResetStage.READY, message = msg))
          }
        },
      )
    }
  }

  fun dismissPasswordReset() {
    _uiState.update { it.copy(passwordReset = null) }
  }

  fun sendAccountPasswordReset(
    acct: AppAccountEntity,
    onDismissDialog: () -> Unit = {},
  ) {
    if (!_uiState.value.isAdmin) return
    if (!isNetworkConnected()) {
      showDialog(AppDialogRequest("No Internet", "Internet connection is required to send a password reset email.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
      return
    }
    val email = acct.email.trim().lowercase()
    if (email.isBlank()) {
      showDialog(AppDialogRequest("Missing Email", "This registered account does not have an email address.", tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
      return
    }
    viewModelScope.launch {
      _uiState.update { it.copy(isAccountActionBusy = true) }
      try {
        cloud.sendPasswordReset(email).fold(
          onSuccess = {
            onDismissDialog()
            showDialog(
              AppDialogRequest(
                title = "Reset Email Sent",
                body = "A Firebase password reset link has been sent to $email.",
                tone = DialogTone.SUCCESS,
                confirmLabel = "OK",
                cancelLabel = null,
              )
            )
          },
          onFailure = { err ->
            showDialog(
              AppDialogRequest(
                title = "Reset Email Failed",
                body = err.message ?: "Unable to send password reset email to $email.",
                tone = DialogTone.ERROR,
                confirmLabel = "OK",
                cancelLabel = null,
              )
            )
          },
        )
      } finally {
        _uiState.update { it.copy(isAccountActionBusy = false) }
      }
    }
  }

  fun recordCustomerMoneyOut(
    customer: CustomerEntity,
    dateEpoch: Long,
    amount: Double,
    note: String,
    addToLedger: Boolean,
    onDone: () -> Unit = {},
  ) {
    if (amount <= 0.0) {
      showDialog(AppDialogRequest("Invalid Amount", "Enter a positive amount.", tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
      return
    }
    if (SarimFormat.isFutureDate(dateEpoch)) {
      showDialog(AppDialogRequest("Invalid Date", "Future dates are refused on customer payouts.", tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
      return
    }
    launchSafely(
      errorTitle = "Money Out Failed",
      successMessage = "Recorded Money Out for ${customer.name}",
      onSuccess = onDone,
    ) {
      repository.saveSaleOrCollection(
        editingId = null,
        dateEpoch = dateEpoch,
        mode = "MONEY_OUT",
        customerName = customer.name,
        newCustomerPhone = customer.phone,
        repName = if (customer.isRepCustomer) customer.repName else "Direct",
        store = null,
        quantityKg = 0.0,
        costPerKg = 0.0,
        paymentType = "MONEY_OUT",
        amountReceived = amount,
        expiredQtyKg = 0.0,
        returnedQtyKg = 0.0,
        addToLedger = addToLedger,
        isRepSale = customer.isRepCustomer,
        notes = note,
        customerId = customer.id,
      )
    }
  }

  /** Shows what each Calculator history period still has unmarked, and marks it after confirmation. */
  fun alignCalculatorLinks() {
    launchSafely(errorTitle = "Link Alignment Failed") {
      val p = repository.alignSettlementLinks(apply = false)
      if (p.isEmpty) {
        postStatus("Calculator history is already fully marked.")
        return@launchSafely
      }
      showDialog(
        AppDialogRequest(
          title = "Mark History Records",
          body = "${p.settlements} settlement period(s) have records that are not marked yet:\n" +
            "• ${p.deliveries} credit delivery(ies) to reps (${SarimFormat.formatKg(p.deliveryKg)}) will be marked paid\n" +
            "• ${p.returns} rep return(s) (${SarimFormat.formatKg(p.returnKg)}) will be marked reconciled\n" +
            "• ${p.repCreditSales} rep credit sale(s) to customers will be marked paid\n" +
            "• ${p.collections} collection(s) from customers will be linked\n\n" +
            "Only records inside each settlement's From–To period are changed.",
          tone = DialogTone.WARNING,
          confirmLabel = "Mark Now",
          onConfirm = {
            launchSafely(errorTitle = "Link Alignment Failed", successMessage = "Calculator history records marked") {
              repository.alignSettlementLinks(apply = true)
            }
          },
        )
      )
    }
  }

  /** One-tap repair for an AI data-audit finding that has a safe automatic fix, then re-runs the audit. */
  fun runAuditAutoFix(fix: com.example.data.ai.AuditAutoFix) {
    if (fix == com.example.data.ai.AuditAutoFix.NONE) return
    launchSafely(errorTitle = "Repair Failed") {
      val n = when (fix) {
        com.example.data.ai.AuditAutoFix.REBUILD_BALANCES -> repository.rebuildCustomerBalances()
        com.example.data.ai.AuditAutoFix.REPAIR_LINKS -> repository.repairSaleLinks()
        com.example.data.ai.AuditAutoFix.FILL_PAYMENT_DATES -> repository.fillSettledPaymentDates()
        com.example.data.ai.AuditAutoFix.NONE -> 0
      }
      postStatus(if (n > 0) fixSyncMessage("Repaired $n record(s)") else "Nothing needed repairing")
      refreshBuyerInsights()
    }
  }

  fun repairSaleLinks() {
    launchSafely(errorTitle = "Link Repair Failed") {
      val repaired = repository.repairSaleLinks()
      postStatus(
        if (repaired > 0) fixSyncMessage("Repaired $repaired linked sale/collection record(s)") else "All sale/collection links are clean"
      )
    }
  }

  /** Moves old orphan transactions (parent deleted) to the Recycle Bin, reversing their effects. */
  fun clearOrphanTransactions(olderThanMs: Long = 30L * 24 * 60 * 60 * 1000) {
    launchSafely(errorTitle = "Orphan Cleanup Failed") {
      val r = repository.clearOrphanTransactions(olderThanMs)
      val msg = buildString {
        append(if (r.cleared > 0) "Cleared ${r.cleared} orphan transaction(s)" else "No orphan transactions found")
        if (r.relinked > 0) append(" · ${r.relinked} linked record(s) updated")
        if (r.skipped.isNotEmpty()) append(" · ${r.skipped.size} could not be removed (still in use)")
      }
      postStatus(msg)
    }
  }

  fun runBalanceCheck() {
    launchSafely(errorTitle = "Balance Check Failed") {
      val r = syncRepo.verifyBalances()
      val lines = r.mismatches.take(8).joinToString("\n") { m ->
        "• ${m.kind} ${m.name}: stored ${SarimFormat.formatRs(m.stored)} vs live ${SarimFormat.formatRs(m.live)}"
      }
      val more = if (r.mismatches.size > 8) "\n…and ${r.mismatches.size - 8} more" else ""
      showDialog(
        AppDialogRequest(
          title = if (r.mismatches.isEmpty()) "Balances Match" else "${r.mismatches.size} Balance Difference(s)",
          body = "Checked ${r.customersChecked} customers and ${r.entitiesChecked} entities (${r.entitiesSkipped} suppliers/transferred entities skipped)." +
            if (r.mismatches.isEmpty()) "\n\nStored balances agree with the transactions." else "\n\n$lines$more\n\nScreens already show the live customer figures; customers are corrected automatically once per session.",
          tone = if (r.mismatches.isEmpty()) DialogTone.SUCCESS else DialogTone.WARNING,
          confirmLabel = "OK",
          cancelLabel = null,
        )
      )
    }
  }

  fun runTimestampCheck() {
    launchSafely(errorTitle = "Timestamp Check Failed") {
      val results = syncRepo.verifyTimestamps()
      val total = results.sumOf { it.total }
      val issues = results.sumOf { it.issues }
      val lines = results.joinToString("\n") { r ->
        if (r.issues == 0) "• ${r.collection}: ${r.total} OK"
        else "• ${r.collection}: ${r.issues} of ${r.total} need attention (${r.missing} missing, ${r.updatedBeforeCreated} updated before created, ${r.inFuture} in the future)"
      }
      showDialog(
        AppDialogRequest(
          title = if (issues == 0) "Timestamps Look Good" else "Timestamp Issues Found",
          body = "Checked $total records.\n\n$lines" + if (issues > 0) "\n\nSync and delta-sync use these times, so re-saving the affected records refreshes them." else "",
          tone = if (issues == 0) DialogTone.SUCCESS else DialogTone.WARNING,
          confirmLabel = "OK",
          cancelLabel = null,
        )
      )
    }
  }

  fun runDeduplicationCleanup() {
    launchSafely(errorTitle = "Cleanup Failed") {
      val removed = syncRepo.deduplicateAllData()
      refreshDiagnostics()
      if (removed > 0 && isNetworkConnected() && !_uiState.value.isOfflineSession) {
        runCatching { syncRepo.syncWithFirestore(isGated = _uiState.value.isGatedSession, session = currentSessionInfo()) }
      }
      showDialog(
        AppDialogRequest(
          title = "Cleanup Complete",
          body = if (removed > 0) "Done! $removed duplicate record(s) removed and synced." else "No duplicate records found. All collections are clean.",
          tone = DialogTone.SUCCESS,
          confirmLabel = "Done",
          cancelLabel = null,
        )
      )
    }
  }

  private var legacyMigrationRunning = false
  private val MIGRATION_TIMEOUT_MS = 180_000L

  /**
   * One-time migration converting legacy multi-doc cloud data into single canonical records.
   * Always runs a dry-run preview first and asks for confirmation before modifying cloud data.
   */
  fun runLegacyCloudMigration(force: Boolean = false) {
    if (!isNetworkConnected() || _uiState.value.isOfflineSession) {
      showDialog(
        AppDialogRequest(
          title = "No Connection",
          body = "Connect to the internet and sign in online to run the cloud migration.",
          tone = DialogTone.WARNING,
          confirmLabel = "OK",
          cancelLabel = null,
        )
      )
      return
    }
    if (legacyMigrationRunning) {
      postStatus("Migration is already running…")
      return
    }
    legacyMigrationRunning = true
    postStatus("Scanning cloud data…")
    launchSafely(errorTitle = "Migration Scan Failed", onError = { legacyMigrationRunning = false }) {
      val preview = try {
        kotlinx.coroutines.withTimeout(MIGRATION_TIMEOUT_MS) {
          kotlinx.coroutines.withContext(com.example.platform.sarimIoDispatcher) {
            syncRepo.migrateLegacyCloudData(dryRun = true, force = force).getOrThrow()
          }
        }
      } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw IllegalStateException("The cloud did not respond in time. Check your connection and try again.")
      } finally {
        legacyMigrationRunning = false
      }
      if (preview.alreadyMigrated) {
        refreshDiagnostics()
        showDialog(
          AppDialogRequest(
            title = "Migration Completed",
            body = preview.formatSummary(),
            tone = DialogTone.SUCCESS,
            confirmLabel = "OK",
            cancelLabel = null,
          )
        )
        return@launchSafely
      }
      val title = if (preview.isClean) "Cloud Already Clean" else "Migrate Legacy Cloud Data"
      val confirmLabel = if (preview.isClean) "Mark Complete" else "Run Migration"
      val tone = if (preview.isClean) DialogTone.SUCCESS else DialogTone.WARNING
      showDialog(
        AppDialogRequest(
          title = title,
          body = preview.formatSummary(),
          tone = tone,
          confirmLabel = confirmLabel,
          onConfirm = {
            postStatus("Migrating cloud data… please keep the app open.")
            launchSafely(errorTitle = "Cloud Migration Failed") {
              val result = try {
                kotlinx.coroutines.withTimeout(MIGRATION_TIMEOUT_MS) {
                  kotlinx.coroutines.withContext(com.example.platform.sarimIoDispatcher) {
                    syncRepo.migrateLegacyCloudData(dryRun = false, force = force).getOrThrow()
                  }
                }
              } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                throw IllegalStateException("The cloud did not respond in time. Nothing was marked complete; try again.")
              }
              refreshDiagnostics()
              showDialog(
                AppDialogRequest(
                  title = if (result.alreadyMigrated) "Migration Completed" else "Cloud Migration Complete",
                  body = result.formatSummary(),
                  tone = DialogTone.SUCCESS,
                  confirmLabel = "Done",
                  cancelLabel = null,
                )
              )
            }
          },
        )
      )
    }
  }

  fun checkDateRollover() {
    val today = SarimFormat.startOfDay(epochMillis())
    if (_uiState.value.currentLocalDayEpoch != today) {
      _uiState.update { it.copy(currentLocalDayEpoch = today) }
    }
  }

  fun attachGpsAndConfirmCustomerAsync(saleId: String) {
    viewModelScope.launch(com.example.platform.sarimIoDispatcher) {
      val loc = platform.currentLocationOrNull() ?: return@launch
      val msg = runCatching {
        repository.patchSaleGpsAndConfirmCustomer(
          saleId = saleId,
          lat = loc.first,
          lng = loc.second,
          isApproximate = platform.isApproximateLocation,
        )
      }.getOrNull()
      if (!msg.isNullOrBlank()) {
        postStatus(msg)
      }
    }
  }

  fun deleteCustomerEditHistoryEntry(customerId: String, index: Int, expected: EditHistoryEntry? = null) {
    launchSafely(errorTitle = "Delete History Entry Failed", successMessage = "Edit history entry removed") {
      repository.deleteCustomerEditHistoryEntry(customerId, index, expected)
    }
  }

  /**
   * Supplier-to-entity sync as a data-driven side effect owned by the ViewModel (not by UI recomposition):
   * recompute a tiny gap set only when the three source lists actually change, and touch the database only when
   * that set is non-empty and new. A consistent workspace costs no I/O at all.
   */
  @OptIn(FlowPreview::class)
  private fun observeSupplierEntityGaps() {
    viewModelScope.launch {
      uiState
        .distinctUntilChanged { a, b ->
          a.rawMaterials === b.rawMaterials && a.purchases === b.purchases && a.paymentEntities === b.paymentEntities
        }
        .map { SarimLinkEngine.supplierEntityGaps(it.rawMaterials, it.purchases, it.paymentEntities) }
        .distinctUntilChanged()
        .filter { it.isNotEmpty() }
        .debounce(300)
        .collectLatest {
          try {
            repository.syncSuppliersToEntities()
          } catch (e: CancellationException) {
            throw e
          } catch (_: Exception) {
            // Best-effort repair; retried when the gap set changes again.
          }
        }
    }
  }

  fun deleteFormulaEditHistoryEntry(formulaId: String, index: Int, expected: EditHistoryEntry? = null) {
    launchSafely(errorTitle = "Delete History Entry Failed", successMessage = "Edit history entry removed") {
      repository.deleteFormulaEditHistoryEntry(formulaId, index, expected)
    }
  }

  fun deletePaymentEntityEditHistoryEntry(entityId: String, index: Int, expected: EditHistoryEntry? = null) {
    launchSafely(errorTitle = "Delete History Entry Failed", successMessage = "Edit history entry removed") {
      repository.deletePaymentEntityEditHistoryEntry(entityId, index, expected)
    }
  }

  /**
   * After an Overview fix, say whether it already
   * reached the person's other devices, is queued for when they are back online, or stays on this device.
   */
  private suspend fun fixSyncMessage(base: String): String {
    val st = _uiState.value
    if (!st.isAuthenticated || st.isOfflineSession) return "$base on this device"
    var pending = runCatching { syncRepo.countPendingSync() }.getOrDefault(0)
    if (isNetworkConnected() && pending > 0) {
      autoSyncMutex.withLock {
        runCatching { syncRepo.syncWithFirestore(isGated = st.isGatedSession, session = currentSessionInfo()) }
      }
      pending = runCatching { syncRepo.countPendingSync() }.getOrDefault(pending)
    }
    return if (!isNetworkConnected() || pending > 0) {
      "$base. It will sync to your other devices when you are back online"
    } else {
      "$base and synced to your other devices"
    }
  }

  fun applyAuditFix(
    finding: AuditFinding,
    newValueRaw: String,
    onComplete: (Boolean) -> Unit = {},
  ) {
    if (finding.recordType == "LINK_REPAIR" || finding.fixKind == AuditFixKind.LINK_REPAIR) {
      launchSafely(
        errorTitle = "Link Repair Failed",
        onSuccess = { onComplete(true) },
        onError = { onComplete(false) },
      ) {
        repository.applyAuditFix("LINK_REPAIR", finding.recordId, finding.fieldKey, "")
        postStatus(fixSyncMessage("Repaired sale & collection links"))
      }
      return
    }
    when (finding.fixKind) {
      AuditFixKind.NUMBER -> {
        val valNum = SarimFormat.parseSafeDouble(newValueRaw)
        val allowNegative = finding.fieldKey == "profit" || finding.fieldKey == "totalProfit"
        if (valNum == null || (!allowNegative && valNum < 0.0)) {
          showDialog(
            AppDialogRequest(
              "Invalid Value",
              if (allowNegative) "Enter a valid number." else "Enter a valid non-negative number.",
              tone = DialogTone.ERROR,
              confirmLabel = "OK",
              cancelLabel = null,
            )
          )
          onComplete(false)
          return
        }
        launchSafely(
          errorTitle = "Audit Fix Failed",
          onSuccess = { onComplete(true) },
          onError = { onComplete(false) },
        ) {
          val ok = repository.applyAuditFix(finding.recordType, finding.recordId, finding.fieldKey, valNum.toString())
          if (!ok) throw IllegalStateException("Record could not be updated.")
          postStatus(fixSyncMessage("Saved"))
        }
      }
      AuditFixKind.DATE -> {
        val epoch = newValueRaw.toLongOrNull()
        if (epoch == null || epoch <= 0L) {
          showDialog(AppDialogRequest("Invalid Date", "Select a valid date.", tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
          onComplete(false)
          return
        }
        launchSafely(
          errorTitle = "Audit Fix Failed",
          onSuccess = { onComplete(true) },
          onError = { onComplete(false) },
        ) {
          val ok = repository.applyAuditFix(finding.recordType, finding.recordId, finding.fieldKey.ifBlank { "dateEpoch" }, epoch.toString())
          if (!ok) throw IllegalStateException("Record could not be updated.")
          postStatus(fixSyncMessage("Saved"))
        }
      }
      AuditFixKind.BOOLEAN,
      AuditFixKind.SELECT_FORMULA,
      AuditFixKind.SELECT_ENTITY,
      AuditFixKind.SELECT_PAY_TYPE,
      AuditFixKind.NEW_ID -> {
        if (newValueRaw.isBlank() && finding.fixKind != AuditFixKind.NEW_ID) {
          showDialog(AppDialogRequest("Selection Required", "Please select a valid value to apply this fix.", tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
          onComplete(false)
          return
        }
        launchSafely(
          errorTitle = "Audit Fix Failed",
          onSuccess = { onComplete(true) },
          onError = { onComplete(false) },
        ) {
          val ok = repository.applyAuditFix(finding.recordType, finding.recordId, finding.fieldKey, newValueRaw)
          if (!ok) throw IllegalStateException("Record could not be updated.")
          postStatus(fixSyncMessage("Saved"))
        }
      }
      AuditFixKind.DELETE_ONLY -> deleteAuditFindingRecord(finding, onComplete = onComplete)
      AuditFixKind.LINK_REPAIR -> onComplete(false)
    }
  }

  fun deleteAuditFindingRecord(
    finding: AuditFinding,
    onComplete: (Boolean) -> Unit = {},
  ) {
    if (!finding.deletable) {
      postStatus("This record cannot be deleted directly from audit")
      onComplete(false)
      return
    }
    launchSafely(
      errorTitle = "Delete Record Failed",
      onSuccess = { onComplete(true) },
      onError = { onComplete(false) },
    ) {
      repository.deleteAuditRecord(finding.recordType, finding.recordId)
      postStatus(fixSyncMessage("Deleted (moved to the Recycle Bin)"))
    }
  }

  private val zakatMutex = Mutex()

  /** False until the saved book has been read once; nothing is written before that, so history cannot be overwritten. */
  private var zakatBookLoaded = false

  fun reloadZakatBook() {
    viewModelScope.launch {
      zakatMutex.withLock {
        try {
          val loaded = repository.loadZakatBook()
          _uiState.update { it.copy(zakatBook = loaded) }
          zakatBookLoaded = true
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          zakatBookLoaded = false
          postStatus("Could not load Zakat history: ${e.message}")
        }
      }
    }
  }

  private fun updateZakatBook(successMessage: String? = null, transform: (ZakatBook) -> ZakatBook) {
    if (!zakatBookLoaded) {
      postStatus("Zakat history is not loaded yet. Reopen the calculator and try again.")
      return
    }
    _uiState.update { it.copy(zakatBook = transform(it.zakatBook)) }
    viewModelScope.launch {
      zakatMutex.withLock {
        try {
          repository.saveZakatBook(_uiState.value.zakatBook)
          if (successMessage != null) postStatus(successMessage)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          postStatus("Could not save Zakat data: ${e.message}")
        }
      }
    }
  }

  fun selectZakatPeriod(period: ZakatPeriod) {
    updateZakatBook { it.copy(startMonth = period.startMonth, selectedPeriodId = period.id) }
  }

  fun setZakatStartMonth(month: Int) {
    updateZakatBook { it.copy(startMonth = month.coerceIn(1, 12), selectedPeriodId = "") }
  }

  fun upsertZakatPayment(payment: ZakatPayment) {
    val cleaned = payment.copy(
      name = payment.name.trim(),
      phone = payment.phone.trim(),
      address = payment.address.trim(),
    )
    if (cleaned.name.isBlank() || cleaned.phone.isBlank() || !cleaned.amount.isFinite() || cleaned.amount <= 0.0) return
    updateZakatBook("Zakat payment saved") { book ->
      book.copy(payments = book.payments.filterNot { it.id == cleaned.id } + cleaned)
    }
  }

  fun deleteZakatPayment(id: String) {
    updateZakatBook("Zakat payment deleted") { book ->
      book.copy(payments = book.payments.filterNot { it.id == id })
    }
  }

  /** Edits the calculator inputs of the selected period only. */
  fun updateZakatConfig(transform: (ZakatConfig) -> ZakatConfig) {
    updateZakatBook { book ->
      val period = book.selectedPeriod()
      val updated = transform(book.configFor(period)).copy(updatedAt = epochMillis())
      book.copy(configs = book.configs + (period.id to updated))
    }
  }

  fun upsertZakatCustomItem(item: ZakatCustomItem) {
    val cleaned = item.copy(
      title = item.title.trim(),
      note = item.note.trim(),
      amount = item.amount.coerceAtLeast(0.0),
    )
    if (cleaned.title.isBlank()) return
    updateZakatConfig { cfg ->
      val idx = cfg.customItems.indexOfFirst { it.id == cleaned.id }
      val next = if (idx >= 0) {
        cfg.customItems.toMutableList().apply { set(idx, cleaned) }
      } else {
        cfg.customItems + cleaned
      }
      cfg.copy(customItems = next)
    }
  }

  fun toggleZakatCustomItem(id: String, enabled: Boolean) {
    updateZakatConfig { cfg ->
      cfg.copy(
        customItems = cfg.customItems.map { if (it.id == id) it.copy(enabled = enabled) else it },
      )
    }
  }

  fun deleteZakatCustomItem(id: String) {
    updateZakatConfig { cfg ->
      cfg.copy(customItems = cfg.customItems.filterNot { it.id == id })
    }
  }

  fun resetZakatConfig() {
    platform.tapFeedback()
    updateZakatConfig { ZakatConfig() }
    postStatus("This period's Zakat settings reset to Hanafi defaults")
  }
}

private data class ObservedDataBundle(
  val prefs: UserPrefs,
  val isOnline: Boolean,
  val pendingSyncCount: Int,
  val failedOps: List<FailedOp>,
  val salesReps: List<String>,
  val operatingCategories: List<String>,
  val fieldExpenseCategories: List<String>,
  val commissionCategories: List<String>,
  val snapshot: BusinessSnapshot,
  val stores: List<StoreEntity>,
  val defaultStoreKey: String = "",
  val rawMaterials: List<RawMaterialEntity>,
  val purchases: List<RawMaterialPurchaseEntity>,
  val formulas: List<FormulaEntity>,
  val factoryBatches: List<FactoryBatchEntity>,
  val productionEntries: List<ProductionEntryEntity>,
  val customers: List<CustomerEntity>,
  val sales: List<SaleTransactionEntity>,
  val paymentEntities: List<PaymentEntityRecord>,
  val paymentTransactions: List<PaymentTransactionEntity>,
  val expenses: List<ExpenseRecordEntity>,
  val dailyLedger: List<DailyLedgerEntity>,
  val settlements: List<CalculatorSettlementEntity>,
  val stockTransfers: List<StockTransferEntity>,
  val paymentTransfers: List<PaymentTransferEntity>,
  val mixCalcs: List<SavedMixCalcEntity>,
  val approvals: List<ApprovalRequestEntity>,
  val accounts: List<AppAccountEntity>,
  val recycleBinItems: List<RecycleBinRecord>,
  val dbStructure: List<CollectionStats>,
  val dbStructureSnapshot: DatabaseStructureSnapshot?,
  val returnLogs: List<ReturnLogEntity>,
  val lastUpdatedMillis: Long,
)

private data class Tuple5<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)

private data class Tuple4<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

private val DEFAULT_OPERATING_CATEGORIES = listOf("Operating Expense")
private val DEFAULT_FIELD_EXPENSE_CATEGORIES = listOf("Fuel", "Food", "Toll", "Repair", "Loading")
private val DEFAULT_COMMISSION_CATEGORIES = listOf("Standard Commission")
