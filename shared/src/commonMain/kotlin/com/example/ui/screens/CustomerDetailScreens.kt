package com.example.ui.screens

import com.example.platform.epochMillis

import com.example.ui.components.LocalSarimFeedback
import com.example.util.FeedbackTone
import com.example.util.FeedbackKind
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.backup.YearCloseMerge
import com.example.data.local.JsonCodecs
import com.example.data.local.SaleTransactionEntity
import com.example.data.model.StandaloneScreen
import com.example.data.repository.SarimLinkEngine
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.AppDialogRequest
import com.example.util.DialogTone
import com.example.util.PhoneNumbers
import com.example.util.SarimFormat
import com.example.util.StatementData
import com.example.util.StatementKind
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlin.math.roundToInt

/**
 * (total sale, total received) for a customer's rows, so Total Sale - Received = Debt. Old debt is the customer's earlier
 * credit purchase, so it counts as a sale (never as received unless it was actually paid). Money out is returned separately:
 * Debt = Total Sale + Money Out - Received.
 */
private fun periodTotalsOf(rows: List<SaleTransactionEntity>): Triple<Double, Double, Double> =
  SarimLinkEngine.periodTotals(rows)

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun CustomerDetailsScreen(
  customerId: String,
  isRep: Boolean,
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val customer = remember(customerId, state.customers) { state.customers.firstOrNull { it.id == customerId } }

  if (customer == null) {
    SarimEmptyState(
      title = "Customer not found",
      subtitle = "Return to the list and pick a valid customer.",
      icon = SolarIcons.PersonOff,
      accent = palette.red,
    )
    return
  }

  val custSales = remember(state.sales, customer.id, customer.name, customer.isRepCustomer) {
    state.sales.filter {
      !it.isDeleted && it.isRepSale == customer.isRepCustomer &&
        (it.customerId == customer.id || it.customerName.equals(customer.name, ignoreCase = true))
    }.sortedWith(com.example.util.TxOrder.sales.reversed())
  }
  // Old debt / year-end rows always group on the customer's earliest day.
  val earliestDay = remember(custSales) { custSales.minOfOrNull { it.dateEpoch } ?: 0L }

  // Live running balance after each row (oldest -> newest).
  val runBal = remember(custSales, customer.name, state.settlements) {
    SarimLinkEngine.runningBalances(custSales.map { it.copy(customerName = customer.name) }, state.settlements)
  }

  // Live balance from the actual transactions (a stored currentCredit can go stale, e.g. after deleted records).
  val liveBalance = remember(custSales, customer.name, customer.isRepCustomer, state.settlements) {
    SarimLinkEngine.partyBalance(customer.name, custSales, customer.isRepCustomer, state.settlements)
  }

  var searchQuery by remember { mutableStateOf("") }
  var filterChip by remember { mutableStateOf("All") }
  val focusKeyExpected = if (customer.isRepCustomer) "rep" else "sales"
  val focusRecordId = state.pendingRecordFocus?.takeIf { it.targetKey == focusKeyExpected }?.recordId
  LaunchedEffect(focusRecordId) {
    if (focusRecordId != null) {
      searchQuery = ""
      filterChip = "All"
    }
  }
  var showMoneyOutDialog by remember { mutableStateOf(false) }

  val filtered = remember(custSales, searchQuery, filterChip) {
    val q = searchQuery.trim().lowercase()
    custSales.filter { tx ->
      val chipOk = when (filterChip) {
        "Credit" -> tx.mode == "SALE" && tx.paymentType == "CREDIT"
        "Cash" -> tx.mode == "SALE" && tx.paymentType == "CASH"
        "Payments" -> tx.mode == "COLLECTION" || tx.mode == "MONEY_OUT"
        // An open credit sale that is not a merged opening row.
        "Unpaid" -> tx.mode == "SALE" && tx.paymentType == "CREDIT" && !tx.creditReceived && !tx.isMerged
        else -> true
      }
      val qOk = q.isEmpty() || tx.storeName.lowercase().contains(q) || tx.mode.lowercase().contains(q) || tx.totalValue.toString().contains(q)
      chipOk && qOk
    }
  }

  val debtNow = liveBalance.coerceAtLeast(0.0)
  val (totalSaleNow, totalReceivedNow, moneyOutNow) = remember(custSales) { periodTotalsOf(custSales) }
  val pctReceived = if (totalReceivedNow + debtNow > 0.005) ((totalReceivedNow / (totalReceivedNow + debtNow)) * 100).roundToInt().coerceIn(0, 100) else 0

  val stmtKind = if (customer.isRepCustomer) StatementKind.REP else StatementKind.CUSTOMER
  var showStatementFlow by remember { mutableStateOf(false) }
  val repAwaitingKg = remember(customer.name, customer.isRepCustomer, state.sales, state.settlements) {
    if (!customer.isRepCustomer) 0.0
    else SarimLinkEngine.getPendingRepDeliveries(customer.name, state.sales, state.settlements).sumOf { it.quantityKg }
  }

  val debtColor = if (debtNow > 0.005) palette.amber else palette.emerald
  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    // Ledger-style summary card (design: "Summary card · ledger concept"). The customer's (or rep customer's)
    // photo fills the card background.
    val hideFigs = state.hideMoneyFigures
    val repAwaitingRow: @Composable ColumnScope.() -> Unit = {
      SarimSecondaryButton(
        text = "Awaiting calculator · open  ${SarimFormat.formatKg(repAwaitingKg)}",
        icon = SolarIcons.ArrowUpward,
        onClick = { viewModel.selectTab(com.example.data.model.MainTab.CALCULATOR, clearSubScreens = true) },
        testTag = "rep_awaiting_calc_btn",
      )
    }
    val settledNow = debtNow <= 0.005
    LedgerSummaryCard(
      name = customer.name,
      page = customer.ledgerPage,
      contactLine = com.example.util.PhoneNumbers.primary(customer.phone),
      address = customer.address,
      tone = debtColor,
      lines = buildList {
        add(LedgerLine("Total sale", SarimFormat.formatRs(totalSaleNow, privacyHidden = hideFigs), palette.textPrimary))
        add(LedgerLine("Received", SarimFormat.formatRs(totalReceivedNow, privacyHidden = hideFigs), palette.green))
        if (moneyOutNow > 0.005) add(LedgerLine("Paid out to customer", SarimFormat.formatRs(moneyOutNow, privacyHidden = hideFigs), palette.amber))
      },
      headLabel = "BALANCE DUE",
      amountText = if (settledNow) "Settled" else SarimFormat.formatRs(debtNow, privacyHidden = hideFigs),
      stamp = if (settledNow) "SETTLED" else "UNPAID",
      tallyPercent = if (custSales.isNotEmpty()) pctReceived else null,
      photoUri = customer.photoUri,
      onPhotoClick = { viewModel.openPhotoViewer(listOf(customer.photoUri), 0) },
      onContactClick = if (customer.phone.isNotBlank()) ({
        runCatching {
          com.example.util.AppLockGuard.suppressFor()
          viewModel.platform.dial(customer.phone)
        }.onFailure { viewModel.postStatus("No dialer app available") }
      }) else null,
      onContactLongClick = if (customer.phone.isNotBlank()) ({
        if (!viewModel.platform.openWhatsAppChat(customer.phone)) viewModel.postStatus("WhatsApp or browser unavailable")
      }) else null,
      menuTestTag = "customer_options_btn",
      menuDescription = "Customer menu",
      menuItems = { close ->
        SarimMenuGroup {
          SarimMenuItem(
            title = if (isRep) "Edit rep customer" else "Edit customer",
            index = 0,
            count = 2,
            leadingIcon = SolarIcons.Edit,
            iconTint = palette.cyan,
            testTag = "customer_menu_edit",
            onClick = {
              close()
              viewModel.openStandalone(if (isRep) StandaloneScreen.RepCustomerEdit(customer.id) else StandaloneScreen.CustomerEdit(customer.id))
            },
          )
          SarimMenuItem(
            title = "Share statement",
            index = 1,
            count = 2,
            leadingIcon = SolarIcons.PictureAsPdf,
            iconTint = palette.green,
            testTag = "customer_menu_pdf",
            onClick = {
              close()
              showStatementFlow = true
            },
          )
        }
      },
      extraContent = if (isRep) repAwaitingRow else null,
    )

    // Reference only: kg sold, amount sold and amount received for each year, month and day.
    val breakdownEntries = remember(custSales) {
      custSales.map { t ->
        val (sold, received, _) = periodTotalsOf(listOf(t))
        val isSale = t.mode == "SALE" && !t.isMerged && !t.isMoneyOut && !t.isRepReturn && !t.isCollection
        com.example.ui.components.PeriodEntry(t.dateEpoch, if (isSale) t.quantityKg else 0.0, sold, received)
      }
    }
    com.example.ui.components.PeriodBreakdownCard(
      entries = breakdownEntries,
      firstLabel = "Sold",
      secondLabel = "Received",
      hide = state.hideMoneyFigures,
      testTag = "cust_period_breakdown",
    )

    // Search & Money Out button (Sales only)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(modifier = Modifier.weight(1f)) {
        SarimTextField(
          value = searchQuery,
          onValueChange = { searchQuery = it },
          label = "",
          placeholder = "Search history...",
          leadingIcon = SolarIcons.Search,
        )
      }
      if (!isRep) {
        SarimSecondaryButton(
          text = "Money Out",
          icon = SolarIcons.ArrowUpward,
          onClick = { showMoneyOutDialog = true },
          testTag = "cust_money_out_btn",
        )
      }
    }

    // Filter toggle
    SarimToggleGroup(
      options = listOf("All", "Credit", "Cash", "Payments", "Unpaid"),
      selected = filterChip,
      labelOf = { it },
      onSelect = { filterChip = it },
      testTagPrefix = "cust_filter",
    )

    // History: same year > month > day ledger + entry sheet as every other history list
    val hide = state.hideMoneyFigures
    // Ledger rows carry no status pills or record badges (PAID / PENDING / COLLECTION /
    // RECONCILED RET / MONEY OUT / EDITED …), matching the Sales and Rep tabs. Type label,
    // amount tone, the unpaid-credit stripe and the balance-after strip still carry the state;
    // the entry details carry no partial-payment (Paid so far / Remaining due) lines either.
    val records = remember(filtered, runBal, hide, palette) {
      filtered.map { tx ->
        val bal = runBal[tx.id] ?: 0.0
        val isReturn = tx.isRepReturn || tx.mode == "REP_RETURN" || tx.paymentType == "REP_RETURN"
        val typeLabel = when {
          isReturn -> "Rep Return"
          tx.mode == "COLLECTION" -> "Collection"
          tx.mode == "MONEY_OUT" -> "Money out"
          tx.transactionType == "OLD_DEBT" || tx.mode == "OLD_DEBT" -> "Old Debt"
          tx.paymentType == "CASH" -> "Cash sale"
          else -> "Credit sale"
        }
        val toneColor = when {
          isReturn -> palette.cyan
          tx.mode == "COLLECTION" -> palette.green
          tx.mode == "MONEY_OUT" -> palette.red
          tx.paymentType == "CASH" || tx.creditReceived -> palette.green
          else -> palette.amber
        }
        val displayAmount = when {
          isReturn -> tx.returnValue.takeIf { it > 0.0 } ?: tx.totalValue
          tx.mode == "COLLECTION" -> tx.amountReceived.takeIf { it > 0.0 } ?: tx.totalValue
          else -> tx.totalValue
        }
        val rowAmount = if (tx.mode == "COLLECTION") SarimLinkEngine.ledgerAmount(tx) else displayAmount
        val details = buildList {
          if (tx.storeName.isNotBlank()) add("Store" to tx.storeName)
          if (com.example.ui.tabs.hasDistinctSupplyDate(tx)) add("Supply Date" to SarimFormat.formatDate(SarimFormat.parseDateInput(tx.supplyDate) ?: tx.dateEpoch))
          if (tx.repName.isNotBlank()) add("Rep" to tx.repName)
          if (isReturn) {
            if (tx.returnedQtyKg > 0.0) add("Returned Qty" to SarimFormat.formatKg(tx.returnedQtyKg))
            if (tx.expiredQtyKg > 0.0) add("Expired Qty" to SarimFormat.formatKg(tx.expiredQtyKg))
            add("Return Value" to SarimFormat.formatRs(displayAmount, privacyHidden = hide))
          } else {
            if (tx.quantityKg > 0.0) {
              add("Quantity" to SarimFormat.formatKg(tx.quantityKg))
              add("Rate / kg" to SarimFormat.formatRs(tx.pricePerKg, privacyHidden = hide))
            }
            if (tx.mode == "SALE" || tx.mode == "OLD_DEBT" || tx.transactionType == "OLD_DEBT") {
              add("Total Value" to SarimFormat.formatRs(tx.totalValue, privacyHidden = hide))
              if (tx.mode == "SALE") add("Profit" to SarimFormat.formatRs(tx.profit, privacyHidden = hide))
              if (tx.creditReceived && !tx.creditReceivedDate.isNullOrBlank()) {
                val stamp = listOfNotNull(
                  SarimFormat.parseDateInput(tx.creditReceivedDate!!)?.let { SarimFormat.formatDate(it) } ?: tx.creditReceivedDate,
                  SarimFormat.formatDisplayTime(tx.creditReceivedTime).takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                add("Settled On" to stamp)
              }
            } else {
              add("Amount Received" to SarimFormat.formatRs(displayAmount, privacyHidden = hide))
              if (tx.expiredQtyKg > 0.0) add("Expired Qty" to SarimFormat.formatKg(tx.expiredQtyKg))
            }
          }
          if (tx.notes.isNotBlank()) add("Notes" to tx.notes)
        }
        val sub = listOfNotNull(
          if (tx.quantityKg > 0.0) "${SarimFormat.formatKg(tx.quantityKg)} @ ${SarimFormat.formatRs(tx.pricePerKg, privacyHidden = hide)}" else null,
          tx.storeName.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        HistoryRecordDisplay(
          item = tx,
          dateEpoch = if (tx.isMerged || tx.transactionType == "OLD_DEBT" || tx.mode == "OLD_DEBT") minOf(tx.dateEpoch, earliestDay) else tx.dateEpoch,
          createdTimeText = SarimFormat.formatDisplayTime(tx.timeStr, tx.createdAt),
          title = typeLabel,
          subtitle = sub,
          amountText = SarimFormat.formatSignedRs(rowAmount, !SarimLinkEngine.isOutgoingSaleRow(tx), hide),
          amountColor = toneColor,
          showStripe = tx.mode == "SALE" && tx.paymentType == "CREDIT" && !tx.creditReceived && !tx.isMerged,
          detailMetrics = details,
          balanceAfterText = balanceAfterText(bal, hide),
          balanceAfterTone = balanceAfterTone(bal),
        )
      }
    }
    AccordionHistoryList(
      expandAll = true,
      records = records,
      yearSummary = { "" },
      monthSummary = { list ->
        val raw = list.map { it.item }
        val sold = SarimLinkEngine.periodQuantity(raw)
        val (soldVal, recVal, _) = SarimLinkEngine.periodTotals(raw)
        "${SarimFormat.formatKg(sold)} sold · Sold ${SarimFormat.formatRs(soldVal, privacyHidden = hide)} · Received ${SarimFormat.formatRs(recVal, privacyHidden = hide)}"
      },
      daySummary = { "" },
      emptyTitle = "No customer history",
      emptySubtitle = "Transactions with ${customer.name} appear here.",
      emptyIcon = SolarIcons.ReceiptLong,
      itemKey = { it.id },
      focusRecordKey = focusRecordId,
      onFocusConsumed = { viewModel.consumePendingRecordFocus() },
      actions = HistoryRecordActions(
        onEdit = { tx ->
          val editBlock = when {
            YearCloseMerge.isMergedId(tx.id) -> "Merged opening balance records cannot be edited directly."
            tx.mode == "MONEY_OUT" || tx.isMoneyOut -> "Customer Money Out payouts cannot be edited directly here. Delete and re-record if needed."
            tx.isRepTransfer || state.settlements.any { !it.isDeleted && it.transferSaleId == tx.id } ->
              "Rep transfers belong to a Calculator settlement. Delete or update that Calculator settlement first."
            !tx.usedInCalcId.isNullOrBlank() ||
              (!tx.isRepSale && tx.id in SarimLinkEngine.reconciledAdminSalesIds(state.settlements)) ||
              (tx.isRepSale && tx.id in SarimLinkEngine.reconciledRepSalesIds(state.settlements)) ||
              (tx.isRepReturn && tx.id in SarimLinkEngine.reconciledRepReturnIds(state.settlements)) ->
              "This entry is already reconciled in the Calculator. Delete the Calculator settlement first to edit it."
            else -> null
          }
          if (editBlock != null) {
            viewModel.showDialog(AppDialogRequest(title = "Cannot Edit", body = editBlock, tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
          } else {
            viewModel.requestSaleEdit(tx.id, tx.isRepSale)
          }
        },
        editLabel = "Edit",
        onDelete = { tx ->
          val blockMsg = if (YearCloseMerge.isMergedId(tx.id)) {
            "Merged opening balance records cannot be deleted."
          } else {
            SarimLinkEngine.getSaleBlockReason(tx, state.settlements)
              ?: SarimLinkEngine.getCollectionDeleteBlockReason(tx, state.rawMaterials)
          }
          if (blockMsg != null) {
            viewModel.showDialog(
              AppDialogRequest(
                title = "Cannot Delete",
                body = blockMsg,
                tone = DialogTone.ERROR,
                confirmLabel = "OK",
                cancelLabel = null,
              )
            )
          } else {
            val dispAmt = when {
              tx.isRepReturn -> tx.returnValue.takeIf { it > 0.0 } ?: tx.totalValue
              tx.mode == "COLLECTION" || tx.mode == "MONEY_OUT" -> tx.amountReceived.takeIf { it > 0.0 } ?: tx.totalValue
              else -> tx.totalValue
            }
            val ledgerNote = if (tx.addToLedger && !tx.ledgerId.isNullOrBlank()) "\nLinked Daily Ledger entry will also be removed." else ""
            viewModel.showDialog(
              AppDialogRequest(
                title = "Delete Transaction",
                body = "Customer: ${customer.name}\nType: ${tx.mode.replace("_", " ")}\nAmount: ${viewModel.redactMoney(SarimFormat.formatRs(dispAmt))}$ledgerNote\n\nMoves to Recycle Bin for 90 days.",
                tone = DialogTone.PERMANENT,
                confirmLabel = "Delete",
                onConfirm = {
                  viewModel.launchSafely(errorTitle = "Delete Failed", successMessage = "Moved to Recycle Bin") {
                    viewModel.repository.deleteSale(tx.id)
                  }
                },
              )
            )
          }
        },
        dayActionLabel = "Invoice",
        onDayAction = { dayItems ->
          val dayKey = SarimFormat.dateInput(dayItems.first().dateEpoch)
          val data = StatementData.salesDayInvoice(stmtKind, customer, custSales, dayKey, hide, state.settlements)
          if (data == null) viewModel.postStatus("Nothing to invoice for this day.")
          else viewModel.platform.shareDayInvoice(data)?.let { viewModel.postStatus(it) }
        },
      ),
    )
    Spacer(Modifier.height(24.dp))
  }

  if (showStatementFlow) {
    val validDates = custSales.map { it.dateEpoch }.filter { it > 0L }
    StatementShareFlow(
      viewModel = viewModel,
      personName = customer.name,
      minEpoch = validDates.minOrNull() ?: 0L,
      maxEpoch = validDates.maxOrNull() ?: 0L,
      buildSpec = { from, to -> StatementData.salesStatement(stmtKind, customer, custSales, from, to, state.hideMoneyFigures, state.settlements) },
      onDismiss = { showStatementFlow = false },
    )
  }

  if (showMoneyOutDialog) {
    var moDateEpoch by remember { mutableLongStateOf(epochMillis()) }
    var moAmountText by remember { mutableStateOf("") }
    var moNote by remember { mutableStateOf("") }
    var moAddToLedger by remember { mutableStateOf(true) }
    Dialog(
      onDismissRequest = { showMoneyOutDialog = false },
      properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
      Surface(
        modifier = Modifier.fillMaxWidth(0.92f).widthIn(max = 460.dp),
        shape = RoundedCornerShape(32.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 6.dp,
      ) {
        Column(modifier = Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
          Text("Money Out — ${customer.name}", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
          Text(
            "Cash payout/refund to customer increases their owed balance and optionally logs to Daily Ledger.",
            color = palette.textMuted,
            fontSize = 12.sp,
          )
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            SarimDatePickerField(
              label = "Date",
              dateEpoch = moDateEpoch,
              onDateSelected = { moDateEpoch = it },
              modifier = Modifier.weight(1f),
              testTag = "mo_date",
            )
            SarimTextField(
              value = moAmountText,
              onValueChange = { moAmountText = it },
              label = "Amount",
              placeholder = "0.00",
              prefixText = "Rs",
              keyboardType = KeyboardType.Decimal,
              modifier = Modifier.weight(1f),
              testTag = "mo_amount",
            )
          }
          SarimTextField(
            value = moNote,
            onValueChange = { moNote = it },
            label = "Note / Remarks",
            placeholder = "Optional payout note...",
            maxLength = 120,
            testTag = "mo_note",
          )
          Row(
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text("Add to Daily Ledger", color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            val feedback = LocalSarimFeedback.current
            Switch(checked = moAddToLedger, onCheckedChange = { feedback(if (it) FeedbackKind.TOGGLE_ON else FeedbackKind.TOGGLE_OFF, FeedbackTone.PRIMARY); moAddToLedger = it })
          }
          Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SarimSecondaryButton("Cancel", onClick = { showMoneyOutDialog = false }, modifier = Modifier.weight(1f))
            SarimPrimaryButton(
              text = "Record Payout",
              icon = SolarIcons.Payments,
              onClick = {
                val amt = SarimFormat.parseSafeDouble(moAmountText)
                if (amt == null || amt <= 0.0) {
                  viewModel.showDialog(AppDialogRequest("Invalid Amount", "Enter a valid positive amount.", tone = DialogTone.ERROR, cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (SarimFormat.isFutureDate(moDateEpoch)) {
                  viewModel.showDialog(AppDialogRequest("Invalid Date", "Future dates are refused on customer payouts.", tone = DialogTone.ERROR, cancelLabel = null))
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
                  "Money Out",
                  listOf(
                    "Customer" to customer.name,
                    "Amount" to viewModel.redactMoney(SarimFormat.formatRs(amt)),
                    "Date" to SarimFormat.formatDate(moDateEpoch),
                    "Daily Ledger" to if (moAddToLedger) "Linked" else "No",
                  ),
                  isUpdate = false,
                ) {
                  viewModel.recordCustomerMoneyOut(
                    customer = customer,
                    dateEpoch = moDateEpoch,
                    amount = amt,
                    note = moNote.trim(),
                    addToLedger = moAddToLedger,
                  ) {
                    showMoneyOutDialog = false
                  }
                }
              },
              modifier = Modifier.weight(1f),
              testTag = "mo_save_btn",
            )
          }
        }
      }
    }
  }
}

@Composable
fun CustomerEditScreen(
  customerId: String?,
  isRep: Boolean,
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val existing = remember(customerId, state.customers) { customerId?.let { id -> state.customers.firstOrNull { it.id == id } } }

  var hydratedCustomerId by remember(customerId) { mutableStateOf<String?>(existing?.id) }
  var initialCustomer by remember(customerId) { mutableStateOf(existing) }
  var photoUris by remember(customerId) { mutableStateOf(listOfNotNull(existing?.photoUri?.takeIf { it.isNotBlank() })) }
  var name by remember(customerId) { mutableStateOf(existing?.name ?: "") }
  var phone by remember(customerId) { mutableStateOf(existing?.phone ?: "") }
  var address by remember(customerId) { mutableStateOf(existing?.address ?: "") }
  var locationStatus by remember { mutableStateOf("") }
  var oldDebitText by remember(customerId) { mutableStateOf(existing?.oldDebit?.takeIf { it != 0.0 }?.toString() ?: "") }
  var customPriceText by remember(customerId) { mutableStateOf(existing?.customSalePrice?.toString() ?: "") }
  var ledgerPage by remember(customerId) { mutableStateOf(existing?.ledgerPage ?: "") }
  LaunchedEffect(customerId, existing?.id) {
    val loaded = existing ?: return@LaunchedEffect
    if (hydratedCustomerId != loaded.id) {
      hydratedCustomerId = loaded.id
      initialCustomer = loaded
      photoUris = listOfNotNull(loaded.photoUri.takeIf { it.isNotBlank() })
      name = loaded.name
      phone = loaded.phone
      address = loaded.address
      oldDebitText = loaded.oldDebit.takeIf { it != 0.0 }?.toString() ?: ""
      customPriceText = loaded.customSalePrice?.toString() ?: ""
      ledgerPage = loaded.ledgerPage
    }
  }

  val locateAddress = SarimPlatformUiHooks.rememberAddressLocator { resolvedAddr, status ->
    if (!resolvedAddr.isNullOrBlank()) address = resolvedAddr
    locationStatus = status
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    // Customer Form (Identity + Contact + Account consolidated into 1 wide card)
    SarimCard {
      SarimSectionHeader(
        title = "Identity",
        icon = SolarIcons.Badge,
        accent = palette.green,
        uppercase = true,
      )
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val curPhoto = photoUris.firstOrNull()
        val renderer = LocalSarimPhotoRenderer.current
        val curPhotoModel = if (!curPhoto.isNullOrBlank() && renderer != null) renderer.rememberModel(curPhoto, 1024) else null
        Box(
          modifier = Modifier
            .size(66.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .testTag("cust_photo_preview")
            .clickable { if (!curPhoto.isNullOrBlank()) viewModel.openPhotoViewer(listOf(curPhoto), 0) },
          contentAlignment = Alignment.Center,
        ) {
          if (curPhotoModel != null && renderer != null) {
            renderer.Image(
              model = curPhotoModel,
              contentDescription = "Customer photo",
              modifier = Modifier.fillMaxSize(),
              contentScale = ContentScale.Crop,
            )
          } else {
            Text(SarimFormat.initials(name.ifBlank { "CU" }), color = palette.green, fontWeight = FontWeight.Bold, fontSize = 20.sp)
          }
        }
        Column(modifier = Modifier.weight(1f)) {
          PhotoAttachmentBar(
            photoUris = photoUris,
            onAddUris = { if (it.isNotEmpty()) photoUris = listOf(it.last()) },
            onClearAll = { photoUris = emptyList() },
            onViewPhotos = { idx -> viewModel.openPhotoViewer(photoUris, idx) },
            onError = { msg -> viewModel.postStatus(msg) },
          )
        }
      }

      SarimTextField(
        value = name,
        onValueChange = { name = it },
        label = "Customer Name",
        placeholder = if (existing == null) "Type name to search or add..." else "Customer name",
        maxLength = 80,
        testTag = "edit_cust_name",
      )

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

      SarimSectionHeader(
        title = "Contact",
        icon = SolarIcons.ContactPhone,
        accent = palette.cyan,
        uppercase = true,
      )
      MultiPhoneField(
        value = phone,
        onValueChange = { phone = it },
        label = "Phone number",
        testTagPrefix = "edit_cust_phone",
      )
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
        Box(modifier = Modifier.weight(1f)) {
          SarimTextField(
            value = address,
            onValueChange = { address = it },
            label = "Address / location",
            placeholder = "Area, shop no., etc.",
            testTag = "edit_cust_address",
          )
        }
        SarimSecondaryButton(
          text = "Locate",
          icon = SolarIcons.MyLocation,
          onClick = locateAddress,
        )
      }
      if (SarimPlatformUiHooks.locationIsApproximate) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          SarimChip(
            text = "Approximate (IP)",
            color = palette.amber,
            modifier = Modifier.testTag("location_approx_badge"),
          )
          Text(
            text = "Estimated via IP & OpenStreetMap; verify street address.",
            color = palette.textMuted,
            fontSize = 11.5.sp,
          )
        }
      }
      if (locationStatus.isNotBlank()) {
        Text(
          text = locationStatus,
          color = if (SarimPlatformUiHooks.locationIsApproximate) palette.amber else palette.cyan,
          fontSize = 12.sp,
          modifier = Modifier.testTag("location_status"),
        )
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

      SarimSectionHeader(
        title = "Account",
        icon = SolarIcons.AccountBalanceWallet,
        accent = palette.amber,
        uppercase = true,
      )
      SarimTextField(
        value = oldDebitText,
        onValueChange = { oldDebitText = it },
        label = "Previous balance (old debt)",
        placeholder = "0.00",
        prefixText = "Rs",
        keyboardType = KeyboardType.Decimal,
        testTag = "edit_cust_old_debit",
      )
      if (!isRep) {
        SarimTextField(
          value = customPriceText,
          onValueChange = { customPriceText = it },
          label = "Custom sale price",
          placeholder = "Factory default",
          prefixText = "Rs",
          suffixText = "/kg",
          keyboardType = KeyboardType.Decimal,
          testTag = "edit_cust_custom_price",
        )
      }
      SarimTextField(
        value = ledgerPage,
        onValueChange = { ledgerPage = it },
        label = "Manual ledger book page",
        placeholder = "e.g. 45",
        maxLength = 12,
        testTag = "edit_cust_ledger_page",
      )
      Text(
        if (isRep) "Shown as a small badge on the customer's photo." else "Shown as a small badge on the customer avatar.",
        color = palette.textMuted,
        fontSize = 11.5.sp,
      )
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      if (existing != null) {
        SarimDangerButton(
          text = "Delete",
          icon = SolarIcons.DeleteOutline,
          modifier = Modifier.weight(1f),
          onClick = {
            val custTxs = state.sales.filter {
              !it.isDeleted && it.isRepSale == existing.isRepCustomer &&
                (it.customerId == existing.id || it.customerName.equals(existing.name, ignoreCase = true))
            }
            val blockMsg = custTxs.firstNotNullOfOrNull { tx ->
              when {
                YearCloseMerge.isMergedId(tx.id) -> "Contains merged opening balance records that cannot be deleted."
                !tx.usedInCalcId.isNullOrBlank() ||
                  (!tx.isRepSale && tx.id in SarimLinkEngine.reconciledAdminSalesIds(state.settlements)) ||
                  (tx.isRepSale && tx.id in SarimLinkEngine.reconciledRepSalesIds(state.settlements)) ||
                  (tx.isRepReturn && tx.id in SarimLinkEngine.reconciledRepReturnIds(state.settlements)) ->
                  "This customer has transactions reconciled in the Calculator. Delete those settlements first."
                else -> SarimLinkEngine.getCollectionDeleteBlockReason(tx, state.rawMaterials)
              }
            }
            if (blockMsg != null) {
              viewModel.showDialog(
                AppDialogRequest(
                  title = "Cannot Delete Customer",
                  body = blockMsg,
                  tone = DialogTone.ERROR,
                  confirmLabel = "OK",
                  cancelLabel = null,
                )
              )
              return@SarimDangerButton
            }
            val debtLine = if (kotlin.math.abs(existing.currentCredit) > 0.01) {
              "\nCurrent debt: ${viewModel.redactMoney(SarimFormat.formatRs(existing.currentCredit))}"
            } else ""
            val txLine = if (custTxs.isNotEmpty()) "\nLinked transactions removed: ${custTxs.size}" else ""
            viewModel.showDialog(
              AppDialogRequest(
                title = "Delete Customer",
                body = "Move ${existing.name} to Recycle Bin?$debtLine$txLine\n\nMoves to Recycle Bin for 90 days.",
                tone = DialogTone.PERMANENT,
                confirmLabel = "Delete",
                onConfirm = {
                  viewModel.launchSafely(
                    errorTitle = "Delete Customer Failed",
                    successMessage = "Moved ${existing.name} to Recycle Bin",
                    onSuccess = { viewModel.closeStandalone() },
                  ) {
                    viewModel.repository.deleteCustomer(existing.id)
                  }
                },
              )
            )
          },
        )
      }
      SarimPrimaryButton(
        text = if (existing == null) "Add Customer" else "Update Customer",
        icon = if (existing == null) SolarIcons.PersonAdd else SolarIcons.Save,
        modifier = Modifier.weight(1f),
        testTag = "save_customer_btn",
        onClick = {
          val base = initialCustomer ?: existing
          val clean = name.trim()
          if (clean.isEmpty() || clean.length > 80) {
            viewModel.showDialog(AppDialogRequest("Invalid Name", "Customer name is required (max 80 characters).", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }

          if (base == null) {
            val cleanPhone = PhoneNumbers.join(PhoneNumbers.split(phone))
            if (cleanPhone.isNotBlank() && !SarimFormat.isValidPhone(cleanPhone)) {
              viewModel.showDialog(AppDialogRequest("Invalid Phone", "Phone number must have 7 to 15 digits.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            val oldD = if (oldDebitText.isBlank()) 0.0 else SarimFormat.parseSafeDouble(oldDebitText)
            if (oldD == null) {
              viewModel.showDialog(AppDialogRequest("Invalid Old Debt", "Enter a plain valid number for previous balance.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            val customP = if (isRep || customPriceText.isBlank()) null else SarimFormat.parseSafeDouble(customPriceText)
            if (!isRep && customPriceText.isNotBlank() && (customP == null || customP <= 0.0)) {
              viewModel.showDialog(AppDialogRequest("Invalid Price", "Enter a positive custom price or leave blank.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            viewModel.confirmSave(
              "Customer",
              listOf("Name" to clean, "Phone" to cleanPhone, "Address" to address.trim(), "Old Debit" to oldDebitText, "Custom Price" to customPriceText, "Ledger Page" to ledgerPage.trim()),
              isUpdate = false,
            ) {
              viewModel.launchSafely(
                errorTitle = "Save Customer Failed",
                successMessage = "Saved customer $clean",
                onSuccess = { viewModel.closeStandalone() },
              ) {
                viewModel.repository.saveCustomer(
                  editingId = null,
                  name = clean,
                  phone = cleanPhone,
                  address = address.trim(),
                  oldDebit = oldD,
                  customSalePrice = if (isRep) null else customP,
                  ledgerPage = ledgerPage.trim(),
                  photoUri = photoUris.firstOrNull().orEmpty(),
                  isRepCustomer = isRep,
                  repName = if (isRep) state.signedInDisplayName else "",
                  actor = state.signedInDisplayName.ifBlank { "Admin" },
                )
              }
            }
            return@SarimPrimaryButton
          }

          val cleanPhone = PhoneNumbers.join(PhoneNumbers.split(phone))
          val cleanAddress = address.trim()
          val cleanLedger = ledgerPage.trim().take(12)
          val cleanOldDebitText = oldDebitText.trim()
          val cleanCustomPriceText = customPriceText.trim()
          val cleanPhoto = photoUris.firstOrNull()?.trim().orEmpty()

          val nameChanged = clean != base.name.trim()
          val phoneChanged = cleanPhone != base.phone.trim()
          val addressChanged = cleanAddress != base.address.trim()
          val ledgerPageChanged = cleanLedger != base.ledgerPage.trim()
          val photoChanged = cleanPhoto != base.photoUri.trim()

          val baseOldDebitStr = base.oldDebit.takeIf { it != 0.0 }?.toString() ?: ""
          val oldDebitInputModified = cleanOldDebitText != baseOldDebitStr
          val oldD = if (cleanOldDebitText.isBlank()) 0.0 else SarimFormat.parseSafeDouble(cleanOldDebitText)
          if (oldDebitInputModified && oldD == null) {
            viewModel.showDialog(AppDialogRequest("Invalid Old Debt", "Enter a plain valid number for previous balance.", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }
          val resolvedOldDebit = if (oldDebitInputModified && oldD != null) oldD else base.oldDebit
          val oldDebitChanged = kotlin.math.abs(resolvedOldDebit - base.oldDebit) > 0.001

          val baseCustomPriceStr = base.customSalePrice?.toString() ?: ""
          val customPriceInputModified = !isRep && cleanCustomPriceText != baseCustomPriceStr
          val customP = if (isRep) {
            base.customSalePrice
          } else if (cleanCustomPriceText.isBlank()) {
            null
          } else {
            SarimFormat.parseSafeDouble(cleanCustomPriceText)
          }
          if (customPriceInputModified && cleanCustomPriceText.isNotBlank() && (customP == null || customP <= 0.0)) {
            viewModel.showDialog(AppDialogRequest("Invalid Price", "Enter a positive custom price or leave blank.", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }
          val resolvedCustomPrice = if (isRep) {
            base.customSalePrice
          } else if (customPriceInputModified) {
            customP
          } else {
            base.customSalePrice
          }
          val customPriceChanged = !isRep && when {
            resolvedCustomPrice == null && base.customSalePrice == null -> false
            resolvedCustomPrice == null || base.customSalePrice == null -> true
            else -> kotlin.math.abs(resolvedCustomPrice - base.customSalePrice) > 0.001
          }

          if (phoneChanged && cleanPhone.isNotBlank() && !SarimFormat.isValidPhone(cleanPhone)) {
            viewModel.showDialog(AppDialogRequest("Invalid Phone", "Phone number must have 7 to 15 digits.", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }

          val hasChanges = nameChanged || phoneChanged || addressChanged || oldDebitChanged ||
            customPriceChanged || ledgerPageChanged || photoChanged
          if (!hasChanges) {
            viewModel.postStatus("No changes to update")
            return@SarimPrimaryButton
          }

          val changedDetails = buildList {
            if (nameChanged) add("Name" to "${base.name.ifBlank { "—" }} -> $clean")
            if (phoneChanged) add("Phone" to "${base.phone.ifBlank { "—" }} -> ${cleanPhone.ifBlank { "Cleared" }}")
            if (addressChanged) add("Address" to "${base.address.ifBlank { "—" }} -> ${cleanAddress.ifBlank { "Cleared" }}")
            if (oldDebitChanged) {
              add("Old Debit" to "${viewModel.redactMoney(SarimFormat.formatRs(base.oldDebit))} -> ${viewModel.redactMoney(SarimFormat.formatRs(resolvedOldDebit))}")
            }
            if (customPriceChanged) {
              val fromP = base.customSalePrice?.let { viewModel.redactMoney(SarimFormat.formatRs(it)) } ?: "Default"
              val toP = resolvedCustomPrice?.let { viewModel.redactMoney(SarimFormat.formatRs(it)) } ?: "Default"
              add("Custom Price" to "$fromP -> $toP")
            }
            if (ledgerPageChanged) add("Ledger Page" to "${base.ledgerPage.ifBlank { "—" }} -> ${cleanLedger.ifBlank { "Cleared" }}")
            if (photoChanged) add("Photo" to if (cleanPhoto.isBlank()) "Removed" else if (base.photoUri.isBlank()) "Added" else "Updated")
          }

          val finalName = if (nameChanged) clean else base.name
          val finalPhone = if (phoneChanged) cleanPhone else base.phone
          val finalAddress = if (addressChanged) cleanAddress else base.address
          val finalLedgerPage = if (ledgerPageChanged) cleanLedger else base.ledgerPage
          val finalPhoto = if (photoChanged) cleanPhoto else base.photoUri

          viewModel.confirmSave(
            "Customer",
            changedDetails,
            isUpdate = true,
            partialUpdate = true,
          ) {
            viewModel.launchSafely(
              errorTitle = "Save Customer Failed",
              successMessage = "Updated customer $finalName",
              onSuccess = { viewModel.closeStandalone() },
            ) {
              viewModel.repository.saveCustomer(
                editingId = base.id,
                name = finalName,
                phone = finalPhone,
                address = finalAddress,
                oldDebit = resolvedOldDebit,
                customSalePrice = resolvedCustomPrice,
                ledgerPage = finalLedgerPage,
                photoUri = finalPhoto,
                isRepCustomer = base.isRepCustomer,
                repName = base.repName,
                actor = state.signedInDisplayName.ifBlank { "Admin" },
              )
            }
          }
        },
      )
    }

    if (existing != null) {
      val hist = remember(existing.editHistoryJson) { JsonCodecs.decodeEditHistory(existing.editHistoryJson) }
      com.example.ui.components.EditHistoryCard(
        entries = hist,
        createdAt = existing.createdAt,
        onDeleteEntry = { idx, entry -> viewModel.deleteCustomerEditHistoryEntry(existing.id, idx, entry) },
      )
    }
    Spacer(Modifier.height(24.dp))
  }
}
