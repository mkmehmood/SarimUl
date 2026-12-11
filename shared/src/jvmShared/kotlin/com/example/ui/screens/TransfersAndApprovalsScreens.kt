package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.ApprovalRequestEntity
import com.example.data.model.ApprovalGroup
import com.example.data.model.ApprovalGrouping
import com.example.data.repository.SarimLinkEngine
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.AppDialogRequest
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel

@Composable
fun StockTransferScreen(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val stores = remember(state.stores) { state.stores.filter { !it.isDeleted } }
  val storeOptions = remember(stores) { listOf("" to "Select Store") + stores.map { it.storeKey to it.name } }

  var fromStoreKey by remember { mutableStateOf("") }
  var toStoreKey by remember { mutableStateOf("") }
  LaunchedEffect(stores) {
    if (fromStoreKey.isNotBlank() && stores.none { it.storeKey == fromStoreKey }) fromStoreKey = ""
    if (toStoreKey.isNotBlank() && stores.none { it.storeKey == toStoreKey }) toStoreKey = ""
  }
  var dateEpoch by remember { mutableLongStateOf(System.currentTimeMillis()) }
  var prevDayRef by remember { mutableLongStateOf(state.currentLocalDayEpoch) }
  LaunchedEffect(state.currentLocalDayEpoch) {
    val newDay = state.currentLocalDayEpoch
    if (newDay != prevDayRef) {
      dateEpoch = SarimLinkEngine.rolloverDateIfUnedited(dateEpoch, prevDayRef, newDay, false)
      prevDayRef = newDay
    }
  }
  var qtyText by remember { mutableStateOf("") }
  var noteText by remember { mutableStateOf("") }

  val fromStore = stores.firstOrNull { it.storeKey == fromStoreKey }
  val toStore = stores.firstOrNull { it.storeKey == toStoreKey }
  val availableAtSource = fromStore?.let { state.snapshot?.storeMetrics?.get(it.storeKey)?.remainingKg ?: 0.0 } ?: 0.0

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    SarimEntryComposerCard(
      badge = "STOCK TRANSFER",
      title = "Move Stock Between Stores",
      subtitle = "Inter-store warehouse inventory allocation",
      accent = palette.cyan,
      icon = SolarIcons.LocalShipping,
      footer = {
        SarimPrimaryButton(
          text = "Transfer Stock",
          icon = SolarIcons.SwapHoriz,
          testTag = "stock_transfer_save_btn",
          onClick = {
            if (fromStore == null || toStore == null) {
              viewModel.showDialog(AppDialogRequest("Select Stores", "Choose both From Store and To Store.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            if (fromStore.storeKey == toStore.storeKey) {
              viewModel.showDialog(AppDialogRequest("Invalid Transfer", "Source and destination store must be different.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            if (SarimFormat.isFutureDate(dateEpoch)) {
              viewModel.showDialog(AppDialogRequest("Invalid Date", "Transfer date cannot be in the future.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            val qty = SarimFormat.parseSafeDouble(qtyText)
            if (qty == null || qty < 0.001 || qty > 1_000_000.0) {
              viewModel.showDialog(AppDialogRequest("Invalid Quantity", "Enter a quantity between 0.001 and 1,000,000 kg.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            if (qty > availableAtSource + 0.0001) {
              viewModel.showDialog(
                AppDialogRequest(
                  title = "Insufficient Stock",
                  body = "${fromStore.name} only has ${SarimFormat.formatKg(availableAtSource)} available.",
                  tone = DialogTone.ERROR,
                  cancelLabel = null,
                )
              )
              return@SarimPrimaryButton
            }
            viewModel.confirmSave(
              "Stock Transfer",
              listOf("From" to fromStore.name, "To" to toStore.name, "Quantity" to SarimFormat.formatKg(qty), "Date" to SarimFormat.formatDate(dateEpoch), "Note" to noteText),
            ) {
              viewModel.launchSafely(
                errorTitle = "Transfer Failed",
                successMessage = "Transferred ${SarimFormat.formatKg(qty)} from ${fromStore.name} to ${toStore.name}",
                onSuccess = {
                  qtyText = ""
                  noteText = ""
                },
              ) {
                viewModel.repository.saveStockTransfer(fromStore, toStore, dateEpoch, qty, noteText)
              }
            }
          },
        )
      },
    ) {
      SarimContextWell(accent = palette.cyan, label = "Store Route") {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
          Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val fromOpts = storeOptions
            SarimPopoverSelector(
              label = "From Store",
              selectedText = fromStore?.name ?: "Select Store",
              options = fromOpts.map { it.second },
              onSelect = { idx, _ -> fromStoreKey = fromOpts.getOrNull(idx)?.first.orEmpty() },
              testTag = "stockTransferFromBtn",
            )
          }
          Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val toOpts = storeOptions
            SarimPopoverSelector(
              label = "To Store",
              selectedText = toStore?.name ?: "Select Store",
              options = toOpts.map { it.second },
              onSelect = { idx, _ -> toStoreKey = toOpts.getOrNull(idx)?.first.orEmpty() },
              testTag = "stockTransferToBtn",
            )
          }
        }
      }

      val availabilityTone = if (fromStore != null && availableAtSource <= 0.0) palette.amber else palette.cyan
      Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = androidx.compose.ui.graphics.lerp(MaterialTheme.colorScheme.surfaceContainerHighest, availabilityTone, 0.08f),
        border = BorderStroke(1.dp, androidx.compose.ui.graphics.lerp(palette.border, availabilityTone, 0.35f)),
      ) {
        Text(
          text = if (fromStore != null) {
            "Available at ${fromStore.name}: ${SarimFormat.formatKg(availableAtSource)}"
          } else {
            "Select a source store to view available stock."
          },
          color = availabilityTone,
          fontSize = 12.5.sp,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp).testTag("stockTransferAvailability"),
        )
      }

      SarimContextWell(label = "Date, Quantity & Notes") {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
          SarimDatePickerField(
            label = "Date",
            dateEpoch = dateEpoch,
            onDateSelected = { dateEpoch = it },
            modifier = Modifier.weight(1f),
            testTag = "stock_transfer_date",
          )
          SarimTextField(
            value = qtyText,
            onValueChange = { qtyText = it },
            label = "Quantity (kg)",
            placeholder = "0.00",
            suffixText = "kg",
            keyboardType = KeyboardType.Decimal,
            modifier = Modifier.weight(1f),
            testTag = "stock_transfer_qty",
          )
        }
        SarimTextField(
          value = noteText,
          onValueChange = { noteText = it },
          label = "Note (optional)",
          placeholder = "e.g. Balancing stock ahead of weekend rush",
          maxLength = 120,
          testTag = "stock_transfer_note",
        )
      }
    }

    SarimSectionHeader(
      title = "Transfer History",
      icon = SolarIcons.History,
      accent = palette.cyan,
      modifier = Modifier.padding(horizontal = 4.dp),
    )
    val transfers = remember(state.stockTransfers) {
        state.stockTransfers.filter { !it.isDeleted }.sortedByDescending { it.dateEpoch }
      }
      AccordionHistoryList(
        records = transfers.map { t ->
          HistoryRecordDisplay(
            item = t,
            dateEpoch = t.dateEpoch,
            title = "${t.fromStoreName} to ${t.toStoreName}",
            subtitle = t.note.ifBlank { "Inter-store transfer" },
            amountText = SarimFormat.formatKg(t.quantityKg),
            amountColor = palette.cyan,
            detailMetrics = listOf(
              "From Store" to t.fromStoreName,
              "To Store" to t.toStoreName,
              "Quantity" to SarimFormat.formatKg(t.quantityKg),
              "Date" to SarimFormat.dateInput(t.dateEpoch),
            ),
            detailNote = if (t.note.isNotBlank()) "Note: ${t.note}" else "",
          )
        },
        yearSummary = { items -> SarimFormat.formatKg(items.sumOf { it.item.quantityKg }) },
        monthSummary = { items -> SarimFormat.formatKg(items.sumOf { it.item.quantityKg }) },
        daySummary = { items -> SarimFormat.formatKg(items.sumOf { it.item.quantityKg }) },
        emptyIcon = SolarIcons.LocalShipping,
        emptySubtitle = "No stock transfers recorded yet.",
        itemKey = { it.id },
        focusRecordKey = state.pendingRecordFocus?.takeIf { it.targetKey == "stock_transfer" }?.recordId,
        onFocusConsumed = { viewModel.consumePendingRecordFocus() },
        actions = HistoryRecordActions<com.example.data.local.StockTransferEntity>(
          deleteLabel = "Delete Transfer",
          onDelete = { t ->
            val blockMsg = SarimLinkEngine.getStockTransferDeleteBlockReason(
              transfer = t,
              production = state.productionEntries,
              sales = state.sales,
              stockTransfers = state.stockTransfers,
              settlements = state.settlements,
            )
            if (blockMsg != null) {
              viewModel.showDialog(AppDialogRequest("Cannot Delete Transfer", blockMsg, tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
            } else {
              viewModel.showDialog(
                AppDialogRequest(
                  title = "Delete Stock Transfer",
                  body = "Reverse ${SarimFormat.formatKg(t.quantityKg)} transfer (${t.fromStoreName} to ${t.toStoreName}) and move to Recycle Bin?",
                  tone = DialogTone.PERMANENT,
                  confirmLabel = "Delete",
                  onConfirm = {
                    viewModel.launchSafely(
                      errorTitle = "Delete Failed",
                      successMessage = "Deleted stock transfer",
                    ) {
                      viewModel.repository.deleteStockTransfer(t.id)
                    }
                  },
                )
              )
            }
          },
        ),
      )
    Spacer(Modifier.height(24.dp))
  }
}

@Composable
fun PaymentTransferScreen(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val entities = remember(state.paymentEntities) { state.paymentEntities.filter { !it.isDeleted && !it.isExpenseEntity } }
  val entityOptions = remember(entities) { entities.map { SarimDropdownOption(id = it.id, label = it.name) } }

  var editingTransferId by remember { mutableStateOf<String?>(null) }
  var fromQuery by remember { mutableStateOf("") }
  var fromEntityId by remember { mutableStateOf<String?>(null) }
  var toQuery by remember { mutableStateOf("") }
  var toEntityId by remember { mutableStateOf<String?>(null) }
  var dateEpoch by remember { mutableLongStateOf(System.currentTimeMillis()) }
  var prevDayRef by remember { mutableLongStateOf(state.currentLocalDayEpoch) }
  var amountText by remember { mutableStateOf("") }
  var noteText by remember { mutableStateOf("") }
  var photoUris by remember { mutableStateOf<List<String>>(emptyList()) }
  val scrollState = rememberScrollState()

  val editingOriginal = editingTransferId?.let { id ->
    state.paymentTransfers.firstOrNull { !it.isDeleted && it.id == id }
  }

  LaunchedEffect(state.currentLocalDayEpoch) {
    val newDay = state.currentLocalDayEpoch
    if (newDay != prevDayRef) {
      dateEpoch = SarimLinkEngine.rolloverDateIfUnedited(dateEpoch, prevDayRef, newDay, editingTransferId != null)
      prevDayRef = newDay
    }
  }

  fun resetForm() {
    editingTransferId = null
    fromQuery = ""
    fromEntityId = null
    toQuery = ""
    toEntityId = null
    dateEpoch = System.currentTimeMillis()
    amountText = ""
    noteText = ""
    photoUris = emptyList()
  }

  fun startEditTransfer(t: com.example.data.local.PaymentTransferEntity) {
    if (com.example.data.backup.YearCloseMerge.isMergedId(t.id) ||
      com.example.data.backup.YearCloseMerge.isMergedId(t.outDocId) ||
      com.example.data.backup.YearCloseMerge.isMergedId(t.inDocId)
    ) {
      viewModel.showDialog(AppDialogRequest("Action Not Allowed", "This transfer cannot be edited.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
      return
    }
    editingTransferId = t.id
    fromEntityId = t.fromEntityId
    fromQuery = t.fromEntityName
    toEntityId = t.toEntityId
    toQuery = t.toEntityName
    dateEpoch = t.dateEpoch
    amountText = t.amount.toString()
    noteText = t.note
    photoUris = if (t.photoUri.isNotBlank()) listOf(t.photoUri) else emptyList()
  }

  LaunchedEffect(state.pendingTransferEditId) {
    val targetId = state.pendingTransferEditId ?: return@LaunchedEffect
    viewModel.consumeTransferEditRequest()
    val tr = state.paymentTransfers.firstOrNull { !it.isDeleted && it.id == targetId }
    if (tr == null) {
      viewModel.postStatus("This transfer cannot be edited.")
    } else {
      startEditTransfer(tr)
      scrollState.animateScrollTo(0)
    }
  }

  val fromEntity = remember(fromEntityId, fromQuery, entities) {
    fromEntityId?.let { id -> entities.firstOrNull { it.id == id } }
      ?: entities.firstOrNull { it.name.equals(fromQuery.trim(), ignoreCase = true) }
  }
  val toEntity = remember(toEntityId, toQuery, entities) {
    toEntityId?.let { id -> entities.firstOrNull { it.id == id } }
      ?: entities.firstOrNull { it.name.equals(toQuery.trim(), ignoreCase = true) }
  }
  val effectiveFromBalance = fromEntity?.let { ent ->
    ent.currentBalance +
      (if (editingOriginal != null && ent.id == editingOriginal.fromEntityId) editingOriginal.amount else 0.0) -
      (if (editingOriginal != null && ent.id == editingOriginal.toEntityId) editingOriginal.amount else 0.0)
  } ?: 0.0

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(scrollState)
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    SarimEntryComposerCard(
      badge = "BALANCE TRANSFER",
      title = if (editingTransferId == null) "Move Balance Between Entities" else "Edit Balance Transfer",
      subtitle = "Atomic transfer across counterparty accounts",
      accent = palette.purple,
      icon = SolarIcons.CurrencyExchange,
      isEditing = editingTransferId != null,
      headerTrailing = {
        TextButton(
          onClick = {
            if (editingTransferId != null) {
              val hasEdits = editingOriginal == null ||
                fromEntity?.id != editingOriginal.fromEntityId ||
                toEntity?.id != editingOriginal.toEntityId ||
                (SarimFormat.parseSafeDouble(amountText) ?: 0.0) != editingOriginal.amount ||
                noteText.trim() != editingOriginal.note ||
                SarimFormat.dateInput(dateEpoch) != SarimFormat.dateInput(editingOriginal.dateEpoch) ||
                (photoUris.firstOrNull() ?: "") != editingOriginal.photoUri
              viewModel.requestCancelEdit(hasEdits) { resetForm() }
            } else {
              resetForm()
            }
          },
          modifier = Modifier.testTag("payment_transfer_clear_cancel_btn"),
        ) {
          Text(if (editingTransferId == null) "Clear" else "Cancel Edit", color = if (editingTransferId == null) palette.cyan else palette.amber)
        }
      },
      footer = {
        SarimPrimaryButton(
          text = if (editingTransferId == null) "Transfer Payment" else "Update Transfer",
          icon = SolarIcons.SwapHoriz,
          testTag = "payment_transfer_save_btn",
          onClick = {
            if (fromEntity == null || toEntity == null) {
              viewModel.showDialog(AppDialogRequest("Select Entities", "Pick valid From Entity and To Entity records.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            if (fromEntity.id == toEntity.id) {
              viewModel.showDialog(AppDialogRequest("Invalid Transfer", "Source and destination entities must differ.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            if (SarimFormat.isFutureDate(dateEpoch)) {
              viewModel.showDialog(AppDialogRequest("Invalid Date", "Future dates are not allowed.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            val amt = SarimFormat.parseSafeDouble(amountText)
            if (amt == null || amt <= 0.0) {
              viewModel.showDialog(AppDialogRequest("Invalid Amount", "Enter a positive transfer amount.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            if (effectiveFromBalance + 0.004 < amt) {
              viewModel.showDialog(
                AppDialogRequest(
                  title = "Insufficient Entity Balance",
                  body = "${fromEntity.name} has ${SarimFormat.formatRs(effectiveFromBalance.coerceAtLeast(0.0), privacyHidden = state.hideMoneyFigures)}, which is less than ${SarimFormat.formatRs(amt, privacyHidden = state.hideMoneyFigures)}.",
                  tone = DialogTone.ERROR,
                  cancelLabel = null,
                )
              )
              return@SarimPrimaryButton
            }
            val currentEditId = editingTransferId
            if (currentEditId != null) {
              val availCash = SarimLinkEngine.computeCashInHandBreakdown(
                sales = state.sales,
                settlements = state.settlements,
                payments = state.paymentTransactions,
                factoryBatches = state.factoryBatches,
                productions = state.productionEntries,
                expenses = state.expenses,
              ).netCash
              if (availCash < -0.01) {
                viewModel.showDialog(
                  AppDialogRequest(
                    title = "Cash Position Negative",
                    body = "Cash position is negative; fix that before editing transfers.",
                    tone = DialogTone.WARNING,
                    confirmLabel = "OK",
                    cancelLabel = null,
                  )
                )
                return@SarimPrimaryButton
              }
            }
            viewModel.confirmSave(
              "Transfer",
              listOf(
                "From" to fromEntity.name,
                "To" to toEntity.name,
                "Amount" to SarimFormat.formatRs(amt, privacyHidden = state.hideMoneyFigures),
                "Date" to SarimFormat.formatDate(dateEpoch),
                "Note" to noteText,
              ),
              isUpdate = currentEditId != null,
            ) {
              viewModel.launchSafely(
                errorTitle = "Transfer Failed",
                successMessage = if (currentEditId != null) {
                  "Updated transfer: ${fromEntity.name} to ${toEntity.name}"
                } else {
                  "Transferred ${SarimFormat.formatRs(amt)} to ${toEntity.name}"
                },
                onSuccess = {
                  if (currentEditId != null) {
                    resetForm()
                  } else {
                    amountText = ""
                    noteText = ""
                    photoUris = emptyList()
                  }
                },
              ) {
                viewModel.repository.savePaymentTransfer(
                  from = fromEntity,
                  to = toEntity,
                  dateEpoch = dateEpoch,
                  amount = amt,
                  note = noteText,
                  photoUri = photoUris.firstOrNull().orEmpty(),
                  editingId = currentEditId,
                )
              }
            }
          },
        )
      },
    ) {
      SarimContextWell(accent = palette.purple, label = "Transfer Route") {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
          Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SarimIdSearchFieldWithDropdown(
              value = fromQuery,
              selectedId = fromEntityId,
              onValueChange = { typed ->
                fromQuery = typed
                val matched = fromEntityId?.let { id -> entities.firstOrNull { it.id == id } }
                if (matched == null || !matched.name.equals(typed.trim(), ignoreCase = true)) {
                  fromEntityId = null
                }
              },
              label = "From Entity",
              placeholder = "Search entity...",
              options = entityOptions,
              onOptionSelected = { opt ->
                fromEntityId = opt.id
                fromQuery = opt.label
              },
              testTag = "payment_transfer_from_search",
            )
          }
          Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SarimIdSearchFieldWithDropdown(
              value = toQuery,
              selectedId = toEntityId,
              onValueChange = { typed ->
                toQuery = typed
                val matched = toEntityId?.let { id -> entities.firstOrNull { it.id == id } }
                if (matched == null || !matched.name.equals(typed.trim(), ignoreCase = true)) {
                  toEntityId = null
                }
              },
              label = "To Entity",
              placeholder = "Search entity...",
              options = entityOptions,
              onOptionSelected = { opt ->
                toEntityId = opt.id
                toQuery = opt.label
              },
              testTag = "payment_transfer_to_search",
            )
          }
        }
      }

      if (fromEntity != null) {
        SarimInlineBalanceDeck(
          leftLabel = "${fromEntity.name} Available",
          leftValue = "Balance: ${SarimFormat.formatRs(effectiveFromBalance, privacyHidden = state.hideMoneyFigures)}",
          leftColor = if (effectiveFromBalance > 0) palette.green else palette.amber,
          rightLabel = toEntity?.let { "${it.name} Balance" },
          rightValue = toEntity?.let { SarimFormat.formatRs(it.currentBalance, privacyHidden = state.hideMoneyFigures) },
          rightColor = palette.purple,
          accent = palette.purple,
        )
      }

      SarimContextWell(label = "Date, Amount & Attachment") {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
          SarimDatePickerField(
            label = "Date",
            dateEpoch = dateEpoch,
            onDateSelected = { dateEpoch = it },
            modifier = Modifier.weight(1f),
            testTag = "payment_transfer_date",
          )
          SarimTextField(
            value = amountText,
            onValueChange = { amountText = it },
            label = "Amount",
            placeholder = "0.00",
            prefixText = "Rs",
            keyboardType = KeyboardType.Decimal,
            modifier = Modifier.weight(1f),
            testTag = "payment_transfer_amount",
          )
        }

        SarimTextField(
          value = noteText,
          onValueChange = { noteText = it },
          label = "Note (optional)",
          placeholder = "e.g. Settling shared supplier bill",
          maxLength = 120,
          testTag = "payment_transfer_note",
        )

        PhotoAttachmentBar(
          photoUris = photoUris,
          onAddUris = { if (it.isNotEmpty()) photoUris = listOf(it.last()) },
          onClearAll = { photoUris = emptyList() },
          onViewPhotos = { idx -> viewModel.openPhotoViewer(photoUris, idx) },
          onError = { msg -> viewModel.postStatus(msg) },
        )
      }
    }

    SarimSectionHeader(
      title = "Transfer History",
      icon = SolarIcons.History,
      accent = palette.purple,
      modifier = Modifier.padding(horizontal = 4.dp),
    )
    val list = remember(state.paymentTransfers) {
        state.paymentTransfers.filter { !it.isDeleted }.sortedByDescending { it.dateEpoch }
      }
      AccordionHistoryList(
        records = list.map { t ->
          HistoryRecordDisplay(
            item = t,
            dateEpoch = t.dateEpoch,
            title = "${t.fromEntityName} to ${t.toEntityName}",
            subtitle = t.note.ifBlank { "Balance transfer" },
            amountText = SarimFormat.formatRs(t.amount, privacyHidden = state.hideMoneyFigures),
            amountColor = palette.purple,
            detailMetrics = listOf(
              "From Entity" to t.fromEntityName,
              "To Entity" to t.toEntityName,
              "Amount" to SarimFormat.formatRs(t.amount, privacyHidden = state.hideMoneyFigures),
              "Date" to SarimFormat.dateInput(t.dateEpoch),
            ),
            detailNote = if (t.note.isNotBlank()) "Note: ${t.note}" else "",
          )
        },
        yearSummary = { items -> SarimFormat.formatRs(items.sumOf { it.item.amount }, privacyHidden = state.hideMoneyFigures) },
        monthSummary = { items -> SarimFormat.formatRs(items.sumOf { it.item.amount }, privacyHidden = state.hideMoneyFigures) },
        daySummary = { items -> SarimFormat.formatRs(items.sumOf { it.item.amount }, privacyHidden = state.hideMoneyFigures) },
        emptyIcon = SolarIcons.CurrencyExchange,
        emptySubtitle = "No payment transfers recorded yet.",
        itemKey = { it.id },
        focusRecordKey = state.pendingRecordFocus?.takeIf { it.targetKey == "payment_transfer" }?.recordId,
        onFocusConsumed = { viewModel.consumePendingRecordFocus() },
        actions = HistoryRecordActions<com.example.data.local.PaymentTransferEntity>(
          editLabel = "Edit Transfer",
          onEdit = { t ->
            startEditTransfer(t)
          },
          deleteLabel = "Delete Transfer",
          onDelete = { t ->
            val blockMsg = SarimLinkEngine.getPaymentTransferDeleteBlockReason(
              transfer = t,
              fromEntity = entities.firstOrNull { it.id == t.fromEntityId },
              toEntity = entities.firstOrNull { it.id == t.toEntityId },
            )
            if (blockMsg != null) {
              viewModel.showDialog(AppDialogRequest("Cannot Delete Transfer", blockMsg, tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
            } else {
              viewModel.showDialog(
                AppDialogRequest(
                  title = "Delete Payment Transfer",
                  body = "Reverse ${SarimFormat.formatRs(t.amount)} transfer (${t.fromEntityName} to ${t.toEntityName}) and move to Recycle Bin?",
                  tone = DialogTone.PERMANENT,
                  confirmLabel = "Delete",
                  onConfirm = {
                    viewModel.launchSafely(
                      errorTitle = "Delete Failed",
                      successMessage = "Deleted payment transfer",
                    ) {
                      viewModel.repository.deletePaymentTransfer(t.id)
                      if (editingTransferId == t.id) resetForm()
                    }
                  },
                )
              )
            }
          },
        ),
      )
    Spacer(Modifier.height(24.dp))
  }
}

@Composable
fun ApprovalsScreen(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val pending = remember(state.approvals) { state.approvals.filter { it.status == "PENDING" }.sortedByDescending { it.createdAt } }

  var searchQuery by remember { mutableStateOf("") }
  var selectedType by remember { mutableStateOf("All") }
  var selectedPerson by remember { mutableStateOf("All") }

  val categories = listOf("All", "Sales", "Payments", "Expenses", "Production", "Factory", "Stock", "Customers", "Other")
  val people = remember(pending) { listOf("All") + pending.map { it.submittedBy }.distinct() }

  val filtered = remember(pending, searchQuery, selectedType, selectedPerson) {
    val q = searchQuery.trim().lowercase()
    pending.filter { req ->
      val typeOk = selectedType == "All" || req.category.equals(selectedType, ignoreCase = true)
      val personOk = selectedPerson == "All" || req.submittedBy.equals(selectedPerson, ignoreCase = true)
      val qOk = q.isEmpty() || req.submittedBy.lowercase().contains(q) || req.targetSummary.lowercase().contains(q) || req.amount.toString().contains(q)
      typeOk && personOk && qOk
    }
  }

  val storeNames = remember(state.stores) { state.stores.associate { it.storeKey to it.name } }
  val groups = remember(filtered) { ApprovalGrouping.groupPending(filtered) }
  val rows = remember(groups, storeNames, state.hideMoneyFigures) {
    groups.map { ApprovalGrouping.toRowDisplay(it, storeNames, state.hideMoneyFigures) }
  }
  val buckets = remember(rows) { ApprovalGrouping.bucketByDay(rows) }
  var inspectedGroup by remember { mutableStateOf<ApprovalGroup?>(null) }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    SarimEntryComposerCard(
      badge = if (pending.isEmpty()) "APPROVAL QUEUE" else "${groups.size} PENDING",
      title = if (pending.isEmpty()) "All Caught Up" else "Staff Approval Queue",
      subtitle = if (pending.isEmpty()) "No staff requests waiting for review" else "Inspect requests before committing to shared books",
      accent = if (pending.isEmpty()) palette.green else palette.amber,
      icon = SolarIcons.FactCheck,
    ) {
      if (pending.isEmpty()) {
        SarimContextWell(accent = palette.green) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SarimChip("All caught up", palette.green)
            Text("No staff requests waiting for approval.", color = palette.textMuted, fontSize = 13.sp)
          }
        }
      } else {
        SarimContextWell(label = "Filter & Bulk Actions") {
          SarimTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = "",
            placeholder = "Search by name, item or amount",
            leadingIcon = SolarIcons.Search,
            testTag = "approvals_search",
          )

          Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            categories.forEach { cat ->
              val count = if (cat == "All") pending.size else pending.count { it.category.equals(cat, ignoreCase = true) }
              if (cat == "All" || count > 0) {
                FilterChip(
                  selected = selectedType == cat,
                  onClick = { selectedType = cat },
                  label = { Text("$cat ($count)") },
                  modifier = Modifier.minimumInteractiveComponentSize(),
                )
              }
            }
          }

          if (people.size > 2) {
            Row(
              modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              people.forEach { person ->
                FilterChip(
                  selected = selectedPerson == person,
                  onClick = { selectedPerson = person },
                  label = { Text(person) },
                  modifier = Modifier.minimumInteractiveComponentSize(),
                )
              }
            }
          }

          if (groups.isNotEmpty()) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              SarimSecondaryButton(
                text = "Approve all (${groups.size})",
                icon = SolarIcons.Check,
                modifier = Modifier.weight(1f),
                onClick = {
                  if (!state.isOnline) {
                    viewModel.showDialog(AppDialogRequest("No Internet", "Approvals require an active internet connection so every device stays in sync.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                    return@SarimSecondaryButton
                  }
                  val prompt = ApprovalGrouping.buildBulkPrompt(
                    approve = true,
                    groups = groups,
                    storeNames = storeNames,
                    hideMoney = state.hideMoneyFigures,
                  )
                  viewModel.showDialog(
                    AppDialogRequest(
                      title = prompt.title,
                      body = prompt.body,
                      tone = DialogTone.CONFIRM,
                      confirmLabel = prompt.confirmLabel,
                      onConfirm = {
                        viewModel.launchSafely(
                          errorTitle = "Approve All Failed",
                          successMessage = "Approved ${prompt.members.size} record(s)",
                        ) {
                          viewModel.resolveApprovals(prompt.members, approved = true)
                        }
                      },
                    )
                  )
                },
              )
              SarimDangerButton(
                text = "Discard all (${groups.size})",
                icon = SolarIcons.Close,
                modifier = Modifier.weight(1f),
                onClick = {
                  if (!state.isOnline) {
                    viewModel.showDialog(AppDialogRequest("No Internet", "Approvals require an active internet connection so every device stays in sync.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                    return@SarimDangerButton
                  }
                  val prompt = ApprovalGrouping.buildBulkPrompt(
                    approve = false,
                    groups = groups,
                    storeNames = storeNames,
                    hideMoney = state.hideMoneyFigures,
                  )
                  viewModel.showDialog(
                    AppDialogRequest(
                      title = prompt.title,
                      body = prompt.body,
                      tone = DialogTone.PERMANENT,
                      confirmLabel = prompt.confirmLabel,
                      onConfirm = {
                        viewModel.launchSafely(
                          errorTitle = "Discard All Failed",
                          successMessage = "Discarded ${prompt.members.size} record(s)",
                        ) {
                          viewModel.resolveApprovals(prompt.members, approved = false)
                        }
                      },
                    )
                  )
                },
              )
            }
          }
        }

        if (buckets.isEmpty()) {
          Text("No matches. Nothing matches your search or filter.", color = palette.textMuted, fontSize = 12.5.sp)
        } else {
          buckets.forEachIndexed { bucketIdx, bucket ->
            if (bucketIdx > 0) Spacer(Modifier.height(4.dp))
            Row(
              modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              SarimChip("${bucket.dayNumber} ${bucket.weekday}", palette.cyan)
              Text(
                bucket.submittersText,
                color = palette.textMuted,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
              )
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
              bucket.rows.forEach { row ->
                key(row.group.id) {
                  val ticketBorderColor = if (row.actionBadge == "Delete") palette.red.copy(alpha = 0.35f) else palette.border.copy(alpha = 0.85f)
                  Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, ticketBorderColor),
                  ) {
                    Column(
                      modifier = Modifier
                        .fillMaxWidth()
                        .clickable { inspectedGroup = row.group }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                      verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                      Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                      ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(row.title, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            if (row.actionBadge.isNotEmpty()) {
                              SarimChip(row.actionBadge, if (row.actionBadge == "Delete") palette.red else palette.cyan)
                            }
                          }
                          if (row.subtitle.isNotBlank()) {
                            Text(row.subtitle, color = palette.textMuted, fontSize = 12.sp)
                          }
                          if (row.byline.isNotBlank()) {
                            Text(row.byline, color = palette.textMuted.copy(alpha = 0.8f), fontSize = 11.sp)
                          }
                        }
                        if (row.amountText.isNotBlank()) {
                          val amtColor = when {
                            row.isMoneyIn -> palette.green
                            row.isCredit -> palette.amber
                            else -> palette.textPrimary
                          }
                          Text(
                            row.amountText,
                            color = amtColor,
                            style = TabularNumberStyle.copy(fontSize = 14.5.sp, fontWeight = FontWeight.ExtraBold),
                          )
                        }
                      }
                      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SarimSecondaryButton(
                          text = "Approve",
                          icon = SolarIcons.Check,
                          modifier = Modifier.weight(1f),
                          onClick = {
                            if (!state.isOnline) {
                              viewModel.showDialog(AppDialogRequest("No Internet", "Approvals require an active internet connection so every device stays in sync.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                              return@SarimSecondaryButton
                            }
                            viewModel.launchSafely(
                              errorTitle = "Approval Failed",
                              successMessage = "Approved",
                            ) {
                              viewModel.resolveApprovals(row.group.members, approved = true)
                            }
                          },
                        )
                        SarimDangerButton(
                          text = "Discard",
                          icon = SolarIcons.Close,
                          modifier = Modifier.weight(1f),
                          onClick = {
                            if (!state.isOnline) {
                              viewModel.showDialog(AppDialogRequest("No Internet", "Approvals require an active internet connection so every device stays in sync.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                              return@SarimDangerButton
                            }
                            viewModel.showDialog(
                              AppDialogRequest(
                                title = "Discard Request?",
                                body = "Discard ${row.title} (${row.subtitle}) from ${row.submitter}?",
                                tone = DialogTone.PERMANENT,
                                confirmLabel = "Discard",
                                onConfirm = {
                                  viewModel.launchSafely(
                                    errorTitle = "Discard Failed",
                                    successMessage = "Discarded by admin",
                                  ) {
                                    viewModel.resolveApprovals(row.group.members, approved = false)
                                  }
                                },
                              )
                            )
                          },
                        )
                      }
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
    Spacer(Modifier.height(24.dp))
  }

  inspectedGroup?.let { group ->
    val sheet = remember(group, storeNames, state.hideMoneyFigures) {
      ApprovalGrouping.buildSheetModel(group, storeNames, state.hideMoneyFigures)
    }
    SarimGlassDialogShell(
      tone = if (group.main.action == "delete") DialogTone.PERMANENT else DialogTone.CONFIRM,
      icon = SolarIcons.FactCheck,
      title = sheet.title,
      chipLabel = sheet.stripLabel,
      subtitle = sheet.typeLine.takeIf { it.isNotBlank() },
      containerTestTag = "approval_detail_sheet",
      onDismiss = { inspectedGroup = null },
      footerContent = {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          SarimDangerButton(
            text = "Discard",
            icon = SolarIcons.Close,
            modifier = Modifier.weight(1f),
            onClick = {
              if (!state.isOnline) {
                viewModel.showDialog(AppDialogRequest("No Internet", "Approvals require an active internet connection so every device stays in sync.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                return@SarimDangerButton
              }
              inspectedGroup = null
              viewModel.launchSafely(errorTitle = "Discard Failed", successMessage = "Discarded by admin") {
                viewModel.resolveApprovals(sheet.group.members, approved = false)
              }
            },
          )
          SarimPrimaryButton(
            text = "Approve",
            icon = SolarIcons.Check,
            modifier = Modifier.weight(1.3f),
            onClick = {
              if (!state.isOnline) {
                viewModel.showDialog(AppDialogRequest("No Internet", "Approvals require an active internet connection so every device stays in sync.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                return@SarimPrimaryButton
              }
              inspectedGroup = null
              viewModel.launchSafely(errorTitle = "Approval Failed", successMessage = "Approved") {
                viewModel.resolveApprovals(sheet.group.members, approved = true)
              }
            },
          )
        }
      },
      bodyContent = {
        if (sheet.amountText.isNotBlank()) {
          Text(
            sheet.amountText,
            color = if (sheet.isMoneyIn) palette.green else palette.amber,
            style = TabularNumberStyle.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold),
          )
          Spacer(Modifier.height(8.dp))
        }
        sheet.lines.forEach { line ->
          Text(line, color = palette.textPrimary, fontSize = 13.sp, lineHeight = 19.sp)
        }
        if (sheet.sectionTitle.isNotBlank() && sheet.sectionLines.isNotEmpty()) {
          Spacer(Modifier.height(10.dp))
          Text(sheet.sectionTitle, color = palette.cyan, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
          Spacer(Modifier.height(4.dp))
          sheet.sectionLines.forEach { line ->
            Text("• $line", color = palette.textMuted, fontSize = 12.sp)
          }
        }
        Spacer(Modifier.height(10.dp))
        SarimCallout(
          text = "${sheet.stripText}\n${sheet.note}",
          toneColor = palette.amber,
        )
      },
    )
  }
}
