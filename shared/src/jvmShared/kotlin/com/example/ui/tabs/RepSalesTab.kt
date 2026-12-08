package com.example.ui.tabs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LocalShipping
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.backup.YearCloseMerge
import com.example.data.local.JsonCodecs
import com.example.data.local.SaleTransactionEntity
import com.example.data.model.StandaloneScreen
import com.example.data.model.TimePeriod
import com.example.data.repository.SarimLinkEngine
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.AppDialogRequest
import com.example.util.AppLockGuard
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.util.StatementData
import com.example.util.StatementKind
import com.example.viewmodel.SarimMetricsEngine
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import com.example.viewmodel.ShareAfterSave
import java.util.Locale
import kotlinx.coroutines.launch

private enum class RepTxMode(val label: String) { SALE("Sale"), COLLECTION("Collection") }
private enum class RepPayType(val label: String) { CREDIT("Credit"), CASH("Cash") }

@Composable
fun RepSalesTab(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()
  val listState = rememberLazyListState()
  val snap = state.snapshot
  val hideMoney = state.hideMoneyFigures

  var mode by remember { mutableStateOf(RepTxMode.SALE) }
  var dateEpoch by remember { mutableLongStateOf(System.currentTimeMillis()) }
  var customerName by remember { mutableStateOf("") }
  var selectedCustomerId by remember { mutableStateOf<String?>(null) }
  var newCustPhone by remember { mutableStateOf("") }
  var quantityText by remember { mutableStateOf("") }
  var payType by remember { mutableStateOf(RepPayType.CREDIT) }
  var amountReceivedText by remember { mutableStateOf("") }
  var expiredQtyText by remember { mutableStateOf("") }

  var adminViewRep by remember { mutableStateOf("") }
  LaunchedEffect(snap?.repsList) {
    val reps = snap?.repsList.orEmpty()
    if (adminViewRep.isBlank() || adminViewRep == "—") {
      adminViewRep = reps.firstOrNull() ?: "—"
    } else if (adminViewRep != "All Reps" && reps.isNotEmpty() && reps.none { it.equals(adminViewRep, ignoreCase = true) }) {
      adminViewRep = reps.first()
    }
  }
  var adminMapDate by remember { mutableLongStateOf(System.currentTimeMillis()) }
  var analyticsPeriod by remember { mutableStateOf(TimePeriod.MONTHLY) }
  var custFilter by remember { mutableStateOf("") }
  var editingRepTxId by remember { mutableStateOf<String?>(null) }
  var sheetRepSale by remember { mutableStateOf<SaleTransactionEntity?>(null) }
  // Web rep-sales.js `_runBal`: live running balance per rep customer (oldest -> newest).
  val repBalAfter = remember(state.sales, state.settlements) { SarimLinkEngine.runningBalances(state.sales.filter { it.isRepSale }, state.settlements) }
  var selectedMapPinId by remember { mutableStateOf<String?>(null) }
  var prevDayRef by remember { mutableLongStateOf(state.currentLocalDayEpoch) }

  LaunchedEffect(state.currentLocalDayEpoch) {
    val newDay = state.currentLocalDayEpoch
    if (newDay != prevDayRef) {
      dateEpoch = SarimLinkEngine.rolloverDateIfUnedited(dateEpoch, prevDayRef, newDay, editingRepTxId != null)
      adminMapDate = SarimLinkEngine.rolloverDateIfUnedited(adminMapDate, prevDayRef, newDay, false)
      prevDayRef = newDay
    }
  }

  val runLocationAndSave = SarimPlatformUiHooks.rememberLocationSaveRunner()

  val allRepCustomers = remember(state.customers, state.sales, state.settlements) {
    com.example.util.TxOrder.customersByDebt(state.customers.filter { it.isRepCustomer }, state.sales, state.settlements)
  }
  val activeAdminFilterRep = if (state.showRepAdminView && adminViewRep != "—" && adminViewRep != "All Reps") {
    adminViewRep
  } else null
  val repCustomers = remember(allRepCustomers, activeAdminFilterRep) {
    if (activeAdminFilterRep == null) allRepCustomers
    else allRepCustomers.filter { it.repName.isBlank() || it.repName.equals(activeAdminFilterRep, ignoreCase = true) }
  }
  val matchedCust = remember(selectedCustomerId, customerName, allRepCustomers) {
    selectedCustomerId?.let { id -> allRepCustomers.firstOrNull { it.id == id } }
      ?: allRepCustomers.firstOrNull { it.name.equals(customerName.trim(), ignoreCase = true) }
  }
  val isNewCust = customerName.isNotBlank() && matchedCust == null
  val origEditRep = editingRepTxId?.let { id -> state.sales.firstOrNull { !it.isDeleted && it.id == id } }
  val isEditingRepSale = origEditRep != null && mode == RepTxMode.SALE && origEditRep.mode == "SALE"
  val defaultStore = remember(state.stores, state.defaultStoreKey) { com.example.util.DefaultStore.resolve(state.stores, state.defaultStoreKey) }
  val unitPrice = if (isEditingRepSale && origEditRep!!.pricePerKg > 0.0) {
    origEditRep.pricePerKg
  } else {
    matchedCust?.customSalePrice ?: (defaultStore?.salePricePerKg ?: 0.0)
  }
  // Web parity (rep-sales.js + profit-cost.js + factory-core.js): production-day -> store-avg -> formula-estimate, locked on edit.
  val repCostIndex = remember(state.productionEntries) { com.example.util.CostIndex.build(state.productionEntries) }
  val repCostDetail = defaultStore?.let {
    repCostIndex.detail(it.storeKey, SarimFormat.dateInput(dateEpoch), state.stores, state.productionEntries, state.formulas, state.rawMaterials)
  }
  val costPerKg = if (isEditingRepSale && origEditRep!!.quantityKg > 0.0) {
    origEditRep.totalCost / origEditRep.quantityKg
  } else {
    repCostDetail?.perKg?.takeIf { it > 0.0 }
      ?: defaultStore?.let { snap?.storeMetrics?.get(it.storeKey)?.avgCostPerKg }
      ?: 0.0
  }
  val repCostSource = if (isEditingRepSale && !origEditRep!!.costSource.isNullOrBlank()) {
    origEditRep.costSource
  } else {
    repCostDetail?.source?.takeIf { it != "none" } ?: "store"
  }
  val qtyNum = SarimFormat.parseSafeDouble(quantityText) ?: 0.0
  val txValue = if (mode == RepTxMode.SALE) qtyNum * unitPrice else (SarimFormat.parseSafeDouble(amountReceivedText) ?: 0.0)

  LazyColumn(
    state = listState,
    modifier = Modifier.fillMaxSize(),
    contentPadding = sarimTabContentPadding(),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    item { ShimmerHeading("Rep Sales", fontSizeSp = 26) }

    // 1. New Transaction Card
    item {
      SarimCard {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            SarimSectionHeader(
              title = if (editingRepTxId == null) "New Transaction" else "Edit Transaction",
              icon = Icons.Outlined.LocalShipping,
              accent = palette.green,
            )
          }
          Box(modifier = Modifier.width(184.dp)) {
            SarimToggleGroup(RepTxMode.entries, mode, { it.label }, { mode = it })
          }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
          Box(modifier = Modifier.weight(1f)) {
            SarimDatePickerField("Date", dateEpoch, onDateSelected = { dateEpoch = it }, testTag = "rep_date")
          }
          Box(modifier = Modifier.weight(1f)) {
            val repCustOptions = remember(repCustomers) {
              repCustomers.map { SarimDropdownOption(id = it.id, label = it.name) }
            }
            SarimIdSearchFieldWithDropdown(
              value = customerName,
              selectedId = selectedCustomerId,
              onValueChange = { typed ->
                val clipped = typed.take(80)
                customerName = clipped
                val picked = selectedCustomerId?.let { id -> repCustomers.firstOrNull { it.id == id } }
                if (picked == null || !picked.name.equals(clipped.trim(), ignoreCase = true)) {
                  selectedCustomerId = null
                }
              },
              label = "Customer Name",
              placeholder = "Search customer...",
              options = repCustOptions,
              onOptionSelected = { opt ->
                selectedCustomerId = opt.id
                customerName = opt.label
              },
              testTag = "rep_cust_name",
            )
          }
        }
        if (isNewCust) {
          Text(
            "No customer named \"${customerName.trim()}\". Pick an existing customer, or add one first with Add Customer.",
            color = palette.amber,
            fontSize = 12.sp,
          )
        }
        if (matchedCust != null) {
          val custBal = SarimLinkEngine.partyBalance(matchedCust.name, state.sales, true, state.settlements, editingRepTxId)
          SarimStatTile("Current Balance", balanceStatusText(custBal, hideMoney), Modifier.fillMaxWidth(), balanceStatusColor(custBal))
        }
        if (mode == RepTxMode.SALE) {
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            SarimTextField(quantityText, { quantityText = it }, "Quantity (kg)", modifier = Modifier.weight(1f), placeholder = "0.000", suffixText = "kg", keyboardType = KeyboardType.Decimal)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
              SarimFieldLabel("Payment Type")
              SarimToggleGroup(RepPayType.entries, payType, { it.label }, { payType = it }, colorOf = { if (it == RepPayType.CASH) palette.green else palette.amber })
            }
          }
        } else {
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            SarimTextField(amountReceivedText, { amountReceivedText = it }, "Amount Received (₨)", modifier = Modifier.weight(1f), placeholder = "0.00", prefixText = "Rs", keyboardType = KeyboardType.Decimal)
            SarimTextField(expiredQtyText, { expiredQtyText = it }, "Expired / Damage Qty (kg)", modifier = Modifier.weight(1f), placeholder = "0", suffixText = "kg", keyboardType = KeyboardType.Decimal)
          }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
          Text(if (mode == RepTxMode.SALE) "Transaction Value:" else "Amount Collected:", color = palette.textMuted, fontSize = 13.sp)
          Text(SarimFormat.formatRs(txValue, true, hideMoney), color = palette.green, style = TabularNumberStyle.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold))
        }
        val repParty = customerName.trim()
        if (repParty.isNotBlank()) {
          val repBase = SarimLinkEngine.partyBalance(repParty, state.sales, true, state.settlements, editingRepTxId)
          if (mode == RepTxMode.SALE) {
            if (payType == RepPayType.CREDIT && qtyNum > 0.0) {
              val repPartial = origEditRep?.takeIf { it.mode == "SALE" }?.partialPaymentReceived ?: 0.0
              BalanceMathCard(
                currentLabel = "Current balance",
                current = repBase,
                steps = listOf(BalanceStep("This credit sale", txValue), BalanceStep("Already received on this sale", -repPartial)),
                afterLabel = "Balance after sale",
                after = repBase + txValue - repPartial,
                hideMoney = hideMoney,
              )
            }
          } else {
            val previewAmt = SarimFormat.parseSafeDouble(amountReceivedText) ?: 0.0
            val previewExp = SarimFormat.parseSafeDouble(expiredQtyText) ?: 0.0
            if (previewAmt > 0.0 || previewExp > 0.0) {
              val previewUnit = SarimLinkEngine.goodsCreditUnitPrice(repParty, state.sales, unitPrice, isRepProfile = true, excludeSaleId = editingRepTxId)
              val previewPlan = SarimLinkEngine.planGoodsCredit(previewExp, previewUnit, (repBase - previewAmt).coerceAtLeast(0.0))
              val previewAfter = repBase - previewAmt - previewPlan.value
              BalanceMathCard(
                currentLabel = "Current balance",
                current = repBase,
                steps = listOf(BalanceStep("Amount received", -previewAmt), BalanceStep("Expired goods credit", -previewPlan.value)),
                afterLabel = "Balance after collection",
                after = previewAfter,
                hideMoney = hideMoney,
              )
              if (previewAfter < -0.01) {
                SarimCallout("Exceeds the balance by ${SarimFormat.formatRs(-previewAfter, true, hideMoney)}. A collection can't move Debt or Settled into Credit.", palette.red)
              } else if (previewAmt > 0.0) {
                // Same dated check the Save button runs, so the preview never promises a save that gets blocked.
                val datedBlock = SarimLinkEngine.creditBlockForChange(
                  state.sales, state.settlements, editingRepTxId?.let { id -> state.sales.firstOrNull { it.id == id } },
                  repParty, true, dateEpoch, -(previewAmt + previewPlan.value),
                )
                if (datedBlock != null) {
                  SarimCallout(
                    "On ${SarimFormat.formatDate(dateEpoch)} the balance would be ${SarimFormat.formatRs(-datedBlock.lowestBalance, true, hideMoney)} Credit (earlier entries are smaller than this amount). Pick a later date or reduce the amount.",
                    palette.red,
                  )
                }
              }
            }
          }
        }
        val cancelEditAction: (() -> Unit)? = if (editingRepTxId != null) {
          {
            val origRep = state.sales.firstOrNull { it.id == editingRepTxId }
            val hasEdits = origRep == null ||
              customerName.trim() != origRep.customerName ||
              quantityText != origRep.quantityKg.toString() ||
              (SarimFormat.parseSafeDouble(amountReceivedText) ?: 0.0) != origRep.amountReceived ||
              (SarimFormat.parseSafeDouble(expiredQtyText) ?: 0.0) != origRep.expiredQtyKg
            viewModel.requestCancelEdit(hasEdits) {
              editingRepTxId = null; selectedCustomerId = null; customerName = ""; newCustPhone = ""; quantityText = ""; amountReceivedText = ""; expiredQtyText = ""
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
              testTag = "btn_cancel_edit_rep",
            )
          }
          SarimPrimaryButton(
            modifier = Modifier.weight(1f),
            text = if (editingRepTxId == null) "Save Transaction" else "Update Transaction",
            icon = if (editingRepTxId == null) Icons.Outlined.Save else Icons.Outlined.Check,
            onClick = {
              if (SarimFormat.isFutureDate(dateEpoch) || customerName.isBlank()) {
                viewModel.showDialog(AppDialogRequest("Invalid Input", "Enter a valid non-future date and customer name.", tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
                return@SarimPrimaryButton
              }
              if (isNewCust) {
                viewModel.showDialog(AppDialogRequest("Customer Not Found", "\"${customerName.trim()}\" is not an existing customer. Add the customer first using Add Customer, then record the transaction.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                return@SarimPrimaryButton
              }
              val amtRec = SarimFormat.parseSafeDouble(amountReceivedText) ?: 0.0
              val expQty = SarimFormat.parseSafeDouble(expiredQtyText) ?: 0.0
              if (mode == RepTxMode.SALE) {
                if (qtyNum !in 0.001..1_000_000.0) {
                  viewModel.showDialog(AppDialogRequest("Invalid Quantity", "Quantity must be between 0.001 and 1,000,000 kg.", tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (defaultStore == null || unitPrice <= 0.0) {
                  viewModel.showDialog(AppDialogRequest("Sale Price Missing", "Sale price not configured. Set prices in Store Manager / Factory Formulas before recording rep sales.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (costPerKg < 0.0) {
                  viewModel.showDialog(AppDialogRequest("Invalid Cost Price", "Invalid cost price detected. Please check Factory Formulas.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                  return@SarimPrimaryButton
                }
              }
              val currentEditId = editingRepTxId
              val origRep = currentEditId?.let { id -> state.sales.firstOrNull { it.id == id } }
              val effectiveUnitPrice = if (origRep != null && origRep.pricePerKg > 0.0) origRep.pricePerKg else unitPrice
              val effectiveCostPerKg = if (origRep != null && origRep.quantityKg > 0.0) (origRep.totalCost / origRep.quantityKg) else costPerKg
              val effectiveTotalVal = SarimLinkEngine.round2(qtyNum * effectiveUnitPrice)
              val computedProfit = SarimLinkEngine.round2(effectiveTotalVal - (qtyNum * effectiveCostPerKg))
              if (mode == RepTxMode.SALE && computedProfit < -0.01) {
                viewModel.showDialog(
                  AppDialogRequest(
                    title = "Loss Sale Blocked",
                    body = viewModel.redactMoney(
                      "This sale would result in a loss of ${SarimFormat.formatRs(kotlin.math.abs(computedProfit))}. Check sale price vs cost price in Factory Formulas.",
                      "This sale cannot be saved at the current price. Please contact the admin.",
                    ),
                    tone = DialogTone.WARNING,
                    confirmLabel = "OK",
                    cancelLabel = null,
                  )
                )
                return@SarimPrimaryButton
              }
              val effectiveRepName = activeAdminFilterRep ?: state.signedInDisplayName
              val commitRepTx: (String?) -> Unit = { repWarn ->
                val launchSave = {
                  viewModel.confirmSave(
                    "Rep Sale",
                    listOf("Date" to SarimFormat.formatDate(dateEpoch), "Customer" to customerName, "Quantity" to quantityText, "Collected" to amountReceivedText, "Expired (kg)" to expiredQtyText),
                    isUpdate = currentEditId != null,
                    warning = repWarn,
                    shareAfterSave = ShareAfterSave(StatementKind.REP, customerName, dateEpoch),
                  ) {
                    viewModel.launchSafely(
                      errorTitle = "Save Rep Transaction Failed",
                      successMessage = if (currentEditId == null) "Rep transaction saved" else "Rep transaction updated",
                      onSuccess = { editingRepTxId = null; selectedCustomerId = null; customerName = ""; newCustPhone = ""; quantityText = ""; amountReceivedText = ""; expiredQtyText = "" },
                    ) {
                      val savedTx = viewModel.repository.saveSaleOrCollection(
                        editingId = currentEditId,
                        dateEpoch = dateEpoch,
                        mode = mode.name,
                        customerName = customerName,
                        newCustomerPhone = newCustPhone,
                        repName = effectiveRepName,
                        store = defaultStore,
                        quantityKg = if (mode == RepTxMode.SALE) qtyNum else 0.0,
                        costPerKg = effectiveCostPerKg,
                        paymentType = payType.name,
                        amountReceived = if (mode == RepTxMode.COLLECTION) amtRec else if (payType == RepPayType.CASH) effectiveTotalVal else 0.0,
                        expiredQtyKg = expQty,
                        returnedQtyKg = 0.0,
                        addToLedger = false,
                        isRepSale = true,
                        lat = origRep?.latitude,
                        lng = origRep?.longitude,
                        costSource = repCostSource,
                        actor = state.signedInDisplayName.ifBlank { "Admin" },
                        customerId = matchedCust?.id ?: selectedCustomerId,
                      )
                      viewModel.attachGpsAndConfirmCustomerAsync(savedTx.id)
                    }
                  }
                }
                if (currentEditId == null) {
                  runLocationAndSave(launchSave)
                } else {
                  launchSave()
                }
              }
              if (mode == RepTxMode.COLLECTION) {
                if (amtRec <= 0.0 && expQty <= 0.0) {
                  viewModel.showDialog(AppDialogRequest("Invalid Collection", "Enter amount received or expired qty.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                  return@SarimPrimaryButton
                }
                val currentDebt = SarimLinkEngine.partyBalance(
                  name = customerName.trim(),
                  sales = state.sales,
                  isRepProfile = true,
                  settlements = state.settlements,
                  excludeSaleId = currentEditId,
                )
                if (currentEditId == null && amtRec > 0.0 && currentDebt <= 0.01) {
                  viewModel.showDialog(AppDialogRequest("No Outstanding Balance", "${customerName.trim()} has no pending credit balance to collect.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (origRep != null && origRep.expiredQtyKg > expQty + 1e-4) {
                  val choraStock = state.rawMaterials.firstOrNull { !it.isDeleted && it.name.equals("CHORA", ignoreCase = true) }?.stockKg ?: 0.0
                  val choraDrop = origRep.expiredQtyKg - expQty
                  if (choraStock + 1e-6 < choraDrop) {
                    viewModel.showDialog(AppDialogRequest("CHORA Stock Used", "Cannot reduce expired quantity by ${SarimFormat.formatKg(choraDrop)}: only ${SarimFormat.formatKg(choraStock)} of CHORA remains unused.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                    return@SarimPrimaryButton
                  }
                }
                val expUnit = SarimLinkEngine.goodsCreditUnitPrice(customerName.trim(), state.sales, unitPrice, isRepProfile = true, excludeSaleId = currentEditId)
                val expPlan = SarimLinkEngine.planGoodsCredit(expQty, expUnit, (currentDebt - amtRec).coerceAtLeast(0.0))
                val collBlock = if (amtRec > currentDebt + 0.01) {
                  SarimLinkEngine.CreditBlock(customerName.trim(), currentDebt - amtRec)
                } else {
                  SarimLinkEngine.creditBlockForChange(state.sales, state.settlements, origRep, customerName.trim(), true, dateEpoch, -(amtRec + expPlan.value))
                }
                if (collBlock != null) {
                  viewModel.showDialog(creditBlockDialog(collBlock, hideMoney, asOfEpoch = if (amtRec > currentDebt + 0.01) null else dateEpoch))
                  return@SarimPrimaryButton
                }
                val notes = buildList {
                  if (expQty > 0.0) {
                    add("Expired ${SarimFormat.formatKg(expQty)} will be added to CHORA raw material.")
                    if (expPlan.value > 0.0) {
                      add(viewModel.redactMoney(
                        "Expired goods credited: ${SarimFormat.formatRs(expPlan.value)} will be deducted from ${customerName.trim()}'s balance.",
                        "Expired goods credit will be deducted from customer's balance.",
                      ))
                    }
                  }
                }
                commitRepTx(notes.takeIf { it.isNotEmpty() }?.joinToString("\n"))
              } else {
                if (origRep != null) {
                  val repSaleDelta = if (payType == RepPayType.CREDIT && !origRep.creditReceived) effectiveTotalVal - origRep.partialPaymentReceived else 0.0
                  val saleBlock = SarimLinkEngine.creditBlockForChange(state.sales, state.settlements, origRep, customerName.trim(), true, dateEpoch, repSaleDelta)
                  if (saleBlock != null) {
                    viewModel.showDialog(creditBlockDialog(saleBlock, hideMoney))
                    return@SarimPrimaryButton
                  }
                }
                val existingDebt = if (payType == RepPayType.CREDIT) {
                  SarimLinkEngine.partyOutstanding(customerName.trim(), state.sales, isRepProfile = true, settlements = state.settlements, excludeSaleId = currentEditId)
                } else 0.0
                val creditWarn = if (existingDebt > 5000.0) {
                  viewModel.redactMoney(
                    "Unpaid balance: ${SarimFormat.formatRs(existingDebt)}\nThis credit sale: ${SarimFormat.formatRs(effectiveTotalVal)}\nNew total: ${SarimFormat.formatRs(existingDebt + effectiveTotalVal)}\n\n${customerName.trim()} already has unpaid credit. Collect it before adding more.",
                    "Check this credit sale before saving.",
                  )
                } else null
                commitRepTx(creditWarn)
              }
            },
          )
        }
      }
    }

    // 2. Admin View Card (Coordinate Route Map + Analytics)
    if (state.showRepAdminView) {
      item {
        val repOpts = listOf("All Reps") + (snap?.repsList ?: emptyList())
        val mapStart = SarimFormat.startOfDay(adminMapDate)
        val mapEnd = SarimFormat.endOfDay(adminMapDate)
        val dayPins = state.sales.filter {
          it.isRepSale && it.dateEpoch in mapStart..mapEnd && (activeAdminFilterRep == null || it.repName.equals(activeAdminFilterRep, ignoreCase = true))
        }
        val mappedPins = remember(dayPins) {
          dayPins.filter { it.latitude != null && it.longitude != null }.sortedBy { it.createdAt }
        }
        val selectedPin = mappedPins.firstOrNull { it.id == selectedMapPinId } ?: mappedPins.lastOrNull()

        SarimCard {
          SarimSectionHeader(
            title = "Admin View",
            icon = Icons.Outlined.Map,
            accent = palette.cyan,
            trailing = {
              if (SarimPlatformUiHooks.locationIsApproximate) {
                SarimChip("Approximate (IP)", palette.amber, modifier = Modifier.testTag("rep_map_approx_badge"))
              }
              SarimChip("${mappedPins.size}/${dayPins.size} GPS", if (mappedPins.isNotEmpty()) palette.green else palette.textMuted)
            },
          )
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SarimPopoverSelector("View For:", activeAdminFilterRep ?: "All Reps", repOpts, { _, o -> adminViewRep = o }, modifier = Modifier.weight(1f), testTag = "rep_admin_selector")
            SarimDatePickerField("Select Date", adminMapDate, onDateSelected = { adminMapDate = it }, modifier = Modifier.weight(1f), testTag = "rep_admin_map_date")
          }

          SarimPlatformUiHooks.repMapCard(
            mappedPins,
            dayPins.size,
            adminMapDate,
            selectedMapPinId,
            hideMoney,
          ) { selectedMapPinId = it }
          Text("Cash Sale (Green) · Collection (Cyan) · Credit Sale (Amber) · Drag & pinch to pan/zoom, tap pin for details", color = palette.textMuted, fontSize = 11.sp)

          if (selectedPin != null) {
            val lat = selectedPin.latitude ?: 0.0
            val lng = selectedPin.longitude ?: 0.0
            val dispVal = if (selectedPin.mode == "COLLECTION") (selectedPin.amountReceived.takeIf { it > 0.0 } ?: selectedPin.totalValue) else selectedPin.totalValue
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(lerp(MaterialTheme.colorScheme.surfaceContainerHigh, palette.cyan, 0.08f))
                .height(IntrinsicSize.Min),
            ) {
              Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(palette.cyan))
              Row(
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Icon(Icons.Outlined.MyLocation, contentDescription = "Selected GPS visit", tint = palette.cyan, modifier = Modifier.size(20.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                  Text("${selectedPin.customerName} (${selectedPin.mode})", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                  Text(
                    "${selectedPin.timeStr.ifBlank { SarimFormat.formatDate(selectedPin.dateEpoch) }} · ${SarimFormat.formatKg(selectedPin.quantityKg)} · ${SarimFormat.formatRs(dispVal, false, hideMoney)}",
                    color = palette.textMuted,
                    fontSize = 11.5.sp,
                  )
                  Text(String.format(Locale.US, "%.5f, %.5f", lat, lng), color = palette.cyan, fontSize = 11.sp)
                }
                SarimTonalIconButton(
                  icon = Icons.AutoMirrored.Outlined.OpenInNew,
                  contentDescription = "Open in Maps",
                  accent = palette.green,
                  testTag = "rep_map_open_external_btn",
                  onClick = {
                    if (!viewModel.platform.openGeoLocation(lat, lng, selectedPin.customerName)) {
                      viewModel.postStatus("No maps app installed")
                    }
                  },
                )
              }
            }
          }
        }
      }

      if (!hideMoney) item {
        val cutoff = SarimMetricsEngine.periodStart(analyticsPeriod)
        val repTxPeriod = state.sales.filter {
          it.isRepSale && it.dateEpoch >= cutoff && (activeAdminFilterRep == null || it.repName.equals(activeAdminFilterRep, ignoreCase = true))
        }
        val cashSales = repTxPeriod.filter { it.mode == "SALE" && it.paymentType == "CASH" }.sumOf { it.totalValue }
        val paidCredits = repTxPeriod.filter {
          it.mode == "SALE" && it.paymentType == "CREDIT" && it.creditReceived && JsonCodecs.decodeCollectionAllocs(it.collectionAllocsJson).isEmpty()
        }.sumOf { it.totalValue }
        val credSales = repTxPeriod.filter { it.mode == "SALE" && it.paymentType == "CREDIT" && !it.creditReceived }
          .sumOf { (it.totalValue - it.partialPaymentReceived).coerceAtLeast(0.0) }
        val colls = repTxPeriod.filter { it.mode == "COLLECTION" }.sumOf { it.amountReceived.takeIf { a -> a > 0.0 } ?: it.totalValue }
        val moneyIn = cashSales + paidCredits + colls

        SarimCard {
          SarimSectionHeader(
            title = if (activeAdminFilterRep != null) "Rep Analytics ($activeAdminFilterRep)" else "Rep Analytics",
            icon = Icons.Outlined.Analytics,
            accent = palette.green,
          )
          SarimToggleGroup(TimePeriod.entries, analyticsPeriod, { it.label }, { analyticsPeriod = it })
          Text("Money in: ${SarimFormat.formatRs(moneyIn)}", color = palette.green, style = TabularNumberStyle.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold))
          SplitRatioBar("Cash + Coll", moneyIn, palette.green, "Credit Sales", credSales, palette.amber)
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SarimStatTile("Collections", SarimFormat.formatRs(colls, false), Modifier.weight(1f), palette.cyan)
            SarimStatTile("Cash sales", SarimFormat.formatRs(cashSales, false), Modifier.weight(1f), palette.green)
            SarimStatTile("Credit sales", SarimFormat.formatRs(credSales, false), Modifier.weight(1f), palette.amber)
          }
        }
      }
    }

    // 3. Customer List
    item {
      val filtered = repCustomers.filter { custFilter.isBlank() || it.name.contains(custFilter, ignoreCase = true) }
        .sortedWith(compareByDescending<com.example.data.local.CustomerEntity> { it.currentCredit }.thenBy { it.name.lowercase() })
      SarimCard {
        SarimSectionHeader(
          title = "Customer List",
          icon = Icons.Outlined.Groups,
          accent = palette.green,
          trailing = {
            SarimTonalIconButton(
              icon = Icons.Outlined.PictureAsPdf,
              contentDescription = "Export rep customers PDF",
              accent = palette.cyan,
              onClick = {
                val repLabel = (activeAdminFilterRep ?: state.signedInDisplayName).ifBlank { "Rep" }
                val listRows = com.example.util.CustomerListPdf.rowsFor(repCustomers, state.sales)
                if (listRows.isEmpty()) {
                  viewModel.postStatus("No customers found to export.")
                } else {
                  com.example.ui.components.shareReportChoices(
                    viewModel,
                    com.example.util.CustomerListPdf.spec(
                      fileBase = "My_Customers_${repLabel.replace(Regex("[^A-Za-z0-9]"), "_")}",
                      title = "My Customers — $repLabel",
                      name = "$repLabel (${listRows.size} customers)",
                      rows = listRows,
                      privacyHidden = hideMoney,
                    ),
                  )
                }
              },
            )
            SarimTonalIconButton(
              icon = Icons.Outlined.PersonAdd,
              contentDescription = "Add rep customer",
              accent = palette.green,
              onClick = { viewModel.openStandalone(StandaloneScreen.RepCustomerEdit(null)) },
            )
          },
        )
        SarimTextField(value = custFilter, onValueChange = { custFilter = it }, label = "", placeholder = "Search customers...", leadingIcon = Icons.Outlined.Search)
        SarimRecordTable(
          rows = filtered.map { c ->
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
                        AppLockGuard.suppressFor()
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
              amount = SarimFormat.formatRs(c.currentCredit, false, hideMoney),
              amountColor = if (c.currentCredit > 1.0) palette.amber else palette.emerald,
              onClick = { viewModel.openStandalone(StandaloneScreen.RepCustomerDetails(c.id)) },
            )
          },
          stats = listOf(
            RecordStat("Outstanding credit", SarimFormat.formatRs(repCustomers.sumOf { it.currentCredit }, false, hideMoney), palette.red),
            RecordStat("Credit sales", SarimFormat.formatRs(repCustomers.sumOf { it.totalSaleValue }, false, hideMoney)),
            RecordStat("Collections", SarimFormat.formatRs(repCustomers.sumOf { it.totalReceived }, false, hideMoney), palette.emerald),
          ),
          emptyTitle = if (custFilter.isBlank()) "No customers yet" else "No customers match your search",
          emptyHint = if (custFilter.isBlank()) "Save a rep transaction or tap + to add a rep customer." else "Try a different name.",
          emptyIcon = Icons.Outlined.Groups,
          emptyAccent = palette.green,
        )
      }
    }

    // 4. Rep History Accordion
    item {
      SarimSectionHeader("Rep Sales History", icon = Icons.Outlined.History, accent = palette.cyan)
      Spacer(Modifier.height(6.dp))
      val repHistory = state.sales.filter {
        it.isRepSale && (activeAdminFilterRep == null || it.repName.equals(activeAdminFilterRep, ignoreCase = true))
      }
      val calcReconciledRepIds = SarimLinkEngine.reconciledRepSalesIds(state.settlements)
      val records = repHistory.map { s ->
        val viaCalc = !s.usedInCalcId.isNullOrBlank() || s.id in calcReconciledRepIds
        val isCash = s.paymentType == "CASH" || s.mode == "COLLECTION"
        val dispAmt = if (s.mode == "COLLECTION" || s.mode == "MONEY_OUT") SarimLinkEngine.ledgerAmount(s) else s.totalValue
        HistoryRecordDisplay(
          item = s,
          badges = recordBadges(isEdited = s.isEdited, isMerged = s.isMerged, createdBy = s.createdBy, salesRep = if (s.isRepSale) s.repName else null, transferFrom = s.transferFrom ?: s.repTransferFrom, isOldDebt = s.transactionType == "OLD_DEBT"),
          dateEpoch = s.dateEpoch,
          title = s.customerName,
          subtitle = "${s.mode} · ${SarimFormat.formatKg(s.quantityKg)}",
          amountText = SarimFormat.formatSignedRs(dispAmt, !SarimLinkEngine.isOutgoingSaleRow(s), hideMoney),
          amountColor = if (isCash || s.creditReceived) palette.green else palette.amber,
          chipText = when {
            s.mode == "SALE" -> when {
              s.paymentType == "CASH" -> "PAID"
              viaCalc -> "PAID"
              s.creditReceived -> "SETTLED"
              s.partialPaymentReceived > 0.0 -> "PARTIAL"
              else -> "PENDING"
            }
            viaCalc -> "RECONCILED"
            else -> s.mode
          },
          chipColor = if (isCash || s.creditReceived || viaCalc) palette.green else palette.amber,
          showStripe = !s.creditReceived && s.mode == "SALE" && s.paymentType == "CREDIT",
          detailMetrics = buildList {
            repBalAfter[s.id]?.let { add("Balance after" to balanceStatusText(it, hideMoney, showSymbol = false)) }
            add("Mode" to s.mode)
            add("Rep" to s.repName.ifBlank { "Rep" })
            if (s.mode == "SALE") {
              add("Quantity" to SarimFormat.formatKg(s.quantityKg))
              add("Rate / kg" to SarimFormat.formatRs(s.pricePerKg, false, hideMoney))
              add("Total Value" to SarimFormat.formatRs(s.totalValue, false, hideMoney))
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
            } else {
              add("Received" to SarimFormat.formatRs(s.amountReceived, false, hideMoney))
              if (s.expiredQtyKg > 0.0) add("Expired Qty" to SarimFormat.formatKg(s.expiredQtyKg))
            }
            if (s.notes.isNotBlank()) add("Notes" to s.notes)
          },
        )
      }
      AccordionHistoryList(
        records = records,
        yearSummary = { "" },
        monthSummary = { "" },
        daySummary = { "" },
        emptyIcon = Icons.Outlined.LocalShipping,
        itemKey = { it.id },
        onItemClick = { rec -> sheetRepSale = rec.item },
      )
    }
  }

  val startRepEdit: (SaleTransactionEntity) -> Unit = { s ->
        val editBlock = when {
          YearCloseMerge.isMergedId(s.id) -> "Merged opening balance records cannot be edited directly."
          !s.usedInCalcId.isNullOrBlank() || s.id in SarimLinkEngine.reconciledRepSalesIds(state.settlements) ->
            "Reconciled Calculator transactions cannot be edited directly. Delete the Calculator settlement first."
          else -> null
        }
        if (editBlock != null) {
          viewModel.showDialog(AppDialogRequest("Action Not Allowed", editBlock, tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
        } else {
          editingRepTxId = s.id
          dateEpoch = s.dateEpoch
          selectedCustomerId = s.customerId.takeIf { it.isNotBlank() }
          customerName = s.customerName
          if (s.mode == "COLLECTION") {
            mode = RepTxMode.COLLECTION
            amountReceivedText = (if (s.mode == "COLLECTION" || s.mode == "MONEY_OUT") SarimLinkEngine.ledgerAmount(s) else s.totalValue).toString()
            expiredQtyText = if (s.expiredQtyKg > 0.0) s.expiredQtyKg.toString() else ""
          } else {
            mode = RepTxMode.SALE
            quantityText = s.quantityKg.toString()
            payType = if (s.paymentType == "CASH") RepPayType.CASH else RepPayType.CREDIT
          }
          scope.launch { listState.animateScrollToItem(0) }
        }
  }

  LaunchedEffect(state.pendingSaleEdit) {
    val req = state.pendingSaleEdit?.takeIf { it.isRep } ?: return@LaunchedEffect
    viewModel.consumeSaleEditRequest()
    val sale = state.sales.firstOrNull { it.id == req.id && !it.isDeleted }
    if (sale == null) viewModel.postStatus("That transaction is no longer available.") else startRepEdit(sale)
  }

  sheetRepSale?.let { s ->
    val isCash = s.paymentType == "CASH" || s.mode == "COLLECTION"
    val sheetDispAmt = if (s.mode == "COLLECTION" || s.mode == "MONEY_OUT") SarimLinkEngine.ledgerAmount(s) else s.totalValue
    SarimRecordBottomSheet(
      title = s.customerName,
      subtitle = "${SarimFormat.formatDate(s.dateEpoch)}${if (s.timeStr.isNotBlank()) " · ${s.timeStr}" else ""}",
      amountText = SarimFormat.formatSignedRs(sheetDispAmt, !SarimLinkEngine.isOutgoingSaleRow(s), hideMoney),
      amountColor = if (isCash || s.creditReceived) palette.green else palette.amber,
      badgeText = if (s.mode == "SALE") {
        when {
          s.paymentType == "CASH" -> "PAID"
          !s.usedInCalcId.isNullOrBlank() -> "PAID"
          s.creditReceived -> "SETTLED"
          s.partialPaymentReceived > 0.0 -> "PARTIAL"
          else -> "PENDING"
        }
      } else if (!s.usedInCalcId.isNullOrBlank()) "RECONCILED" else s.mode,
      badgeColor = if (isCash || s.creditReceived || !s.usedInCalcId.isNullOrBlank()) palette.green else palette.amber,
      metrics = buildList {
        repBalAfter[s.id]?.let { add("Balance after" to balanceStatusText(it, hideMoney, showSymbol = false)) }
        add("Mode" to s.mode)
        add("Rep" to s.repName.ifBlank { "Rep" })
        if (s.mode == "SALE") {
          add("Quantity" to SarimFormat.formatKg(s.quantityKg))
          add("Rate / kg" to SarimFormat.formatRs(s.pricePerKg, false, hideMoney))
          add("Total Value" to SarimFormat.formatRs(s.totalValue, false, hideMoney))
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
        } else {
          add("Amount Received" to SarimFormat.formatRs(sheetDispAmt, false, hideMoney))
          if (s.expiredQtyKg > 0.0) add("Expired Qty" to SarimFormat.formatKg(s.expiredQtyKg))
        }
        if (s.notes.isNotBlank()) add("Notes" to s.notes)
      },
      onDismiss = { sheetRepSale = null },
      extraActionLabel = "Invoice",
      extraActionIcon = Icons.Outlined.Share,
      onExtraAction = {
        val cust = state.customers.firstOrNull { !it.isDeleted && it.isRepCustomer && (it.id == s.customerId || it.name.equals(s.customerName, ignoreCase = true)) }
        val data = cust?.let { StatementData.salesDayInvoice(StatementKind.REP, it, customerSalesOf(state, it), SarimFormat.dateInput(s.dateEpoch), state.hideMoneyFigures, state.settlements) }
        if (data == null) viewModel.postStatus("Nothing to invoice for this day.")
        else viewModel.platform.shareDayInvoice(data)?.let { viewModel.postStatus(it) }
      },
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
      onEdit = { startRepEdit(s) },
      onDelete = {
        val blockMsg = when {
          YearCloseMerge.isMergedId(s.id) -> "Merged opening balance records cannot be deleted."
          else -> SarimLinkEngine.getSaleBlockReason(s, state.settlements)
            ?: SarimLinkEngine.getCollectionDeleteBlockReason(s, state.rawMaterials)
            ?: SarimLinkEngine.creditBlockForChange(state.sales, state.settlements, s, null, s.isRepSale, s.dateEpoch, null)?.let {
              "Deleting this would move ${it.party} from Debt/Settled into Credit (${SarimFormat.formatRs(-it.lowestBalance, true, hideMoney)} Credit). Delete or reduce the payments recorded after it first."
            }
        }
        if (blockMsg != null) {
          viewModel.showDialog(AppDialogRequest("Action Not Allowed", blockMsg, tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
        } else {
          val isColl = s.mode == "COLLECTION" || s.isCollection
          val payLabel = when {
            isColl -> "Collection"
            s.paymentType == "CREDIT" -> "Credit Sale"
            else -> "Cash Sale"
          }
          val msg = buildString {
            append("Permanently delete this $payLabel?")
            append("\nCustomer: ${s.customerName}")
            append("\nDate: ${SarimFormat.dateInput(s.dateEpoch)}")
            if (isColl) {
              if (sheetDispAmt > 0.0) append("\nAmount: ${SarimFormat.formatRs(sheetDispAmt, false, hideMoney)}")
              if (s.expiredQtyKg > 0.0) append("\nExpired / Damage: ${SarimFormat.formatKg(s.expiredQtyKg)}")
              append("\n\nNote: Deleting this collection will restore the credit balance to this customer.")
              if (s.expiredQtyKg > 0.0 && !s.isRepReturn) append("\nNote: ${SarimFormat.formatKg(s.expiredQtyKg)} will be removed from CHORA raw material.")
            } else {
              append("\nQty: ${SarimFormat.formatKg(s.quantityKg)}")
              append("\nValue: ${SarimFormat.formatRs(sheetDispAmt, false, hideMoney)}")
              if (s.paymentType == "CREDIT") {
                append("\n\nWarning: Deleting removes this credit balance from ${s.customerName}'s ledger.")
              }
            }
            append("\n\nThis cannot be undone.")
          }
          viewModel.showDialog(
            AppDialogRequest(
              title = "Delete $payLabel",
              body = msg,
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
