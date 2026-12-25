package com.example.ui.tabs

import androidx.compose.ui.graphics.Color
import com.example.ui.components.sarimDialogLook
import com.example.platform.epochMillis

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.backup.YearCloseMerge
import com.example.data.local.PaymentEntityRecord
import com.example.data.local.PaymentTransactionEntity
import com.example.data.local.isMaterialSale
import com.example.data.model.StandaloneScreen
import com.example.data.model.TimePeriod
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimPaymentsSummary
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.AppDialogRequest
import com.example.viewmodel.ShareAfterSave
import com.example.util.StatementKind
import com.example.util.ReportSpecs
import com.example.util.DialogHighlight
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import com.example.platform.PlatformTime
import kotlinx.coroutines.launch

/** Operating / in / out toggle group in the Transaction Manager. */
private enum class PayTxType(val label: String, val title: String, val sub: String, val code: String) {
  EXPENSE("Operating Expense", "Operating Expense", "", "EXPENSE"),
  PAYMENT_IN("Payment IN (Cash In)", "Payment IN", "Cash In", "PAYMENT_IN"),
  PAYMENT_OUT("Payment OUT (Cash Out)", "Payment OUT", "Cash Out", "PAYMENT_OUT"),
}

/** Picking from the dropdown locks the type buttons that don't fit. */
private enum class PickedKind { ENTITY, EXPENSE }

private enum class UnifiedViewMode(val label: String) {
  ENTITIES("Entities & Balances"),
  EXPENSES("Expenses"),
}

/** Period filter: today, last 7 days, last 30 days, or everything. */
private enum class UnifiedPeriod(val label: String, val daysBack: Int?) {
  TODAY("Today", 0),
  WEEK("This Week", 7),
  MONTH("This Month", 30),
  ALL("All Time", null),
}

private fun unifiedPeriodStart(period: UnifiedPeriod, now: Long = epochMillis()): Long {
  val days = period.daysBack ?: return 0L
  return PlatformTime.addDays(SarimFormat.startOfDay(now), -days, startOfDayResult = true)
}

