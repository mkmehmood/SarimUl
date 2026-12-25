package com.example.ui.screens

import com.example.platform.epochMillis

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.codec.JsonCodecs
import com.example.data.local.RawMaterialDistributionEntity
import com.example.data.local.RawMaterialPurchaseEntity
import com.example.data.repository.SarimLinkEngine
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.ui.theme.SarimLayout
import com.example.ui.theme.SarimShapes
import com.example.util.feedback.AppDialogRequest
import com.example.util.feedback.DialogChoice
import com.example.util.feedback.DialogTone
import com.example.util.format.PhoneNumbers
import com.example.util.format.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.launch
import com.example.ui.components.dialogs.*
import com.example.ui.components.ledger.*
import com.example.ui.components.platform.*

@Composable
fun AddEntityScreen(
  entityId: String?,
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val editingEntity = remember(entityId, state.paymentEntities) {
    entityId?.let { id -> state.paymentEntities.firstOrNull { !it.isDeleted && it.id == id } }
  }

  var hydratedEntityId by remember(entityId) { mutableStateOf<String?>(editingEntity?.id) }
  var initialEntity by remember(entityId) { mutableStateOf(editingEntity) }
  var photoUris by remember(entityId) {
    mutableStateOf(listOfNotNull(editingEntity?.photoUri?.takeIf { it.isNotBlank() }))
  }
  var name by remember(entityId) { mutableStateOf(editingEntity?.name ?: "") }
  var phone by remember(entityId) { mutableStateOf(editingEntity?.phone ?: "") }
  var wallet by remember(entityId) { mutableStateOf(editingEntity?.wallet ?: "") }
  var ledgerPage by remember(entityId) { mutableStateOf(editingEntity?.ledgerPage ?: "") }
  // CREDIT = we owe them (Payable), DEBIT = they owe us (Receivable).
  val openingOptions = listOf("CREDIT", "DEBIT")
  var openingType by remember(entityId) {
    mutableStateOf(if (editingEntity?.openingType == "DEBIT") "DEBIT" else "CREDIT")
  }
  var openingAmountText by remember(entityId) {
    mutableStateOf(editingEntity?.openingAmount?.takeIf { it > 0.0 }?.toString() ?: "")
  }
  LaunchedEffect(entityId, editingEntity?.id) {
    val loaded = editingEntity ?: return@LaunchedEffect
    if (hydratedEntityId != loaded.id) {
      hydratedEntityId = loaded.id
      initialEntity = loaded
      photoUris = listOfNotNull(loaded.photoUri.takeIf { it.isNotBlank() })
      name = loaded.name
      phone = loaded.phone
      wallet = loaded.wallet
      ledgerPage = loaded.ledgerPage
      openingType = if (loaded.openingType == "DEBIT") "DEBIT" else "CREDIT"
      openingAmountText = loaded.openingAmount.takeIf { it > 0.0 }?.toString() ?: ""
    }
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    // Consolidated Identity + Contact & payment + Account card
    SarimCard {
      SarimSectionHeader(
        title = "Identity",
        icon = SolarIcons.PersonAdd,
        accent = palette.green,
        uppercase = true,
      )
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        val currentPhoto = photoUris.firstOrNull()
        Box(
          modifier = Modifier
            .size(68.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .testTag("entity_photo_preview")
            .clickable {
              if (!currentPhoto.isNullOrBlank()) viewModel.openPhotoViewer(listOf(currentPhoto), 0)
            },
          contentAlignment = Alignment.Center,
        ) {
          if (!currentPhoto.isNullOrBlank()) {
            val photoRenderer = LocalSarimPhotoRenderer.current
            val photoModel = photoRenderer?.rememberModel(currentPhoto.orEmpty(), 1024)
            if (photoRenderer != null && photoModel != null) {
              photoRenderer.Image(photoModel, "Entity photo", Modifier.fillMaxSize())
            } else {
              Text(SarimFormat.initials(name.ifBlank { "EN" }), color = palette.green, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            }
          } else {
            Text(SarimFormat.initials(name.ifBlank { "EN" }), color = palette.green, fontWeight = FontWeight.Bold, fontSize = 20.sp)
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
        label = "Entity Name",
        placeholder = "Name",
        maxLength = 80,
        testTag = "entityName",
      )

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

      SarimSectionHeader(
        title = "Contact and payment details",
        icon = SolarIcons.ContactPhone,
        accent = palette.cyan,
        uppercase = true,
      )
      MultiPhoneField(
        value = phone,
        onValueChange = { phone = it },
        label = "Phone number",
        testTagPrefix = "entityPhone",
      )
      SarimTextField(
        value = wallet,
        onValueChange = { wallet = it },
        label = "Wallet / account details",
        placeholder = "JazzCash, Easypaisa or bank account",
        maxLength = 120,
        testTag = "entityWallet",
      )
      SarimTextField(
        value = ledgerPage,
        onValueChange = { ledgerPage = it },
        label = "Manual ledger book page",
        placeholder = "e.g. 45",
        maxLength = 12,
        testTag = "entityLedgerPage",
      )
      Text("Shown as a small badge on the entity's photo.", color = palette.textMuted, fontSize = 11.5.sp)

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

      SarimSectionHeader(
        title = "Account",
        icon = SolarIcons.AccountBalanceWallet,
        accent = palette.amber,
        uppercase = true,
      )
      SarimToggleGroup(
        options = openingOptions,
        selected = openingType,
        labelOf = { if (it == "CREDIT") "Payable" else "Receivable" },
        onSelect = { openingType = it },
        testTagPrefix = "entityOpeningType",
      )
      SarimTextField(
        value = openingAmountText,
        onValueChange = { openingAmountText = it },
        label = "Old balance",
        placeholder = "0.00",
        keyboardType = KeyboardType.Decimal,
        testTag = "entityOpeningAmount",
      )
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      if (editingEntity != null) {
        SarimDangerButton(
          text = "Delete",
          icon = SolarIcons.DeleteOutline,
          modifier = Modifier.weight(1f),
          onClick = {
            val blockReason = SarimLinkEngine.getEntityDeleteBlockReason(
              entity = editingEntity,
              allTxs = state.paymentTransactions,
              sales = state.sales,
              settlements = state.settlements,
              factoryBatches = state.factoryBatches,
              productions = state.productionEntries,
            )
            if (blockReason != null) {
              viewModel.showDialog(
                AppDialogRequest(
                  title = "Cannot Delete Entity",
                  body = blockReason,
                  tone = DialogTone.ERROR,
                  confirmLabel = "OK",
                  cancelLabel = null,
                )
              )
              return@SarimDangerButton
            }
            val linkedCount = state.paymentTransactions.count { !it.isDeleted && it.entityId == editingEntity.id && !SarimLinkEngine.isOpeningRow(it) }
            val balNote = if (kotlin.math.abs(editingEntity.currentBalance) > 0.01) {
              val kind = if (editingEntity.currentBalance >= 0) "Payable" else "Receivable"
              "\nBalance ($kind): ${viewModel.redactMoney(SarimFormat.formatRs(kotlin.math.abs(editingEntity.currentBalance)))}"
            } else ""
            val txNote = if (linkedCount > 0) "\nLinked transactions: $linkedCount" else ""
            viewModel.showDialog(
              AppDialogRequest(
                title = "Delete Entity",
                body = "Move ${editingEntity.name} to Recycle Bin?$balNote$txNote",
                tone = DialogTone.PERMANENT,
                confirmLabel = "Delete",
                onConfirm = {
                  viewModel.launchSafely(
                    errorTitle = "Delete Failed",
                    successMessage = "Deleted ${editingEntity.name}",
                    onSuccess = { viewModel.closeStandalone() },
                  ) {
                    viewModel.repository.deletePaymentEntity(editingEntity.id)
                  }
                },
              )
            )
          },
        )
      }
      SarimPrimaryButton(
        text = if (editingEntity == null) "Save Entity" else "Update Entity",
        icon = if (editingEntity == null) SolarIcons.PersonAdd else SolarIcons.Save,
        modifier = Modifier.weight(1f),
        testTag = "save_entity_btn",
        onClick = {
          val base = initialEntity ?: editingEntity
          val clean = name.trim()
          if (clean.isEmpty()) {
            viewModel.showDialog(AppDialogRequest("Name Required", "Enter an entity name.", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }

          if (base == null) {
            val normalizedNew = clean.replace(" ", "").lowercase()
            val duplicate = state.paymentEntities.any {
              !it.isDeleted && it.name.replace(" ", "").lowercase() == normalizedNew
            }
            if (duplicate) {
              viewModel.showDialog(AppDialogRequest("Duplicate Entity", "An entity named '$clean' already exists.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            val cleanPhone = PhoneNumbers.join(PhoneNumbers.split(phone))
            if (cleanPhone.isNotBlank() && !SarimFormat.isValidPhone(cleanPhone)) {
              viewModel.showDialog(AppDialogRequest("Invalid Phone", "Phone number must have 7 to 15 digits.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            val openAmt = if (openingAmountText.isBlank()) 0.0 else SarimFormat.parseSafeDouble(openingAmountText)
            if (openAmt == null || openAmt < 0.0) {
              viewModel.showDialog(AppDialogRequest("Invalid Amount", "Enter a valid non-negative opening amount.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
            viewModel.confirmSave(
              "Entity",
              listOf(
                "Name" to clean,
                "Phone" to cleanPhone,
                "Wallet" to wallet.trim(),
                "Old Balance" to "${if (openingType == "CREDIT") "Payable" else "Receivable"} ${viewModel.redactMoney(SarimFormat.formatRs(openAmt))}",
                "Ledger Page" to ledgerPage.trim(),
              ),
              isUpdate = false,
            ) {
              viewModel.launchSafely(
                errorTitle = "Save Entity Failed",
                successMessage = "Entity saved",
                onSuccess = { viewModel.closeStandalone() },
              ) {
                viewModel.repository.savePaymentEntity(
                  editingId = null,
                  name = clean,
                  phone = cleanPhone,
                  wallet = wallet.trim(),
                  ledgerPage = ledgerPage.trim(),
                  openingType = openingType,
                  openingAmount = openAmt,
                  photoUri = photoUris.firstOrNull().orEmpty(),
                  actor = state.signedInDisplayName.ifBlank { "Admin" },
                )
              }
            }
            return@SarimPrimaryButton
          }

          val cleanPhone = PhoneNumbers.join(PhoneNumbers.split(phone))
          val cleanWallet = wallet.trim()
          val cleanLedger = ledgerPage.trim().take(12)
          val cleanOpeningAmountText = openingAmountText.trim()
          val cleanPhoto = photoUris.firstOrNull()?.trim().orEmpty()

          val nameChanged = clean != base.name.trim()
          val phoneChanged = cleanPhone != base.phone.trim()
          val walletChanged = cleanWallet != base.wallet.trim()
          val ledgerPageChanged = cleanLedger != base.ledgerPage.trim()
          val baseOpeningType = if (base.openingType == "DEBIT") "DEBIT" else "CREDIT"
          val openingTypeChanged = openingType != baseOpeningType
          val baseOpenStr = base.openingAmount.takeIf { it > 0.0 }?.toString() ?: ""
          val openInputModified = cleanOpeningAmountText != baseOpenStr
          val parsedOpenAmt = if (cleanOpeningAmountText.isBlank()) 0.0 else SarimFormat.parseSafeDouble(cleanOpeningAmountText)
          if (openInputModified && (parsedOpenAmt == null || parsedOpenAmt < 0.0)) {
            viewModel.showDialog(AppDialogRequest("Invalid Amount", "Enter a valid non-negative opening amount.", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }
          val resolvedOpenAmt = if (openInputModified && parsedOpenAmt != null) parsedOpenAmt else base.openingAmount
          val openingAmountChanged = kotlin.math.abs(resolvedOpenAmt - base.openingAmount) > 0.001
          val photoChanged = cleanPhoto != base.photoUri.trim()

          if (nameChanged) {
            val normalizedNew = clean.replace(" ", "").lowercase()
            val duplicate = state.paymentEntities.any {
              !it.isDeleted && it.id != base.id && it.name.replace(" ", "").lowercase() == normalizedNew
            }
            if (duplicate) {
              viewModel.showDialog(AppDialogRequest("Duplicate Entity", "An entity named '$clean' already exists.", tone = DialogTone.ERROR, cancelLabel = null))
              return@SarimPrimaryButton
            }
          }
          if (phoneChanged && cleanPhone.isNotBlank() && !SarimFormat.isValidPhone(cleanPhone)) {
            viewModel.showDialog(AppDialogRequest("Invalid Phone", "Phone number must have 7 to 15 digits.", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }

          val hasChanges = nameChanged || phoneChanged || walletChanged || ledgerPageChanged ||
            openingTypeChanged || openingAmountChanged || photoChanged
          if (!hasChanges) {
            viewModel.postStatus("No changes to update")
            return@SarimPrimaryButton
          }

          fun openingTypeLabel(t: String) = if (t == "CREDIT") "Payable" else "Receivable"
          val changedDetails = buildList {
            if (nameChanged) add("Name" to "${base.name.ifBlank { "—" }} -> $clean")
            if (phoneChanged) add("Phone" to "${base.phone.ifBlank { "—" }} -> ${cleanPhone.ifBlank { "Cleared" }}")
            if (walletChanged) add("Wallet" to "${base.wallet.ifBlank { "—" }} -> ${cleanWallet.ifBlank { "Cleared" }}")
            if (ledgerPageChanged) add("Ledger Page" to "${base.ledgerPage.ifBlank { "—" }} -> ${cleanLedger.ifBlank { "Cleared" }}")
            if (openingTypeChanged) add("Old Balance Type" to "${openingTypeLabel(baseOpeningType)} -> ${openingTypeLabel(openingType)}")
            if (openingAmountChanged) {
              add("Old Balance Amount" to "${viewModel.redactMoney(SarimFormat.formatRs(base.openingAmount))} -> ${viewModel.redactMoney(SarimFormat.formatRs(resolvedOpenAmt))}")
            }
            if (photoChanged) add("Photo" to if (cleanPhoto.isBlank()) "Removed" else if (base.photoUri.isBlank()) "Added" else "Updated")
          }

          val finalName = if (nameChanged) clean else base.name
          val finalPhone = if (phoneChanged) cleanPhone else base.phone
          val finalWallet = if (walletChanged) cleanWallet else base.wallet
          val finalLedger = if (ledgerPageChanged) cleanLedger else base.ledgerPage
          val finalOpeningType = if (openingTypeChanged) openingType else baseOpeningType
          val finalPhoto = if (photoChanged) cleanPhoto else base.photoUri

          viewModel.confirmSave(
            "Entity",
            changedDetails,
            isUpdate = true,
            partialUpdate = true,
          ) {
            viewModel.launchSafely(
              errorTitle = "Save Entity Failed",
              successMessage = "Updated entity $finalName",
              onSuccess = { viewModel.closeStandalone() },
            ) {
              viewModel.repository.savePaymentEntity(
                editingId = base.id,
                name = finalName,
                phone = finalPhone,
                wallet = finalWallet,
                ledgerPage = finalLedger,
                openingType = finalOpeningType,
                openingAmount = resolvedOpenAmt,
                photoUri = finalPhoto,
                address = base.address,
                category = base.category,
                notes = base.notes,
                actor = state.signedInDisplayName.ifBlank { "Admin" },
              )
            }
          }
        },
      )
    }

    // Edit history (only when editing)
    if (editingEntity != null) {
      val history = remember(editingEntity.editHistoryJson) { JsonCodecs.decodeEditHistory(editingEntity.editHistoryJson) }
      com.example.ui.components.ledger.EditHistoryCard(
        entries = history,
        createdAt = editingEntity.createdAt,
        onDeleteEntry = { idx, entry -> viewModel.deletePaymentEntityEditHistoryEntry(editingEntity.id, idx, entry) },
      )
    }
    Spacer(Modifier.height(24.dp))
  }
}

@Composable
fun AddRawMaterialScreen(
  materialId: String?,
  state: SarimUiState,
  viewModel: SarimViewModel,
  /** "PURCHASE" (stock in, payable) or "DISTRIBUTE" (stock out, receivable). Each has its own screen. */
  fixedMode: String = "PURCHASE",
) {
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()
  val scrollState = rememberScrollState()
  val materials = remember(state.rawMaterials) { state.rawMaterials.filter { !it.isDeleted } }
  val initialMat = remember(materialId, materials) { materialId?.let { id -> materials.firstOrNull { it.id == id } } }

  val mode = fixedMode // PURCHASE or DISTRIBUTE - fixed per screen, no in-screen toggle
  val isDist = mode == "DISTRIBUTE"
  val distributions by viewModel.repository.distributions.collectAsState(initial = emptyList())
  var editingDistId by remember(materialId) { mutableStateOf<String?>(null) }
  val editingDist = remember(editingDistId, distributions) {
    editingDistId?.let { id -> distributions.firstOrNull { it.id == id && !it.isDeleted } }
  }
  var historyTop by remember { mutableIntStateOf(0) }
  var editingLotId by remember(materialId) { mutableStateOf<String?>(null) }
  val editingLot = remember(editingLotId, state.purchases) {
    editingLotId?.let { id -> state.purchases.firstOrNull { it.id == id && !it.isDeleted } }
  }
  var hydratedMatId by remember(materialId) { mutableStateOf<String?>(initialMat?.id) }
  var selectedMaterialId by remember(materialId) { mutableStateOf<String?>(initialMat?.id) }
  var materialName by remember(materialId) { mutableStateOf(initialMat?.name ?: "") }
  var dateEpoch by remember { mutableLongStateOf(epochMillis()) }
  var unitName by remember(materialId) { mutableStateOf(initialMat?.unitName ?: "bag") }
  var qtyText by remember { mutableStateOf("") }
  var weightPerUnitText by remember(materialId) { mutableStateOf(initialMat?.conversionFactorKg?.toString() ?: "1") }
  var costPerUnitText by remember { mutableStateOf("") }
  var supplierMode by remember { mutableStateOf("NONE") } // NONE, EXISTING, NEW
  var selectedExistingSupplierId by remember { mutableStateOf<String?>(null) }
  var existingSupplierName by remember { mutableStateOf("") }
  var newSupplierName by remember { mutableStateOf("") }
  var newSupplierPhone by remember { mutableStateOf("") }

  LaunchedEffect(materialId, initialMat?.id) {
    val loaded = initialMat ?: return@LaunchedEffect
    if (hydratedMatId != loaded.id && editingLotId == null) {
      hydratedMatId = loaded.id
      selectedMaterialId = loaded.id
      materialName = loaded.name
      unitName = loaded.unitName
      weightPerUnitText = loaded.conversionFactorKg.toString()
    }
  }

  fun showHistory() {
    scope.launch { scrollState.animateScrollTo(historyTop) }
  }

  fun clearEditForm() {
    editingLotId = null
    editingDistId = null
    qtyText = ""
    costPerUnitText = ""
    supplierMode = "NONE"
    selectedExistingSupplierId = null
    existingSupplierName = ""
    newSupplierName = ""
    newSupplierPhone = ""
  }

  /** After a saved purchase the whole form starts blank: material, unit and weight are cleared too. */
  fun resetAfterSave() {
    clearEditForm()
    selectedMaterialId = null
    materialName = ""
    unitName = "bag"
    weightPerUnitText = "1"
  }

  fun loadDistIntoEditor(d: RawMaterialDistributionEntity) {
    editingLotId = null
    editingDistId = d.id
    selectedMaterialId = d.materialId.takeIf { it.isNotBlank() }
    materialName = d.materialName
    dateEpoch = d.dateEpoch
    unitName = d.unitName
    qtyText = d.unitsSold.toString()
    weightPerUnitText = d.weightPerUnitKg.toString()
    costPerUnitText = d.pricePerUnit.toString()
    supplierMode = if (d.buyerId.isNullOrBlank()) "NONE" else "EXISTING"
    selectedExistingSupplierId = d.buyerId?.takeIf { it.isNotBlank() }
    existingSupplierName = d.buyerName.orEmpty()
    newSupplierName = ""
    newSupplierPhone = ""
    scope.launch { scrollState.animateScrollTo(0) }
  }

  fun loadLotIntoEditor(p: RawMaterialPurchaseEntity) {
    editingDistId = null
    editingLotId = p.id
    selectedMaterialId = p.materialId.takeIf { it.isNotBlank() }
    materialName = p.materialName
    dateEpoch = p.dateEpoch
    unitName = p.unitName
    qtyText = p.unitsBought.toString()
    weightPerUnitText = p.weightPerUnitKg.toString()
    costPerUnitText = p.costPerUnit.toString()
    supplierMode = p.supplierMode.ifBlank { "NONE" }
    selectedExistingSupplierId = p.supplierId?.takeIf { it.isNotBlank() }
    existingSupplierName = p.supplierName.orEmpty()
    newSupplierName = ""
    newSupplierPhone = ""
    scope.launch { scrollState.animateScrollTo(0) }
  }

  val matchedMaterial = remember(selectedMaterialId, materialName, materials) {
    selectedMaterialId?.let { id -> materials.firstOrNull { it.id == id } }
      ?: materials.firstOrNull { it.name.equals(materialName.trim(), ignoreCase = true) }
  }
  val entities = remember(state.paymentEntities) { state.paymentEntities.filter { !it.isDeleted } }
  val selectedExistingSupplier = remember(selectedExistingSupplierId, existingSupplierName, entities) {
    selectedExistingSupplierId?.let { id -> entities.firstOrNull { it.id == id } }
      ?: entities.firstOrNull { it.name.equals(existingSupplierName.trim(), ignoreCase = true) }
  }

  val unitsBought = SarimFormat.parseSafeDouble(qtyText) ?: 0.0
  val wtPerUnit = SarimFormat.parseSafeDouble(weightPerUnitText) ?: 0.0
  val costPerUnit = SarimFormat.parseSafeDouble(costPerUnitText) ?: 0.0
  val stockKgAdd = unitsBought * wtPerUnit
  val totalAmt = unitsBought * costPerUnit
  val costPerKg = if (wtPerUnit > 0.0001) costPerUnit / wtPerUnit else 0.0

  // Action buttons sit between the entry card and the history (not in a pinned bottom bar).
  val actionButtons: @Composable () -> Unit = {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          if (isDist) {
            if (editingDist != null) {
              SarimSecondaryButton(
                text = "Cancel Edit",
                icon = SolarIcons.Close,
                modifier = Modifier.weight(1f),
                onClick = {
                  viewModel.requestCancelEdit(hasChanges = true) {
                    clearEditForm()
                    showHistory()
                  }
                },
              )
            }
            SarimPrimaryButton(
              text = if (editingDist != null) "Update Distribution" else "Save Distribution",
              icon = SolarIcons.Save,
              modifier = Modifier.weight(1f),
              testTag = "save_distribution_btn",
              onClick = {
                val mat = matchedMaterial
                if (mat == null) {
                  viewModel.showDialog(AppDialogRequest("Select Material", "Pick a saved raw material to distribute.", tone = DialogTone.ERROR, cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (SarimFormat.isFutureDate(dateEpoch)) {
                  viewModel.showDialog(AppDialogRequest("Invalid Date", "Future distribution dates are refused.", tone = DialogTone.ERROR, cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (unitsBought !in 0.001..1_000_000.0) {
                  viewModel.showDialog(AppDialogRequest("Invalid Quantity", "Units must be between 0.001 and 1,000,000.", tone = DialogTone.ERROR, cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (wtPerUnit !in 0.001..100_000.0) {
                  viewModel.showDialog(AppDialogRequest("Invalid Weight", "Weight per unit must be between 0.001 and 100,000 kg.", tone = DialogTone.ERROR, cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (costPerUnit !in 0.0..100_000_000.0) {
                  viewModel.showDialog(AppDialogRequest("Invalid Price", "Price per unit must be between 0 and 100,000,000.", tone = DialogTone.ERROR, cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (supplierMode != "NONE" && totalAmt <= 0.0) {
                  viewModel.showDialog(AppDialogRequest("Price Required", "Enter a price per unit to book a receivable.", tone = DialogTone.ERROR, cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (supplierMode == "EXISTING" && selectedExistingSupplier == null) {
                  viewModel.showDialog(AppDialogRequest("Buyer Required", "Select an existing buyer from the dropdown.", tone = DialogTone.ERROR, cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (supplierMode == "NEW") {
                  val buyerClean = newSupplierName.trim()
                  if (buyerClean.isEmpty()) {
                    viewModel.showDialog(AppDialogRequest("Buyer Name Required", "Enter the new buyer name.", tone = DialogTone.ERROR, cancelLabel = null))
                    return@SarimPrimaryButton
                  }
                  if (entities.any { it.name.replace(" ", "").equals(buyerClean.replace(" ", ""), ignoreCase = true) }) {
                    viewModel.showDialog(AppDialogRequest("Buyer Already Exists", "$buyerClean is already saved. Switch buyer mode to 'Existing' and select them.", tone = DialogTone.ERROR, cancelLabel = null))
                    return@SarimPrimaryButton
                  }
                  if (newSupplierPhone.isNotBlank() && !SarimFormat.isValidPhone(newSupplierPhone)) {
                    viewModel.showDialog(AppDialogRequest("Invalid Phone", "Buyer phone must be 7 to 15 digits.", tone = DialogTone.ERROR, cancelLabel = null))
                    return@SarimPrimaryButton
                  }
                }
                viewModel.confirmSave(
                  "Distribution",
                  listOf(
                    "Material" to mat.name,
                    "Quantity" to "${SarimFormat.formatQty(unitsBought, 2)} $unitName (${SarimFormat.formatKg(stockKgAdd)})",
                    "Price / Unit" to viewModel.redactMoney(SarimFormat.formatRs(costPerUnit)),
                    "Total sale" to viewModel.redactMoney(SarimFormat.formatRs(totalAmt)),
                    "Buyer" to when (supplierMode) {
                      "EXISTING" -> selectedExistingSupplier?.name.orEmpty()
                      "NEW" -> newSupplierName.trim()
                      else -> "Cash"
                    },
                  ),
                  isUpdate = editingDist != null,
                ) {
                  viewModel.launchSafely(
                    errorTitle = "Distribution Save Failed",
                    successMessage = if (editingDist != null) "Updated distribution (${mat.name})" else "Saved distribution (${mat.name})",
                    onSuccess = {
                      resetAfterSave()
                      showHistory()
                    },
                  ) {
                    viewModel.repository.saveRawMaterialDistribution(
                      editingId = editingDist?.id,
                      materialId = mat.id,
                      dateEpoch = dateEpoch,
                      dateStr = SarimFormat.dateInput(dateEpoch),
                      unitName = unitName,
                      unitsSold = unitsBought,
                      weightPerUnitKg = wtPerUnit,
                      pricePerUnit = costPerUnit,
                      buyerMode = supplierMode,
                      existingBuyerId = selectedExistingSupplier?.id,
                      newBuyerName = newSupplierName,
                      newBuyerPhone = newSupplierPhone,
                    )
                  }
                }
              },
            )
          } else {
          if (editingLot != null) {
            SarimSecondaryButton(
              text = "Cancel Edit",
              icon = SolarIcons.Close,
              modifier = Modifier.weight(1f),
              onClick = {
                viewModel.requestCancelEdit(hasChanges = true) {
                  clearEditForm()
                  showHistory()
                }
              },
            )
          } else if (matchedMaterial != null) {
            SarimDangerButton(
              text = "Delete Material",
              icon = SolarIcons.DeleteOutline,
              modifier = Modifier.weight(1f),
              onClick = {
                val usedFormulas = state.formulas.filter { f ->
                  !f.isDeleted && JsonCodecs.decodeIngredients(f.ingredientsJson).any {
                    it.refType.equals("MATERIAL", ignoreCase = true) && it.refId == matchedMaterial.id
                  }
                }
                if (usedFormulas.isNotEmpty()) {
                  viewModel.showDialog(
                    AppDialogRequest(
                      title = "Cannot Delete Material",
                      body = "${matchedMaterial.name} is still used in formula(s): ${usedFormulas.joinToString { it.name }}. Remove it from those formulas first.",
                      tone = DialogTone.ERROR,
                      confirmLabel = "OK",
                      cancelLabel = null,
                    )
                  )
                  return@SarimDangerButton
                }
                val matLots = state.purchases.filter { !it.isDeleted && it.materialId == matchedMaterial.id }
                val totalVal = matchedMaterial.stockKg * matchedMaterial.avgCostPerKg
                val supPayableNote = if (matchedMaterial.pendingSupplierAmount > 0.01) {
                  "\nPending supplier payables reversed: ${viewModel.redactMoney(SarimFormat.formatRs(matchedMaterial.pendingSupplierAmount))}"
                } else ""
                viewModel.showDialog(
                  AppDialogRequest(
                    title = "Delete Material",
                    body = "Delete ${matchedMaterial.name} from inventory?\nIn Stock: ${SarimFormat.formatKg(matchedMaterial.stockKg)} (${viewModel.redactMoney(SarimFormat.formatRs(totalVal))})\nPurchase lots removed: ${matLots.size}$supPayableNote\n\nMoves to Recycle Bin for 90 days.",
                    tone = DialogTone.PERMANENT,
                    confirmLabel = "Delete",
                    onConfirm = {
                      viewModel.launchSafely(
                        errorTitle = "Delete Material Failed",
                        successMessage = "Deleted ${matchedMaterial.name}",
                        onSuccess = { viewModel.closeStandalone() },
                      ) {
                        viewModel.repository.deleteRawMaterial(matchedMaterial.id)
                      }
                    },
                  )
                )
              },
            )
          }
          SarimPrimaryButton(
            text = if (editingLot != null) "Update Purchase" else "Save Purchase",
            icon = SolarIcons.Save,
            modifier = Modifier.weight(1f),
            testTag = "save_purchase_btn",
            onClick = {
              val cleanMat = materialName.trim()
              if (cleanMat.isEmpty() || cleanMat.length > 80) {
                viewModel.showDialog(AppDialogRequest("Invalid Material", "Material name is required (max 80 characters).", tone = DialogTone.ERROR, cancelLabel = null))
                return@SarimPrimaryButton
              }
              if (SarimFormat.isFutureDate(dateEpoch)) {
                viewModel.showDialog(AppDialogRequest("Invalid Date", "Future purchase dates are refused.", tone = DialogTone.ERROR, cancelLabel = null))
                return@SarimPrimaryButton
              }
              if (unitsBought !in 0.001..1_000_000.0) {
                viewModel.showDialog(AppDialogRequest("Invalid Quantity", "Units bought must be between 0.001 and 1,000,000.", tone = DialogTone.ERROR, cancelLabel = null))
                return@SarimPrimaryButton
              }
              if (wtPerUnit !in 0.001..100_000.0) {
                viewModel.showDialog(AppDialogRequest("Invalid Weight", "Weight per unit must be between 0.001 and 100,000 kg.", tone = DialogTone.ERROR, cancelLabel = null))
                return@SarimPrimaryButton
              }
              if (wtPerUnit != 1.0 && unitName.trim().isEmpty()) {
                viewModel.showDialog(AppDialogRequest("Unit Name Required", "Unit name is required when weight per unit is not 1.", tone = DialogTone.ERROR, cancelLabel = null))
                return@SarimPrimaryButton
              }
              if (unitName.trim().length > 30) {
                viewModel.showDialog(AppDialogRequest("Invalid Unit Name", "Unit name cannot exceed 30 characters.", tone = DialogTone.ERROR, cancelLabel = null))
                return@SarimPrimaryButton
              }
              if (costPerUnit !in 0.01..100_000_000.0) {
                viewModel.showDialog(AppDialogRequest("Invalid Cost", "Cost per unit must be between 0.01 and 100,000,000.", tone = DialogTone.ERROR, cancelLabel = null))
                return@SarimPrimaryButton
              }
              if (supplierMode == "EXISTING" && selectedExistingSupplier == null) {
                viewModel.showDialog(AppDialogRequest("Supplier Required", "Select an existing supplier from the dropdown.", tone = DialogTone.ERROR, cancelLabel = null))
                return@SarimPrimaryButton
              }
              if (supplierMode == "NEW") {
                val supClean = newSupplierName.trim()
                if (supClean.isEmpty()) {
                  viewModel.showDialog(AppDialogRequest("Supplier Name Required", "Enter the new supplier name.", tone = DialogTone.ERROR, cancelLabel = null))
                  return@SarimPrimaryButton
                }
                val dup = entities.any { it.name.replace(" ", "").equals(supClean.replace(" ", ""), ignoreCase = true) }
                if (dup) {
                  viewModel.showDialog(
                    AppDialogRequest(
                      title = "Supplier Already Exists",
                      body = "$supClean is already saved. Switch supplier mode to 'Existing' and select them.",
                      tone = DialogTone.ERROR,
                      cancelLabel = null,
                    )
                  )
                  return@SarimPrimaryButton
                }
                if (newSupplierPhone.isNotBlank() && !SarimFormat.isValidPhone(newSupplierPhone)) {
                  viewModel.showDialog(AppDialogRequest("Invalid Phone", "Supplier phone must be 7 to 15 digits.", tone = DialogTone.ERROR, cancelLabel = null))
                  return@SarimPrimaryButton
                }
              }

              fun executePurchaseSave(adjustPayable: Boolean) {
                viewModel.launchSafely(
                  errorTitle = "Purchase Save Failed",
                  successMessage = if (editingLot != null) "Updated purchase ($cleanMat)" else "Saved raw material purchase ($cleanMat)",
                  onSuccess = {
                    resetAfterSave()
                    showHistory()
                  },
                ) {
                  viewModel.repository.saveRawMaterialPurchase(
                    materialName = cleanMat,
                    dateEpoch = dateEpoch,
                    unitName = unitName,
                    unitsBought = unitsBought,
                    weightPerUnitKg = wtPerUnit,
                    costPerUnit = costPerUnit,
                    supplierMode = supplierMode,
                    existingSupplier = selectedExistingSupplier,
                    newSupplierName = newSupplierName,
                    newSupplierPhone = newSupplierPhone,
                    editingLotId = editingLot?.id,
                    adjustSupplierPayable = adjustPayable,
                    materialId = matchedMaterial?.id ?: selectedMaterialId,
                  )
                }
              }

              if (editingLot != null &&
                editingLot.supplierMode == "EXISTING" &&
                supplierMode == "EXISTING" &&
                !editingLot.supplierId.isNullOrBlank() &&
                selectedExistingSupplier?.id == editingLot.supplierId &&
                kotlin.math.abs(totalAmt - editingLot.totalAmount) > 0.01
              ) {
                viewModel.showDialog(
                  AppDialogRequest(
                    title = "Update Supplier Payable?",
                    body = "Purchase total changed from ${viewModel.redactMoney(SarimFormat.formatRs(editingLot.totalAmount))} to ${viewModel.redactMoney(SarimFormat.formatRs(totalAmt))} for ${selectedExistingSupplier?.name.orEmpty()}.\n\nUpdate their payable balance as well?",
                    tone = DialogTone.CONFIRM,
                    choices = listOf(
                      DialogChoice("adjust", "Update Payable", "Adjust supplier balance to match the new total"),
                      DialogChoice("keep", "Keep Old Payable", "Update stock and cost without changing supplier balance"),
                    ),
                    cancelLabel = "Cancel",
                    onChoiceSelected = { choice -> executePurchaseSave(adjustPayable = choice == "adjust") },
                  )
                )
              } else {
                viewModel.confirmSave(
                  "Inventory Item",
                  listOf(
                    "Material" to cleanMat,
                    "Quantity" to "${SarimFormat.formatQty(unitsBought, 2)} $unitName (${SarimFormat.formatKg(stockKgAdd)})",
                    "Cost / Unit" to viewModel.redactMoney(SarimFormat.formatRs(costPerUnit)),
                    "Total" to viewModel.redactMoney(SarimFormat.formatRs(totalAmt)),
                  ),
                  isUpdate = editingLot != null,
                ) {
                  executePurchaseSave(adjustPayable = true)
                }
              }
            },
          )
          }
        }
  }

  Scaffold(
    containerColor = palette.background,
    // The shell Scaffold already applies status/nav-bar/keyboard insets; applying them again
    // here pushed the form down and left the fields stuck behind doubled padding.
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
  ) { pad ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(pad)
        .verticalScroll(scrollState)
        .padding(SarimLayout.ScreenPadding),
      verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
    ) {
      // Card 1: Material + New purchase + Supplier consolidated
      SarimCard {
        SarimSectionHeader(
          title = "Material",
          icon = SolarIcons.Inventory2,
          accent = palette.green,
          uppercase = true,
        )
        // Inline row: material search grows, date sits beside it
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
          Box(modifier = Modifier.weight(1.4f)) {
            val materialOptions = remember(materials) {
              materials.map { SarimDropdownOption(id = it.id, label = it.name) }
            }
            SarimIdSearchFieldWithDropdown(
              value = materialName,
              selectedId = selectedMaterialId,
              onValueChange = { typed ->
                val clipped = typed.take(80)
                materialName = clipped
                val pickedMat = selectedMaterialId?.let { id -> materials.firstOrNull { it.id == id } }
                if (pickedMat == null || !pickedMat.name.equals(clipped.trim(), ignoreCase = true)) {
                  selectedMaterialId = null
                }
              },
              label = "Search or add material",
              placeholder = "Search saved materials or type a new one",
              options = materialOptions,
              onOptionSelected = { opt ->
                selectedMaterialId = opt.id
                materialName = opt.label
                materials.firstOrNull { it.id == opt.id }?.let { m ->
                  unitName = m.unitName
                  weightPerUnitText = m.conversionFactorKg.toString()
                }
              },
              leadingIcon = SolarIcons.Inventory2,
              testTag = "factoryMaterialName",
            )
          }
          Box(modifier = Modifier.weight(1f)) {
            SarimDatePickerField(
              label = "Date",
              dateEpoch = dateEpoch,
              onDateSelected = { dateEpoch = it },
              testTag = "factoryPurchaseDate",
            )
          }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimStatTile("Collected", SarimFormat.formatKg(matchedMaterial?.collectedKg ?: 0.0), modifier = Modifier.weight(1f), accentColor = palette.cyan)
          SarimStatTile("In stock", SarimFormat.formatKg(matchedMaterial?.stockKg ?: 0.0), modifier = Modifier.weight(1f), accentColor = palette.green)
          if (isDist) {
            val distributedKg = distributions
              .filter { !it.isDeleted && (matchedMaterial == null || it.materialId == matchedMaterial.id) }
              .sumOf { it.totalKg }
            SarimStatTile("Distributed", SarimFormat.formatKg(distributedKg), modifier = Modifier.weight(1f), accentColor = palette.amber)
          } else {
            SarimStatTile("Pending suppliers", SarimFormat.formatRs(matchedMaterial?.pendingSupplierAmount ?: 0.0, privacyHidden = state.hideMoneyFigures), modifier = Modifier.weight(1f), accentColor = palette.amber)
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

        SarimSectionHeader(
          title = if (isDist) "Distribute stock (sale)" else "New purchase",
          icon = if (isDist) SolarIcons.Payments else SolarIcons.ShoppingCart,
          accent = palette.cyan,
          uppercase = true,
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimTextField(
            value = unitName,
            onValueChange = { unitName = it },
            label = "Unit name",
            placeholder = "bag, box, carton",
            maxLength = 30,
            modifier = Modifier.weight(1f),
            testTag = "factoryMaterialUnitName",
          )
          SarimTextField(
            value = qtyText,
            onValueChange = { qtyText = it },
            label = if (isDist) "Units to distribute" else "Units bought",
            placeholder = "0",
            keyboardType = KeyboardType.Decimal,
            modifier = Modifier.weight(1f),
            testTag = "factoryMaterialQuantity",
          )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimTextField(
            value = weightPerUnitText,
            onValueChange = { weightPerUnitText = it },
            label = "Weight per unit",
            placeholder = "1",
            suffixText = "kg",
            keyboardType = KeyboardType.Decimal,
            modifier = Modifier.weight(1f),
            testTag = "factoryMaterialConversionFactor",
          )
          SarimTextField(
            value = costPerUnitText,
            onValueChange = { costPerUnitText = it },
            label = if (isDist) "Price per unit" else "Cost per unit",
            placeholder = "0.00",
            keyboardType = KeyboardType.Decimal,
            modifier = Modifier.weight(1f),
            testTag = "factoryMaterialCost",
          )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimStatTile(if (isDist) "Stock out (kg)" else "Stock (kg)", SarimFormat.formatKg(stockKgAdd), modifier = Modifier.weight(1f))
          SarimStatTile(if (isDist) "Price per kg" else "Cost per kg", SarimFormat.formatRs(costPerKg, privacyHidden = state.hideMoneyFigures), modifier = Modifier.weight(1f))
          SarimStatTile(if (isDist) "Total sale" else "Total cost", SarimFormat.formatRs(totalAmt, privacyHidden = state.hideMoneyFigures), modifier = Modifier.weight(1f), accentColor = palette.green)
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

        SarimSectionHeader(
          title = if (isDist) "Buyer (receivable)" else "Supplier (payable)",
          icon = if (isDist) SolarIcons.Storefront else SolarIcons.LocalShipping,
          accent = palette.amber,
          uppercase = true,
        )
        SarimToggleGroup(
          options = listOf("NONE", "EXISTING", "NEW"),
          selected = supplierMode,
          labelOf = { if (isDist && it == "NONE") "Cash" else it.lowercase().replaceFirstChar { c -> c.uppercase() } },
          onSelect = { supplierMode = it },
          testTagPrefix = "factorySupplierSeg",
        )
        when (supplierMode) {
          "EXISTING" -> {
            val supplierOptions = remember(entities) {
              entities.filter { !it.isExpenseEntity }.map { SarimDropdownOption(id = it.id, label = it.name) }
            }
            SarimIdSearchFieldWithDropdown(
              value = existingSupplierName,
              selectedId = selectedExistingSupplierId,
              onValueChange = { typed ->
                existingSupplierName = typed
                val matched = selectedExistingSupplierId?.let { id -> entities.firstOrNull { it.id == id } }
                if (matched == null || !matched.name.equals(typed.trim(), ignoreCase = true)) {
                  selectedExistingSupplierId = null
                }
              },
              label = if (isDist) "Select buyer" else "Select supplier",
              placeholder = "Search or select supplier...",
              options = supplierOptions,
              onOptionSelected = { opt ->
                selectedExistingSupplierId = opt.id
                existingSupplierName = opt.label
              },
              testTag = "factoryExistingSupplier",
            )
          }
          "NEW" -> {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
              SarimTextField(
                value = newSupplierName,
                onValueChange = { newSupplierName = it },
                label = if (isDist) "Buyer name" else "Supplier name",
                maxLength = 80,
                placeholder = "Company or person",
                modifier = Modifier.weight(1f),
                testTag = "factorySupplierName",
              )
              SarimTextField(
                value = newSupplierPhone,
                onValueChange = { newSupplierPhone = it },
                label = "Phone",
                placeholder = "Phone number",
                keyboardType = KeyboardType.Phone,
                modifier = Modifier.weight(1f),
                testTag = "factorySupplierPhone",
              )
            }
            SarimCheckboxRow(
              checked = true,
              onCheckedChange = {},
              enabled = false,
              label = if (isDist) "Also add to Quick Entity Selection as a PAYOR (receivable)" else "Also add to Quick Entity Selection as a PAYEE",
              testTag = "factorySupplierAutoEntity",
            )
          }
        }
        val linkedSupId = matchedMaterial?.supplierId?.takeIf { it.isNotBlank() }
        if (!isDist && matchedMaterial != null && linkedSupId != null && editingLot == null) {
          val linkedSupName = matchedMaterial.supplierName?.ifBlank { "Supplier" } ?: "Supplier"
          val linkedPayableCount = state.paymentTransactions.count {
            !it.isDeleted && it.isPayable && it.entityId == linkedSupId &&
              (it.materialId == matchedMaterial.id || matchedMaterial.id in JsonCodecs.decodeStrings(it.materialIdsJson))
          }
          val linkedLotsCount = state.purchases.count {
            !it.isDeleted && it.materialId == matchedMaterial.id && it.supplierId == linkedSupId
          }
          HorizontalDivider(color = palette.border)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clip(SarimShapes.Small)
              .background(androidx.compose.ui.graphics.lerp(MaterialTheme.colorScheme.surfaceContainerHigh, palette.amber, 0.10f))
              .height(IntrinsicSize.Min),
          ) {
            Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(palette.amber))
            Column(modifier = Modifier.weight(1f).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                  Text("Linked Supplier: $linkedSupName", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                  Text(
                    "Stock ${SarimFormat.formatKg(matchedMaterial.stockKg)} · Payable ${SarimFormat.formatRs(matchedMaterial.pendingSupplierAmount, privacyHidden = state.hideMoneyFigures)}",
                    color = palette.textMuted,
                    fontSize = 11.5.sp,
                  )
                }
                SarimChip("Linked", palette.amber)
              }
              SarimDangerButton(
                text = "Unlink Supplier & Reverse",
                icon = SolarIcons.LinkOff,
                modifier = Modifier.fillMaxWidth(),
                testTag = "unlink_supplier_btn",
                onClick = {
                  val txMsg = if (linkedPayableCount > 0) "\n\n$linkedPayableCount payable transaction(s) will be reversed." else ""
                  val lotsMsg = if (linkedLotsCount > 0) "\n$linkedLotsCount purchase lot link(s) will be cleared." else ""
                  viewModel.showDialog(
                    AppDialogRequest(
                      title = "Unlink $linkedSupName?",
                      body = "Unlink $linkedSupName from \"${matchedMaterial.name}\"?\nCurrent Stock: ${SarimFormat.formatKg(matchedMaterial.stockKg)}\nOutstanding Payable: ${viewModel.redactMoney(SarimFormat.formatRs(matchedMaterial.pendingSupplierAmount))}$txMsg$lotsMsg\n\nThe material stays in inventory as Pending Payable and can be linked to another supplier.",
                      tone = DialogTone.PERMANENT,
                      confirmLabel = "Unlink",
                      onConfirm = {
                        viewModel.launchSafely(
                          errorTitle = "Unlink Supplier Failed",
                          successMessage = "Unlinked $linkedSupName from ${matchedMaterial.name}",
                          onSuccess = {
                            supplierMode = "NONE"
                            existingSupplierName = ""
                          },
                        ) {
                          viewModel.repository.unlinkSupplierFromMaterial(matchedMaterial.id)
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

      actionButtons()

      // History is per material: it only appears once a material is selected.
      if (matchedMaterial == null) {
        SarimCard {
          SarimSectionHeader(
            title = if (isDist) "Distribution history" else "Purchase history",
            icon = SolarIcons.History,
            accent = palette.purple,
          )
          Text(
            if (isDist) "Select a material above to see its distribution history." else "Select a material above to see its purchase history.",
            color = palette.textMuted,
            fontSize = 12.5.sp,
          )
        }
      } else Box(modifier = Modifier.onGloballyPositioned { historyTop = it.positionInParent().y.toInt() }) {
      if (isDist) {
        val distHist = remember(distributions, matchedMaterial) {
          distributions.filter { !it.isDeleted && it.materialId == matchedMaterial.id }
            .sortedByDescending { it.dateEpoch }
        }
        SarimCard {
          SarimSectionHeader(
            title = "Distribution history",
            subtitle = matchedMaterial.name,
            icon = SolarIcons.History,
            accent = palette.purple,
            badge = if (distHist.size == 1) "1 entry" else "${distHist.size} entries",
          )
          if (distHist.isNotEmpty()) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              SarimStatTile("DISTRIBUTED", SarimFormat.formatKg(distHist.sumOf { it.totalKg }), modifier = Modifier.weight(1f), accentColor = palette.purple)
              SarimStatTile("SOLD FOR", SarimFormat.formatRs(distHist.sumOf { it.totalAmount }, privacyHidden = state.hideMoneyFigures), modifier = Modifier.weight(1f), accentColor = palette.green)
            }
          }
          AccordionHistoryList(
            records = distHist.map { d ->
              val money = { v: Double -> SarimFormat.formatRs(v, privacyHidden = state.hideMoneyFigures) }
              val hasBuyer = !d.buyerId.isNullOrBlank()
              val buyerLabel = d.buyerName?.takeIf { it.isNotBlank() } ?: if (hasBuyer) "Buyer" else "Cash"
              HistoryRecordDisplay(
                item = d,
                dateEpoch = d.dateEpoch,
                createdTimeText = SarimFormat.formatDisplayTime(null, d.createdAt.takeIf { it > 0L } ?: d.dateEpoch),
                title = buyerLabel,
                subtitle = "${SarimFormat.formatQty(d.unitsSold, 2)} ${d.unitName} · ${SarimFormat.formatKg(d.totalKg)}",
                amountText = money(d.totalAmount),
                amountColor = palette.green,
                chipText = if (hasBuyer) "Receivable" else "Cash",
                chipColor = if (hasBuyer) palette.amber else palette.cyan,
                tone = if (hasBuyer) HistoryTone.WARN else HistoryTone.MUTED,
                detailMetrics = listOf(
                  "Material" to d.materialName,
                  "Units" to "${SarimFormat.formatQty(d.unitsSold, 2)} ${d.unitName}",
                  "Total Weight" to SarimFormat.formatKg(d.totalKg),
                  "Price / ${d.unitName}" to money(d.pricePerUnit),
                  "Price / kg" to money(if (d.totalKg > 0.0001) d.totalAmount / d.totalKg else 0.0),
                  "Buyer" to buyerLabel,
                  "Date" to SarimFormat.dateInput(d.dateEpoch),
                ),
              )
            },
            yearSummary = { items -> "Distributed ${SarimFormat.formatRs(items.sumOf { it.item.totalAmount }, showSymbol = false, privacyHidden = state.hideMoneyFigures)}" },
            monthSummary = { items -> "${SarimFormat.formatKg(items.sumOf { it.item.totalKg })} · ${SarimFormat.formatRs(items.sumOf { it.item.totalAmount }, showSymbol = false, privacyHidden = state.hideMoneyFigures)}" },
            daySummary = { items -> SarimFormat.formatKg(items.sumOf { it.item.totalKg }) },
            itemKey = { it.id },
            emptyIcon = SolarIcons.Inventory2,
            emptySubtitle = "No distributions recorded yet.",
            actions = HistoryRecordActions<RawMaterialDistributionEntity>(
              editLabel = "Edit",
              onEdit = { d -> loadDistIntoEditor(d) },
              deleteLabel = "Delete Distribution",
              onDelete = { d ->
                viewModel.showDialog(
                  AppDialogRequest(
                    title = "Delete Distribution",
                    body = "Return ${SarimFormat.formatKg(d.totalKg)} to ${d.materialName} stock" +
                      (if (!d.buyerId.isNullOrBlank() && d.totalAmount > 0.01) " and reverse the ${viewModel.redactMoney(SarimFormat.formatRs(d.totalAmount))} receivable" else "") + "?",
                    tone = DialogTone.PERMANENT,
                    confirmLabel = "Delete",
                    onConfirm = {
                      viewModel.launchSafely(
                        errorTitle = "Delete Distribution Failed",
                        successMessage = "Deleted distribution",
                        onSuccess = {
                          if (editingDistId == d.id) clearEditForm()
                          showHistory()
                        },
                      ) {
                        viewModel.repository.deleteRawMaterialDistribution(d.id)
                      }
                    },
                  )
                )
              },
            ),
          )
        }
      } else {
      // Purchase history accordion
      SarimCard {
        // A material whose purchases are not tracked (older stock) also gets an
        // "Opening stock" card. It is display-only, so it is a synthetic lot whose id no real lot can have.
        val openingRowId = "opening:${matchedMaterial.id}"
        val hist = remember(state.purchases, matchedMaterial) {
          val lots = state.purchases.filter { !it.isDeleted && it.materialId == matchedMaterial.id }
          val opening = if (!matchedMaterial.purchasesTracked) {
            listOf(
              RawMaterialPurchaseEntity(
                id = "opening:${matchedMaterial.id}",
                materialId = matchedMaterial.id,
                materialName = matchedMaterial.name,
                dateEpoch = matchedMaterial.createdAt,
                createdAt = matchedMaterial.createdAt,
                unitName = "kg",
                unitsBought = matchedMaterial.stockKg,
                weightPerUnitKg = 1.0,
                costPerUnit = matchedMaterial.avgCostPerKg,
                totalKg = matchedMaterial.stockKg,
                totalAmount = matchedMaterial.stockKg * matchedMaterial.avgCostPerKg,
                supplierMode = if (matchedMaterial.supplierId.isNullOrBlank()) "NONE" else "EXISTING",
                supplierId = matchedMaterial.supplierId,
                supplierName = matchedMaterial.supplierName,
                paymentStatus = matchedMaterial.paymentStatus,
                totalPayable = matchedMaterial.pendingSupplierAmount,
              ),
            )
          } else emptyList()
          (lots + opening).sortedByDescending { it.dateEpoch }
        }
        val boughtLots = hist.filter { it.id != openingRowId }
        SarimSectionHeader(
          title = "Purchase history",
          subtitle = matchedMaterial.name,
          icon = SolarIcons.History,
          accent = palette.purple,
          badge = if (boughtLots.size == 1) "1 entry" else "${boughtLots.size} entries",
        )
        if (boughtLots.isNotEmpty()) {
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SarimStatTile("PURCHASED", SarimFormat.formatKg(boughtLots.sumOf { it.totalKg }), modifier = Modifier.weight(1f), accentColor = palette.purple)
            SarimStatTile("SPENT", SarimFormat.formatRs(boughtLots.sumOf { it.totalAmount }, privacyHidden = state.hideMoneyFigures), modifier = Modifier.weight(1f), accentColor = palette.amber)
          }
        }
        AccordionHistoryList(
          records = hist.map { p ->
            val isOpening = p.id == openingRowId
            val hasSupplier = !p.supplierId.isNullOrBlank()
            // Nothing is pending without a supplier or once the lot is paid.
            val pending = if (!hasSupplier || p.paymentStatus == "paid") 0.0 else p.totalPayable.coerceAtLeast(0.0)
            val owes = hasSupplier && pending > 0.005
            val supplierLabel = p.supplierName?.takeIf { it.isNotBlank() } ?: if (hasSupplier) "Supplier" else "None"
            val money = { v: Double -> SarimFormat.formatRs(v, privacyHidden = state.hideMoneyFigures) }
            val createdTime = SarimFormat.formatDisplayTime(null, p.createdAt.takeIf { it > 0L } ?: p.dateEpoch)
            HistoryRecordDisplay(
              item = p,
              dateEpoch = p.dateEpoch,
              createdTimeText = createdTime,
              // History is per material, so each card is titled by who it was bought from.
              title = when {
                isOpening -> "Opening stock"
                else -> if (hasSupplier) supplierLabel else "Cash purchase"
              },
              subtitle = if (isOpening) "Stock now ${SarimFormat.formatKg(p.totalKg)}"
              else "${SarimFormat.formatQty(p.unitsBought, 2)} ${p.unitName} · ${SarimFormat.formatKg(p.totalKg)}",
              amountText = money(if (isOpening && hasSupplier) pending else p.totalAmount),
              amountColor = palette.amber,
              chipText = when {
                hasSupplier -> if (owes) "Pending" else "Paid"
                isOpening -> "Opening"
                else -> "Cash"
              },
              chipColor = when {
                hasSupplier -> if (owes) palette.amber else palette.green
                else -> palette.cyan
              },
              tone = when {
                hasSupplier -> if (owes) HistoryTone.WARN else HistoryTone.GOOD
                else -> HistoryTone.MUTED
              },
              detailMetrics = (if (isOpening) {
                listOf(
                  "Date" to SarimFormat.dateInput(p.dateEpoch),
                  "Stock now" to SarimFormat.formatKg(p.totalKg),
                  "Supplier" to supplierLabel,
                )
              } else {
                listOf(
                  "Units Bought" to "${SarimFormat.formatQty(p.unitsBought, 2)} ${p.unitName}",
                  "Total Weight" to SarimFormat.formatKg(p.totalKg),
                  "Cost / ${p.unitName}" to money(p.costPerUnit),
                  "Cost / kg" to money(if (p.totalKg > 0.0001) p.totalAmount / p.totalKg else 0.0),
                  "Supplier" to supplierLabel,
                  "Date" to SarimFormat.dateInput(p.dateEpoch),
                )
              }) + (if (hasSupplier) listOf("Pending" to money(pending)) else emptyList<Pair<String, String>>()),
            )
          },
          yearSummary = { items -> "Purchased ${SarimFormat.formatRs(items.filter { it.item.id != openingRowId }.sumOf { it.item.totalAmount }, showSymbol = false, privacyHidden = state.hideMoneyFigures)}" },
          monthSummary = { items -> "${SarimFormat.formatKg(items.filter { it.item.id != openingRowId }.sumOf { it.item.totalKg })} · ${SarimFormat.formatRs(items.filter { it.item.id != openingRowId }.sumOf { it.item.totalAmount }, showSymbol = false, privacyHidden = state.hideMoneyFigures)}" },
          daySummary = { items -> SarimFormat.formatKg(items.filter { it.item.id != openingRowId }.sumOf { it.item.totalKg }) },
          itemKey = { it.id },
          emptyIcon = SolarIcons.Inventory2,
          emptySubtitle = "No purchases recorded yet.",
          actions = HistoryRecordActions<RawMaterialPurchaseEntity>(
            editLabel = "Edit",
            onEdit = { p -> loadLotIntoEditor(p) },
            canEdit = { p -> p.id != openingRowId },
            canDelete = { p -> p.id != openingRowId },
            deleteLabel = "Delete Purchase",
            onDelete = { p ->
              val lotMat = materials.firstOrNull { it.id == p.materialId } ?: matchedMaterial
              val blockMsg = SarimLinkEngine.getPurchaseLotDeleteBlockReason(p, lotMat)
              if (blockMsg != null) {
                viewModel.showDialog(
                  AppDialogRequest(
                    title = "Cannot Delete Purchase Lot",
                    body = blockMsg,
                    tone = DialogTone.ERROR,
                    confirmLabel = "OK",
                    cancelLabel = null,
                  )
                )
              } else {
                val payableNote = if (!p.supplierId.isNullOrBlank() && p.totalPayable > 0.01) {
                  "\nSupplier payable reduced by: ${viewModel.redactMoney(SarimFormat.formatRs(p.totalPayable))}"
                } else ""
                viewModel.showDialog(
                  AppDialogRequest(
                    title = "Delete Purchase Lot",
                    body = "Deduct ${SarimFormat.formatKg(p.totalKg)} from ${p.materialName}$payableNote and move this purchase to Recycle Bin?",
                    tone = DialogTone.PERMANENT,
                    confirmLabel = "Delete",
                    onConfirm = {
                      viewModel.launchSafely(
                        errorTitle = "Delete Purchase Failed",
                        successMessage = "Deleted purchase lot",
                        onSuccess = {
                          if (editingLotId == p.id) clearEditForm()
                          showHistory()
                        },
                      ) {
                        viewModel.repository.deletePurchaseLot(p.id)
                      }
                    },
                  )
                )
              }
            },
          ),
        )
      }
      }
      }
    }
  }
}
