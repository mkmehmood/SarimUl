package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import com.example.data.model.MainTab
import com.example.ui.theme.avatarColorForName
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.PaymentTransactionEntity
import com.example.data.model.StandaloneScreen
import com.example.data.model.TimePeriod
import com.example.data.repository.SarimLinkEngine
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.AppDialogRequest
import com.example.util.DialogTone
import com.example.util.StatementData
import com.example.util.SarimFormat
import com.example.viewmodel.SarimMetricsEngine
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel

/** One row of the web entity ledger (`renderEntityOverlayContent` entries). */
private data class EntityLedgerRow(
  val tx: PaymentTransactionEntity,
  val label: String,
  val sub: String,
  val isIn: Boolean,
  val isTransfer: Boolean,
  val balanceAfter: Double,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EntityDetailsScreen(
  entityId: String,
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  var showStatementFlow by remember { mutableStateOf(false) }
  var menuExpanded by remember { mutableStateOf(false) }
  val entity = remember(entityId, state.paymentEntities) { state.paymentEntities.firstOrNull { !it.isDeleted && it.id == entityId } }

  if (entity == null) {
    SarimEmptyState(
      title = "Entity not found",
      subtitle = "Return to Payments to select a valid entity.",
      icon = SolarIcons.AccountBalance,
      accent = palette.red,
    )
    return
  }

  val hide = state.hideMoneyFigures
  val txs = remember(state.paymentTransactions, entity) {
    state.paymentTransactions.filter {
      !it.isDeleted && (it.entityId == entity.id || it.entityOrExpenseName.equals(entity.name, ignoreCase = true))
    }.sortedWith(compareByDescending<PaymentTransactionEntity> { SarimFormat.startOfDay(it.dateEpoch) }.thenByDescending { it.createdAt })
  }

  var searchQuery by remember { mutableStateOf("") }
  var filter by remember { mutableStateOf("All") }
  val focusEntityTxId = state.pendingRecordFocus?.takeIf { it.targetKey == "transactions" }?.recordId
  LaunchedEffect(focusEntityTxId) {
    if (focusEntityTxId != null) {
      searchQuery = ""
      filter = "All"
    }
  }

  // Transfers between entities are stored as a pair of payment documents (web "Transfers" filter).
  val transferByDocId = remember(state.paymentTransfers) {
    buildMap {
      state.paymentTransfers.filter { !it.isDeleted }.forEach { t ->
        put(t.outDocId, t)
        put(t.inDocId, t)
      }
    }
  }

  val isSupplier = remember(entity, state.rawMaterials, state.purchases, state.paymentTransactions) {
    entity.id in SarimLinkEngine.supplierIdSet(
      entities = listOf(entity),
      materials = state.rawMaterials,
      lots = state.purchases,
      payments = state.paymentTransactions,
    )
  }

  // Web: running "balance after" per entry, walked oldest → newest and anchored on the live balance.
  val ledgerRows = remember(txs, transferByDocId, entity.currentBalance) {
    val balAfter = StatementData.entityLiveBalances(entity, txs)
    txs.map { t ->
      val isIn = t.type == "PAYMENT_IN"
      val transfer = transferByDocId[t.id]
      val label = when {
        transfer != null -> if (isIn) "Transfer in" else "Transfer out"
        t.type == "EXPENSE" -> "Expense"
        t.isPayable && isIn -> "Credit purchase"
        t.isPayable && !isIn -> "Supplier payment"
        isIn -> "Payment in"
        else -> "Payment out"
      }
      val peer = transfer?.let { if (isIn) "From: ${it.fromEntityName}" else "To: ${it.toEntityName}" } ?: ""
      val sub = listOf(peer, t.description).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "No description" }
      EntityLedgerRow(t, label, sub, isIn, transfer != null, balAfter[t.id] ?: 0.0)
    }
  }

  val filtered = remember(ledgerRows, searchQuery, filter) {
    val q = searchQuery.trim().lowercase()
    ledgerRows.filter { r ->
      val fOk = when (filter) {
        "Payment In" -> r.isIn && !r.isTransfer
        "Payment Out" -> !r.isIn && !r.isTransfer
        "Transfers" -> r.isTransfer
        else -> true
      }
      val qOk = q.isEmpty() ||
        r.label.lowercase().contains(q) ||
        r.sub.lowercase().contains(q) ||
        r.tx.amount.toString().contains(q) ||
        SarimFormat.dateInput(r.tx.dateEpoch).contains(q) ||
        SarimFormat.formatDate(r.tx.dateEpoch).lowercase().contains(q)
      fOk && qOk
    }
  }

  val realTxs = txs.filter { it.type != "EXPENSE" }
  val totalIn = realTxs.filter { it.type == "PAYMENT_IN" }.sumOf { it.amount }
  val totalOut = realTxs.filter { it.type == "PAYMENT_OUT" }.sumOf { it.amount }

  fun balanceText(b: Double): String =
    if (b < -0.005) "${SarimFormat.formatRs(-b, false, hide)} REC" else SarimFormat.formatRs(b.coerceAtLeast(0.0), false, hide)

  val bal = entity.currentBalance
  val settled = kotlin.math.abs(bal) < 0.005
  val balLabel = when {
    bal > 0.005 -> "PAYABLE"
    bal < -0.005 -> "RECEIVABLE"
    else -> "BALANCE"
  }
  val balTone = if (bal > 0.005) palette.red else palette.green

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    // Consolidated Header + Payable/Receivable Summary Card
    // The entity's photo (when it has one) fills the summary card background instead of a round avatar.
    SarimCard(
      tonalAccent = balTone,
      backdropPhotoUri = entity.photoUri,
      onBackdropClick = { viewModel.openPhotoViewer(listOf(entity.photoUri), 0) },
    ) {
      val onPhoto = LocalOnPhotoCard.current
      Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(modifier = Modifier.weight(1f)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(entity.name, color = if (onPhoto) Color.White else palette.textPrimary, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, style = photoTextStyle())
            // Just the ledger page number, in italics (no "Page" word).
            if (entity.ledgerPage.isNotBlank()) {
              Text(entity.ledgerPage, color = if (onPhoto) Color(0xFFFFE066) else palette.cyan, fontStyle = FontStyle.Italic, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, style = photoTextStyle())
            }
            if (isSupplier) SarimChip("Supplier", palette.purple)
          }
          if (entity.phone.isNotBlank() || entity.wallet.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              if (entity.phone.isNotBlank()) {
                Text(
                  entity.phone,
                  color = if (onPhoto) Color(0xFF5CE1FF) else palette.cyan,
                  fontSize = 13.5.sp,
                  fontWeight = FontWeight.Bold,
                  style = photoTextStyle(),
                  modifier = Modifier.testTag("manageEntityStats").combinedClickable(
                    onClick = {
                      runCatching {
                        com.example.util.AppLockGuard.suppressFor()
                        viewModel.platform.dial(entity.phone)
                      }.onFailure { viewModel.postStatus("No dialer app available") }
                    },
                    onLongClick = {
                      if (!viewModel.platform.openWhatsAppChat(entity.phone)) viewModel.postStatus("WhatsApp or browser unavailable")
                    },
                  ),
                )
              }
              if (entity.phone.isNotBlank() && entity.wallet.isNotBlank()) {
                Text(" · ", color = if (onPhoto) Color.White else palette.textMuted, fontSize = 13.sp, fontWeight = FontWeight.Bold, style = photoTextStyle())
              }
              if (entity.wallet.isNotBlank()) {
                Text(entity.wallet, color = if (onPhoto) Color(0xFF9DFFB8) else palette.textMuted, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, style = photoTextStyle())
              }
            }
          }
          if (entity.address.isNotBlank()) {
            Text(entity.address, color = if (onPhoto) Color(0xFFFFD166) else palette.textMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold, style = photoTextStyle())
          }
        }
        Box {
          SarimTonalIconButton(
            icon = SolarIcons.MoreVert,
            contentDescription = "More actions",
            accent = if (onPhoto) Color.White else palette.textPrimary,
            onClick = { menuExpanded = !menuExpanded },
            testTag = "entity_options_btn",
          )
          DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            shape = SarimMenuDefaults.ContainerShape,
            containerColor = palette.surfaceElevated,
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, palette.textPrimary.copy(alpha = 0.12f)),
          ) {
            SarimMenuGroup {
              SarimMenuItem(
                title = "Edit entity",
                index = 0,
                count = 2,
                leadingIcon = SolarIcons.Edit,
                iconTint = palette.cyan,
                testTag = "entity_menu_edit",
                onClick = {
                  menuExpanded = false
                  viewModel.openStandalone(StandaloneScreen.AddEntity(entity.id))
                },
              )
              SarimMenuItem(
                title = "Share statement",
                index = 1,
                count = 2,
                leadingIcon = SolarIcons.PictureAsPdf,
                iconTint = palette.green,
                testTag = "entity_menu_pdf",
                onClick = {
                  menuExpanded = false
                  showStatementFlow = true
                },
              )
            }
          }
        }
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

      Text(balLabel, color = if (onPhoto) Color.White else palette.textMuted, fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold, style = photoTextStyle())
      Text(
        if (settled) "Settled" else SarimFormat.formatSignedRs(kotlin.math.abs(bal), bal > 0.0, hide),
        color = if (onPhoto) balTone.brightOnPhoto() else balTone,
        style = TabularNumberStyle.copy(fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, shadow = if (onPhoto) PhotoTextShadow else null),
      )
      if (txs.isNotEmpty()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimStatTile("TOTAL IN", SarimFormat.formatSignedRs(totalIn, true, hide), modifier = Modifier.weight(1f), accentColor = palette.green)
          SarimStatTile("TOTAL OUT", SarimFormat.formatSignedRs(totalOut, false, hide), modifier = Modifier.weight(1f), accentColor = palette.red)
        }
      }
    }

    SarimTextField(
      value = searchQuery,
      onValueChange = { searchQuery = it },
      label = "",
      placeholder = "Search history...",
      leadingIcon = SolarIcons.Search,
      testTag = "entity-trans-search",
    )

    SarimToggleGroup(
      options = listOf("All", "Payment In", "Payment Out", "Transfers"),
      selected = filter,
      labelOf = { it },
      onSelect = { filter = it },
      testTagPrefix = "entity_filter",
    )

    if (txs.isEmpty()) {
      // Web empty ledger: "No payments yet" + "Record first payment".
      SarimCard {
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimEmptyState(
            title = "No payments yet",
            subtitle = "Payments in, payments out and transfers for ${entity.name} will appear here.",
            icon = SolarIcons.AccountBalanceWallet,
            accent = palette.green,
          )
          SarimPrimaryButton(
            text = "Record first payment",
            icon = SolarIcons.Payments,
            onClick = { viewModel.openEntityPaymentFromDetails(entity.id) },
            testTag = "entity_record_first_payment",
          )
        }
      }
    } else {
      run {
        val outLabel = "Out"
        val inLabel = "In"
        AccordionHistoryList(
          expandAll = true,
          records = filtered.map { r ->
            val tx = r.tx
            HistoryRecordDisplay(
              item = tx,
              badges = recordBadges(isEdited = tx.isEdited, isMerged = tx.isMerged, createdBy = tx.createdBy),
              dateEpoch = tx.dateEpoch,
              title = r.label,
              subtitle = r.sub,
              amountText = SarimFormat.formatSignedRs(tx.amount, r.isIn, hide),
              amountColor = if (r.isIn) palette.green else palette.red,
              chipText = when {
                r.isTransfer -> "TRANSFER"
                tx.isPayable -> "SUPPLIER"
                else -> ""
              },
              chipColor = when {
                r.isTransfer -> palette.amber
                tx.isPayable -> palette.purple
                else -> null
              },
              // Web entity overlay `balanceAfterHtml(_balText(_bal), _bal > 0.005 ? 'debt' : 'clear')`.
              balanceAfterText = balanceText(r.balanceAfter),
              balanceAfterTone = balanceAfterTone(r.balanceAfter),
              detailMetrics = buildList {
                add("Type" to r.label)
                add("Date" to SarimFormat.dateInput(tx.dateEpoch) + if (tx.timeStr.isNotBlank()) " ${tx.timeStr}" else "")
                add("Amount" to SarimFormat.formatSignedRs(tx.amount, r.isIn, hide))
                add("Daily Ledger" to if (tx.addToLedger) "Linked" else "Not linked")
              },
              detailNote = if (tx.description.isNotBlank()) "Note: ${tx.description}" else "",
            )
          },
          yearSummary = { "" },
          monthSummary = { items ->
            val out = items.filter { it.item.type == "PAYMENT_OUT" }.sumOf { it.item.amount }
            val got = items.filter { it.item.type == "PAYMENT_IN" }.sumOf { it.item.amount }
            "$outLabel ${SarimFormat.formatSignedRs(out, false, hide)} · $inLabel ${SarimFormat.formatSignedRs(got, true, hide)}"
          },
          daySummary = { "" },
          emptyTitle = "No matching history",
          emptySubtitle = "No matching history. Clear the search or pick All.",
          emptyIcon = SolarIcons.AccountBalanceWallet,
          itemKey = { it.id },
          focusRecordKey = focusEntityTxId,
          onFocusConsumed = { viewModel.consumePendingRecordFocus() },
          actions = HistoryRecordActions<PaymentTransactionEntity>(
            // Web entity overlay "Edit": payments open in the Payments tab form, transfers in Payment Transfer.
            onEdit = { tx ->
              val transfer = transferByDocId[tx.id]
              if (transfer != null) {
                viewModel.openTransferForEdit(transfer.id)
              } else {
                viewModel.requestPaymentEdit(tx.id)
              }
            },
            editLabel = "Edit",
            deleteLabel = "Delete",
            onDelete = { tx ->
              val blockMsg = SarimLinkEngine.getPaymentTxDeleteBlockReason(
                tx = tx,
                allTxs = state.paymentTransactions,
                sales = state.sales,
                settlements = state.settlements,
                factoryBatches = state.factoryBatches,
                productions = state.productionEntries,
              )
              if (blockMsg != null) {
                viewModel.showDialog(
                  AppDialogRequest(
                    title = "Cannot Delete Payment",
                    body = blockMsg,
                    tone = DialogTone.ERROR,
                    confirmLabel = "OK",
                    cancelLabel = null,
                  )
                )
              } else {
                val typeLabel = when {
                  tx.isPayable && tx.type == "PAYMENT_IN" -> "Supplier Credit Purchase (IN)"
                  tx.isPayable && tx.type == "PAYMENT_OUT" -> "Supplier Payment (OUT)"
                  tx.type == "PAYMENT_IN" -> "Payment Received (IN)"
                  else -> "Payment Made (OUT)"
                }
                val (impactMats, impactOuts) = SarimLinkEngine.describeSupplierLinkImpact(
                  tx = tx,
                  materials = state.rawMaterials,
                  lots = state.purchases,
                  payments = state.paymentTransactions,
                )
                val ledgerNote = if (tx.addToLedger && !tx.ledgerId.isNullOrBlank()) "\nNote: Linked Daily Ledger entry will also be removed." else ""
                val payableNote = when {
                  tx.isPayable && tx.type == "PAYMENT_OUT" -> "\n\nNote: Supplier payable status will be restored — material will revert to pending payment."
                  tx.isPayable && tx.type == "PAYMENT_IN" -> buildString {
                    val mNames = impactMats.joinToString(", ").ifBlank { "the material" }
                    append("\n\nNote: Credit purchase record removed — supplier will be unlinked from $mNames.")
                    if (impactOuts.isNotEmpty()) {
                      val outSum = viewModel.redactMoney(SarimFormat.formatRs(impactOuts.sumOf { it.amount }))
                      append("\nAlso removes ${impactOuts.size} linked supplier payment(s) totaling $outSum.")
                    }
                  }
                  else -> ""
                }
                val noteLine = if (tx.description.isNotBlank()) "\nNote: ${tx.description}" else ""
                viewModel.showDialog(
                  AppDialogRequest(
                    title = if (tx.type == "PAYMENT_IN") "Delete Payment IN" else "Delete Payment OUT",
                    body = "Delete this $typeLabel?\n\nEntity: ${entity.name}\nAmount: ${viewModel.redactMoney(SarimFormat.formatRs(tx.amount))}\nDate: ${SarimFormat.dateInput(tx.dateEpoch)}$noteLine$payableNote$ledgerNote\n\nThis cannot be undone.",
                    tone = DialogTone.PERMANENT,
                    confirmLabel = "Delete",
                    onConfirm = {
                      viewModel.launchSafely(errorTitle = "Delete Failed", successMessage = "Moved to Recycle Bin") {
                        viewModel.repository.deletePaymentTransaction(tx.id)
                      }
                    },
                  )
                )
              }
            },
            extraLabel = { tx -> if (tx.photoUri.isNotBlank()) "View photo" else null },
            onExtra = { tx -> viewModel.openPhotoViewer(listOf(tx.photoUri), 0) },
            dayActionLabel = "Invoice",
            onDayAction = { dayItems ->
              val dayKey = SarimFormat.dateInput(dayItems.first().dateEpoch)
              val data = StatementData.entityDayInvoice(entity, txs, dayKey, hide)
              if (data == null) viewModel.postStatus("Nothing to invoice for this day.")
              else viewModel.platform.shareDayInvoice(data)?.let { viewModel.postStatus(it) }
            },
          ),
        )
      }
    }
    Spacer(Modifier.height(24.dp))
  }

  if (showStatementFlow) {
    val validDates = txs.map { it.dateEpoch }.filter { it > 0L }
    StatementShareFlow(
      viewModel = viewModel,
      personName = entity.name,
      minEpoch = validDates.minOrNull() ?: 0L,
      maxEpoch = validDates.maxOrNull() ?: 0L,
      buildSpec = { from, to -> StatementData.entityStatement(entity, txs, from, to, hide) },
      onDismiss = { showStatementFlow = false },
    )
  }
}