@Composable
fun PaymentsTab(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val snap = state.snapshot
  val hideMoney = state.hideMoneyFigures

  var dateEpoch by remember { mutableLongStateOf(epochMillis()) }
  var nameText by remember { mutableStateOf("") }
  var amountText by remember { mutableStateOf("") }
  var descriptionText by remember { mutableStateOf("") }
  var photoUris by remember { mutableStateOf<List<String>>(emptyList()) }
  var txType by remember { mutableStateOf(PayTxType.PAYMENT_OUT) }
  // The add-to-ledger box is unchecked on every fresh form.
  var addToLedger by remember { mutableStateOf(false) }
  var pickedKind by remember { mutableStateOf<PickedKind?>(null) }
  var pickedName by remember { mutableStateOf("") }
  var pickedEntityId by remember { mutableStateOf<String?>(null) }

  // The tracker opens on "Daily" for the selected date.
  var trackerPeriod by remember { mutableStateOf(TimePeriod.DAILY) }
  var unifiedSearch by remember { mutableStateOf("") }
  var unifiedMode by remember { mutableStateOf(UnifiedViewMode.ENTITIES) }
  var unifiedPeriod by remember { mutableStateOf(UnifiedPeriod.MONTH) }
  var editingTxId by remember { mutableStateOf<String?>(null) }
  var sheetPayment by remember { mutableStateOf<PaymentTransactionEntity?>(null) }
  val scope = rememberCoroutineScope()
  val listState = androidx.compose.foundation.lazy.rememberLazyListState()
  var prevDayRef by remember { mutableLongStateOf(state.currentLocalDayEpoch) }

  LaunchedEffect(state.currentLocalDayEpoch) {
    val newDay = state.currentLocalDayEpoch
    if (newDay != prevDayRef) {
      dateEpoch = SarimLinkEngine.rolloverDateIfUnedited(dateEpoch, prevDayRef, newDay, editingTxId != null)
      prevDayRef = newDay
    }
  }

  fun resetForm() {
    editingTxId = null
    nameText = ""
    amountText = ""
    descriptionText = ""
    photoUris = emptyList()
    addToLedger = false
    pickedKind = null
    pickedName = ""
    pickedEntityId = null
    txType = PayTxType.PAYMENT_OUT
    dateEpoch = epochMillis()
  }

  val editingOriginal = editingTxId?.let { id -> state.paymentTransactions.firstOrNull { it.id == id } }

  // One dropdown with an EXPENSES section and an ENTITIES section.
  val activeEntities = remember(state.paymentEntities) {
    state.paymentEntities.filter { !it.isDeleted && !it.isExpenseEntity }
  }
  val expenseNames = remember(state.operatingCategories, state.paymentTransactions, state.expenses) {
    com.example.data.repository.OperatingCategoriesHelper.liveExpenseDropdownNames(
      categories = state.operatingCategories,
      payments = state.paymentTransactions,
      expenses = state.expenses,
    )
  }
  val entityNames = remember(activeEntities) {
    activeEntities.map { it.name.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }
  }
  val supplierIds = remember(state.paymentEntities, state.rawMaterials, state.purchases, state.paymentTransactions) {
    SarimLinkEngine.supplierIdSet(state.paymentEntities, state.rawMaterials, state.purchases, state.paymentTransactions)
  }
  val supplierMatNamesByEntityId = remember(state.rawMaterials, state.purchases) {
    val map = hashMapOf<String, LinkedHashSet<String>>()
    state.rawMaterials.filter { !it.isDeleted && !it.supplierId.isNullOrBlank() }.forEach { m ->
      map.getOrPut(m.supplierId!!) { linkedSetOf() } += m.name
    }
    state.purchases.filter { !it.isDeleted && !it.supplierId.isNullOrBlank() }.forEach { l ->
      map.getOrPut(l.supplierId!!) { linkedSetOf() } += l.materialName
    }
    map.mapValues { (_, set) -> set.joinToString(" ") }
  }
  val materialNameByTargetId = remember(state.rawMaterials, state.purchases) {
    buildMap {
      state.rawMaterials.filter { !it.isDeleted }.forEach { put(it.id, it.name) }
      state.purchases.filter { !it.isDeleted }.forEach { put(it.id, it.materialName) }
    }
  }
  val paymentOptions = remember(expenseNames, activeEntities, editingOriginal, supplierIds, supplierMatNamesByEntityId) {
    val expOpts = expenseNames.map { SarimDropdownOption(id = "EXPENSE|$it", label = it) }
    val entOpts = activeEntities
      .filter { it.name.trim().isNotBlank() }
      .distinctBy { it.id }
      .map { ent ->
        val trimmed = ent.name.trim()
        val isSup = ent.id in supplierIds
        val supMats = supplierMatNamesByEntityId[ent.id].orEmpty()
        SarimDropdownOption(
          id = "ENTITY|${ent.id}",
          label = trimmed,
          filterText = listOfNotNull(
            trimmed,
            ent.wallet.takeIf { it.isNotBlank() },
            com.example.util.PhoneNumbers.primary(ent.phone).takeIf { it.isNotBlank() },
            if (isSup) "supplier" else null,
            supMats.takeIf { it.isNotBlank() },
          ).joinToString(" "),
        )
      }
    if (editingOriginal != null) {
      if (editingOriginal.type == "EXPENSE") expOpts else entOpts
    } else {
      expOpts + entOpts
    }
  }

  fun typeLocked(t: PayTxType): Boolean = when {
    editingOriginal != null -> editingOriginal.type != t.code
    pickedKind == PickedKind.ENTITY -> t == PayTxType.EXPENSE
    pickedKind == PickedKind.EXPENSE -> t != PayTxType.EXPENSE
    else -> false
  }

  /** Loads a payment into the Transaction Manager for editing (Payments tab sheet or entity screen Edit). */
  fun startEdit(p: PaymentTransactionEntity) {
    val matchedTransfer = state.paymentTransfers.firstOrNull {
      !it.isDeleted && (
        it.outDocId == p.id || it.inDocId == p.id ||
          p.id == "${SarimLinkEngine.TRF_OUT_PROJ_PREFIX}${it.id}" ||
          p.id == "${SarimLinkEngine.TRF_IN_PROJ_PREFIX}${it.id}"
        )
    }
    if (matchedTransfer != null) {
      viewModel.openTransferForEdit(matchedTransfer.id)
      return
    }
    if (p.id.startsWith(SarimLinkEngine.LOT_PROJ_PREFIX)) {
      val lotId = p.id.removePrefix(SarimLinkEngine.LOT_PROJ_PREFIX)
      val lot = state.purchases.firstOrNull { !it.isDeleted && it.id == lotId }
      viewModel.openStandalone(StandaloneScreen.AddRawMaterial(lot?.materialId))
      return
    }
    val hasConsumedCredit = p.type == "PAYMENT_IN" && state.paymentTransactions.any { other ->
      !other.isDeleted && other.type == "PAYMENT_OUT" &&
        com.example.data.local.JsonCodecs.decodeConsumedCredits(other.consumedCreditsJson).any { it.id == p.id }
    }
    val blockMsg = when {
      p.isMaterialSale -> "This is a raw material sale. Edit it from Distribute Raw Materials."
      YearCloseMerge.isMergedId(p.id) -> "Merged opening balance records cannot be edited."
      hasConsumedCredit -> "This Payment IN has supplier credit already consumed by a Payment OUT. Delete that Payment OUT first."
      p.isPayable || !p.materialId.isNullOrBlank() || p.supplierCreditAmount > 0.001 ->
        "This payment settled a supplier payable or credit. Delete and re-enter it to change it."
      else -> null
    }
    if (blockMsg != null) {
      viewModel.showDialog(AppDialogRequest("Action Not Allowed", blockMsg, tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
    } else {
      editingTxId = p.id
      pickedKind = null
      pickedEntityId = if (p.type == "EXPENSE") null else p.entityId?.takeIf { it.isNotBlank() }
      pickedName = if (pickedEntityId != null) p.entityOrExpenseName.trim() else ""
      dateEpoch = p.dateEpoch
      txType = PayTxType.entries.firstOrNull { it.code == p.type } ?: PayTxType.PAYMENT_OUT
      nameText = p.entityOrExpenseName
      amountText = p.amount.toString()
      descriptionText = p.description
      photoUris = if (p.photoUri.isNotBlank()) listOf(p.photoUri) else emptyList()
      addToLedger = p.addToLedger
      scope.launch { listState.animateScrollToItem(0) }
    }
  }

  LaunchedEffect(state.pendingPaymentEditId) {
    val id = state.pendingPaymentEditId ?: return@LaunchedEffect
    viewModel.consumePaymentEditRequest()
    val tx = state.paymentTransactions.firstOrNull { it.id == id && !it.isDeleted }
    if (tx == null) {
      viewModel.postStatus("That payment is no longer available.")
    } else {
      startEdit(tx)
      if (editingTxId == tx.id) listState.animateScrollToItem(0)
    }
  }

  LaunchedEffect(state.pendingPreselectedEntityId) {
    val entId = state.pendingPreselectedEntityId ?: return@LaunchedEffect
    viewModel.consumePreselectedEntityRequest()
    val ent = activeEntities.firstOrNull { it.id == entId }
    if (ent != null) {
      resetForm()
      val trimmed = ent.name.trim()
      pickedKind = PickedKind.ENTITY
      pickedEntityId = ent.id
      pickedName = trimmed
      nameText = trimmed
      txType = PayTxType.PAYMENT_OUT
      listState.animateScrollToItem(0)
    }
  }

  LazyColumn(
    state = listState,
    modifier = Modifier
      .fillMaxSize()
      .testTag("payments_list"),
    contentPadding = sarimTabContentPadding(),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    // The transaction type toggle sits right under the app header.
    item {
        SarimToggleGroup(
          options = PayTxType.entries.toList(),
          selected = txType,
          labelOf = { it.title },
          colorOf = {
            when (it) {
              PayTxType.EXPENSE -> palette.red
              PayTxType.PAYMENT_IN -> palette.green
              PayTxType.PAYMENT_OUT -> palette.amber
            }
          },
          enabledOf = { !typeLocked(it) },
          onSelect = { txType = it },
          testTagOf = { "expense_type_${it.code.lowercase()}" },
        )
    }

    // 1. Transaction Manager
    item {
      SarimCard {
        SarimSectionHeader(
          shimmer = true,
          title = if (editingTxId == null) "Payments" else "Edit Transaction",
          icon = SolarIcons.AccountBalanceWallet,
          accent = palette.green,
          // The date shares the title line (it used to be its own field in the card).
          trailing = {
            SarimDatePickerField("", dateEpoch, onDateSelected = { dateEpoch = it }, modifier = Modifier.width(140.dp), testTag = "expense_date")
          },
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
          SarimIdSearchFieldWithDropdown(
            value = nameText,
            onValueChange = { v ->
              nameText = v
              if ((pickedKind != null || pickedEntityId != null) && !v.trim().equals(pickedName, ignoreCase = true)) {
                pickedKind = null
                pickedName = ""
                pickedEntityId = null
              }
            },
            label = "Name/Entity",
            placeholder = "Search expenses or entities...",
            options = paymentOptions,
            selectedId = pickedEntityId?.let { "ENTITY|$it" },
            onOptionSelected = { picked ->
              nameText = picked.label
              pickedName = picked.label.trim()
              if (picked.id.startsWith("ENTITY|")) {
                val entId = picked.id.removePrefix("ENTITY|")
                pickedKind = PickedKind.ENTITY
                pickedEntityId = entId
                if (editingOriginal == null && txType == PayTxType.EXPENSE) {
                  txType = PayTxType.PAYMENT_OUT
                }
              } else {
                pickedKind = PickedKind.EXPENSE
                pickedEntityId = null
                if (editingOriginal == null && txType != PayTxType.EXPENSE) {
                  txType = PayTxType.EXPENSE
                }
              }
            },
            modifier = Modifier.weight(1f),
            testTag = "expense_name",
          )
          if (editingTxId == null) {
            SarimTonalIconButton(
              icon = SolarIcons.PersonAdd,
              contentDescription = "Add entity",
              accent = palette.green,
              testTag = "payments_add_entity_btn",
              onClick = { viewModel.openStandalone(StandaloneScreen.AddEntity(null)) },
            )
          }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
          SarimTextField(
            value = amountText,
            onValueChange = { amountText = it },
            label = "Amount",
            placeholder = "0",
            keyboardType = KeyboardType.Decimal,
            modifier = Modifier.weight(1f),
            testTag = "expense_amount",
            groupDigits = true,
          )
          SarimTextField(
            value = descriptionText,
            onValueChange = { descriptionText = it },
            label = "Description (Optional)",
            placeholder = "Add details...",
            modifier = Modifier.weight(1.2f),
            testTag = "expense_description",
          )
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SarimFieldLabel(" ")
            PhotoAttachmentBar(
              photoUris = photoUris,
              onAddUris = { if (it.isNotEmpty()) photoUris = listOf(it.last()) },
              onClearAll = { photoUris = emptyList() },
              onViewPhotos = { idx -> viewModel.openPhotoViewer(photoUris, idx) },
              onError = { msg -> viewModel.showDialog(AppDialogRequest("Photo Error", msg, tone = DialogTone.ERROR, cancelLabel = null)) },
              compact = true,
            )
          }
        }


        // The ledger section is hidden for operating expenses.
        if (txType != PayTxType.EXPENSE) {
          SarimCheckboxRow(checked = addToLedger, onCheckedChange = { addToLedger = it }, label = "Add to Daily Ledger")
        }

        val cancelEditAction: (() -> Unit)? = if (editingTxId != null) {
          {
            val hasEdits = editingOriginal == null ||
              nameText.trim() != editingOriginal.entityOrExpenseName ||
              (SarimFormat.parseSafeDouble(amountText) ?: 0.0) != editingOriginal.amount ||
              descriptionText.trim() != editingOriginal.description ||
              SarimFormat.dateInput(dateEpoch) != SarimFormat.dateInput(editingOriginal.dateEpoch) ||
              (photoUris.firstOrNull() ?: "") != editingOriginal.photoUri ||
              addToLedger != editingOriginal.addToLedger
            viewModel.requestCancelEdit(hasEdits) { resetForm() }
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
              testTag = "btn_cancel_edit_payment",
            )
          }
          SarimPrimaryButton(
            modifier = Modifier.weight(1f),
            text = if (editingTxId == null) "Save Transaction" else "Update Transaction",
            icon = if (editingTxId == null) SolarIcons.Save else SolarIcons.Check,
            onClick = {
              if (SarimFormat.isFutureDate(dateEpoch)) {
                viewModel.showDialog(AppDialogRequest("Invalid Date", "Future dates are not allowed.", confirmLabel = "OK", cancelLabel = null))
                return@SarimPrimaryButton
              }
              val amt = SarimFormat.parseSafeDouble(amountText)
              if (nameText.isBlank()) {
                viewModel.showDialog(AppDialogRequest("Invalid Entry", "Please enter name/entity", confirmLabel = "OK", cancelLabel = null))
                return@SarimPrimaryButton
              }
              if (amt == null || amt <= 0.0) {
                viewModel.showDialog(AppDialogRequest("Invalid Entry", "Please enter valid amount", confirmLabel = "OK", cancelLabel = null))
                return@SarimPrimaryButton
              }
              val trimmedName = nameText.trim()
              val matchedEntity = if (txType == PayTxType.EXPENSE) null else {
                pickedEntityId?.let { eid -> activeEntities.firstOrNull { it.id == eid } }
                  ?: activeEntities.firstOrNull { it.name.equals(trimmedName, ignoreCase = true) }
              }
              val knownEntity = matchedEntity != null || entityNames.any { it.equals(trimmedName, ignoreCase = true) }
              if (txType != PayTxType.EXPENSE && !knownEntity && expenseNames.any { it.equals(trimmedName, ignoreCase = true) }) {
                viewModel.showDialog(
                  AppDialogRequest(
                    title = "Reserved Category Name",
                    body = "\"$trimmedName\" is an operating expense category, not an entity. Switch to Operating Expense mode or use a different name.",
                    tone = DialogTone.WARNING,
                    confirmLabel = "OK",
                    cancelLabel = null,
                  )
                )
                return@SarimPrimaryButton
              }
              if (txType != PayTxType.EXPENSE && !knownEntity) {
                viewModel.showDialog(
                  AppDialogRequest(
                    title = "Entity Not Found",
                    body = "\"$trimmedName\" is not an existing entity. Add it first using Add Entity in Unified Records, then record the payment. Operating expenses can still use any name.",
                    tone = DialogTone.WARNING,
                    confirmLabel = "OK",
                    cancelLabel = null,
                  )
                )
                return@SarimPrimaryButton
              }
              val currentEditId = editingTxId
              if (currentEditId != null && editingOriginal != null && editingOriginal.type != txType.code) {
                viewModel.showDialog(AppDialogRequest("Type Locked", "The type cannot be changed while editing. Delete and re-enter it instead.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                return@SarimPrimaryButton
              }
              val availCash = SarimLinkEngine.computeCashInHandBreakdown(
                sales = state.sales,
                settlements = state.settlements,
                payments = state.paymentTransactions,
                factoryBatches = state.factoryBatches,
                productions = state.productionEntries,
                expenses = state.expenses,
              ).netCash
              val cashBlock = SarimLinkEngine.validatePaymentCashForSave(
                editingOriginal = editingOriginal,
                newType = txType.code,
                newAmount = amt,
                availableCash = availCash,
                entityId = matchedEntity?.id,
                purchases = state.purchases,
                materials = state.rawMaterials,
              )
              if (cashBlock != null) {
                val reqLabel = if (cashBlock.isEditExtra) "Extra required" else "Required"
                viewModel.showDialog(
                  AppDialogRequest(
                    title = "Low Cash in Hand",
                    body = viewModel.redactMoney(
                      "Insufficient cash in hand.\nAvailable: ${SarimFormat.formatRs(cashBlock.availableCash)}\n$reqLabel: ${SarimFormat.formatRs(cashBlock.requiredCash)}",
                      "Insufficient cash in hand.",
                    ),
                    tone = DialogTone.ERROR,
                    confirmLabel = "OK",
                    cancelLabel = null,
                  )
                )
                return@SarimPrimaryButton
              }
              val saveToLedger = txType != PayTxType.EXPENSE && addToLedger
              viewModel.confirmSave(
                if (txType == PayTxType.EXPENSE) "Expense" else "Transaction",
                listOf("Name" to nameText, "Amount" to SarimFormat.formatSignedRs(amt, txType == PayTxType.PAYMENT_IN, hideMoney), "Date" to SarimFormat.formatDate(dateEpoch), "Note" to descriptionText),
                isUpdate = currentEditId != null,
                shareAfterSave = if (txType == PayTxType.EXPENSE) null else ShareAfterSave(StatementKind.ENTITY, nameText, dateEpoch),
              ) {
                val savedType = txType
                val savedMessage = when {
                    currentEditId != null -> "Transaction updated"
                    savedType == PayTxType.EXPENSE -> "Operating expense recorded: $trimmedName"
                    savedType == PayTxType.PAYMENT_IN -> "Payment IN recorded: $trimmedName"
                    else -> "Payment OUT recorded: $trimmedName"
                  }
                viewModel.launchSafely(
                  errorTitle = "Save Payment Failed",
                  successMessage = savedMessage,
                  onSuccess = { resetForm() },
                ) {
                  if (savedType == PayTxType.EXPENSE) {
                    viewModel.repository.saveCategoryIfNew("categories", nameText)
                  }
                  val created = viewModel.repository.savePaymentTransaction(
                    editingId = currentEditId,
                    dateEpoch = dateEpoch,
                    type = savedType.code,
                    name = nameText,
                    amount = amt,
                    description = descriptionText,
                    photoUri = photoUris.firstOrNull() ?: "",
                    addToLedger = saveToLedger,
                    actor = state.signedInDisplayName.ifBlank { "Admin" },
                    entityId = matchedEntity?.id,
                  )
                  if (currentEditId == null) viewModel.offerUndo(savedMessage) { viewModel.repository.deletePaymentTransaction(created.id) }
                }
              }
            },
          )
        }
      }
    }

    if (state.isAdmin && !hideMoney && snap != null) {
      // Shared window for Economic Health Dashboard & Cash In Hand Tracker
      val (trackerFrom, trackerTo) = SarimPaymentsSummary.cashTrackerWindow(trackerPeriod, dateEpoch)
      val windowedCash = SarimLinkEngine.computeCashInHandBreakdown(
        sales = state.sales,
        settlements = state.settlements,
        payments = state.paymentTransactions,
        factoryBatches = state.factoryBatches,
        cutoffEpoch = trackerFrom,
        endEpoch = trackerTo,
        productions = state.productionEntries,
        expenses = state.expenses,
      )
      val windowedCredits = SarimLinkEngine.computeOutstandingCredits(
        sales = state.sales,
        settlements = state.settlements,
        cutoffEpoch = trackerFrom,
        endEpoch = trackerTo,
      )
      val health = SarimPaymentsSummary.computeHealthSummary(
        cashBreakdown = windowedCash,
        credits = windowedCredits,
        rawInventoryValue = snap.rawInventoryValue,
        formulaUnitsInventoryValue = snap.formulaUnitsInventoryValue,
        supplierPayables = snap.supplierPayables,
        entityPayables = snap.entityPayables,
      )
      val periodTitleLabel = if (trackerPeriod == TimePeriod.ALL_TIME) "All Times" else trackerPeriod.label
      val periodSubtitle = "$periodTitleLabel · ${SarimPaymentsSummary.periodRangeLabel(trackerPeriod, dateEpoch)}"

      // 2. Unified Economic Health & Cash In Hand Tracker (synced with period & date selector)
      item {
        val currentRatioColor = when {
          health.currentRatio == null -> palette.cyan
          health.currentRatio < 1.0 -> palette.red
          health.currentRatio < 2.0 -> palette.amber
          else -> palette.green
        }
        val quickRatioColor = if (health.quickRatio != null && health.quickRatio < 1.0) palette.red else palette.purple
        val cashRatioColor = if (health.cashRatio != null && health.cashRatio < 0.2) palette.red else palette.green
        val cashTone = when {
          health.cashInHand < 0 -> palette.red
          health.cashInHand < 10_000 -> palette.amber
          else -> palette.green
        }
        val wcTone = when {
          health.netWorkingCapital < 0 -> palette.red
          health.netWorkingCapital < 50_000 -> palette.amber
          else -> palette.green
        }

        SarimCard(
          tonalAccent = palette.green,
          modifier = Modifier.testTag("econ_health_card"),
        ) {
          SarimSectionHeader(
            title = "Economic Health & Cash Tracker",
            icon = SolarIcons.Analytics,
            subtitle = periodSubtitle,
            accent = palette.green,
            uppercase = true,
          )
          SarimToggleGroup(
            TimePeriod.entries,
            trackerPeriod,
            { if (it == TimePeriod.ALL_TIME) "All Times" else it.label },
            { trackerPeriod = it },
            testTagPrefix = "cash_tracker",
          )

          Surface(
            modifier = Modifier.fillMaxWidth().sarimDialogLook(sarimTonalSurface(MaterialTheme.colorScheme.surfaceContainerLow, cashTone, 0.08f), SarimShapes.Tile),
            shape = SarimShapes.Tile,
            color = Color.Transparent,
            border = BorderStroke(1.dp, cashTone.copy(alpha = 0.25f)),
            contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = "NET CASH IN HAND (${periodTitleLabel.uppercase()})",
                color = palette.textMuted,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp,
              )
              Text(
                text = SarimPaymentsSummary.formatHealthAmount(health.cashInHand),
                color = cashTone,
                style = TabularNumberStyle.copy(fontSize = 24.sp, fontWeight = FontWeight.Bold),
                modifier = Modifier.testTag("econ_health_net_cash"),
              )
              HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = "Operating Cash Flow:",
                  color = palette.textMuted,
                  fontSize = 12.5.sp,
                  fontWeight = FontWeight.Medium,
                )
                Text(
                  text = SarimPaymentsSummary.formatHealthAmount(health.operatingCashFlow),
                  color = if (health.operatingCashFlow >= 0) palette.green else palette.red,
                  style = TabularNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                  modifier = Modifier.testTag("econ_health_operating_cash_flow"),
                )
              }
            }
          }

          HealthSection("CASH IN HAND & NET CASH FLOW", palette.cyan)
          HealthLine(
            "Direct Sales Cash:",
            SarimPaymentsSummary.formatHealthAmount(health.directSalesCash),
            if (health.directSalesCash >= 0) palette.green else palette.red,
          )
          HealthLine("Production Stock Value:", SarimFormat.formatSignedRs(health.productionValue, true), palette.cyan)
          HealthLine("Sold Stock Value (Deducted):", SarimFormat.formatSignedRs(health.soldStockValue, false), palette.red)
          HealthLine("Returned Stock Value:", SarimFormat.formatSignedRs(health.returnedStockValue, true), palette.green)
          HealthLine(
            "Calculator Collections:",
            SarimPaymentsSummary.formatHealthAmount(health.representativeCollections),
            if (health.representativeCollections >= 0) palette.green else palette.red,
          )
          HealthLine("Payments In:", SarimFormat.formatSignedRs(health.externalPaymentsReceived, true), palette.green)
          HealthLine("Payments Out:", SarimFormat.formatSignedRs(health.externalPaymentsMade, false), palette.red)
          HealthLine("Operating Expenses:", SarimFormat.formatSignedRs(health.operatingExpenses, false), palette.red)
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
          HealthLine(
            "NET CASH IN HAND:",
            SarimPaymentsSummary.formatHealthAmount(health.cashInHand),
            if (health.cashInHand >= 0) palette.green else palette.red,
            bold = true,
            valueTestTag = "cash_tracker_net_cash",
          )

          Surface(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("outstanding_credits_card").sarimDialogLook(sarimTonalSurface(MaterialTheme.colorScheme.surfaceContainerLow, palette.amber, 0.08f), SarimShapes.Tile),
            shape = SarimShapes.Tile,
            color = Color.Transparent,
            border = BorderStroke(1.dp, palette.amber.copy(alpha = 0.28f)),
            contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = "TOTAL OUTSTANDING CREDITS",
                color = palette.amber,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
              )
              HorizontalDivider(color = palette.amber.copy(alpha = 0.25f))
              HealthLine(
                "Sales Tab Credits:",
                SarimPaymentsSummary.formatHealthAmount(health.trackerSalesCredits),
                if (health.trackerSalesCredits < -0.005) palette.red else palette.textPrimary,
                valueTestTag = "tracker_sales_credits",
              )
              HealthLine(
                "Calculator Credits:",
                SarimPaymentsSummary.formatHealthAmount(health.trackerCalculatorCredits),
                if (health.trackerCalculatorCredits < -0.005) palette.red else palette.textPrimary,
                valueTestTag = "tracker_calc_credits",
              )
              HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
              HealthLine(
                "TOTAL CREDITS:",
                SarimPaymentsSummary.formatHealthAmount(health.trackerTotalCredits),
                if (health.trackerTotalCredits >= 0) palette.amber else palette.red,
                bold = true,
                valueTestTag = "tracker_total_credits",
              )
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Box(
                  modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(palette.amber),
                )
                Text(
                  text = "Credits awaiting collection",
                  color = palette.textMuted,
                  fontSize = 11.sp,
                )
              }
            }
          }

          HealthSection("CURRENT ASSETS & RECEIVABLES", palette.green)
          HealthLine(
            "Cash in Hand (Above):",
            SarimPaymentsSummary.formatHealthAmount(health.cashInHand),
            if (health.cashInHand >= 0) palette.textPrimary else palette.red,
          )
          HealthLine("Raw Materials Inventory:", SarimFormat.formatRs(health.rawInventoryValue), palette.cyan)
          HealthLine("Formula Units Inventory:", SarimFormat.formatRs(health.formulaUnitsInventoryValue), palette.purple)
          Text(
            text = "ACCOUNTS RECEIVABLE",
            color = palette.amber,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
          )
          HealthLine(
            "Direct Customer Credits:",
            SarimPaymentsSummary.formatHealthAmount(health.directCustomerCredits),
            if (health.directCustomerCredits < -0.005) palette.red else palette.textPrimary,
            valueTestTag = "econ_health_direct_credits",
          )
          HealthLine(
            "Representative Credits:",
            SarimFormat.formatRs(health.representativeCredits),
            palette.textPrimary,
            valueTestTag = "econ_health_rep_credits",
          )
          HealthLine(
            "TOTAL RECEIVABLES:",
            SarimPaymentsSummary.formatHealthAmount(health.totalReceivables),
            if (health.totalReceivables < -0.005) palette.red else palette.amber,
            bold = true,
            valueTestTag = "econ_health_total_receivables",
          )
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
          HealthLine(
            "TOTAL CURRENT ASSETS:",
            SarimPaymentsSummary.formatHealthAmount(health.totalCurrentAssets),
            if (health.totalCurrentAssets >= 0) palette.green else palette.red,
            bold = true,
          )

          HealthSection("CURRENT LIABILITIES & CAPITAL", palette.red)
          Text(
            text = "ACCOUNTS PAYABLE",
            color = palette.textMuted,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
          )
          HealthLine("Supplier Payables (Raw Material Invoices):", SarimFormat.formatRs(health.supplierPayables), palette.red)
          HealthLine("Entity Payables (Payment Entities):", SarimFormat.formatRs(health.entityPayables), palette.red)
          HealthLine("TOTAL ACCOUNTS PAYABLE:", SarimFormat.formatRs(health.totalAccountsPayable), palette.red, bold = true)
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
          HealthLine("TOTAL CURRENT LIABILITIES:", SarimFormat.formatRs(health.totalCurrentLiabilities), palette.red, bold = true)
          Spacer(Modifier.height(2.dp))
          HealthLine(
            "Net Working Capital:",
            SarimPaymentsSummary.formatHealthAmount(health.netWorkingCapital),
            wcTone,
            bold = true,
          )
          HealthLine(
            "Total Enterprise Value:",
            SarimPaymentsSummary.formatHealthAmount(health.enterpriseValue),
            if (health.enterpriseValue >= 0) palette.textPrimary else palette.red,
            bold = true,
          )

          HealthSection("FINANCIAL RATIOS", palette.purple)
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SarimStatTile("Current Ratio", SarimPaymentsSummary.formatRatio(health.currentRatio), Modifier.weight(1f), currentRatioColor)
            SarimStatTile("Quick Ratio", SarimPaymentsSummary.formatRatio(health.quickRatio), Modifier.weight(1f), quickRatioColor)
            SarimStatTile("Cash Ratio", SarimPaymentsSummary.formatRatio(health.cashRatio), Modifier.weight(1f), cashRatioColor)
          }
        }
      }

      // 4. Unified Records
      item {
        val q = unifiedSearch.trim().lowercase()
        val periodStart = unifiedPeriodStart(unifiedPeriod)
        val periodEnd = SarimFormat.endOfDay(epochMillis())
        val liveEntities = state.paymentEntities.filter { !it.isDeleted && !it.isExpenseEntity }
        val totalReceivables = snap.entityReceivables
        val totalPayables = snap.supplierPayables + snap.entityPayables
        val txPeriodExpenses = state.paymentTransactions.filter {
          !it.isDeleted &&
            it.type == "EXPENSE" &&
            !it.isMerged &&
            !YearCloseMerge.isMergedId(it.id) &&
            (if (unifiedPeriod == UnifiedPeriod.ALL) it.dateEpoch >= periodStart else SarimFormat.isInDateRange(it.dateEpoch, periodStart, periodEnd))
        }
        val allTxIds = state.paymentTransactions.mapTo(hashSetOf()) { it.id }
        val allTxExpenseIds = state.paymentTransactions.mapNotNullTo(hashSetOf()) { it.expenseId?.takeIf { eid -> eid.isNotBlank() } }
        val mergedPeriodExpenses = com.example.data.repository.OperatingCategoriesHelper
          .liveExpensesOnly(state.paymentTransactions, state.expenses)
          .filter {
            ((it.isMerged || YearCloseMerge.isMergedId(it.id)) || (it.id !in allTxIds && it.id !in allTxExpenseIds)) &&
              (if (unifiedPeriod == UnifiedPeriod.ALL) it.dateEpoch >= periodStart else SarimFormat.isInDateRange(it.dateEpoch, periodStart, periodEnd))
          }
          .map { exp ->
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
        val periodExpenses = txPeriodExpenses + mergedPeriodExpenses
        val totalExpenses = periodExpenses.sumOf { it.amount }
        fun entityMatchesQuery(ent: PaymentEntityRecord): Boolean {
          if (q.isBlank()) return true
          if (ent.name.lowercase().contains(q) || ent.phone.contains(q) || ent.wallet.lowercase().contains(q)) return true
          if (ent.id in supplierIds && ("supplier".contains(q) || supplierMatNamesByEntityId[ent.id].orEmpty().lowercase().contains(q))) return true
          return false
        }
        val entityRows = liveEntities
          .filter(::entityMatchesQuery)
          .sortedByDescending { kotlin.math.abs(it.currentBalance) }
        val expenseGroups = periodExpenses
          .filter { q.isBlank() || it.entityOrExpenseName.lowercase().contains(q) }
          .groupBy { it.entityOrExpenseName }
          .map { (name, list) -> Triple(name, list, list.maxOf { it.dateEpoch }) }
          .sortedByDescending { it.third }

        SarimCard {
          SarimSectionHeader(
            title = "Unified Records",
            icon = if (unifiedMode == UnifiedViewMode.ENTITIES) SolarIcons.AccountBalance else SolarIcons.ReceiptLong,
            accent = palette.green,
            subtitle = if (unifiedMode == UnifiedViewMode.ENTITIES) "${entityRows.size} entities" else "${expenseGroups.size} expenses",
            uppercase = true,
            trailing = {
              SarimTonalIconButton(
                icon = SolarIcons.PictureAsPdf,
                contentDescription = "Download PDF",
                accent = palette.cyan,
                testTag = "unified_records_pdf_btn",
                onClick = {
                  val spec = if (unifiedMode == UnifiedViewMode.ENTITIES) {
                    val exportEntities = liveEntities.filter(::entityMatchesQuery)
                    ReportSpecs.unifiedEntitiesSpec(
                      periodLabel = unifiedPeriod.label,
                      entities = exportEntities,
                      materials = state.rawMaterials,
                      transactions = state.paymentTransactions,
                      privacyHidden = hideMoney,
                      purchases = state.purchases,
                    )
                  } else {
                    val exportExpenses = periodExpenses.filter { q.isBlank() || it.entityOrExpenseName.lowercase().contains(q) }
                    ReportSpecs.unifiedExpensesSpec(
                      periodLabel = unifiedPeriod.label,
                      expenses = exportExpenses,
                      privacyHidden = hideMoney,
                    )
                  }
                  com.example.ui.components.shareReportChoices(viewModel, spec)
                },
              )
            },
          )
          SarimTextField(
            value = unifiedSearch,
            onValueChange = { unifiedSearch = it },
            label = "",
            placeholder = if (unifiedMode == UnifiedViewMode.ENTITIES) "Search entities..." else "Search expenses...",
            leadingIcon = SolarIcons.Search,
            testTag = "unified_search",
          )
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SarimPopoverSelector(
              label = "View Mode",
              selectedText = unifiedMode.label,
              options = UnifiedViewMode.entries.map { it.label },
              onSelect = { idx, _ -> unifiedMode = UnifiedViewMode.entries[idx] },
              modifier = Modifier.weight(1f),
            )
            SarimPopoverSelector(
              label = "Period",
              selectedText = unifiedPeriod.label,
              options = UnifiedPeriod.entries.map { it.label },
              onSelect = { idx, _ -> unifiedPeriod = UnifiedPeriod.entries[idx] },
              modifier = Modifier.weight(1f),
            )
          }

          fun phoneDetail(phone: String) = RecordDetail(
            text = phone,
            color = palette.green,
            underline = true,
            onClick = {
              runCatching {
                com.example.util.AppLockGuard.suppressFor()
                viewModel.platform.dial(phone)
              }.onFailure { viewModel.postStatus("No dialer app available") }
            },
            onLongClick = {
              if (!viewModel.platform.openWhatsAppChat(phone)) viewModel.postStatus("WhatsApp or browser unavailable")
            },
          )
          // Same table as Sales > CUSTOMERS: one bordered list, avatar + ledger-page badge, phone dial / WhatsApp, pinned totals.
          if (unifiedMode == UnifiedViewMode.ENTITIES) {
            val net = totalReceivables - totalPayables
            SarimRecordTable(
              rows = entityRows.map { ent ->
                val bal = ent.currentBalance
                val isSup = ent.id in supplierIds
                val contactDetail = when {
                  ent.phone.isNotBlank() -> phoneDetail(com.example.util.PhoneNumbers.primary(ent.phone))
                  ent.wallet.isNotBlank() -> RecordDetail(ent.wallet)
                  else -> RecordDetail("No contact")
                }
                RecordRow(
                  key = ent.id,
                  name = ent.name.uppercase(),
                  avatarBadge = ent.ledgerPage,
                  avatarPhoto = ent.photoUri,
                  onAvatarClick = { viewModel.openPhotoViewer(listOf(ent.photoUri), 0) },
                  details = listOfNotNull(
                    if (isSup) RecordDetail("Supplier", color = palette.purple) else null,
                    contactDetail,
                  ),
                  amount = if (kotlin.math.abs(bal) < 0.01) SarimFormat.formatRs(0.0, true, hideMoney) else SarimFormat.formatSignedRs(kotlin.math.abs(bal), bal > 0.0, hideMoney),
                  amountColor = if (bal > 0.01) palette.red else palette.emerald,
                  tag = when {
                    bal > 0.01 -> "PAYABLE"
                    bal < -0.01 -> "RECEIVABLE"
                    else -> "SETTLED"
                  },
                  onClick = { viewModel.openStandalone(StandaloneScreen.EntityDetails(ent.id)) },
                )
              },
              stats = listOf(
                RecordStat("Net Balance", SarimFormat.formatSignedRs(kotlin.math.abs(net), net >= 0, hideMoney), if (net >= 0) palette.emerald else palette.red),
              ),
              emptyTitle = if (q.isBlank()) "No entities yet" else "No entities match your search",
              emptyHint = if (q.isBlank()) "Add an entity using Add Entity first." else "Try a different name.",
              emptyIcon = SolarIcons.AccountBalance,
              emptyAccent = palette.green,
            )
          } else {
            val netTotal = -expenseGroups.sumOf { g -> g.second.sumOf { it.amount } }
            SarimRecordTable(
              rows = expenseGroups.map { (expName, list, _) ->
                RecordRow(
                  key = expName,
                  name = expName.uppercase(),
                  showAvatar = false,
                  details = listOf(RecordDetail(if (list.size > 1) "Operating · ${list.size} transactions" else "Operating")),
                  amount = SarimFormat.formatSignedRs(list.sumOf { it.amount }, false, hideMoney),
                  amountColor = palette.amber,
                  onClick = { viewModel.openStandalone(StandaloneScreen.ExpenseDetails(expName)) },
                )
              },
              stats = listOf(
                RecordStat("Net Total", SarimFormat.formatRs(netTotal, true, hideMoney), if (netTotal >= 0) palette.emerald else palette.red),
              ),
              emptyTitle = if (q.isBlank()) "No expenses in this period" else "No expenses match your search",
              emptyHint = if (q.isBlank()) "Change the period to see more." else "Try a different name.",
              emptyIcon = SolarIcons.ReceiptLong,
              emptyAccent = palette.amber,
            )
          }

          // Unified summary grid
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SarimStatTile("Total Receivable", SarimFormat.formatRs(totalReceivables, true, hideMoney), Modifier.weight(1f), palette.green)
            SarimStatTile("Expenses", SarimFormat.formatRs(totalExpenses, true, hideMoney), Modifier.weight(1f), palette.amber)
          }
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SarimStatTile("Supplies Payable", SarimFormat.formatRs(snap.supplierPayables, true, hideMoney), Modifier.weight(1f), palette.purple)
            SarimStatTile("Entity Payable", SarimFormat.formatRs(snap.entityPayables, true, hideMoney), Modifier.weight(1f), palette.red)
          }
        }
      }

      // 5. Payment History (cards, filtered by the Name/Entity box)
      item {
        SarimSectionHeader("Payment History", icon = SolarIcons.History, accent = palette.cyan)
        Spacer(Modifier.height(6.dp))
        val typed = nameText.trim().lowercase()
        val exactPick = pickedKind != null
        val targetEntId = pickedEntityId
        // Cached: only rebuilt when the payments, the search/pick or a display input changes, not on every unrelated
        // state update (sync status, timestamps, ...).
        val records = remember(
          state.paymentEntities, state.paymentTransactions, state.purchases, state.paymentTransfers, state.distributions,
          typed, exactPick, targetEntId, materialNameByTargetId, supplierIds, hideMoney, palette,
        ) {
        val entityById = state.paymentEntities.filter { !it.isDeleted }.associateBy { it.id }
        val projectedAll = SarimLinkEngine.entityLedgerTransactions(
          payments = state.paymentTransactions,
          lots = state.purchases,
          paymentTransfers = state.paymentTransfers,
          distributions = state.distributions,
        )
        val historyTxs = projectedAll.filter { p ->
          if (p.isDeleted || SarimLinkEngine.isOpeningRow(p)) return@filter false
          if (targetEntId != null && p.type != "EXPENSE") {
            return@filter p.entityId == targetEntId ||
              (p.entityId.isNullOrBlank() && p.entityOrExpenseName.trim().lowercase() == typed)
          }
          if (typed.isEmpty()) return@filter true
          val n = p.entityOrExpenseName.trim().lowercase()
          if (exactPick) n == typed else n.contains(typed)
        }
        historyTxs.map { p ->
          val isIn = p.type == "PAYMENT_IN"
          val ent = p.entityId?.let { entityById[it] }
          val isTransferLeg = p.id.startsWith(SarimLinkEngine.TRF_OUT_PROJ_PREFIX) ||
            p.id.startsWith(SarimLinkEngine.TRF_IN_PROJ_PREFIX)
          val linkedMatNames = SarimLinkEngine.txMaterialIds(p).mapNotNull { materialNameByTargetId[it] }.distinct()
          val entityType = when {
            isTransferLeg -> if (isIn) "Transfer in" else "Transfer out"
            p.type == "EXPENSE" -> "Expense"
            p.isMaterialSale -> "Credit sale"
            p.isPayable && isIn -> "Credit purchase"
            p.isPayable && !isIn -> "Supplier payment"
            ent != null && ent.id in supplierIds -> "Supplier"
            ent != null && ent.type.isNotBlank() -> ent.type.replaceFirstChar { it.uppercase() }
            p.entityType.isNotBlank() -> p.entityType.replaceFirstChar { it.uppercase() }
            else -> ""
          }
          val displayTime = SarimFormat.formatDisplayTime(p.timeStr, p.createdAt)
          HistoryRecordDisplay(
            item = p,
            badges = recordBadges(isEdited = p.isEdited, isMerged = p.isMerged, createdBy = p.createdBy),
            dateEpoch = p.dateEpoch,
            createdTimeText = displayTime,
            title = ent?.name ?: p.entityOrExpenseName,
            subtitle = p.description.ifBlank { linkedMatNames.joinToString(", ").ifBlank { "No description" } },
            amountText = SarimFormat.formatSignedRs(p.amount, isIn, hideMoney),
            amountColor = if (isIn) palette.green else palette.red,
            chipText = when {
              isTransferLeg -> "Transfer"
              p.isMaterialSale -> "Sale"
              p.isPayable && isIn -> "Credit"
              p.isPayable && !isIn -> "Supplier"
              isIn -> "In"
              else -> "Out"
            },
            chipColor = when {
              isTransferLeg -> palette.amber
              p.isPayable -> palette.purple
              isIn -> palette.green
              else -> palette.red
            },
            detailMetrics = buildList {
              if (entityType.isNotBlank()) add("Type" to entityType)
              if (linkedMatNames.isNotEmpty()) add("Material" to linkedMatNames.joinToString(", "))
              add("Date" to SarimFormat.dateInput(p.dateEpoch) + if (displayTime.isNotBlank()) " · $displayTime" else "")
              add("Amount" to SarimFormat.formatSignedRs(p.amount, isIn, hideMoney))
              add("Description" to p.description.ifBlank { "No description" })
              add("Daily Ledger" to if (p.addToLedger) "Linked" else "Not linked")
            },
          )
        }
        }
        AccordionHistoryList(
          records = records,
          yearSummary = { "" },
          monthSummary = { items ->
            val inTot = items.filter { it.item.type == "PAYMENT_IN" }.sumOf { it.item.amount }
            val outTot = items.filter { it.item.type != "PAYMENT_IN" }.sumOf { it.item.amount }
            "In ${SarimFormat.formatSignedRs(inTot, true, hideMoney)} · Out ${SarimFormat.formatSignedRs(outTot, false, hideMoney)}"
          },
          daySummary = { items ->
            val inTot = items.filter { it.item.type == "PAYMENT_IN" }.sumOf { it.item.amount }
            val outTot = items.filter { it.item.type != "PAYMENT_IN" }.sumOf { it.item.amount }
            "In ${SarimFormat.formatSignedRs(inTot, true, hideMoney)} · Out ${SarimFormat.formatSignedRs(outTot, false, hideMoney)}"
          },
          itemKey = { it.id },
          emptyTitle = if (typed.isEmpty()) "No payment transactions found." else "No matching payments",
          emptySubtitle = if (typed.isEmpty()) "Saved payments and expenses will list here." else "No matching payments. Clear the name to see all.",
          emptyIcon = SolarIcons.AccountBalanceWallet,
          onItemClick = { rec -> sheetPayment = rec.item },
        )
      }
    }
  }

  sheetPayment?.let { p ->
    val isIn = p.type == "PAYMENT_IN"
    val linkedMatNames = SarimLinkEngine.txMaterialIds(p).mapNotNull { materialNameByTargetId[it] }.distinct()
    val deleteTitle = when (p.type) {
      "PAYMENT_IN" -> "Delete Payment IN"
      "PAYMENT_OUT" -> "Delete Payment OUT"
      else -> "Delete Expense"
    }
    val isTransferLegSheet = p.id.startsWith(SarimLinkEngine.TRF_OUT_PROJ_PREFIX) ||
      p.id.startsWith(SarimLinkEngine.TRF_IN_PROJ_PREFIX)
    val deleteTypeDesc = when {
      isTransferLegSheet -> if (isIn) "Transfer In" else "Transfer Out"
      p.isMaterialSale -> "Raw Material Sale (Receivable)"
      p.isPayable && p.type == "PAYMENT_IN" -> "Supplier Credit Purchase (IN)"
      p.isPayable && p.type == "PAYMENT_OUT" -> "Supplier Payment (OUT)"
      p.type == "PAYMENT_IN" -> "Payment Received (IN)"
      p.type == "PAYMENT_OUT" -> "Payment Made (OUT)"
      else -> "Operating Expense"
    }
    val badgeLabel = when {
      isTransferLegSheet -> if (isIn) "TRANSFER IN" else "TRANSFER OUT"
      p.isMaterialSale -> "CREDIT SALE"
      p.isPayable && isIn -> "CREDIT PURCHASE"
      p.isPayable && !isIn -> "SUPPLIER PMT"
      else -> p.type.replace("_", " ")
    }
    val sheetTime = SarimFormat.formatDisplayTime(p.timeStr, p.createdAt)
    SarimRecordBottomSheet(
      title = p.entityOrExpenseName,
      subtitle = listOfNotNull(
        SarimFormat.formatDate(p.dateEpoch),
        sheetTime.takeIf { it.isNotBlank() },
      ).joinToString(" · "),
      amountText = SarimFormat.formatSignedRs(p.amount, isIn, hideMoney),
      amountColor = if (isIn) palette.green else palette.red,
      badgeText = badgeLabel,
      badgeColor = if (isTransferLegSheet) palette.amber else if (p.isPayable) palette.purple else if (isIn) palette.green else palette.red,
      metrics = buildList {
        add("Type" to deleteTypeDesc)
        if (linkedMatNames.isNotEmpty()) add("Material" to linkedMatNames.joinToString(", "))
        add("Date" to SarimFormat.dateInput(p.dateEpoch))
        add("Amount" to SarimFormat.formatSignedRs(p.amount, isIn, hideMoney))
        if (p.description.isNotBlank()) add("Description" to p.description)
        add("Daily Ledger" to if (p.addToLedger) "Linked" else "Not linked")
      },
      onDismiss = { sheetPayment = null },
      extraActionLabel = if (p.photoUri.isNotBlank()) "View Attached Photo" else null,
      extraActionIcon = if (p.photoUri.isNotBlank()) SolarIcons.Visibility else null,
      onExtraAction = if (p.photoUri.isNotBlank()) { { viewModel.openPhotoViewer(listOf(p.photoUri), 0) } } else null,
      onEdit = { startEdit(p) },
      onDelete = {
        val matchedTransfer = state.paymentTransfers.firstOrNull {
          !it.isDeleted && (
            it.outDocId == p.id || it.inDocId == p.id ||
              p.id == "${SarimLinkEngine.TRF_OUT_PROJ_PREFIX}${it.id}" ||
              p.id == "${SarimLinkEngine.TRF_IN_PROJ_PREFIX}${it.id}"
            )
        }
        val isProjectedLot = p.id.startsWith(SarimLinkEngine.LOT_PROJ_PREFIX)
        if (matchedTransfer != null) {
          viewModel.showDialog(
            AppDialogRequest(
              title = "Delete Payment Transfer",
              body = "Delete this transfer?\nFrom: ${matchedTransfer.fromEntityName}\nTo: ${matchedTransfer.toEntityName}\nDate: ${SarimFormat.dateInput(matchedTransfer.dateEpoch)}\n\nThis cannot be undone.",
              tone = DialogTone.PERMANENT,
              highlight = DialogHighlight("Amount", viewModel.redactMoney(SarimFormat.formatRs(matchedTransfer.amount))),
              confirmLabel = "Delete",
              onConfirm = {
                viewModel.launchSafely(errorTitle = "Delete Transfer Failed", successMessage = "Moved to Recycle Bin") {
                  viewModel.repository.deletePaymentTransfer(matchedTransfer.id)
                }
              },
            )
          )
        } else if (isProjectedLot) {
          val lotId = p.id.removePrefix(SarimLinkEngine.LOT_PROJ_PREFIX)
          val lot = state.purchases.firstOrNull { !it.isDeleted && it.id == lotId }
          if (lot != null) {
            viewModel.showDialog(
              AppDialogRequest(
                title = "Delete Credit Purchase",
                body = "Delete this raw material purchase?\nEntity: ${p.entityOrExpenseName}\nMaterial: ${lot.materialName}\nDate: ${SarimFormat.dateInput(lot.dateEpoch)}\n\nStock and supplier balance will be adjusted. This cannot be undone.",
                tone = DialogTone.PERMANENT,
                highlight = DialogHighlight("Amount", viewModel.redactMoney(SarimFormat.formatRs(lot.totalAmount))),
                confirmLabel = "Delete",
                onConfirm = {
                  viewModel.launchSafely(errorTitle = "Delete Purchase Failed", successMessage = "Moved to Recycle Bin") {
                    viewModel.repository.deletePurchaseLot(lot.id)
                  }
                },
              )
            )
          }
        } else if (p.isMaterialSale && !p.materialId.isNullOrBlank()) {
          val distId = p.materialId
          viewModel.showDialog(
            AppDialogRequest(
              title = "Delete Raw Material Sale",
              body = "Delete this Raw Material Sale (Receivable)?\nEntity: ${p.entityOrExpenseName}\nDate: ${SarimFormat.dateInput(p.dateEpoch)}\n\nNote: The sold stock returns to inventory and the buyer's receivable is reversed.\n\nThis cannot be undone.",
              tone = DialogTone.PERMANENT,
              highlight = DialogHighlight("Amount", SarimFormat.formatSignedRs(p.amount, isIn, hideMoney)),
              confirmLabel = "Delete",
              onConfirm = {
                viewModel.launchSafely(errorTitle = "Delete Sale Failed", successMessage = "Moved to Recycle Bin") {
                  viewModel.repository.deleteRawMaterialDistribution(distId)
                }
              },
            )
          )
        } else {
          val blockMsg = SarimLinkEngine.getPaymentTxDeleteBlockReason(
            tx = p,
            allTxs = state.paymentTransactions,
            sales = state.sales,
            settlements = state.settlements,
            factoryBatches = state.factoryBatches,
            productions = state.productionEntries,
          )
          if (blockMsg != null) {
            viewModel.showDialog(AppDialogRequest("Action Not Allowed", blockMsg, tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
          } else {
            val (impactMats, impactOuts) = SarimLinkEngine.describeSupplierLinkImpact(
              tx = p,
              materials = state.rawMaterials,
              lots = state.purchases,
              payments = state.paymentTransactions,
            )
            val impactNotes = buildString {
              if (p.isMaterialSale) {
                append("\n\nNote: The sold stock returns to inventory and the buyer's receivable is reversed.")
              }
              if (p.isPayable && p.type == "PAYMENT_OUT") {
                append("\n\nNote: Supplier payable status will be restored — material purchase reverts to pending payment.")
              }
              if (p.isPayable && p.type == "PAYMENT_IN") {
                val matName = impactMats.joinToString(", ").ifBlank {
                  linkedMatNames.joinToString(", ").ifBlank { "the material" }
                }
                append("\n\nNote: Credit purchase record removed — supplier will be unlinked from $matName.")
                if (impactOuts.isNotEmpty()) {
                  val outSum = viewModel.redactMoney(SarimFormat.formatRs(impactOuts.sumOf { it.amount }))
                  append("\nAlso removes ${impactOuts.size} linked supplier payment(s) totaling $outSum.")
                }
              }
              if (p.addToLedger) {
                append("\nNote: Linked Daily Ledger entry will also be removed.")
              }
            }
            viewModel.showDialog(
              AppDialogRequest(
                title = deleteTitle,
                body = "Delete this $deleteTypeDesc?\nEntity: ${p.entityOrExpenseName}\nDate: ${SarimFormat.dateInput(p.dateEpoch)}$impactNotes\n\nThis cannot be undone.",
                tone = DialogTone.PERMANENT,
                highlight = DialogHighlight("Amount", SarimFormat.formatSignedRs(p.amount, isIn, hideMoney)),
                confirmLabel = "Delete",
                onConfirm = {
                  viewModel.launchSafely(errorTitle = "Delete Payment Failed", successMessage = "Moved to Recycle Bin") {
                    viewModel.repository.deletePaymentTransaction(p.id)
                  }
                },
              )
            )
          }
        }
      },
    )
  }
}

@Composable
private fun HealthLine(
  label: String,
  value: String,
  valueColor: androidx.compose.ui.graphics.Color,
  bold: Boolean = false,
  valueTestTag: String? = null,
) {
  val palette = LocalSarimPalette.current
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = label,
      color = if (bold) palette.textPrimary else palette.textMuted,
      fontSize = 12.5.sp,
      fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
      modifier = Modifier
        .weight(1f)
        .padding(end = 8.dp),
    )
    Text(
      text = value,
      color = valueColor,
      style = TabularNumberStyle.copy(fontSize = 12.5.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold),
      modifier = if (valueTestTag != null) Modifier.testTag(valueTestTag) else Modifier,
    )
  }
}

@Composable
private fun HealthSection(title: String, color: androidx.compose.ui.graphics.Color) {
  Spacer(Modifier.height(4.dp))
  Text(title, color = color, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
  HorizontalDivider(color = color.copy(alpha = 0.25f))
}
