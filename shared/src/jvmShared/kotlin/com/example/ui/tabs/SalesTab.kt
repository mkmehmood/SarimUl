package com.example.ui.tabs

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AssignmentReturn
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LocalShipping
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.PointOfSale
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.backup.YearCloseMerge
import com.example.data.local.CustomerEntity
import com.example.data.local.JsonCodecs
import com.example.data.local.SaleTransactionEntity
import com.example.data.model.StandaloneScreen
import com.example.data.model.TimePeriod
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimStockCheck
import com.example.data.repository.StockTone
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.ui.theme.avatarColorForName
import com.example.ui.theme.storeColorForKey
import com.example.util.AppDialogRequest
import com.example.viewmodel.ShareAfterSave
import com.example.util.StatementKind
import com.example.util.StatementData
import com.example.util.DialogHighlight
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.viewmodel.SarimMetricsEngine
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.launch

private enum class SalesMode(val label: String) {
  SALE("Sale"),
  COLLECTION("Collection"),
  REP_RETURN("Rep Return"),
}

private enum class PaymentChoice(val label: String) {
  CREDIT("Credit"),
  CASH("Cash"),
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SalesTab(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()
  val listState = rememberLazyListState()
  val snap = state.snapshot
  val hideMoney = state.hideMoneyFigures

  var mode by remember { mutableStateOf(SalesMode.SALE) }
  var dateEpoch by remember { mutableLongStateOf(System.currentTimeMillis()) }
  var customerName by remember { mutableStateOf("") }
  var selectedCustomerId by remember { mutableStateOf<String?>(null) }
  var newCustPhone by remember { mutableStateOf("") }
  var selectedRep by remember { mutableStateOf("Direct") }
  var quantityText by remember { mutableStateOf("") }
  val activeStores = remember(state.stores) { state.stores.filter { !it.isDeleted } }
  var selectedStoreKey by remember { mutableStateOf("") }
  var paymentChoice by remember { mutableStateOf(PaymentChoice.CREDIT) }
  var saleAddToLedger by remember { mutableStateOf(true) }
  var amountReceivedText by remember { mutableStateOf("") }
  var expiredQtyText by remember { mutableStateOf("") }
  var repExpiredQtyText by remember { mutableStateOf("") }
  var repReturnedQtyText by remember { mutableStateOf("") }
  var collAddToLedger by remember { mutableStateOf(true) }
  var showStockDetails by remember { mutableStateOf(false) }
  var editingSaleId by remember { mutableStateOf<String?>(null) }
  var sheetSale by remember { mutableStateOf<SaleTransactionEntity?>(null) }
  var prevDayRef by remember { mutableLongStateOf(state.currentLocalDayEpoch) }

  /** Sale, Collection and Rep Return share fields, so every saved transaction clears all of them (mode, store, rep stay). */
  fun resetAllEntryForms() {
    editingSaleId = null
    selectedCustomerId = null
    customerName = ""
    newCustPhone = ""
    quantityText = ""
    amountReceivedText = ""
    expiredQtyText = ""
    repExpiredQtyText = ""
    repReturnedQtyText = ""
  }

  LaunchedEffect(activeStores, editingSaleId) {
    if (activeStores.isEmpty()) {
      if (editingSaleId == null) selectedStoreKey = ""
    } else if (selectedStoreKey.isBlank() || (editingSaleId == null && activeStores.none { it.storeKey == selectedStoreKey })) {
      selectedStoreKey = activeStores.first().storeKey
    }
  }

  LaunchedEffect(state.currentLocalDayEpoch) {
    val newDay = state.currentLocalDayEpoch
    if (newDay != prevDayRef) {
      dateEpoch = SarimLinkEngine.rolloverDateIfUnedited(dateEpoch, prevDayRef, newDay, editingSaleId != null)
      prevDayRef = newDay
    }
  }

  var custSearchFilter by remember { mutableStateOf("") }
  var summaryPeriod by remember { mutableStateOf(TimePeriod.DAILY) }

  val isRepSelected = !selectedRep.equals("Direct", ignoreCase = true)
  val availableModes = remember(isRepSelected) {
    if (isRepSelected) listOf(SalesMode.SALE, SalesMode.REP_RETURN)
    else listOf(SalesMode.SALE, SalesMode.COLLECTION)
  }
  LaunchedEffect(isRepSelected) {
    if (isRepSelected) {
      if (mode == SalesMode.COLLECTION) mode = SalesMode.SALE
      paymentChoice = PaymentChoice.CREDIT
      saleAddToLedger = false
    } else {
      if (mode == SalesMode.REP_RETURN) mode = SalesMode.SALE
    }
  }

  val directCustomers = remember(state.customers, state.sales, state.settlements) {
    com.example.util.TxOrder.customersByDebt(state.customers.filter { !it.isRepCustomer }, state.sales, state.settlements)
  }
  val activePartyName = if (isRepSelected) selectedRep else customerName.trim()
  val matchedCustomer = remember(selectedCustomerId, activePartyName, directCustomers, isRepSelected) {
    if (isRepSelected) null
    else selectedCustomerId?.let { id -> directCustomers.firstOrNull { it.id == id } }
      ?: directCustomers.firstOrNull { it.name.equals(activePartyName, ignoreCase = true) }
  }
  val repPriceContact = remember(activePartyName, directCustomers, isRepSelected) {
    if (!isRepSelected) null
    else directCustomers.firstOrNull { it.name.equals(activePartyName, ignoreCase = true) }
  }
  val isNewCustomer = !isRepSelected && customerName.isNotBlank() && matchedCustomer == null

  val store = activeStores.firstOrNull { it.storeKey == selectedStoreKey } ?: activeStores.firstOrNull()
  val storeStock = store?.let { snap?.storeMetrics?.get(it.storeKey) }
  // Per-store, per-day stock exactly like the web app: what this store produced / got back on the
  // selected date, minus what it already sold that date (the sale being edited is excluded).
  val dateKey = SarimFormat.dateInput(dateEpoch)
  val daySnap = remember(store?.storeKey, dateKey, state.productionEntries, state.sales, state.settlements, state.stockTransfers, editingSaleId) {
    store?.let {
      SarimStockCheck.snapshot(it.storeKey, dateKey, state.productionEntries, state.sales, state.settlements, state.stockTransfers, editingSaleId)
    }
  }
  val inStockKg = daySnap?.availableKg ?: 0.0
  // Web parity (profit-cost.js + factory-core.js + utilities-sales.js): production-day -> store-avg -> formula-estimate, with _sameBasis lock on edit.
  val origEditSale = editingSaleId?.let { id -> state.sales.firstOrNull { !it.isDeleted && it.id == id } }
  val isSameSaleBasis = origEditSale != null && mode == SalesMode.SALE && origEditSale.mode == "SALE" &&
    origEditSale.storeKey == (store?.storeKey ?: "") && origEditSale.customerName.equals(activePartyName, true)
  val costIndex = remember(state.productionEntries) { com.example.util.CostIndex.build(state.productionEntries) }
  val costDetail = store?.let {
    costIndex.detail(it.storeKey, dateKey, state.stores, state.productionEntries, state.formulas, state.rawMaterials)
  }
  val unitCostKg = if (isSameSaleBasis && origEditSale!!.quantityKg > 0.0) {
    origEditSale.totalCost / origEditSale.quantityKg
  } else {
    costDetail?.perKg?.takeIf { it > 0.0 } ?: storeStock?.avgCostPerKg ?: 0.0
  }
  val unitCostSource = if (isSameSaleBasis && !origEditSale!!.costSource.isNullOrBlank()) {
    origEditSale.costSource
  } else {
    costDetail?.source?.takeIf { it != "none" } ?: "store"
  }
  val unitPriceKg = if (isSameSaleBasis && origEditSale!!.pricePerKg > 0.0) {
    origEditSale.pricePerKg
  } else {
    matchedCustomer?.customSalePrice ?: repPriceContact?.customSalePrice ?: (store?.salePricePerKg ?: 400.0)
  }

  val qtyNum = SarimFormat.parseSafeDouble(quantityText) ?: 0.0
  val totalValue = qtyNum * unitPriceKg
  val totalCost = qtyNum * unitCostKg
  val profit = totalValue - totalCost
  val overStock = mode == SalesMode.SALE && qtyNum > 0.0 && qtyNum - inStockKg > 1e-6

  val repOptions = remember(snap?.repsList) { listOf("Direct") + (snap?.repsList ?: emptyList()) }
  val reconciledReturns = remember(state.settlements) { SarimLinkEngine.reconciledRepReturnIds(state.settlements) }
  // Web Sales tab `_balAfter`: live running balance per admin customer (oldest → newest).
  val balAfter = remember(state.sales, state.settlements) { SarimLinkEngine.runningBalances(state.sales.filter { !it.isRepSale }, state.settlements) }

  val repOutstanding = remember(selectedRep, isRepSelected, state.sales, state.settlements, editingSaleId) {
    if (!isRepSelected) 0.0
    else SarimLinkEngine.partyOutstanding(
      name = selectedRep,
      sales = state.sales,
      isRepProfile = false,
      settlements = state.settlements,
      excludeSaleId = editingSaleId,
    )
  }
  val repBalance = remember(selectedRep, isRepSelected, state.sales, state.settlements, editingSaleId) {
    if (!isRepSelected) 0.0
    else SarimLinkEngine.partyBalance(selectedRep, state.sales, false, state.settlements, editingSaleId)
  }
  val repPendingDeliveriesKg = remember(selectedRep, isRepSelected, state.sales, state.settlements) {
    if (!isRepSelected) 0.0
    else SarimLinkEngine.getPendingRepDeliveries(selectedRep, state.sales, state.settlements).sumOf { it.quantityKg }
  }
  val repPendingReturnsKg = remember(selectedRep, isRepSelected, state.sales, state.settlements, editingSaleId) {
    if (!isRepSelected) 0.0
    else SarimLinkEngine.getPendingRepReturns(selectedRep, state.sales, state.settlements)
      .filter { it.id != editingSaleId }
      .sumOf { it.expiredQtyKg + it.returnedQtyKg }
  }

  LazyColumn(
    state = listState,
    modifier = Modifier.fillMaxSize(),
    contentPadding = sarimTabContentPadding(),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    item { ShimmerHeading("Sales", fontSizeSp = 26) }

    // 1. New Sale / Collection / Rep Return Card
    item {
      SarimCard {
        val formHeaderAccent = when {
          mode == SalesMode.REP_RETURN -> palette.amber
          isRepSelected -> palette.cyan
          else -> palette.green
        }
        SarimSectionHeader(
          title = when {
            editingSaleId == null && mode == SalesMode.REP_RETURN -> "Rep Return ($selectedRep)"
            editingSaleId == null && isRepSelected -> "Deliver to Rep ($selectedRep)"
            editingSaleId == null -> "New Sale"
            mode == SalesMode.COLLECTION -> "Edit Collection"
            mode == SalesMode.REP_RETURN -> "Edit Rep Return"
            else -> "Edit Sale"
          },
          accent = formHeaderAccent,
          // New Sale (or the edit title) and the Sale / Collection toggle share one row.
          trailing = {
            SarimToggleGroup(
              options = availableModes,
              selected = if (mode in availableModes) mode else availableModes.first(),
              labelOf = { it.label },
              onSelect = { if (editingSaleId == null) mode = it },
              modifier = Modifier.width(210.dp),
              testTagPrefix = "sales_mode",
            )
          },
        )

        val lockRepReturnIdentity = editingSaleId != null && mode == SalesMode.REP_RETURN
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
          Box(modifier = Modifier.weight(1f)) {
            SarimDatePickerField("Date", dateEpoch, onDateSelected = {
              if (lockRepReturnIdentity) {
                viewModel.showDialog(AppDialogRequest("Action Not Allowed", "The rep and date of a return cannot be changed. Delete it and enter it again.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
              } else {
                dateEpoch = it
              }
            }, testTag = "cust_date")
          }
          Box(modifier = Modifier.weight(1f)) {
            if (isRepSelected) {
            SarimTextField(
              value = selectedRep,
              onValueChange = {},
              label = "Customer Name",
              maxLength = 80,
              readOnly = true,
              dashedReadOnly = true,
              testTag = "cust_name",
            )
            } else {
            val custOptions = remember(directCustomers) {
              directCustomers.map { SarimDropdownOption(id = it.id, label = it.name) }
            }
            SarimIdSearchFieldWithDropdown(
              value = customerName,
              selectedId = selectedCustomerId,
              onValueChange = { typed ->
                val clipped = typed.take(80)
                customerName = clipped
                val picked = selectedCustomerId?.let { id -> directCustomers.firstOrNull { it.id == id } }
                if (picked == null || !picked.name.equals(clipped.trim(), ignoreCase = true)) {
                  selectedCustomerId = null
                }
              },
              label = "Customer Name",
              placeholder = "Search or type new...",
              options = custOptions,
              onOptionSelected = { opt ->
                selectedCustomerId = opt.id
                customerName = opt.label
              },
              testTag = "cust_name",
            )

            }
          }
        }

        SarimFieldLabel("Sales Representative (For Calculator Link)")
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          val scheme = MaterialTheme.colorScheme
          repOptions.forEach { rep ->
            val sel = rep.equals(selectedRep, ignoreCase = true)
            val chipSource = remember { MutableInteractionSource() }
            val (scale, corner) = rememberExpressivePress(chipSource, restCorner = 12.dp, pressedCorner = 8.dp)
            val chipShape = RoundedCornerShape(corner)
            Surface(
              shape = chipShape,
              color = if (sel) lerp(scheme.surfaceContainerHigh, palette.green, 0.22f) else scheme.surfaceContainerHigh,
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(chipShape)
                .testTag("sales_rep_chip_${rep.lowercase().replace(" ", "_")}")
                .clickable(interactionSource = chipSource, indication = LocalIndication.current) {
                  if (lockRepReturnIdentity && !sel) {
                    viewModel.showDialog(AppDialogRequest("Action Not Allowed", "The rep and date of a return cannot be changed. Delete it and enter it again.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                  } else {
                    selectedRep = rep
                  }
                },
            ) {
              Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(rep, color = if (sel) palette.green else palette.textMuted, fontSize = 12.5.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.SemiBold)
              }
            }
          }
        }

        if (isRepSelected) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(10.dp))
              .background(lerp(MaterialTheme.colorScheme.surfaceContainerHigh, palette.cyan, 0.08f))
              .height(IntrinsicSize.Min),
          ) {
            Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(palette.cyan))
            Row(modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
              Column {
                Text("Rep Balance", color = palette.textMuted, fontSize = 11.sp)
                Text(balanceStatusText(repBalance, hideMoney), color = balanceStatusColor(repBalance), style = TabularNumberStyle.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold))
              }
              Column(horizontalAlignment = Alignment.End) {
                Text("Awaiting Calc", color = palette.textMuted, fontSize = 11.sp)
                Text(SarimFormat.formatKg(repPendingDeliveriesKg), color = palette.textPrimary, style = TabularNumberStyle.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold))
              }
            }
          }
        } else {
          if (isNewCustomer) {
            Text(
              "No customer named \"${customerName.trim()}\". Pick an existing customer, or add one first with Add Customer.",
              color = palette.amber,
              fontSize = 12.sp,
              modifier = Modifier.testTag("new_cust_not_found"),
            )
          }

          if (matchedCustomer != null) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(lerp(MaterialTheme.colorScheme.surfaceContainerHigh, palette.amber, 0.08f))
                .height(IntrinsicSize.Min),
            ) {
              Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(palette.amber))
              Row(modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                  val custBal = SarimLinkEngine.partyBalance(matchedCustomer.name, state.sales, false, state.settlements, editingSaleId)
                  Text("Current Balance", color = palette.textMuted, fontSize = 11.sp)
                  Text(balanceStatusText(custBal, hideMoney), color = balanceStatusColor(custBal), style = TabularNumberStyle.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold))
                }
                Column(horizontalAlignment = Alignment.End) {
                  Text("Total Quantity", color = palette.textMuted, fontSize = 11.sp)
                  Text(SarimFormat.formatKg(matchedCustomer.totalQuantityKg), color = palette.textPrimary, style = TabularNumberStyle.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold))
                }
              }
            }
          }
        }

        when (mode) {
          SalesMode.SALE -> {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
              SarimTextField(
                value = quantityText,
                onValueChange = { quantityText = it },
                label = "Quantity (kg)",
                placeholder = "0.000",
                suffixText = "kg",
                keyboardType = KeyboardType.Decimal,
                modifier = Modifier.weight(1f),
                testTag = "cust_quantity",
              )
              if (!isRepSelected) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                  SarimFieldLabel("Payment")
                  SarimToggleGroup(
                    options = PaymentChoice.entries,
                    selected = paymentChoice,
                    labelOf = { it.label },
                    onSelect = { paymentChoice = it },
                    colorOf = { if (it == PaymentChoice.CASH) palette.green else palette.amber },
                    testTagPrefix = "sales_payment",
                  )
                }
              }
            }

            if (activeStores.isNotEmpty()) {
              SarimFieldLabel("Supply")
              SarimToggleGroup(
                options = activeStores,
                selected = store ?: activeStores.first(),
                labelOf = { it.name },
                onSelect = { selectedStoreKey = it.storeKey },
                colorOf = { storeColorForKey(it.storeKey, palette.isDark) },
                testTagPrefix = "sales_store",
              )
            }

            if (!isRepSelected) {
              if (paymentChoice == PaymentChoice.CASH) {
                SarimCheckboxRow(
                  checked = saleAddToLedger,
                  onCheckedChange = { saleAddToLedger = it },
                  label = "Add cash sale to Daily Ledger (Cash In +)",
                )
              }
            }

            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(lerp(MaterialTheme.colorScheme.surfaceContainerHigh, palette.emerald, 0.08f))
                .height(IntrinsicSize.Min),
            ) {
              Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(palette.emerald))
              Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                  Text("Total Cost:", color = palette.textMuted, fontSize = 12.5.sp)
                  Text(SarimFormat.formatRs(totalCost, true, hideMoney), color = palette.red, style = TabularNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                  Text("Total Value:", color = palette.textMuted, fontSize = 12.5.sp)
                  Text(SarimFormat.formatRs(totalValue, true, hideMoney), color = palette.green, style = TabularNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.ExtraBold))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                  Text("Profit:", color = palette.textMuted, fontSize = 12.5.sp)
                  Text(SarimFormat.formatRs(profit, true, hideMoney), color = palette.emerald, style = TabularNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.ExtraBold))
                }
              }
            }

            val tileTone = SarimStockCheck.tone(inStockKg, qtyNum)
            val stockTone = when (tileTone) {
              StockTone.SHORT -> palette.red
              StockTone.LOW -> palette.amber
              StockTone.OK -> palette.green
            }
            val stockSource = remember { MutableInteractionSource() }
            val (stockScale, stockCorner) = rememberExpressivePress(stockSource, restCorner = 10.dp, pressedCorner = 8.dp, pressedScale = 0.99f)
            val stockShape = RoundedCornerShape(stockCorner)
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { scaleX = stockScale; scaleY = stockScale }
                .clip(stockShape)
                .background(lerp(MaterialTheme.colorScheme.surfaceContainerHigh, stockTone, 0.10f))
                .height(IntrinsicSize.Min)
                .clickable(interactionSource = stockSource, indication = LocalIndication.current) { showStockDetails = !showStockDetails },
            ) {
              Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(stockTone))
              Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                  Text("In Stock: ${SarimFormat.formatKg(inStockKg.coerceAtLeast(0.0))}", color = stockTone, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                  SarimChip(SarimStockCheck.note(inStockKg, qtyNum), stockTone)
                }
                LinearProgressIndicator(
                  progress = { SarimStockCheck.usedFraction(inStockKg, qtyNum) },
                  modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)),
                  color = stockTone,
                  trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
                if (showStockDetails && daySnap != null) {
                  Text(
                    "Produced: ${SarimFormat.formatKg(daySnap.producedKg)} · Returned: ${SarimFormat.formatKg(daySnap.returnsKg + daySnap.transferInKg)} · Sold: ${SarimFormat.formatKg(daySnap.soldKg + daySnap.transferOutKg)}",
                    color = palette.textMuted,
                    fontSize = 11.5.sp,
                  )
                }
              }
            }
            val salePartyName = if (isRepSelected) selectedRep else customerName.trim()
            val saleIsCredit = isRepSelected || paymentChoice == PaymentChoice.CREDIT
            if (saleIsCredit && qtyNum > 0.0 && salePartyName.isNotBlank() && salePartyName != "Direct") {
              val saleBase = SarimLinkEngine.partyBalance(salePartyName, state.sales, false, state.settlements, editingSaleId)
              val salePartial = origEditSale?.takeIf { it.mode == "SALE" }?.partialPaymentReceived ?: 0.0
              BalanceMathCard(
                currentLabel = "Current balance",
                current = saleBase,
                steps = listOf(BalanceStep("This credit sale", totalValue), BalanceStep("Already received on this sale", -salePartial)),
                afterLabel = "Balance after sale",
                after = saleBase + totalValue - salePartial,
                hideMoney = hideMoney,
              )
            }
          }

          SalesMode.COLLECTION -> {
            val amtRec = SarimFormat.parseSafeDouble(amountReceivedText) ?: 0.0
            val expQty = SarimFormat.parseSafeDouble(expiredQtyText) ?: 0.0
            val currentDebt = SarimLinkEngine.partyBalance(customerName.trim(), state.sales, false, state.settlements, editingSaleId)
            val expUnitPrice = SarimLinkEngine.goodsCreditUnitPrice(
              name = customerName.trim(),
              sales = state.sales,
              fallbackPrice = unitPriceKg,
              isRepProfile = false,
              excludeSaleId = editingSaleId,
            )
            val expPlan = SarimLinkEngine.planGoodsCredit(expQty, expUnitPrice, (currentDebt - amtRec).coerceAtLeast(0.0))
            val afterDebt = currentDebt - amtRec - expPlan.value

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
              SarimTextField(
                value = amountReceivedText,
                onValueChange = { amountReceivedText = it },
                label = "Amount Received (₨)",
                placeholder = "0.00",
                prefixText = "Rs",
                keyboardType = KeyboardType.Decimal,
                modifier = Modifier.weight(1f),
                testTag = "cust_amount_collected",
              )
              SarimTextField(
                value = expiredQtyText,
                onValueChange = { expiredQtyText = it },
                label = "Expired / Damage Qty (kg)",
                placeholder = "0",
                suffixText = "kg",
                keyboardType = KeyboardType.Decimal,
                modifier = Modifier.weight(1f),
                testTag = "cust_expired_qty",
              )
            }
            if (expQty > 0.0) {
              SarimCallout(
                "Expired goods credit: ${SarimFormat.formatRs(expPlan.value, true, hideMoney)} (@ ${SarimFormat.formatRs(expUnitPrice)}/kg) — moves to CHORA",
                palette.amber,
              )
            }
            SarimCheckboxRow(
              checked = collAddToLedger,
              onCheckedChange = { collAddToLedger = it },
              label = "Add to Daily Ledger",
            )
            BalanceMathCard(
              currentLabel = "Current balance",
              current = currentDebt,
              steps = listOf(BalanceStep("Amount received", -amtRec), BalanceStep("Expired goods credit", -expPlan.value)),
              afterLabel = "Balance after collection",
              after = afterDebt,
              hideMoney = hideMoney,
            )
            if (afterDebt < -0.01) {
              SarimCallout("Exceeds the balance by ${SarimFormat.formatRs(-afterDebt, true, hideMoney)}. A collection can't move Debt or Settled into Credit.", palette.red)
            } else if (amtRec > 0.0 && customerName.isNotBlank()) {
              // Same dated check the Save button runs, so the preview never promises a save that gets blocked.
              val datedBlock = SarimLinkEngine.creditBlockForChange(
                state.sales, state.settlements, editingSaleId?.let { id -> state.sales.firstOrNull { it.id == id } },
                customerName.trim(), false, dateEpoch, -(amtRec + expPlan.value),
              )
              if (datedBlock != null) {
                SarimCallout(
                  "On ${SarimFormat.formatDate(dateEpoch)} the balance would be ${SarimFormat.formatRs(-datedBlock.lowestBalance, true, hideMoney)} Credit (earlier entries are smaller than this amount). Pick a later date or reduce the amount.",
                  palette.red,
                )
              }
            }
          }

          SalesMode.REP_RETURN -> {
            val repExp = SarimFormat.parseSafeDouble(repExpiredQtyText) ?: 0.0
            val repRet = SarimFormat.parseSafeDouble(repReturnedQtyText) ?: 0.0
            val allowanceKg = (repPendingDeliveriesKg - repPendingReturnsKg).coerceAtLeast(0.0)
            val repUnitPrice = SarimLinkEngine.goodsCreditUnitPrice(
              name = selectedRep,
              sales = state.sales,
              fallbackPrice = unitPriceKg,
              isRepProfile = false,
              excludeSaleId = editingSaleId,
            )
            val creditPlan = SarimLinkEngine.planGoodsCredit(repExp + repRet, repUnitPrice, repOutstanding)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              SarimTextField(
                value = repExpiredQtyText,
                onValueChange = { repExpiredQtyText = it },
                label = "Expired Qty (kg)",
                placeholder = "0",
                suffixText = "kg",
                keyboardType = KeyboardType.Decimal,
                modifier = Modifier.weight(1f),
                testTag = "rep_return_expired_qty",
              )
              SarimTextField(
                value = repReturnedQtyText,
                onValueChange = { repReturnedQtyText = it },
                label = "Returned Qty (kg)",
                placeholder = "0",
                suffixText = "kg",
                keyboardType = KeyboardType.Decimal,
                modifier = Modifier.weight(1f),
                testTag = "rep_return_returned_qty",
              )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              SarimStatTile("Return Allowance", SarimFormat.formatKg(allowanceKg), Modifier.weight(1f), palette.cyan)
              SarimStatTile("Goods Credit", SarimFormat.formatRs(creditPlan.value, false, hideMoney), Modifier.weight(1f), palette.green)
            }
            if (repExp + repRet > 0.0) {
              BalanceMathCard(
                currentLabel = "Current balance",
                current = repBalance,
                steps = listOf(BalanceStep("Goods credit (expired + returned)", -creditPlan.value)),
                afterLabel = "Balance after return",
                after = repBalance - creditPlan.value,
                hideMoney = hideMoney,
              )
            }
          }
        }

        val cancelEditAction: (() -> Unit)? = if (editingSaleId != null) {
          {
            val origSale = state.sales.firstOrNull { it.id == editingSaleId }
            val hasEdits = origSale == null ||
              customerName.trim() != origSale.customerName ||
              quantityText != origSale.quantityKg.toString() ||
              (SarimFormat.parseSafeDouble(amountReceivedText) ?: 0.0) != displaySaleAmount(origSale) ||
              (SarimFormat.parseSafeDouble(expiredQtyText) ?: 0.0) != origSale.expiredQtyKg ||
              (SarimFormat.parseSafeDouble(repExpiredQtyText) ?: 0.0) != origSale.expiredQtyKg ||
              (SarimFormat.parseSafeDouble(repReturnedQtyText) ?: 0.0) != origSale.returnedQtyKg
            viewModel.requestCancelEdit(hasEdits) {
              editingSaleId = null; selectedCustomerId = null; customerName = ""; newCustPhone = ""; quantityText = ""
              amountReceivedText = ""; expiredQtyText = ""; repExpiredQtyText = ""; repReturnedQtyText = ""
            }
          }
        } else null

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (cancelEditAction != null) {
            SarimSecondaryButton(
              text = "Cancel Edit",
              onClick = cancelEditAction,
              modifier = Modifier.weight(1f),
              testTag = "btn_cancel_edit_sale",
            )
          }
          SarimPrimaryButton(
            modifier = Modifier.weight(1f),
            text = if (editingSaleId == null) "Save Transaction" else "Update Transaction",
            icon = if (editingSaleId == null) Icons.Outlined.Save else Icons.Outlined.Check,
            testTag = "btn_save_cust_transaction",
            onClick = {
              if (SarimFormat.isFutureDate(dateEpoch)) {
                viewModel.showDialog(AppDialogRequest("Invalid Date", "Future dates are refused.", confirmLabel = "OK", cancelLabel = null))
                return@SarimPrimaryButton
              }
              if (!isRepSelected && (customerName.isBlank() || customerName.length > 80)) {
                viewModel.showDialog(AppDialogRequest("Customer Required", "Enter a valid customer name (max 80 characters).", confirmLabel = "OK", cancelLabel = null))
                return@SarimPrimaryButton
              }
              if (isNewCustomer) {
                viewModel.showDialog(AppDialogRequest("Customer Not Found", "\"${customerName.trim()}\" is not an existing customer. Add the customer first using Add Customer, then record the transaction.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                return@SarimPrimaryButton
              }
              when (mode) {
                SalesMode.SALE -> {
                  if (store == null || unitPriceKg <= 0.0) {
                    viewModel.showDialog(AppDialogRequest("Sale Price Missing", "Sale price not configured for this store. Set prices in Store Manager first.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                    return@SarimPrimaryButton
                  }
                  if (qtyNum !in 0.001..1_000_000.0) {
                    viewModel.showDialog(AppDialogRequest("Invalid Quantity", "Quantity must be between 0.001 and 1,000,000 kg.", tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
                    return@SarimPrimaryButton
                  }
                  val stockIssue = daySnap?.let {
                    SarimStockCheck.blockingIssue(store.name, SarimFormat.formatDate(dateEpoch), it, qtyNum)
                  }
                  if (stockIssue != null) {
                    viewModel.showDialog(AppDialogRequest(stockIssue.first, stockIssue.second, tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
                    return@SarimPrimaryButton
                  }
                  val effPayment = if (isRepSelected) PaymentChoice.CREDIT else paymentChoice
                  if (origEditSale != null) {
                    val saleDelta = if (effPayment == PaymentChoice.CREDIT && !origEditSale.creditReceived) totalValue - origEditSale.partialPaymentReceived else 0.0
                    val saleBlock = SarimLinkEngine.creditBlockForChange(
                      state.sales, state.settlements, origEditSale,
                      if (isRepSelected) selectedRep else customerName.trim(), false, dateEpoch, saleDelta,
                    )
                    if (saleBlock != null) {
                      viewModel.showDialog(creditBlockDialog(saleBlock, hideMoney))
                      return@SarimPrimaryButton
                    }
                  }
                  val existingCredit = if (!isRepSelected && effPayment == PaymentChoice.CREDIT && customerName.isNotBlank()) {
                    SarimLinkEngine.partyOutstanding(
                      name = customerName.trim(),
                      sales = state.sales,
                      isRepProfile = false,
                      settlements = state.settlements,
                      excludeSaleId = editingSaleId,
                    ).coerceAtLeast(0.0)
                  } else 0.0
                  val creditWarning = if (existingCredit > 5000.0) {
                    viewModel.redactMoney(
                      "Unpaid balance: ${SarimFormat.formatRs(existingCredit)}\nThis credit sale: ${SarimFormat.formatRs(totalValue)}\nNew total: ${SarimFormat.formatRs(existingCredit + totalValue)}\n\n${customerName.trim()} already has unpaid credit. Collect it before adding more.",
                      "Check this credit sale before saving.",
                    )
                  } else null
                  viewModel.confirmSave(
                    "Transaction",
                    listOf("Customer" to (if (isRepSelected) selectedRep else customerName), "Store" to store.name, "Quantity" to SarimFormat.formatKg(qtyNum), "Payment" to effPayment.name, "Date" to SarimFormat.formatDate(dateEpoch)),
                    isUpdate = editingSaleId != null,
                    warning = creditWarning,
                    shareAfterSave = if (isRepSelected) null else ShareAfterSave(StatementKind.CUSTOMER, customerName, dateEpoch),
                  ) {
                    viewModel.launchSafely(
                      errorTitle = "Save Sale Failed",
                      successMessage = if (editingSaleId == null) "Sale saved" else "Sale updated",
                      onSuccess = { resetAllEntryForms() },
                    ) {
                      viewModel.repository.saveSaleOrCollection(
                        editingId = editingSaleId,
                        dateEpoch = dateEpoch,
                        mode = "SALE",
                        customerName = if (isRepSelected) selectedRep else customerName,
                        newCustomerPhone = if (isRepSelected) "" else newCustPhone,
                        repName = selectedRep,
                        store = store,
                        quantityKg = qtyNum,
                        costPerKg = unitCostKg,
                        paymentType = effPayment.name,
                        amountReceived = if (effPayment == PaymentChoice.CASH) totalValue else 0.0,
                        expiredQtyKg = 0.0,
                        returnedQtyKg = 0.0,
                        addToLedger = !isRepSelected && effPayment == PaymentChoice.CASH && saleAddToLedger,
                        isRepSale = false,
                        costSource = unitCostSource,
                        actor = state.signedInDisplayName.ifBlank { "Admin" },
                        customerId = if (isRepSelected) null else (matchedCustomer?.id ?: selectedCustomerId),
                      )
                    }
                  }
                }

                SalesMode.COLLECTION -> {
                  val amtRec = SarimFormat.parseSafeDouble(amountReceivedText) ?: 0.0
                  val expQty = SarimFormat.parseSafeDouble(expiredQtyText) ?: 0.0
                  if (amtRec <= 0.0 && expQty <= 0.0) {
                    viewModel.showDialog(AppDialogRequest("Invalid Collection", "Enter amount received or expired qty.", confirmLabel = "OK", cancelLabel = null))
                    return@SarimPrimaryButton
                  }
                  val currentDebt = SarimLinkEngine.partyBalance(customerName.trim(), state.sales, false, state.settlements, editingSaleId)
                  if (editingSaleId == null && amtRec > 0.0 && currentDebt <= 0.01) {
                    viewModel.showDialog(AppDialogRequest("No Outstanding Balance", "${customerName.trim()} has no pending credit balance to collect.", confirmLabel = "OK", cancelLabel = null))
                    return@SarimPrimaryButton
                  }
                  val origColl = editingSaleId?.let { id -> state.sales.firstOrNull { it.id == id } }
                  if (origColl != null && origColl.expiredQtyKg > expQty + 1e-4) {
                    val choraStock = state.rawMaterials.firstOrNull { !it.isDeleted && it.name.equals("CHORA", ignoreCase = true) }?.stockKg ?: 0.0
                    val choraDrop = origColl.expiredQtyKg - expQty
                    if (choraStock + 1e-6 < choraDrop) {
                      viewModel.showDialog(AppDialogRequest("CHORA Stock Used", "Cannot reduce expired quantity by ${SarimFormat.formatKg(choraDrop)}: only ${SarimFormat.formatKg(choraStock)} of CHORA remains unused.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                      return@SarimPrimaryButton
                    }
                  }
                  val expUnit = SarimLinkEngine.goodsCreditUnitPrice(customerName.trim(), state.sales, unitPriceKg, isRepProfile = false, excludeSaleId = editingSaleId)
                  val expPlan = SarimLinkEngine.planGoodsCredit(expQty, expUnit, (currentDebt - amtRec).coerceAtLeast(0.0))
                  val collBlock = if (amtRec > currentDebt + 0.01) {
                    SarimLinkEngine.CreditBlock(customerName.trim(), currentDebt - amtRec)
                  } else {
                    SarimLinkEngine.creditBlockForChange(state.sales, state.settlements, origColl, customerName.trim(), false, dateEpoch, -(amtRec + expPlan.value))
                  }
                  if (collBlock != null) {
                    viewModel.showDialog(creditBlockDialog(collBlock, hideMoney, asOfEpoch = if (amtRec > currentDebt + 0.01) null else dateEpoch))
                    return@SarimPrimaryButton
                  }
                  val collNotes = buildList {
                    if (expQty > 0.0) {
                      add("Expired ${SarimFormat.formatKg(expQty)} will be added to CHORA raw material.")
                      if (expPlan.value > 0.0) {
                        add(viewModel.redactMoney(
                          "Expired goods credit: ${SarimFormat.formatRs(expPlan.value)} will be deducted from ${customerName.trim()}'s balance.",
                          "Expired goods credit will be deducted from customer's balance.",
                        ))
                      }
                    }
                  }
                  viewModel.confirmSave(
                    "Transaction",
                    listOf("Customer" to customerName, "Amount" to SarimFormat.formatRs(amtRec, false, hideMoney), "Expired (kg)" to expiredQtyText, "Date" to SarimFormat.formatDate(dateEpoch)),
                    isUpdate = editingSaleId != null,
                    warning = collNotes.takeIf { it.isNotEmpty() }?.joinToString("\n"),
                    shareAfterSave = ShareAfterSave(StatementKind.CUSTOMER, customerName, dateEpoch),
                  ) {
                    viewModel.launchSafely(
                      errorTitle = "Save Collection Failed",
                      successMessage = if (editingSaleId == null) "Collection saved" else "Collection updated",
                      onSuccess = { resetAllEntryForms() },
                    ) {
                      viewModel.repository.saveSaleOrCollection(
                        editingId = editingSaleId,
                        dateEpoch = dateEpoch,
                        mode = "COLLECTION",
                        customerName = customerName,
                        newCustomerPhone = newCustPhone,
                        repName = "Direct",
                        store = store,
                        quantityKg = 0.0,
                        costPerKg = 0.0,
                        paymentType = "CASH",
                        amountReceived = amtRec,
                        expiredQtyKg = expQty,
                        returnedQtyKg = 0.0,
                        addToLedger = collAddToLedger,
                        isRepSale = false,
                        actor = state.signedInDisplayName.ifBlank { "Admin" },
                        customerId = matchedCustomer?.id ?: selectedCustomerId,
                      )
                    }
                  }
                }

                SalesMode.REP_RETURN -> {
                  if (selectedRep.isBlank() || selectedRep == "Direct") {
                    viewModel.showDialog(AppDialogRequest("Rep Required", "Please select a sales representative.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                    return@SarimPrimaryButton
                  }
                  val origReturn = editingSaleId?.let { id -> state.sales.firstOrNull { it.id == id } }
                  if (origReturn != null && (!selectedRep.equals(origReturn.repName, true) || SarimFormat.dateInput(dateEpoch) != SarimFormat.dateInput(origReturn.dateEpoch))) {
                    viewModel.showDialog(AppDialogRequest("Action Not Allowed", "The rep and date of a return cannot be changed. Delete it and enter it again.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                    return@SarimPrimaryButton
                  }
                  val repExp = SarimFormat.parseSafeDouble(repExpiredQtyText) ?: 0.0
                  val repRet = SarimFormat.parseSafeDouble(repReturnedQtyText) ?: 0.0
                  if (repExp <= 0.0 && repRet <= 0.0) {
                    viewModel.showDialog(AppDialogRequest("Invalid Return", "Enter expired and/or returned quantity in kg.", confirmLabel = "OK", cancelLabel = null))
                    return@SarimPrimaryButton
                  }
                  val (deliveredKg, alreadyRetKg, allowanceKg) = SarimLinkEngine.getRepReturnAllowance(
                    repName = selectedRep,
                    excludeId = editingSaleId,
                    sales = state.sales,
                    settlements = state.settlements,
                  )
                  if (repExp + repRet > allowanceKg + 1e-4) {
                    viewModel.showDialog(
                      AppDialogRequest(
                        title = "Return Exceeds Pending Deliveries",
                        body = "$selectedRep has ${SarimFormat.formatKg(deliveredKg)} delivered awaiting calculation and ${SarimFormat.formatKg(alreadyRetKg)} already pending return.\nMax returnable now: ${SarimFormat.formatKg(allowanceKg)}\nRequested: ${SarimFormat.formatKg(repExp + repRet)}",
                        tone = DialogTone.WARNING,
                        confirmLabel = "OK",
                        cancelLabel = null,
                      )
                    )
                    return@SarimPrimaryButton
                  }
                  val retUnit = SarimLinkEngine.goodsCreditUnitPrice(selectedRep, state.sales, unitPriceKg, isRepProfile = false, excludeSaleId = editingSaleId)
                  val retPlan = SarimLinkEngine.planGoodsCredit(repExp + repRet, retUnit, repOutstanding)
                  val retBlock = SarimLinkEngine.creditBlockForChange(state.sales, state.settlements, origReturn, selectedRep, false, dateEpoch, -retPlan.value)
                  if (retBlock != null) {
                    viewModel.showDialog(creditBlockDialog(retBlock, hideMoney))
                    return@SarimPrimaryButton
                  }
                  viewModel.confirmSave(
                    "Transaction",
                    listOf("Rep" to selectedRep, "Expired (kg)" to repExpiredQtyText, "Returned (kg)" to repReturnedQtyText, "Date" to SarimFormat.formatDate(dateEpoch)),
                    isUpdate = editingSaleId != null,
                  ) {
                    viewModel.launchSafely(
                      errorTitle = "Save Rep Return Failed",
                      successMessage = if (editingSaleId == null) "Rep return saved" else "Rep return updated",
                      onSuccess = { resetAllEntryForms() },
                    ) {
                      viewModel.repository.saveRepReturn(
                        editingId = editingSaleId,
                        dateEpoch = dateEpoch,
                        repName = selectedRep,
                        expiredQtyKg = repExp,
                        returnedQtyKg = repRet,
                        fallbackUnitPrice = unitPriceKg,
                        actor = state.signedInDisplayName.ifBlank { "Admin" },
                      )
                    }
                  }
                }
              }
            },
          )
        }
      }
    }

    if (state.isAdmin) {
    // 2. CUSTOMERS List Card
    item {
      val filteredCusts = directCustomers.filter {
        custSearchFilter.isBlank() || it.name.contains(custSearchFilter, ignoreCase = true) || it.phone.contains(custSearchFilter)
      }.sortedWith(compareByDescending<com.example.data.local.CustomerEntity> { it.currentCredit }.thenBy { it.name.lowercase() })
      SarimCard {
        SarimSectionHeader(
          title = "Customers",
          icon = Icons.Outlined.Groups,
          accent = palette.green,
          subtitle = "${directCustomers.size} active",
          uppercase = true,
          trailing = {
            SarimTonalIconButton(
              icon = Icons.Outlined.PictureAsPdf,
              contentDescription = "Export customers PDF",
              accent = palette.cyan,
              onClick = {
                val listRows = com.example.util.CustomerListPdf.rowsFor(directCustomers, state.sales)
                if (listRows.isEmpty()) {
                  viewModel.postStatus("No customers found to export.")
                } else {
                  com.example.ui.components.shareReportChoices(
                    viewModel,
                    com.example.util.CustomerListPdf.spec(
                      fileBase = "All_Customers_List",
                      title = "All Customers — Complete List",
                      name = "Customers (${listRows.size})",
                      rows = listRows,
                      privacyHidden = hideMoney,
                    ),
                  )
                }
              },
            )
            SarimTonalIconButton(
              icon = Icons.Outlined.PersonAdd,
              contentDescription = "Add customer",
              accent = palette.green,
              onClick = { viewModel.openStandalone(StandaloneScreen.CustomerEdit(null)) },
            )
          },
        )
        SarimTextField(
          value = custSearchFilter,
          onValueChange = { custSearchFilter = it },
          label = "",
          placeholder = "Search customers...",
          leadingIcon = Icons.Outlined.Search,
          testTag = "customer_filter",
        )
        SarimRecordTable(
          rows = filteredCusts.map { c ->
            val owes = c.currentCredit > 0.01
            RecordRow(
              key = c.id,
              name = c.name.uppercase(),
              avatarBadge = c.ledgerPage,
              avatarPhoto = c.photoUri,
              onAvatarClick = { viewModel.openPhotoViewer(listOf(c.photoUri), 0) },
              details = if (c.phone.isNotBlank()) {
                listOf(
                  RecordDetail(
                    text = c.phone,
                    color = palette.green,
                    underline = true,
                    onClick = {
                      runCatching {
                        com.example.util.AppLockGuard.suppressFor()
                        viewModel.platform.dial(c.phone)
                      }.onFailure { viewModel.postStatus("No dialer app available") }
                    },
                    onLongClick = {
                      if (!viewModel.platform.openWhatsAppChat(c.phone)) viewModel.postStatus("WhatsApp or browser unavailable")
                    },
                  ),
                )
              } else {
                listOf(RecordDetail("No phone"))
              },
              amount = SarimFormat.formatRs(c.currentCredit, true, hideMoney),
              amountColor = if (owes) palette.red else palette.emerald,
              onClick = { viewModel.openStandalone(StandaloneScreen.CustomerDetails(c.id)) },
            )
          },
          stats = listOf(
            RecordStat("Outstanding credit", SarimFormat.formatRs(directCustomers.sumOf { it.currentCredit }, true, hideMoney), palette.red),
            RecordStat("Quantity sold", SarimFormat.formatKg(directCustomers.sumOf { it.totalQuantityKg })),
          ),
          emptyTitle = if (custSearchFilter.isBlank()) "No customers yet" else "No customers match your search",
          emptyHint = if (custSearchFilter.isBlank()) "Add a customer or save a sale to create one." else "Try a different name.",
          emptyIcon = Icons.Outlined.Groups,
          emptyAccent = palette.green,
        )
      }
    }

    // 3. Direct Sales Summary & Analytics (aligned with web computeCustomerPeriodStats)
    item {
      val summaryCutoff = SarimMetricsEngine.periodStart(summaryPeriod)
      var periodKg = 0.0
      var totalVal = 0.0
      var totalProfit = 0.0
      var cashIncl = 0.0
      var pendingCredits = 0.0
      state.sales.forEach { item ->
        if (item.isRepSale || item.isRepReturn || item.isDeleted) return@forEach
        if (item.mode == "MONEY_OUT" || item.isMoneyOut || item.paymentType == "MONEY_OUT") return@forEach
        if (item.dateEpoch < summaryCutoff) return@forEach
        val isRepLinked = SarimLinkEngine.isRepLinkedAdminSale(item)
        val isAdminCollection = !isRepLinked && (item.mode == "COLLECTION" || item.isCollection) && item.paymentType != "PARTIAL_PAYMENT"
        val isOldDebt = item.transactionType == "OLD_DEBT" || item.mode == "OLD_DEBT"
        if (!isRepLinked && !isAdminCollection && !isOldDebt && (item.mode == "COLLECTION" || item.paymentType == "PARTIAL_PAYMENT")) return@forEach
        if (isRepLinked && item.paymentType == "PARTIAL_PAYMENT") return@forEach
        when {
          isAdminCollection -> {
            val collVal = item.amountReceived.takeIf { it > 0.0 } ?: item.totalValue
            cashIncl += collVal
          }
          isOldDebt -> {
            if (!item.creditReceived) {
              pendingCredits += (item.totalValue - item.partialPaymentReceived).coerceAtLeast(0.0)
            }
          }
          item.isMerged && item.mergedSummaryJson.isNotBlank() -> {
            val ms = JsonCodecs.decodeLedgerLink(item.mergedSummaryJson)
            cashIncl += (ms?.get("cashSales") as? Number)?.toDouble() ?: 0.0
            pendingCredits += (ms?.get("unpaidCredit") as? Number)?.toDouble() ?: 0.0
            periodKg += item.quantityKg
            totalVal += item.totalValue
            totalProfit += item.profit
          }
          isRepLinked -> {
            if (item.paymentType == "CREDIT" && !item.creditReceived) {
              pendingCredits += (item.totalValue - item.partialPaymentReceived).coerceAtLeast(0.0)
            }
          }
          item.paymentType == "CREDIT" && !item.creditReceived -> {
            pendingCredits += (item.totalValue - item.partialPaymentReceived).coerceAtLeast(0.0)
            periodKg += item.quantityKg
            totalVal += item.totalValue
            totalProfit += item.profit
          }
          item.paymentType == "CASH" || item.creditReceived -> {
            cashIncl += item.totalValue
            periodKg += item.quantityKg
            totalVal += item.totalValue
            totalProfit += item.profit
          }
        }
      }

      SarimCard {
        val margin = if (totalVal > 0.01) ((totalProfit / totalVal) * 100.0).toInt() else 0
        SarimSectionHeader(
          title = "${summaryPeriod.label} Direct Sales",
          icon = Icons.Outlined.Analytics,
          accent = palette.green,
          badge = "$margin% margin",
        )
        SarimToggleGroup(TimePeriod.entries, summaryPeriod, { it.label }, { summaryPeriod = it })
        Text(
          SarimFormat.formatRs(totalVal, true, hideMoney),
          color = palette.green,
          style = TabularNumberStyle.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold),
        )
        DonutShareChart(
          slices = listOf(Triple("Cash & Coll", cashIncl, palette.green), Triple("Pending Credit", pendingCredits, palette.amber)),
          centerLabel = "Split",
        )
        SplitRatioBar("Cash", cashIncl, palette.green, "Credit", pendingCredits, palette.amber, privacyHidden = hideMoney)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimStatTile("Quantity", SarimFormat.formatKg(periodKg), Modifier.weight(1f), palette.cyan)
          SarimStatTile("Net profit", SarimFormat.formatRs(totalProfit, false, hideMoney), Modifier.weight(1f), palette.emerald)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimStatTile("Cash (incl. rec)", SarimFormat.formatRs(cashIncl, false, hideMoney), Modifier.weight(1f), palette.green)
          SarimStatTile("Pending credits", SarimFormat.formatRs(pendingCredits, false, hideMoney), Modifier.weight(1f), palette.amber)
        }
      }
    }

    // 4. Sales History Accordion
    item {
      SarimSectionHeader("Sales History", icon = Icons.Outlined.History, accent = palette.cyan)
      Spacer(Modifier.height(6.dp))
      val directTx = state.sales.filter { !it.isRepSale }
      val records = directTx.map { s ->
        val isRepLink = SarimLinkEngine.isRepLinkedAdminSale(s)
        val isCash = s.paymentType == "CASH" || s.mode == "COLLECTION"
        val isReconciledRet = s.isRepReturn && s.id in reconciledReturns
        val dispAmt = displaySaleAmount(s)
        val chipLabel = when {
          s.isRepReturn -> if (isReconciledRet) "RECONCILED RET" else "REP RETURN"
          s.isRepTransfer -> "TRANSFER"
          s.mode == "COLLECTION" -> "COLLECTION"
          s.mode == "MONEY_OUT" -> "MONEY OUT"
          isRepLink -> if (s.creditReceived) "PAID" else "REP LINKED"
          s.paymentType == "CASH" -> "PAID"
          s.creditReceived -> "SETTLED"
          s.partialPaymentReceived > 0.0 -> "PARTIAL"
          else -> "PENDING"
        }
        val chipColor = when {
          s.isRepReturn -> if (isReconciledRet) palette.green else palette.cyan
          s.isRepTransfer -> palette.purple
          isCash || s.creditReceived -> palette.green
          isRepLink -> palette.cyan
          else -> palette.amber
        }
        val subtitle = when {
          s.isRepReturn -> "Exp ${SarimFormat.formatKg(s.expiredQtyKg)} · Ret ${SarimFormat.formatKg(s.returnedQtyKg)}"
          s.isRepTransfer -> "${SarimFormat.formatKg(s.quantityKg)} · From ${s.repTransferFrom ?: "Rep"}"
          s.mode == "SALE" -> "${SarimFormat.formatKg(s.quantityKg)} · ${s.storeName}${if (isRepLink) " · Rep" else ""}${if (hasDistinctSupplyDate(s)) " · Supply ${SarimFormat.formatDate(SarimFormat.parseDateInput(s.supplyDate) ?: s.dateEpoch)}" else ""}"
          else -> s.mode
        }
        HistoryRecordDisplay(
          item = s,
          badges = recordBadges(isEdited = s.isEdited, isMerged = s.isMerged, createdBy = s.createdBy, salesRep = if (s.isRepSale) s.repName else null, transferFrom = s.transferFrom ?: s.repTransferFrom, isOldDebt = s.transactionType == "OLD_DEBT"),
          dateEpoch = s.dateEpoch,
          title = s.customerName,
          subtitle = subtitle,
          amountText = SarimFormat.formatSignedRs(dispAmt, !SarimLinkEngine.isOutgoingSaleRow(s), hideMoney),
          amountColor = if (isCash || s.creditReceived || s.isRepReturn) palette.green else palette.amber,
          chipText = chipLabel,
          chipColor = chipColor,
          showStripe = !s.creditReceived && !s.isRepReturn && s.mode == "SALE" && s.paymentType == "CREDIT",
          detailMetrics = buildSaleMetrics(s, hideMoney, balAfter[s.id]),
        )
      }
      AccordionHistoryList(
        records = records,
        yearSummary = { items -> SarimFormat.formatKg(items.sumOf { it.item.quantityKg }) },
        monthSummary = { items ->
          "${SarimFormat.formatKg(items.sumOf { it.item.quantityKg })} sold · ${SarimFormat.formatRs(items.sumOf { displaySaleAmount(it.item) }, false, hideMoney)}"
        },
        daySummary = { items ->
          "${SarimFormat.formatKg(items.sumOf { it.item.quantityKg })} sold · ${SarimFormat.formatRs(items.sumOf { displaySaleAmount(it.item) }, false, hideMoney)}"
        },
        emptyIcon = Icons.Outlined.ReceiptLong,
        itemKey = { it.id },
        onItemClick = { rec -> sheetSale = rec.item },
      )
    }
    }  // end admin-only block
  }

  val startSaleEdit: (SaleTransactionEntity) -> Unit = { s ->
    val isReconciledRet = s.isRepReturn && s.id in reconciledReturns
        val editBlock = when {
          YearCloseMerge.isMergedId(s.id) -> "Merged Entry" to "Merged opening balance entries cannot be edited."
          s.isRepTransfer || state.settlements.any { !it.isDeleted && it.transferSaleId == s.id } ->
            "Transfer Locked" to "Rep transfers belong to a Calculator settlement. Delete or update that Calculator settlement first."
          !s.usedInCalcId.isNullOrBlank() ||
            (!s.isRepSale && s.id in SarimLinkEngine.reconciledAdminSalesIds(state.settlements)) ||
            isReconciledRet ->
            "Transaction Reconciled" to "This entry is already reconciled in the Calculator. Delete the Calculator settlement first to edit it."
          s.mode == "MONEY_OUT" || s.isMoneyOut ->
            "Money Out Locked" to "Customer Money Out payouts cannot be edited directly here. Delete and re-record if needed."
          else -> null
        }
        if (editBlock != null) {
          viewModel.showDialog(
            AppDialogRequest(
              title = editBlock.first,
              body = editBlock.second,
              tone = DialogTone.ERROR,
              confirmLabel = "OK",
              cancelLabel = null,
            )
          )
        } else {
          loadSaleIntoEditor(
            s = s,
            onSetEditing = { editingSaleId = it },
            onSetDate = { dateEpoch = it },
            onSetCustomerId = { selectedCustomerId = it },
            onSetCustomer = { customerName = it },
            onSetRep = { selectedRep = it },
            onSetMode = { mode = it },
            onSetQty = { quantityText = it },
            onSetStore = { selectedStoreKey = it },
            onSetPay = { paymentChoice = it },
            onSetSaleLedger = { saleAddToLedger = it },
            onSetAmtRec = { amountReceivedText = it },
            onSetCollExp = { expiredQtyText = it },
            onSetCollLedger = { collAddToLedger = it },
            onSetRepExp = { repExpiredQtyText = it },
            onSetRepRet = { repReturnedQtyText = it },
          )
          scope.launch { listState.animateScrollToItem(0) }
        }
  }

  LaunchedEffect(state.pendingSaleEdit) {
    val req = state.pendingSaleEdit?.takeIf { !it.isRep } ?: return@LaunchedEffect
    viewModel.consumeSaleEditRequest()
    val sale = state.sales.firstOrNull { it.id == req.id && !it.isDeleted }
    if (sale == null) viewModel.postStatus("That transaction is no longer available.") else startSaleEdit(sale)
  }

  sheetSale?.let { s ->
    val isReconciledRet = s.isRepReturn && s.id in reconciledReturns
    val isCash = s.paymentType == "CASH" || s.mode == "COLLECTION"
    val dispAmt = displaySaleAmount(s)
    SarimRecordBottomSheet(
      title = s.customerName,
      subtitle = "${SarimFormat.formatDate(s.dateEpoch)}${if (s.timeStr.isNotBlank()) " · ${s.timeStr}" else ""}",
      amountText = SarimFormat.formatSignedRs(dispAmt, !SarimLinkEngine.isOutgoingSaleRow(s), hideMoney),
      amountColor = if (isCash || s.creditReceived || s.isRepReturn) palette.green else palette.amber,
      badgeText = when {
        s.isRepReturn -> if (isReconciledRet) "RECONCILED" else "REP RETURN"
        s.isRepTransfer -> "TRANSFER"
        s.mode == "SALE" -> when {
          s.paymentType == "CASH" -> "PAID"
          s.creditReceived -> if (!s.usedInCalcId.isNullOrBlank()) "PAID" else "SETTLED"
          s.partialPaymentReceived > 0.0 -> "PARTIAL"
          else -> "PENDING"
        }
        else -> s.mode
      },
      badgeColor = if (isCash || s.creditReceived || s.isRepReturn) palette.green else palette.amber,
      metrics = buildSaleMetrics(s, hideMoney, balAfter[s.id]),
      onDismiss = { sheetSale = null },
      extraActionLabel = if (!s.isRepReturn) "Invoice" else null,
      extraActionIcon = if (!s.isRepReturn) Icons.Outlined.Share else null,
      onExtraAction = if (!s.isRepReturn) {
        {
          val cust = state.customers.firstOrNull { !it.isDeleted && it.isRepCustomer == s.isRepSale && (it.id == s.customerId || it.name.equals(s.customerName, ignoreCase = true)) }
            ?: if (!s.isRepSale && SarimLinkEngine.isRepLinkedAdminSale(s) && s.customerName.isNotBlank()) {
              CustomerEntity(name = s.customerName, repName = s.repName)
            } else null
          val data = cust?.let {
            StatementData.salesDayInvoice(
              if (s.isRepSale) StatementKind.REP else StatementKind.CUSTOMER,
              it, customerSalesOf(state, it), SarimFormat.dateInput(s.dateEpoch), hideMoney, state.settlements,
            )
          }
          if (data == null) viewModel.postStatus("Nothing to invoice for this day.")
          else viewModel.platform.shareDayInvoice(data)?.let { viewModel.postStatus(it) }
        }
      } else null,
      secondaryActionLabel = if (SarimLinkEngine.isSettleableSale(s) && !s.isMerged) (if (s.creditReceived) "Mark Unpaid" else "Mark Paid") else null,
      secondaryActionIcon = if (SarimLinkEngine.isSettleableSale(s) && !s.isMerged) Icons.Outlined.CheckCircle else null,
      onSecondaryAction = if (SarimLinkEngine.isSettleableSale(s) && !s.isMerged) {
        {
          val reason = SarimLinkEngine.getSettleToggleBlockReason(s, state.sales, state.settlements)
          if (reason != null) {
            viewModel.showDialog(AppDialogRequest("Cannot Update Status", reason, tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
          } else {
            viewModel.toggleSaleCreditStatus(s.id)
          }
        }
      } else null,
      onEdit = { startSaleEdit(s) },
      onDelete = {
        val blockMsg = if (YearCloseMerge.isMergedId(s.id)) {
          "Merged opening balance entries cannot be deleted."
        } else {
          SarimLinkEngine.getSaleBlockReason(s, state.settlements)
            ?: SarimLinkEngine.getCollectionDeleteBlockReason(s, state.rawMaterials)
            ?: SarimLinkEngine.creditBlockForChange(state.sales, state.settlements, s, null, s.isRepSale, s.dateEpoch, null)?.let {
              "Deleting this would move ${it.party} from Debt/Settled into Credit (${SarimFormat.formatRs(-it.lowestBalance, true, hideMoney)} Credit). Delete or reduce the payments recorded after it first."
            }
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
          val typeLabel = when {
            s.isRepReturn -> "Rep Return"
            s.mode == "COLLECTION" -> "Collection"
            s.mode == "MONEY_OUT" -> "Money Out"
            s.paymentType == "CASH" -> "Cash Sale"
            else -> "Credit Sale"
          }
          val detailLine = when {
            s.isRepReturn -> "Rep: ${s.repName.ifBlank { s.customerName }}\nReturned: ${SarimFormat.formatKg(s.returnedQtyKg)} · Expired: ${SarimFormat.formatKg(s.expiredQtyKg)}\nGoods Credit: ${viewModel.redactMoney(SarimFormat.formatRs(dispAmt))}"
            s.mode == "COLLECTION" -> "Customer: ${s.customerName}\nCollected: ${viewModel.redactMoney(SarimFormat.formatRs(dispAmt))}${if (s.expiredQtyKg > 0.0) "\nExpired Chora reversed: ${SarimFormat.formatKg(s.expiredQtyKg)}" else ""}"
            s.mode == "MONEY_OUT" -> "Customer: ${s.customerName}\nPayout Reversed: ${viewModel.redactMoney(SarimFormat.formatRs(dispAmt))}"
            else -> "Customer: ${s.customerName}\nQty: ${SarimFormat.formatKg(s.quantityKg)} (${s.storeName})\nAmount: ${viewModel.redactMoney(SarimFormat.formatRs(dispAmt))}"
          }
          val ledgerLine = if (s.addToLedger && !s.ledgerId.isNullOrBlank()) "\nLinked Daily Ledger entry will also be removed." else ""
          viewModel.showDialog(
            AppDialogRequest(
              title = "Delete $typeLabel?",
              body = "$detailLine$ledgerLine\n\nMoves to Recycle Bin for 90 days.",
              tone = DialogTone.PERMANENT,
              confirmLabel = "Delete",
              onConfirm = {
                viewModel.launchSafely(errorTitle = "Delete Failed", successMessage = "Moved to Recycle Bin") {
                  viewModel.repository.deleteSale(s.id)
                }
              },
            )
          )
        }
      },
    )
  }
}

private fun displaySaleAmount(s: SaleTransactionEntity): Double = when {
  s.mode == "COLLECTION" || s.mode == "MONEY_OUT" -> SarimLinkEngine.ledgerAmount(s)
  s.isRepReturn -> s.returnValue
  else -> s.totalValue
}

/** [balanceAfter] is the live running balance (web Sales tab `_balAfter`), shown first like the web detail rows. */
private fun buildSaleMetrics(s: SaleTransactionEntity, hideMoney: Boolean, balanceAfter: Double?): List<Pair<String, String>> = buildList {
  if (balanceAfter != null) add("Balance after" to balanceStatusText(balanceAfter, hideMoney, showSymbol = false))
  add("Mode" to s.mode)
  if (s.storeName.isNotBlank()) add("Store" to s.storeName)
  if (hasDistinctSupplyDate(s)) add("Supply Date" to SarimFormat.formatDate(SarimFormat.parseDateInput(s.supplyDate) ?: s.dateEpoch))
  when {
    s.isRepReturn -> {
      add("Rep" to s.repName.ifBlank { s.customerName })
      add("Expired Qty" to SarimFormat.formatKg(s.expiredQtyKg))
      add("Returned Qty" to SarimFormat.formatKg(s.returnedQtyKg))
      add("Goods Credit" to SarimFormat.formatRs(s.returnValue, false, hideMoney))
    }
    s.mode == "SALE" -> {
      add("Quantity" to SarimFormat.formatKg(s.quantityKg))
      add("Rate / kg" to SarimFormat.formatRs(s.pricePerKg, true, hideMoney))
      add("Total Cost" to SarimFormat.formatRs(s.totalCost, false, hideMoney))
      add("Total Value" to SarimFormat.formatRs(s.totalValue, false, hideMoney))
      add("Profit" to SarimFormat.formatRs(s.profit, false, hideMoney))
      add("Payment" to s.paymentType)
      if (s.paymentType == "CREDIT" && !s.creditReceived && s.partialPaymentReceived > 0.0) {
        add("Paid so far" to SarimFormat.formatRs(s.partialPaymentReceived, false, hideMoney))
        add("Remaining due" to SarimFormat.formatRs((s.totalValue - s.partialPaymentReceived).coerceAtLeast(0.0), false, hideMoney))
      }
      if (s.creditReceived && !s.creditReceivedDate.isNullOrBlank()) {
        val stamp = listOfNotNull(
          SarimFormat.parseDateInput(s.creditReceivedDate!!)?.let { SarimFormat.formatDate(it) } ?: s.creditReceivedDate,
          s.creditReceivedTime?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        add("Settled On" to stamp)
      }
      add("Rep" to s.repName.ifBlank { "Direct" })
      if (!s.repTransferFrom.isNullOrBlank()) add("Transferred From" to s.repTransferFrom!!)
    }
    else -> {
      add("Amount Received" to SarimFormat.formatRs(displaySaleAmount(s), false, hideMoney))
      if (s.expiredQtyKg > 0.0) {
        add("Expired Qty" to SarimFormat.formatKg(s.expiredQtyKg))
        if (s.expiredValue > 0.0) add("Expired Credit" to SarimFormat.formatRs(s.expiredValue, false, hideMoney))
      }
    }
  }
  if (s.notes.isNotBlank()) add("Notes" to s.notes)
}

/** Web parity: "Supply Date" is shown only when it differs from the recorded date. */
fun hasDistinctSupplyDate(s: SaleTransactionEntity): Boolean {
  if (s.mode != "SALE" || s.isRepReturn || s.supplyDate.isBlank()) return false
  val rec = s.dateStr.ifBlank { SarimFormat.dateInput(s.dateEpoch) }
  return s.supplyDate != rec
}

private fun loadSaleIntoEditor(
  s: SaleTransactionEntity,
  onSetEditing: (String) -> Unit,
  onSetDate: (Long) -> Unit,
  onSetCustomerId: (String?) -> Unit,
  onSetCustomer: (String) -> Unit,
  onSetRep: (String) -> Unit,
  onSetMode: (SalesMode) -> Unit,
  onSetQty: (String) -> Unit,
  onSetStore: (String) -> Unit,
  onSetPay: (PaymentChoice) -> Unit,
  onSetSaleLedger: (Boolean) -> Unit,
  onSetAmtRec: (String) -> Unit,
  onSetCollExp: (String) -> Unit,
  onSetCollLedger: (Boolean) -> Unit,
  onSetRepExp: (String) -> Unit,
  onSetRepRet: (String) -> Unit,
) {
  onSetEditing(s.id)
  // Web parity: the editor's date field is the supply date; the record date itself is kept on save.
  onSetDate(SarimFormat.parseDateInput(s.supplyDate) ?: s.dateEpoch)
  val rep = s.repName.takeIf { it.isNotBlank() && !it.equals("NONE", true) && !it.equals("ADMIN", true) } ?: "Direct"
  onSetRep(rep)
  onSetCustomerId(s.customerId.takeIf { it.isNotBlank() })
  onSetCustomer(s.customerName)
  when {
    s.isRepReturn -> {
      onSetMode(SalesMode.REP_RETURN)
      onSetRepExp(if (s.expiredQtyKg > 0.0) s.expiredQtyKg.toString() else "")
      onSetRepRet(if (s.returnedQtyKg > 0.0) s.returnedQtyKg.toString() else "")
    }
    s.mode == "COLLECTION" -> {
      onSetMode(SalesMode.COLLECTION)
      onSetAmtRec(displaySaleAmount(s).toString())
      onSetCollExp(if (s.expiredQtyKg > 0.0) s.expiredQtyKg.toString() else "")
      onSetCollLedger(s.addToLedger)
    }
    else -> {
      onSetMode(SalesMode.SALE)
      onSetQty(s.quantityKg.toString())
      if (s.storeKey.isNotBlank()) onSetStore(s.storeKey)
      onSetPay(if (s.paymentType == "CASH") PaymentChoice.CASH else PaymentChoice.CREDIT)
      onSetSaleLedger(s.addToLedger)
    }
  }
}