@Composable
fun ExpenseDetailsScreen(
  expenseName: String,
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val periodRanges = remember {
    listOf(
      TimePeriod.DAILY to "Today",
      TimePeriod.WEEKLY to "This Week",
      TimePeriod.MONTHLY to "This Month",
      TimePeriod.YEARLY to "This Year",
      TimePeriod.ALL_TIME to "All Time",
    )
  }
  var selectedPeriod by remember { mutableStateOf(TimePeriod.ALL_TIME) }
  var useCustomRange by remember { mutableStateOf(false) }
  var customFrom by remember { mutableLongStateOf(SarimFormat.daysAgo(30)) }
  var customTo by remember { mutableLongStateOf(System.currentTimeMillis()) }
  var searchQuery by remember { mutableStateOf("") }
  val focusExpenseTxId = state.pendingRecordFocus?.takeIf { it.targetKey == "expenses" }?.recordId
  LaunchedEffect(focusExpenseTxId) {
    if (focusExpenseTxId != null) {
      searchQuery = ""
      selectedPeriod = TimePeriod.ALL_TIME
      useCustomRange = false
    }
  }
  var quickAmount by remember { mutableStateOf("") }
  var quickDesc by remember { mutableStateOf("") }

  val startEpoch = remember(selectedPeriod) { SarimMetricsEngine.periodStart(selectedPeriod) }
  val selectedRangeLabel = remember(selectedPeriod, useCustomRange, customFrom, customTo) {
    if (useCustomRange) "${SarimFormat.formatDate(customFrom)} – ${SarimFormat.formatDate(customTo)}"
    else periodRanges.firstOrNull { it.first == selectedPeriod }?.second ?: "All Time"
  }

  val allNameExpensesPair = remember(state.paymentTransactions, state.expenses, expenseName) {
    val allTxIds = state.paymentTransactions.mapTo(hashSetOf()) { it.id }
    val allTxExpenseIds = state.paymentTransactions.mapNotNullTo(hashSetOf()) { it.expenseId?.takeIf { eid -> eid.isNotBlank() } }
    val txRows = state.paymentTransactions.filter {
      !it.isDeleted &&
        (it.type == "EXPENSE" || it.isExpense) &&
        !it.isMerged &&
        !com.example.data.backup.YearCloseMerge.isMergedId(it.id) &&
        (it.entityOrExpenseName.equals(expenseName, ignoreCase = true) || it.category?.equals(expenseName, ignoreCase = true) == true)
    }
    val standaloneRows = com.example.data.repository.OperatingCategoriesHelper
      .liveExpensesOnly(state.paymentTransactions, state.expenses)
      .filter {
        (it.name.equals(expenseName, ignoreCase = true) || it.category.equals(expenseName, ignoreCase = true)) &&
          ((it.isMerged || com.example.data.backup.YearCloseMerge.isMergedId(it.id)) ||
            (it.id !in allTxIds && it.id !in allTxExpenseIds))
      }
    val standaloneIds = standaloneRows.mapTo(hashSetOf()) { it.id }
    val mappedStandalone = standaloneRows.map { exp ->
      PaymentTransactionEntity(
        id = exp.id,
        dateEpoch = exp.dateEpoch,
        type = "EXPENSE",
        entityOrExpenseName = exp.name,
        amount = exp.amount,
        description = exp.description,
        dateStr = exp.date,
        isExpense = true,
        expenseId = exp.id,
        category = exp.category,
        isEdited = exp.isEdited,
        editedAt = exp.editedAt,
        isMerged = exp.isMerged,
        createdBy = exp.createdBy,
        createdAt = exp.createdAt,
        updatedAt = exp.updatedAt,
      )
    }
    (txRows + mappedStandalone).sortedByDescending { it.dateEpoch } to standaloneIds
  }
  val allNameExpenses = allNameExpensesPair.first
  val standaloneExpenseIds = allNameExpensesPair.second

  val txs = remember(allNameExpenses, startEpoch, selectedPeriod, useCustomRange, customFrom, customTo, searchQuery) {
    val q = searchQuery.trim().lowercase()
    val nowEnd = SarimFormat.endOfDay(System.currentTimeMillis())
    allNameExpenses.filter {
      val matchesRange = when {
        useCustomRange -> SarimFormat.isInDateRange(it.dateEpoch, customFrom, customTo)
        selectedPeriod == TimePeriod.ALL_TIME -> it.dateEpoch >= startEpoch
        else -> SarimFormat.isInDateRange(it.dateEpoch, startEpoch, nowEnd)
      }
      matchesRange &&
        (q.isEmpty() || it.description.lowercase().contains(q) || it.amount.toString().contains(q))
    }.sortedByDescending { it.dateEpoch }
  }
  val total = remember(txs) { txs.sumOf { it.amount } }
  // Web `#expenseOverlayStats`: filtered total, record count badge and all-time total badge.
  val allTimeTotal = remember(allNameExpenses) { allNameExpenses.sumOf { it.amount } }


  var menuExpanded by remember { mutableStateOf(false) }
  val hide = state.hideMoneyFigures

  fun exportPdf() {
    if (txs.isEmpty()) {
      viewModel.postStatus("No records to export in $selectedRangeLabel")
      return
    }
    val nowMs = System.currentTimeMillis()
    com.example.ui.components.shareReportChoices(
      viewModel,
      com.example.util.ReportSpecs.expenseCategorySpec(
        expenseName = expenseName,
        rangeLabel = selectedRangeLabel,
        generatedLabel = "${SarimFormat.formatDate(nowMs)} ${SarimFormat.formatClock(nowMs)}",
        expenses = txs,
        privacyHidden = hide,
      ),
    )
  }

  fun confirmDeleteAll() {
    val allNameTxs = allNameExpenses
    val blockMsg = allNameTxs.firstNotNullOfOrNull { tx ->
      if (tx.id in standaloneExpenseIds) null
      else SarimLinkEngine.getPaymentTxDeleteBlockReason(
        tx = tx,
        allTxs = state.paymentTransactions,
        sales = state.sales,
        settlements = state.settlements,
        factoryBatches = state.factoryBatches,
        productions = state.productionEntries,
      )
    }
    if (blockMsg != null) {
      viewModel.showDialog(
        AppDialogRequest(
          title = "Cannot Delete All Expenses",
          body = blockMsg,
          tone = DialogTone.ERROR,
          confirmLabel = "OK",
          cancelLabel = null,
        )
      )
    } else {
      val totalAmt = allNameTxs.sumOf { it.amount }
      val linkedCount = allNameTxs.count { it.addToLedger && !it.ledgerId.isNullOrBlank() }
      val minDate = allNameTxs.minOfOrNull { it.dateEpoch }?.let { SarimFormat.dateInput(it) } ?: "—"
      val maxDate = allNameTxs.maxOfOrNull { it.dateEpoch }?.let { SarimFormat.dateInput(it) } ?: "—"
      val ledgerLine = if (linkedCount > 0) "\n$linkedCount linked Daily Ledger entry/entries will also be removed." else ""
      viewModel.showDialog(
        AppDialogRequest(
          title = "Delete All Expenses",
          body = "Delete ${allNameTxs.size} $expenseName expense record(s) totaling ${viewModel.redactMoney(SarimFormat.formatRs(totalAmt))} ($minDate to $maxDate)?$ledgerLine\n\nMoves to Recycle Bin for 90 days.",
          tone = DialogTone.PERMANENT,
          confirmLabel = "Delete All",
          onConfirm = {
            viewModel.launchSafely(
              errorTitle = "Delete Failed",
              successMessage = "Deleted all $expenseName expenses",
              onSuccess = { viewModel.closeStandalone() },
            ) {
              viewModel.repository.deleteAllExpensesByName(expenseName)
            }
          },
        )
      )
    }
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    // Consolidated Profile header + Total Expenses Summary + Quick Add Expense
    SarimCard(tonalAccent = palette.red) {
      Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        InitialsAvatar(expenseName, avatarColorForName(expenseName), sizeDp = 50.dp)
        Column(modifier = Modifier.weight(1f)) {
          Text(expenseName, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
          Text("Operating expense", color = palette.textMuted, fontSize = 13.sp)
        }
        Box {
          SarimTonalIconButton(
            icon = SolarIcons.MoreVert,
            contentDescription = "More actions",
            accent = palette.textPrimary,
            onClick = { menuExpanded = !menuExpanded },
            testTag = "expense_options_btn",
          )
          DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            shape = SarimMenuDefaults.ContainerShape,
            containerColor = palette.surfaceElevated,
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, palette.textPrimary.copy(alpha = 0.12f)),
          ) {
            SarimMenuGroup {
              val menuCount = if (txs.isNotEmpty()) 2 else 1
              SarimMenuItem(
                title = "Export PDF",
                index = 0,
                count = menuCount,
                leadingIcon = SolarIcons.PictureAsPdf,
                iconTint = palette.green,
                testTag = "expense_export_pdf_btn",
                onClick = {
                  menuExpanded = false
                  exportPdf()
                },
              )
              if (txs.isNotEmpty()) {
                SarimMenuItem(
                  title = "Delete all expenses",
                  index = 1,
                  count = menuCount,
                  leadingIcon = SolarIcons.Delete,
                  iconTint = palette.red,
                  contentColor = palette.red,
                  testTag = "expense_menu_delete_all",
                  onClick = {
                    menuExpanded = false
                    confirmDeleteAll()
                  },
                )
              }
            }
          }
        }
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

      Text("TOTAL EXPENSES", color = palette.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
      Text(
        SarimFormat.formatRs(total, privacyHidden = hide),
        color = palette.red,
        style = TabularNumberStyle.copy(fontSize = 24.sp, fontWeight = FontWeight.ExtraBold),
      )
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SarimStatTile("RECORDS", "${txs.size}", modifier = Modifier.weight(1f), accentColor = palette.amber)
        SarimStatTile("ALL-TIME", SarimFormat.formatRs(allTimeTotal, privacyHidden = hide), modifier = Modifier.weight(1f), accentColor = palette.red)
      }
    }

    SarimCard {
      SarimSectionHeader(
        title = "Quick Add Expense",
        icon = SolarIcons.ReceiptLong,
        accent = palette.red,
      )
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        SarimTextField(
          value = quickAmount,
          onValueChange = { quickAmount = it },
          label = "Amount (Rs)",
          placeholder = "0.00",
          keyboardType = KeyboardType.Decimal,
          modifier = Modifier.weight(1f),
          testTag = "quickExpenseAmount",
        )
        SarimTextField(
          value = quickDesc,
          onValueChange = { quickDesc = it },
          label = "Description (optional)",
          placeholder = "e.g. Monthly rent",
          modifier = Modifier.weight(1.5f),
          testTag = "quickExpenseDescription",
        )
      }
      SarimPrimaryButton(
        text = "Save Expense",
        icon = SolarIcons.Save,
        onClick = {
          val amt = SarimFormat.parseSafeDouble(quickAmount)
          if (amt == null || amt <= 0.0) {
            viewModel.showDialog(AppDialogRequest("Invalid Amount", "Enter a positive expense amount.", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }
          val cashNow = SarimLinkEngine.computeCashInHandBreakdown(
            sales = state.sales,
            settlements = state.settlements,
            payments = state.paymentTransactions,
            factoryBatches = state.factoryBatches,
            productions = state.productionEntries,
            expenses = state.expenses,
          ).netCash
          if (amt > cashNow + 0.01) {
            viewModel.showDialog(
              AppDialogRequest(
                title = "Low Cash in Hand",
                body = viewModel.redactMoney(
                  "Insufficient cash in hand.\nAvailable: ${SarimFormat.formatRs(cashNow.coerceAtLeast(0.0))}\nRequired: ${SarimFormat.formatRs(amt)}",
                  "Insufficient cash in hand.",
                ),
                tone = DialogTone.ERROR,
                confirmLabel = "OK",
                cancelLabel = null,
              )
            )
            return@SarimPrimaryButton
          }
          viewModel.confirmSave(
            "Expense",
            listOf(
              "Expense" to expenseName,
              "Amount" to viewModel.redactMoney(SarimFormat.formatRs(amt)),
              "Note" to quickDesc.ifBlank { "—" },
            ),
            isUpdate = false,
          ) {
            viewModel.launchSafely(
              errorTitle = "Save Expense Failed",
              successMessage = "Saved $expenseName expense",
              onSuccess = {
                quickAmount = ""
                quickDesc = ""
              },
            ) {
              viewModel.repository.savePaymentTransaction(
                editingId = null,
                dateEpoch = System.currentTimeMillis(),
                type = "EXPENSE",
                name = expenseName,
                amount = amt,
                description = quickDesc,
                photoUri = "",
                addToLedger = false,
              )
              viewModel.repository.saveCategoryIfNew("categories", expenseName)
            }
          }
        },
      )
      Text("* Adds a new expense record under \"$expenseName\" for today's date.", color = palette.textMuted, fontSize = 11.5.sp)
    }

    SarimTextField(
      value = searchQuery,
      onValueChange = { searchQuery = it },
      label = "",
      placeholder = "Search history...",
      leadingIcon = SolarIcons.Search,
      testTag = "expense_history_search",
    )

    SarimToggleGroup(
      options = periodRanges.map { it.first as TimePeriod? } + listOf(null),
      selected = if (useCustomRange) null else selectedPeriod,
      labelOf = { p ->
        if (p == null) "From–To"
        else periodRanges.firstOrNull { it.first == p }?.second?.replace("This ", "") ?: p.label
      },
      onSelect = { picked ->
        if (picked == null) {
          useCustomRange = true
        } else {
          selectedPeriod = picked
          useCustomRange = false
        }
      },
      testTagPrefix = "expense_range",
    )

    AnimatedVisibility(visible = useCustomRange) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
      ) {
        SarimDatePickerField(
          label = "From",
          dateEpoch = customFrom,
          onDateSelected = {
            val s = SarimFormat.startOfDay(it)
            customFrom = s
            if (SarimFormat.startOfDay(customTo) < s) customTo = SarimFormat.endOfDay(s)
          },
          modifier = Modifier.weight(1f),
          testTag = "expense_from_date",
        )
        SarimDatePickerField(
          label = "To",
          dateEpoch = customTo,
          onDateSelected = {
            val e = SarimFormat.endOfDay(it)
            customTo = e
            if (SarimFormat.startOfDay(customFrom) > SarimFormat.startOfDay(e)) customFrom = SarimFormat.startOfDay(e)
          },
          modifier = Modifier.weight(1f),
          testTag = "expense_to_date",
        )
      }
    }

    AccordionHistoryList(
      records = txs.map { tx ->
        HistoryRecordDisplay(
          item = tx,
          badges = recordBadges(isEdited = tx.isEdited, isMerged = tx.isMerged, createdBy = tx.createdBy),
          dateEpoch = tx.dateEpoch,
          title = tx.description.ifBlank { "No description" },
          subtitle = SarimFormat.formatDate(tx.dateEpoch) + if (tx.timeStr.isNotBlank()) " · ${tx.timeStr}" else "",
          amountText = SarimFormat.formatSignedRs(tx.amount, false, state.hideMoneyFigures),
          amountColor = palette.amber,
          chipText = "Expense",
          chipColor = palette.amber,
          detailMetrics = listOf(
            "Category" to expenseName,
            "Date" to SarimFormat.dateInput(tx.dateEpoch),
            "Amount" to SarimFormat.formatSignedRs(tx.amount, false, state.hideMoneyFigures),
            "Daily Ledger" to if (tx.addToLedger) "Linked" else "Not linked",
          ),
          detailNote = if (tx.description.isNotBlank()) "Note: ${tx.description}" else "",
        )
      },
      yearSummary = { "" },
      monthSummary = { items -> SarimFormat.formatSignedRs(items.sumOf { it.item.amount }, false, state.hideMoneyFigures) },
      daySummary = { "" },
      emptyTitle = "No expense records",
      emptySubtitle = "No expense records found for selected period",
      emptyIcon = SolarIcons.ReceiptLong,
      itemKey = { it.id },
      focusRecordKey = focusExpenseTxId,
      onFocusConsumed = { viewModel.consumePendingRecordFocus() },
      actions = HistoryRecordActions<PaymentTransactionEntity>(
        onEdit = { tx ->
          if (tx.id in standaloneExpenseIds || com.example.data.backup.YearCloseMerge.isMergedId(tx.id) || tx.isMerged) {
            viewModel.showDialog(
              AppDialogRequest(
                title = "Action Not Allowed",
                body = "This expense record cannot be edited directly.",
                tone = DialogTone.WARNING,
                confirmLabel = "OK",
                cancelLabel = null,
              )
            )
          } else {
            viewModel.requestPaymentEdit(tx.id)
          }
        },
        editLabel = "Edit",
        deleteLabel = "Delete",
        onDelete = { tx ->
          val isStandalone = tx.id in standaloneExpenseIds
          val blockMsg = if (isStandalone) null else SarimLinkEngine.getPaymentTxDeleteBlockReason(
            tx = tx,
            allTxs = state.paymentTransactions,
            sales = state.sales,
            settlements = state.settlements,
            factoryBatches = state.factoryBatches,
            productions = state.productionEntries,
          )
          if (blockMsg != null) {
            viewModel.showDialog(
              AppDialogRequest(
                title = "Cannot Delete Expense",
                body = blockMsg,
                tone = DialogTone.ERROR,
                confirmLabel = "OK",
                cancelLabel = null,
              )
            )
          } else {
            val ledgerNote = if (tx.addToLedger && !tx.ledgerId.isNullOrBlank()) "\nLinked Daily Ledger entry will also be removed." else ""
            viewModel.showDialog(
              AppDialogRequest(
                title = "Delete Expense?",
                body = "$expenseName · ${viewModel.redactMoney(SarimFormat.formatRs(tx.amount))}$ledgerNote\n\nMoves to Recycle Bin for 90 days.",
                tone = DialogTone.PERMANENT,
                confirmLabel = "Delete",
                onConfirm = {
                  viewModel.launchSafely(errorTitle = "Delete Failed", successMessage = "Moved to Recycle Bin") {
                    if (isStandalone) {
                      viewModel.repository.deleteAuditRecord("EXPENSE", tx.id)
                    } else {
                      viewModel.repository.deletePaymentTransaction(tx.id)
                    }
                  }
                },
              )
            )
          }
        },
        extraLabel = { tx -> if (tx.photoUri.isNotBlank()) "Photo" else null },
        onExtra = { tx -> viewModel.openPhotoViewer(listOf(tx.photoUri), 0) },
      ),
    )
    Spacer(Modifier.height(24.dp))
  }
}
