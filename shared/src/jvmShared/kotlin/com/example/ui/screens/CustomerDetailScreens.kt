package com.example.ui.screens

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
  // Web `pinOpeningDays`: old debt / year-end rows always group on the customer's earliest day.
  val earliestDay = remember(custSales) { custSales.minOfOrNull { it.dateEpoch } ?: 0L }

  // Web customers.js `_runBal`: live running balance after each row (oldest -> newest).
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
  var menuExpanded by remember { mutableStateOf(false) }
  var showMoneyOutDialog by remember { mutableStateOf(false) }

  val filtered = remember(custSales, searchQuery, filterChip) {
    val q = searchQuery.trim().lowercase()
    custSales.filter { tx ->
      val chipOk = when (filterChip) {
        "Credit" -> tx.mode == "SALE" && tx.paymentType == "CREDIT"
        "Cash" -> tx.mode == "SALE" && tx.paymentType == "CASH"
        "Payments" -> tx.mode == "COLLECTION" || tx.mode == "MONEY_OUT"
        // Web customers.js `unpaid`: an open credit sale that is not a merged opening row.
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

  val debtColor = if (debtNow > 0.005) palette.amber else palette.emerald
  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    // Customer Profile Header + Balance Card
    SarimCard(tonalAccent = debtColor) {
      Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        InitialsAvatar(customer.name, palette.amber, sizeDp = 50.dp, badgeText = customer.ledgerPage, photoUri = customer.photoUri, onPhotoClick = { viewModel.openPhotoViewer(listOf(customer.photoUri), 0) })
        Column(modifier = Modifier.weight(1f)) {
          Text(customer.name, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
          if (customer.phone.isNotBlank()) {
            Text(
              customer.phone,
              color = palette.cyan,
              fontSize = 13.sp,
              modifier = Modifier.combinedClickable(
                onClick = {
                  runCatching {
                    com.example.util.AppLockGuard.suppressFor()
                    viewModel.platform.dial(customer.phone)
                  }.onFailure {
                    viewModel.postStatus("No dialer app available")
                  }
                },
                onLongClick = {
                  if (!viewModel.platform.openWhatsAppChat(customer.phone)) viewModel.postStatus("WhatsApp or browser unavailable")
                },
              ),
            )
          }
          if (customer.address.isNotBlank()) {
            Text(customer.address, color = palette.textMuted, fontSize = 11.5.sp)
          }
        }
        Box {
          SarimTonalIconButton(
            icon = SolarIcons.MoreVert,
            contentDescription = "Customer menu",
            accent = palette.textPrimary,
            onClick = { menuExpanded = !menuExpanded },
            testTag = "customer_options_btn",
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
                title = "Edit customer",
                index = 0,
                count = 2,
                leadingIcon = SolarIcons.Edit,
                iconTint = palette.cyan,
                testTag = "customer_menu_edit",
                onClick = {
                  menuExpanded = false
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
                  menuExpanded = false
                  showStatementFlow = true
                },
              )
            }
          }
        }
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

      Text("CURRENT DEBT", color = palette.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
      Text(
        SarimFormat.formatRs(debtNow, privacyHidden = state.hideMoneyFigures),
        color = debtColor,
        style = TabularNumberStyle.copy(fontSize = 24.sp, fontWeight = FontWeight.ExtraBold),
      )
      if (custSales.isNotEmpty()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimStatTile("TOTAL SALE", SarimFormat.formatRs(totalSaleNow, privacyHidden = state.hideMoneyFigures), modifier = Modifier.weight(1f), accentColor = palette.cyan)
          SarimStatTile("RECEIVED", SarimFormat.formatRs(totalReceivedNow, privacyHidden = state.hideMoneyFigures), modifier = Modifier.weight(1f), accentColor = palette.green)
        }
        if (moneyOutNow > 0.005) {
          Text(
            "+ ${SarimFormat.formatRs(moneyOutNow, privacyHidden = state.hideMoneyFigures)} money paid out to this customer (added to debt)",
            color = palette.textMuted,
            fontSize = 12.sp,
          )
        }
      }
      if (custSales.size >= 3) {
        LinearProgressIndicator(
          progress = { pctReceived / 100f },
          modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)),
          color = palette.green,
          trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        Text("$pctReceived% of the amount owed has been received", color = palette.textMuted, fontSize = 12.sp)
      }
    }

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
          text = "Money Out −",
          icon = SolarIcons.ArrowUpward,
          onClick = { showMoneyOutDialog = true },
          testTag = "cust_money_out_btn",
        )
      }
    }

    // Filter toggle (web .cm-filters)
    SarimToggleGroup(
      options = listOf("All", "Credit", "Cash", "Payments", "Unpaid"),
      selected = filterChip,
      labelOf = { it },
      onSelect = { filterChip = it },
      testTagPrefix = "cust_filter",
    )

    // History: same year > month > day ledger + entry sheet as every other history list
    val hide = state.hideMoneyFigures
    val records = remember(filtered, runBal, hide, palette, state.settlements) {
      val reconciledRets = SarimLinkEngine.reconciledRepReturnIds(state.settlements)
      filtered.map { tx ->
        val bal = runBal[tx.id] ?: 0.0
        val isReturn = tx.isRepReturn || tx.mode == "REP_RETURN" || tx.paymentType == "REP_RETURN"
        val plain = SarimLinkEngine.isLedgerPlain(tx)
        val isCreditUnpaid = !plain && tx.paymentType == "CREDIT" && !tx.creditReceived
        val partialPaid = if (isCreditUnpaid && tx.partialPaymentReceived > 0.0) tx.partialPaymentReceived else 0.0
        val remainingDue = (tx.totalValue - partialPaid).coerceAtLeast(0.0)
        val settlesAsPaid = tx.creditReceived || tx.paymentType == "CASH" || tx.mode == "COLLECTION" || isReturn
        val typeLabel = when {
          isReturn -> "Rep Return"
          tx.mode == "COLLECTION" -> "Collection"
          tx.mode == "MONEY_OUT" -> "Money out"
          tx.transactionType == "OLD_DEBT" || tx.mode == "OLD_DEBT" -> "Old Debt"
          tx.paymentType == "CASH" -> "Cash sale"
          else -> "Credit sale"
        }
        val toneColor = when {
          plain -> palette.textPrimary
          isReturn -> palette.cyan
          tx.mode == "COLLECTION" -> palette.green
          tx.mode == "MONEY_OUT" -> palette.red
          tx.paymentType == "CASH" || tx.creditReceived -> palette.green
          else -> palette.amber
        }
        val chipText = when {
          plain -> ""
          tx.isMerged -> if (tx.creditReceived) "SETTLED" else "PENDING"
          isReturn -> if (tx.id in reconciledRets) "RECONCILED RET" else "REP RETURN"
          tx.isRepTransfer -> "TRANSFER"
          tx.mode == "COLLECTION" -> "COLLECTION"
          tx.mode == "MONEY_OUT" -> "MONEY OUT"
          tx.paymentType == "CASH" -> "PAID"
          tx.creditReceived -> if (!tx.usedInCalcId.isNullOrBlank()) "PAID" else "PAID"
          partialPaid > 0.0 -> "PARTIAL (${SarimFormat.formatRs(remainingDue, privacyHidden = hide)} due)"
          else -> "PENDING"
        }
        val chipColor = when {
          isReturn -> palette.cyan
          tx.isRepTransfer -> palette.purple
          settlesAsPaid -> palette.green
          tx.mode == "MONEY_OUT" -> palette.red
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
              if (partialPaid > 0.0) {
                add("Paid so far" to SarimFormat.formatRs(partialPaid, privacyHidden = hide))
                add("Remaining due" to SarimFormat.formatRs(remainingDue, privacyHidden = hide))
              }
              if (!plain && tx.creditReceived && !tx.creditReceivedDate.isNullOrBlank()) {
                val stamp = listOfNotNull(
                  SarimFormat.parseDateInput(tx.creditReceivedDate!!)?.let { SarimFormat.formatDate(it) } ?: tx.creditReceivedDate,
                  tx.creditReceivedTime?.takeIf { it.isNotBlank() },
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
          badges = recordBadges(isEdited = tx.isEdited, isMerged = tx.isMerged, createdBy = tx.createdBy, salesRep = if (tx.isRepSale) tx.repName else null, transferFrom = tx.transferFrom ?: tx.repTransferFrom, isOldDebt = tx.transactionType == "OLD_DEBT"),
          dateEpoch = if (tx.isMerged || tx.transactionType == "OLD_DEBT" || tx.mode == "OLD_DEBT") minOf(tx.dateEpoch, earliestDay) else tx.dateEpoch,
          title = typeLabel,
          subtitle = sub,
          amountText = SarimFormat.formatSignedRs(rowAmount, !SarimLinkEngine.isOutgoingSaleRow(tx), hide),
          amountColor = toneColor,
          chipText = chipText,
          chipColor = chipColor,
          showStripe = !plain && tx.mode == "SALE" && tx.paymentType == "CREDIT" && !tx.creditReceived && !tx.isMerged,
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
        extraLabel = { tx ->
          if (SarimLinkEngine.isSettleableSale(tx) && !tx.isMerged) {
            if (tx.creditReceived) "Mark Unpaid" else "Mark Paid"
          } else null
        },
        extraIcon = SolarIcons.CheckCircle,
        onExtra = { tx ->
          val reason = SarimLinkEngine.getSettleToggleBlockReason(tx, state.sales, state.settlements)
          if (reason != null) {
            viewModel.showDialog(
              AppDialogRequest(
                title = "Cannot Update Status",
                body = reason,
                tone = DialogTone.WARNING,
                confirmLabel = "OK",
                cancelLabel = null,
              )
            )
          } else {
            viewModel.toggleSaleCreditStatus(tx.id)
          }
        },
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
    StatementShareFlow(
      viewModel = viewModel,
      personName = customer.name,
      minEpoch = custSales.minOfOrNull { it.dateEpoch } ?: 0L,
      maxEpoch = custSales.maxOfOrNull { it.dateEpoch } ?: 0L,
      buildSpec = { from, to -> StatementData.salesStatement(stmtKind, customer, custSales, from, to, state.hideMoneyFigures, state.settlements) },
      onDismiss = { showStatementFlow = false },
    )
  }

  if (showMoneyOutDialog) {
    var moDateEpoch by remember { mutableLongStateOf(System.currentTimeMillis()) }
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
      SarimTextField(
        value = phone,
        onValueChange = { phone = it },
        label = "Phone number",
        placeholder = "03XX-XXXXXXX",
        keyboardType = KeyboardType.Phone,
        testTag = "edit_cust_phone",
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

    if (existing != null) {
      val hist = remember(existing.editHistoryJson) { JsonCodecs.decodeEditHistory(existing.editHistoryJson) }
      com.example.ui.components.EditHistoryCard(
        entries = hist,
        createdAt = existing.createdAt,
        onDeleteEntry = { idx, entry -> viewModel.deleteCustomerEditHistoryEntry(existing.id, idx, entry) },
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
            val cleanPhone = phone.trim()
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

          val cleanPhone = phone.trim()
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
    Spacer(Modifier.height(24.dp))
  }
}
