package com.example.ui.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.example.data.local.ProductionEntryEntity
import com.example.data.model.StandaloneScreen
import com.example.data.model.TimePeriod
import com.example.data.repository.SarimStoreSummary
import com.example.data.repository.SarimLinkEngine
import com.example.ui.components.*
import com.example.ui.theme.FrauncesFontFamily
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.ui.theme.contrastInkOn
import com.example.ui.theme.storeColorForKey
import com.example.util.AppDialogRequest
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.util.ShareOutcome
import com.example.util.SarimProductionPhotoShare
import com.example.viewmodel.SarimMetricsEngine
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.launch

private enum class ProdTopView(val label: String) {
  COMBINED("Combined"),
  STORE_ENTRY("Store Entry"),
}

@Composable
fun ProductionTab(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()
  val listState = rememberLazyListState()
  val snap = state.snapshot
  val hideMoney = state.hideMoneyFigures

  var topView by remember { mutableStateOf(ProdTopView.STORE_ENTRY) }
  var selectedDate by remember { mutableLongStateOf(System.currentTimeMillis()) }
  var grossWeight by remember { mutableStateOf("") }
  var containerWeight by remember { mutableStateOf("0") }
  var selectedStoreKey by remember { mutableStateOf("") }
  var formulaUnits by remember { mutableStateOf("1") }
  var attachedPhotos by remember { mutableStateOf<List<String>>(emptyList()) }
  var editingEntryId by remember { mutableStateOf<String?>(null) }
  var sheetEntry by remember { mutableStateOf<ProductionEntryEntity?>(null) }
  var pickGroup by remember { mutableStateOf<ProdDayGroup?>(null) }
  var selectedPhotoIds by remember { mutableStateOf<Set<String>>(emptySet()) }
  var prevDayRef by remember { mutableLongStateOf(state.currentLocalDayEpoch) }

  LaunchedEffect(state.stores) {
    val activeStores = state.stores.filter { !it.isDeleted }
    if (activeStores.isNotEmpty() && activeStores.none { it.storeKey == selectedStoreKey }) {
      selectedStoreKey = activeStores.first().storeKey
    }
  }

  LaunchedEffect(state.currentLocalDayEpoch) {
    val newDay = state.currentLocalDayEpoch
    if (newDay != prevDayRef) {
      selectedDate = SarimLinkEngine.rolloverDateIfUnedited(selectedDate, prevDayRef, newDay, editingEntryId != null)
      prevDayRef = newDay
    }
  }

  var combinedPeriod by remember { mutableStateOf(SarimStoreSummary.Period.DAY) }
  var storePeriod by remember { mutableStateOf(SarimStoreSummary.Period.DAY) }

  val activeStores = remember(state.stores) { state.stores.filter { !it.isDeleted } }
  val selectedStore = activeStores.firstOrNull { it.storeKey == selectedStoreKey } ?: activeStores.firstOrNull()
  val linkedFormula = selectedStore?.let { st ->
    state.formulas.firstOrNull { !it.isDeleted && it.id == st.formulaId }
  }
  val formulaSummary = linkedFormula?.let { snap?.formulaSummaries?.get(it.id) }

  val grossNum = SarimFormat.parseSafeDouble(grossWeight) ?: 0.0
  val contNum = SarimFormat.parseSafeDouble(containerWeight) ?: 0.0
  val netKg = (grossNum - contNum).coerceAtLeast(0.0)
  val unitsNum = SarimFormat.parseSafeDouble(formulaUnits) ?: 0.0
  // Web parity: editing an entry of the same formula keeps its original (frozen) unit cost and gets its own units back as credit.
  val editingOriginal = editingEntryId?.let { id -> state.productionEntries.firstOrNull { it.id == id } }
  val sameFormulaEdit = editingOriginal != null && editingOriginal.formulaId == linkedFormula?.id
  // Standard costing: units carry what they actually cost to make (moving average of the pool), not today's material price.
  val poolUnitCost = linkedFormula?.let {
    com.example.data.repository.FormulaPool.averageUnitCost(it.id, state.factoryBatches, state.productionEntries, excludeEntryId = editingEntryId)
  }
  val liveUnitCost = poolUnitCost ?: formulaSummary?.totalCostPerUnit ?: 0.0
  val unitCost = if (sameFormulaEdit && editingOriginal!!.formulaUnitCost > 0.0 && netKg > 0.0) editingOriginal.formulaUnitCost else liveUnitCost
  val unitCredit = if (sameFormulaEdit) editingOriginal!!.formulaUnitsUsed else 0.0
  val totalFormulaCost = unitsNum * unitCost
  val costPerKg = if (netKg > 0.0001) totalFormulaCost / netKg else 0.0
  val salePricePerKg = selectedStore?.salePricePerKg ?: 0.0
  val profitPerKg = salePricePerKg - costPerKg
  val unitsAvailable = linkedFormula?.unitsAvailable ?: 0.0
  val insufficientUnits = unitsNum > unitsAvailable + unitCredit + 1e-9

  val overview = remember(activeStores, state.productionEntries, state.sales, state.stockTransfers, state.settlements, combinedPeriod, selectedDate, state.isAdmin, topView) {
    if (state.isAdmin && topView == ProdTopView.COMBINED) {
      SarimStoreSummary.summarize(
        activeStores.map { it.storeKey to it.name },
        state.productionEntries, state.sales, state.stockTransfers, combinedPeriod, selectedDate,
        state.settlements,
      )
    } else null
  }
  val dayRows = remember(activeStores, state.productionEntries, state.sales, state.stockTransfers, state.settlements, combinedPeriod, selectedDate, state.isAdmin, topView) {
    if (state.isAdmin && topView == ProdTopView.COMBINED) {
      SarimStoreSummary.dailyBreakdown(
        activeStores.map { it.storeKey to it.name },
        state.productionEntries, state.sales, state.stockTransfers, combinedPeriod, selectedDate,
        state.settlements,
      )
    } else emptyList()
  }
  val storeEntries = remember(state.productionEntries, selectedStoreKey) {
    state.productionEntries.filter { !it.isDeleted && it.storeKey == selectedStoreKey }
  }
  val storeStats = remember(storeEntries, selectedDate) { SarimStoreSummary.periodStats(storeEntries, selectedDate) }

  fun displayRecords(list: List<ProductionEntryEntity>): List<HistoryRecordDisplay<ProductionEntryEntity>> = list.map { p ->
    val pCostPerKg = if (p.netWeightKg > 0.0001) p.totalFormulaCost / p.netWeightKg else 0.0
    val pSalePerKg = if (p.netWeightKg > 0.0001) p.totalValue / p.netWeightKg else 0.0
    HistoryRecordDisplay(
      item = p,
      badges = recordBadges(isEdited = p.isEdited, isMerged = p.isMerged, createdBy = p.createdBy, managedBy = p.managedBy),
      dateEpoch = p.dateEpoch,
      createdTimeText = SarimFormat.formatDisplayTime(p.timeStr, p.createdAt),
      title = p.storeName,
      subtitle = "${p.formulaName} · ${SarimFormat.formatQty(p.formulaUnitsUsed, 2)} units",
      amountText = SarimFormat.formatKg(p.netWeightKg),
      amountColor = storeColorForKey(p.storeKey, palette.isDark),
      chipText = SarimFormat.formatRs(p.totalProfit, false, hideMoney),
      chipColor = if (p.totalProfit >= 0) palette.green else palette.red,
      detailMetrics = listOf(
        "Gross Weight" to SarimFormat.formatKg(p.grossWeightKg),
        "Container Weight" to SarimFormat.formatKg(p.containerWeightKg),
        "Net Weight" to SarimFormat.formatKg(p.netWeightKg),
        "Formula Units" to SarimFormat.formatQty(p.formulaUnitsUsed, 2),
        "Cost / kg" to SarimFormat.formatRs(pCostPerKg, true, hideMoney),
        "Sale / kg" to SarimFormat.formatRs(pSalePerKg, true, hideMoney),
        "Total Cost" to SarimFormat.formatRs(p.totalFormulaCost, false, hideMoney),
        "Total Value" to SarimFormat.formatRs(p.totalValue, false, hideMoney),
        "Total Profit" to SarimFormat.formatRs(p.totalProfit, false, hideMoney),
      ),
    )
  }

  LazyColumn(
    state = listState,
    modifier = Modifier.fillMaxSize(),
    contentPadding = sarimTabContentPadding(),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    // Header
    item {
      Column(verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap)) {
        if (state.isAdmin) {
          SarimToggleGroup(
            options = ProdTopView.entries,
            selected = topView,
            labelOf = { it.label },
            onSelect = { topView = it },
            testTagPrefix = "prod_view",
          )
        }
      }
    }

    if (topView == ProdTopView.STORE_ENTRY || !state.isAdmin) {
      item {
        SarimCard {
          SarimSectionHeader(
            shimmer = true,
            title = if (editingEntryId == null) "Manufacturing" else "Edit Production Entry",
            icon = SolarIcons.PrecisionManufacturing,
            accent = palette.green,
            subtitle = if (selectedStore != null && linkedFormula == null) "Assign a formula in Store Manager first." else null,
            // The units-available warning now shares the title line (web colours: good >= 10, warning < 10, danger <= 0).
            trailing = {
              if (selectedStore != null && linkedFormula == null) {
                SarimChip("No formula linked", palette.red)
              } else {
                val availTone = when {
                  unitsAvailable <= 0.0 -> palette.red
                  unitsAvailable < 10.0 -> palette.amber
                  else -> palette.green
                }
                SarimChip(
                  "${SarimFormat.formatQty(unitsAvailable, 2)} units available" + (linkedFormula?.name?.let { " · $it" } ?: ""),
                  availTone,
                )
              }
            },
          )

          // 2. Date
          SarimDatePickerField("Select Date", selectedDate, onDateSelected = { selectedDate = it }, testTag = "prod_date")

          // 3-4. Gross & Container weight
          Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SarimTextField(
              value = grossWeight,
              onValueChange = { grossWeight = it },
              label = "Gross Weight (kg)",
              placeholder = "0.000",
              suffixText = "kg",
              keyboardType = KeyboardType.Decimal,
              modifier = Modifier.weight(1f),
              testTag = "gross_wt",
            )
            SarimTextField(
              value = containerWeight,
              onValueChange = { containerWeight = it },
              label = "Container Weight (kg)",
              placeholder = "0.000",
              suffixText = "kg",
              keyboardType = KeyboardType.Decimal,
              modifier = Modifier.weight(1f),
              testTag = "cont_wt",
            )
          }

          // 5-6. Net Production + Dynamic Cost Value
          SarimTextField(
            value = SarimFormat.formatQty(netKg, 3),
            onValueChange = {},
            label = "Net Production (kg)",
            suffixText = "kg",
            readOnly = true,
            dashedReadOnly = true,
            testTag = "net_wt",
          )
          Text(
            // Per kg of net production (formula cost of the units used / net kg), with the units total as context.
            "Dynamic Cost: ${SarimFormat.formatRs(costPerKg, true, hideMoney)}/kg" +
              if (netKg > 0.0001) "  (${SarimFormat.formatRs(totalFormulaCost, true, hideMoney)} for ${SarimFormat.formatQty(unitsNum, 2)} unit(s))" else "",
            color = palette.red,
            style = TabularNumberStyle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
          )

          // 7. Select Store
          if (activeStores.isNotEmpty()) {
            SarimFieldLabel("Select Store")
            SarimToggleGroup(
              options = activeStores,
              selected = selectedStore ?: activeStores.first(),
              labelOf = { it.name },
              onSelect = { selectedStoreKey = it.storeKey },
              colorOf = { storeColorForKey(it.storeKey, palette.isDark) },
              testTagPrefix = "prod_store",
            )
          }

          // 8-10. Formula Units Used, Sale Price and Photo in a single row
          Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            SarimTextField(
              value = formulaUnits,
              onValueChange = { formulaUnits = it },
              label = "Formula Units Used",
              keyboardType = KeyboardType.Decimal,
              modifier = Modifier.weight(1f),
              testTag = "formula_units",
            )
            if (!hideMoney) {
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SarimFieldLabel("Sale Price (per kg)")
                Box(modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp), contentAlignment = Alignment.CenterStart) {
                  Text(
                    "${SarimFormat.formatRs(salePricePerKg, false, false)}/kg",
                    color = palette.green,
                    style = TabularNumberStyle.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
                    maxLines = 1,
                  )
                }
              }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              SarimFieldLabel(" ")
              PhotoAttachmentBar(
                photoUris = attachedPhotos,
                onAddUris = { attachedPhotos = attachedPhotos + it },
                onClearAll = { attachedPhotos = emptyList() },
                onViewPhotos = { idx -> viewModel.openPhotoViewer(attachedPhotos, idx) },
                onError = { msg -> viewModel.showDialog(AppDialogRequest("Photo Error", msg, tone = com.example.util.DialogTone.ERROR, cancelLabel = null)) },
                compact = true,
              )
            }
          }
          Text("Units of factory mixture consumed", color = palette.textMuted, fontSize = 11.sp)

          // Formula cost panel (web: prod-formula-cost-block)
          val scheme = MaterialTheme.colorScheme
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(16.dp))
              .background(lerp(scheme.surfaceContainerLow, palette.red, 0.08f))
              .border(1.dp, palette.red.copy(alpha = 0.34f), RoundedCornerShape(16.dp))
              .height(IntrinsicSize.Min),
          ) {
            Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(palette.red))
            Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Formula Unit Cost:", color = palette.textMuted, fontSize = 12.sp)
                Text(SarimFormat.formatRs(unitCost, true, hideMoney) + "/unit", color = palette.red, style = TabularNumberStyle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Bold))
              }
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Total Formula Cost:", color = palette.textMuted, fontSize = 12.sp)
                Text(SarimFormat.formatRs(totalFormulaCost, true, hideMoney), color = palette.red, style = TabularNumberStyle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Bold))
              }
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Cost per kg:", color = palette.textMuted, fontSize = 12.sp)
                Text(SarimFormat.formatRs(costPerKg, true, hideMoney) + "/kg", color = palette.red, style = TabularNumberStyle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Bold))
              }
              val recipeToday = formulaSummary?.totalCostPerUnit
              if (poolUnitCost != null && recipeToday != null && kotlin.math.abs(recipeToday - unitCost) > 0.5) {
                Text(
                  "Average cost of the units on hand (what they cost to make). Today's recipe costs " +
                    SarimFormat.formatRs(recipeToday, true, hideMoney) + " per unit.",
                  color = palette.textMuted,
                  fontSize = 11.sp,
                )
              }
            }
          }

          // Result box (web: prod-profit-block)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(16.dp))
              .background(lerp(scheme.surfaceContainerLow, palette.emerald, 0.08f))
              .border(1.dp, palette.emerald.copy(alpha = 0.34f), RoundedCornerShape(16.dp))
              .height(IntrinsicSize.Min),
          ) {
            Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(palette.emerald))
            Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Dynamic Cost Price:", color = palette.textMuted, fontSize = 12.5.sp)
                Text(SarimFormat.formatRs(costPerKg, true, hideMoney) + "/kg", color = palette.red, style = TabularNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold))
              }
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Sale Price:", color = palette.textMuted, fontSize = 12.5.sp)
                Text(SarimFormat.formatRs(salePricePerKg, true, hideMoney) + "/kg", color = palette.green, style = TabularNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.ExtraBold))
              }
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Profit (per kg):", color = palette.textMuted, fontSize = 12.5.sp)
                Text(SarimFormat.formatRs(if (netKg > 0.0) profitPerKg else 0.0, true, hideMoney), color = palette.emerald, style = TabularNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.ExtraBold))
              }
            }
          }

          if (insufficientUnits) {
            SarimCallout("Insufficient formula units available! Please reduce formula units used.", palette.amber)
          }

          val cancelEditAction: (() -> Unit)? = if (editingEntryId != null) {
            {
              val hasEdits = editingOriginal == null ||
                grossWeight != editingOriginal.grossWeightKg.toString() ||
                containerWeight != editingOriginal.containerWeightKg.toString() ||
                formulaUnits != editingOriginal.formulaUnitsUsed.toString() ||
                selectedStoreKey != editingOriginal.storeKey
              viewModel.requestCancelEdit(hasEdits) {
                editingEntryId = null; grossWeight = ""; containerWeight = "0"; formulaUnits = "1"; attachedPhotos = emptyList()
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
                testTag = "btn_cancel_edit_production",
              )
            }
            SarimPrimaryButton(
              modifier = Modifier.weight(1f),
              text = if (editingEntryId == null) "Save Production" else "Update Production",
              icon = if (editingEntryId == null) SolarIcons.Save else SolarIcons.Check,
              testTag = "btn_save_production",
              onClick = {
                if (SarimFormat.isFutureDate(selectedDate)) {
                  viewModel.showDialog(AppDialogRequest("Invalid Date", "Future dates are not allowed.", confirmLabel = "OK", cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (grossNum !in 0.001..1_000_000.0) {
                  viewModel.showDialog(AppDialogRequest("Invalid Weight", "Gross weight must be between 0.001 and 1,000,000 kg.", confirmLabel = "OK", cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (contNum < 0.0 || unitsNum <= 0.0) {
                  viewModel.showDialog(AppDialogRequest("Invalid Input", "Container weight must be >= 0 and formula units > 0.", tone = com.example.util.DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (grossNum - contNum <= 0.0) {
                  viewModel.showDialog(AppDialogRequest("Invalid Net Weight", "Net production must be greater than zero. Please check weights.", tone = com.example.util.DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                  return@SarimPrimaryButton
                }
                val store = selectedStore
                if (store == null) {
                  viewModel.showDialog(AppDialogRequest("Store Required", "Please select a store before saving production.", tone = com.example.util.DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                  return@SarimPrimaryButton
                }
                val formula = linkedFormula
                if (formula == null) {
                  viewModel.showDialog(AppDialogRequest("Formula Required", "No formula is linked to ${store.name}. Assign a formula in Store Manager first.", tone = com.example.util.DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (salePricePerKg <= 0.0) {
                  viewModel.showDialog(AppDialogRequest("Sale Price Missing", "Please set a sale price for ${store.name} in Store Manager first.", tone = com.example.util.DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (unitCost <= 0.0) {
                  viewModel.showDialog(AppDialogRequest("Formula Cost Missing", "This formula has no cost (no ingredients or ingredient costs are zero). Set the formula and ingredient costs first.", tone = com.example.util.DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
                  return@SarimPrimaryButton
                }
                if (insufficientUnits) {
                  val shortage = unitsNum - (unitsAvailable + unitCredit)
                  viewModel.showDialog(
                    AppDialogRequest(
                      "Not Enough Formula Units",
                      "Not enough formula units at ${store.name}\nAvailable: ${SarimFormat.formatQty(unitsAvailable + unitCredit, 2)} units\nRequested: ${SarimFormat.formatQty(unitsNum, 2)} units\nShortage: ${SarimFormat.formatQty(shortage, 2)} units",
                      tone = com.example.util.DialogTone.WARNING,
                      confirmLabel = "OK",
                      cancelLabel = null,
                    )
                  )
                  return@SarimPrimaryButton
                }
                viewModel.confirmSave(
  "Production Entry",
  listOf("Store" to store.name, "Date" to SarimFormat.formatDate(selectedDate), "Gross Weight" to grossWeight, "Container" to containerWeight, "Net Weight" to SarimFormat.formatKg(netKg), "Units" to formulaUnits),
  isUpdate = editingEntryId != null,
  ) {
  viewModel.launchSafely(
                  errorTitle = "Production Save Failed",
                  successMessage = "Production entry saved",
                  onSuccess = {
                    editingEntryId = null
                    grossWeight = ""
                    containerWeight = "0"
                    formulaUnits = "1"
                    attachedPhotos = emptyList()
                  },
                ) {
                  viewModel.repository.saveProductionEntry(
                    editingId = editingEntryId,
                    dateEpoch = selectedDate,
                    store = store,
                    formula = formula,
                    grossKg = grossNum,
                    containerKg = contNum,
                    unitsUsed = unitsNum,
                    unitCost = unitCost,
                    photoUris = attachedPhotos,
                    actor = state.signedInDisplayName.ifBlank { "Admin" },
                  )
                }
  }
              },
            )
          }
        }
      }
      if (state.isAdmin) {
        item {
         Column {
          val dayRows = SarimStoreSummary.storeDayHistory(storeEntries, selectedStoreKey, selectedDate)
          SarimSectionHeader(
            title = "${selectedStore?.name ?: "Store"} · ${SarimFormat.formatDate(selectedDate)}",
            icon = SolarIcons.Storefront,
            accent = palette.purple,
          )
          Spacer(Modifier.height(6.dp))
          if (dayRows.isEmpty()) {
            SarimEmptyState(
              title = "No records found for this selection.",
              subtitle = "Production saved for this store on this date will appear here.",
              icon = SolarIcons.PrecisionManufacturing,
              accent = palette.purple,
            )
          } else {
            val recs = displayRecords(dayRows)
            recs.forEachIndexed { idx, rec ->
              Box(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                LedgerRow(rec, idx) { sheetEntry = rec.item }
              }
            }
          }
         }
        }
      }
    } else {
      // Combined View (All Stores Overview wide card; comparison charts moved to Overview)
      item {
        SarimCard {
          SarimSectionHeader(
            shimmer = true,
            title = "Manufacturing",
            icon = SolarIcons.Storefront,
            accent = palette.purple,
          )
          SarimToggleGroup(SarimStoreSummary.Period.entries, combinedPeriod, { it.label }, { combinedPeriod = it })
          overview?.stores?.forEach { sum ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            StoreSummarySection(
              summary = sum,
              accent = storeColorForKey(sum.storeKey, palette.isDark),
              periodLabel = combinedPeriod.label,
              hideMoney = hideMoney,
              onCustomerClick = { id -> viewModel.openStandalone(StandaloneScreen.CustomerDetails(id)) },
            )
          }
          overview?.combined?.let { total ->
            HorizontalDivider(color = palette.cyan.copy(alpha = 0.45f), thickness = 1.5.dp)
            StoreSummarySection(
              summary = total,
              accent = palette.cyan,
              periodLabel = combinedPeriod.label,
              hideMoney = hideMoney,
              isTotal = true,
              onCustomerClick = { id -> viewModel.openStandalone(StandaloneScreen.CustomerDetails(id)) },
            )
          }
          if (dayRows.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            DayByDayBreakdown(dayRows)
          }
        }
      }
    }

    // Production History Accordion (admin only; entry-only for other roles)
    if (state.isAdmin && topView == ProdTopView.COMBINED) item {
      val entriesWithPhotos = remember(state.productionEntries) {
        state.productionEntries.filter { JsonCodecs.decodeStrings(it.photoUrisJson).isNotEmpty() }
      }
      val triggerMultiPhotoShare: (List<ProductionEntryEntity>) -> Unit = { chosen ->
        scope.launch {
          viewModel.postStatus("Preparing captioned photos…")
          SarimProductionPhotoShare.share(chosen, hideMoney) { viewModel.repository.photoData(it) }.fold(
            onSuccess = { (count, outcome) ->
              if (outcome == ShareOutcome.FAILED) {
                viewModel.postStatus("Unable to open the share sheet")
              } else {
                selectedPhotoIds = emptySet()
                viewModel.postStatus("Shared $count captioned photo(s) — summary copied to clipboard")
              }
            },
            onFailure = { err ->
              viewModel.postStatus(err.localizedMessage ?: "Failed to prepare captioned photos")
            },
          )
        }
      }
      SarimSectionHeader("Production History", icon = SolarIcons.History, accent = palette.purple)
      // Web share bar: appears once entries are marked; Clear / Share.
      if (selectedPhotoIds.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            "${selectedPhotoIds.size} entr${if (selectedPhotoIds.size == 1) "y" else "ies"} selected",
            color = palette.textPrimary,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
          )
          SarimSecondaryButton(
            text = "Clear",
            icon = SolarIcons.Close,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            testTag = "prod_clear_selected_photos_btn",
            onClick = { selectedPhotoIds = emptySet() },
          )
          SarimPrimaryButton(
            text = "Share",
            icon = SolarIcons.Share,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            testTag = "prod_share_selected_photos_btn",
            onClick = { triggerMultiPhotoShare(entriesWithPhotos.filter { it.id in selectedPhotoIds }) },
          )
        }
      }
      Spacer(Modifier.height(6.dp))
      val sourceEntries = state.productionEntries
      // One row per store per day: entries of the same store on the same date are combined.
      val groups = remember(sourceEntries) {
        sourceEntries
          .groupBy { Triple(it.dateStr.ifBlank { SarimFormat.dateInput(it.dateEpoch) }, it.storeKey, it.isReturn) }
          .map { (k, list) -> ProdDayGroup(id = "${k.first}|${k.second}|${k.third}", entries = list.sortedBy { it.createdAt }) }
          .sortedByDescending { it.dateEpoch }
      }
      val records = groups.map { g ->
        val pCostPerKg = if (g.netWeightKg > 0.0001) g.totalFormulaCost / g.netWeightKg else 0.0
        val pSalePerKg = if (g.netWeightKg > 0.0001) g.totalValue / g.netWeightKg else 0.0
        val photoCount = g.entries.sumOf { JsonCodecs.decodeStrings(it.photoUrisJson).size }
        val groupPhotos = g.entries.flatMap { JsonCodecs.decodeStrings(it.photoUrisJson) }
        val allSelected = g.entries.all { it.id in selectedPhotoIds }
        val chipLabel = SarimFormat.formatRs(g.totalProfit, false, hideMoney)
        val chipClr = if (g.totalProfit >= 0) palette.green else palette.red
        val first = g.entries.first()
        val groupTimeText = g.entries
          .mapNotNull { e -> SarimFormat.formatDisplayTime(e.timeStr, e.createdAt).takeIf { it.isNotBlank() } }
          .distinct()
          .let { times ->
            when {
              times.isEmpty() -> ""
              times.size == 1 -> times.first()
              else -> "${times.first()} to ${times.last()}"
            }
          }
        HistoryRecordDisplay(
          item = g,
          badges = recordBadges(isEdited = g.entries.any { it.isEdited }, isMerged = g.entries.any { it.isMerged }, createdBy = g.entries.firstNotNullOfOrNull { e -> e.createdBy?.takeIf { it.isNotBlank() } }, managedBy = g.entries.firstNotNullOfOrNull { e -> e.managedBy?.takeIf { it.isNotBlank() } }),
          dateEpoch = g.dateEpoch,
          createdTimeText = groupTimeText,
          title = first.storeName,
          subtitle = if (g.entries.size == 1) "${first.formulaName} · ${SarimFormat.formatQty(g.formulaUnitsUsed, 2)} units"
          else "${g.entries.size} entries · ${SarimFormat.formatQty(g.formulaUnitsUsed, 2)} units",
          amountText = SarimFormat.formatKg(g.netWeightKg),
          amountColor = storeColorForKey(first.storeKey, palette.isDark),
          chipText = chipLabel,
          chipColor = chipClr,
          footer = if (groupPhotos.isNotEmpty() && !first.isReturn) {
            {
              ProdPhotoActions(
                photoCount = groupPhotos.size,
                marked = allSelected,
                onView = { viewModel.openPhotoViewer(groupPhotos, 0) },
                onToggle = {
                  val ids = g.entries.filter { JsonCodecs.decodeStrings(it.photoUrisJson).isNotEmpty() }.map { it.id }.toSet()
                  selectedPhotoIds = if (allSelected) selectedPhotoIds - ids else selectedPhotoIds + ids
                },
                onHoldShare = {
                  triggerMultiPhotoShare(g.entries.filter { JsonCodecs.decodeStrings(it.photoUrisJson).isNotEmpty() })
                },
              )
            }
          } else null,
          detailMetrics = listOf(
            "Entries" to "${g.entries.size}",
            "Gross Weight" to SarimFormat.formatKg(g.grossWeightKg),
            "Container Weight" to SarimFormat.formatKg(g.containerWeightKg),
            "Net Weight" to SarimFormat.formatKg(g.netWeightKg),
            "Formula Units" to SarimFormat.formatQty(g.formulaUnitsUsed, 2),
            "Cost / kg" to SarimFormat.formatRs(pCostPerKg, true, hideMoney),
            "Sale / kg" to SarimFormat.formatRs(pSalePerKg, true, hideMoney),
            "Total Cost" to SarimFormat.formatRs(g.totalFormulaCost, false, hideMoney),
            "Total Value" to SarimFormat.formatRs(g.totalValue, false, hideMoney),
            "Total Profit" to SarimFormat.formatRs(g.totalProfit, false, hideMoney),
          ),
        )
      }
      AccordionHistoryList(
        records = records,
        yearSummary = { items -> SarimFormat.formatKg(items.sumOf { it.item.netWeightKg }) },
        monthSummary = { items -> SarimFormat.formatKg(items.sumOf { it.item.netWeightKg }) },
        daySummary = { items -> SarimFormat.formatKg(items.sumOf { it.item.netWeightKg }) },
        emptyIcon = SolarIcons.PrecisionManufacturing,
        itemKey = { it.id },
        focusRecordKey = state.pendingRecordFocus?.takeIf { it.targetKey == "production" }?.recordId?.let { rid ->
          groups.firstOrNull { g -> g.entries.any { it.id == rid } }?.id ?: rid
        },
        onFocusConsumed = { viewModel.consumePendingRecordFocus() },
        onItemClick = { rec ->
          val g = rec.item
          if (g.entries.size == 1) {
            sheetEntry = g.entries.first()
          } else {
            pickGroup = g
          }
        },
      )
    }
  }

  pickGroup?.let { g ->
    SarimGlassDialogShell(
      tone = DialogTone.CONFIRM,
      icon = SolarIcons.Scale,
      title = g.entries.first().storeName,
      chipLabel = "Entries",
      subtitle = "${SarimFormat.formatDate(g.dateEpoch)} · ${g.entries.size} records",
      onDismiss = { pickGroup = null },
      footerContent = {
        val withPhotos = g.entries.filter { JsonCodecs.decodeStrings(it.photoUrisJson).isNotEmpty() }
        val totalPhotos = withPhotos.sumOf { JsonCodecs.decodeStrings(it.photoUrisJson).size }
        if (totalPhotos > 0) {
          SarimGlassDialogButton(
            text = "Share all $totalPhotos photo(s)",
            solid = true,
            tone = DialogTone.CONFIRM,
            onClick = {
              pickGroup = null
              scope.launch {
                viewModel.postStatus("Preparing captioned photos…")
                SarimProductionPhotoShare.share(withPhotos, hideMoney) { viewModel.repository.photoData(it) }.fold(
                  onSuccess = { (count, outcome) ->
                    if (outcome == ShareOutcome.FAILED) {
                      viewModel.postStatus("Unable to open the share sheet")
                    } else {
                      viewModel.postStatus("Shared $count captioned photo(s) — summary copied to clipboard")
                    }
                  },
                  onFailure = { err ->
                    viewModel.postStatus(err.localizedMessage ?: "Failed to prepare captioned photos")
                  },
                )
              }
            },
            modifier = Modifier.fillMaxWidth(),
            testTag = "prod_share_group_photos_btn",
          )
        }
        SarimGlassDialogButton(
          text = "Close",
          solid = false,
          tone = DialogTone.CONFIRM,
          onClick = { pickGroup = null },
          modifier = Modifier.fillMaxWidth(),
        )
      },
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val scheme = MaterialTheme.colorScheme
        g.entries.forEachIndexed { i, e ->
          Surface(
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 52.dp)
              .clip(RoundedCornerShape(18.dp))
              .clickable { pickGroup = null; sheetEntry = e },
            shape = RoundedCornerShape(18.dp),
            color = scheme.surfaceContainerLow,
            border = BorderStroke(1.dp, palette.border.copy(alpha = 0.45f)),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                  "#${i + 1} · ${e.formulaName}",
                  color = palette.textPrimary,
                  fontSize = 14.sp,
                  fontWeight = FontWeight.SemiBold,
                )
                Text(
                  "${SarimFormat.formatDisplayTime(e.timeStr, e.createdAt).ifBlank { "—" }} · ${SarimFormat.formatKg(e.netWeightKg)}" +
                    JsonCodecs.decodeStrings(e.photoUrisJson).size.let { n -> if (n > 0) " · $n photo(s)" else "" },
                  color = palette.textMuted,
                  fontSize = 12.sp,
                )
              }
              Icon(SolarIcons.ChevronRight, contentDescription = "Open entry", tint = palette.textMuted, modifier = Modifier.size(18.dp))
            }
          }
        }
      }
    }
  }

  sheetEntry?.let { p ->
    val photos = remember(p.photoUrisJson) { JsonCodecs.decodeStrings(p.photoUrisJson) }
    val pCostPerKg = if (p.netWeightKg > 0.0001) p.totalFormulaCost / p.netWeightKg else 0.0
    val pSalePerKg = if (p.netWeightKg > 0.0001) p.totalValue / p.netWeightKg else 0.0
    val sheetTime = SarimFormat.formatDisplayTime(p.timeStr, p.createdAt)
    SarimRecordBottomSheet(
      title = p.storeName,
      subtitle = listOfNotNull(
        SarimFormat.formatDate(p.dateEpoch),
        sheetTime.takeIf { it.isNotBlank() },
        p.formulaName,
      ).joinToString(" · "),
      amountText = SarimFormat.formatKg(p.netWeightKg),
      amountColor = storeColorForKey(p.storeKey, palette.isDark),
      badgeText = SarimFormat.formatRs(p.totalProfit, false, hideMoney),
      badgeColor = if (p.totalProfit >= 0) palette.green else palette.red,
      metrics = listOf(
        "Gross Weight" to SarimFormat.formatKg(p.grossWeightKg),
        "Container Weight" to SarimFormat.formatKg(p.containerWeightKg),
        "Net Weight" to SarimFormat.formatKg(p.netWeightKg),
        "Formula Units Used" to SarimFormat.formatQty(p.formulaUnitsUsed, 2),
        "Cost / kg" to SarimFormat.formatRs(pCostPerKg, true, hideMoney),
        "Sale / kg" to SarimFormat.formatRs(pSalePerKg, true, hideMoney),
        "Total Cost" to SarimFormat.formatRs(p.totalFormulaCost, false, hideMoney),
        "Total Value" to SarimFormat.formatRs(p.totalValue, false, hideMoney),
        "Total Profit" to SarimFormat.formatRs(p.totalProfit, false, hideMoney),
      ),
      // View + Share sit together in one combined row; the footer dock keeps the standard Delete / Edit pair.
      extraContent = if (photos.isNotEmpty()) {
        {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            HistorySheetButton(
              text = "View ${photos.size}",
              kind = SheetButtonKind.SECONDARY,
              icon = SolarIcons.Visibility,
              modifier = Modifier.weight(1f),
              testTag = "prod_view_photos_btn",
              onClick = {
                sheetEntry = null
                viewModel.openPhotoViewer(photos, 0)
              },
            )
            HistorySheetButton(
              text = "Share ${photos.size}",
              kind = SheetButtonKind.SECONDARY,
              icon = SolarIcons.Share,
              modifier = Modifier.weight(1f),
              testTag = "prod_share_captioned_btn",
              onClick = {
                sheetEntry = null
                scope.launch {
                  viewModel.postStatus("Preparing captioned photos…")
                  SarimProductionPhotoShare.share(listOf(p), hideMoney) { viewModel.repository.photoData(it) }.fold(
                    onSuccess = { (count, outcome) ->
                      if (outcome == ShareOutcome.FAILED) {
                        viewModel.postStatus("Unable to open the share sheet")
                      } else {
                        viewModel.postStatus("Shared $count captioned photo(s) — summary copied to clipboard")
                      }
                    },
                    onFailure = { err ->
                      viewModel.postStatus(err.localizedMessage ?: "Failed to prepare captioned photos")
                    },
                  )
                }
              },
            )
          }
        }
      } else null,
      onDismiss = { sheetEntry = null },
      onEdit = {
        if (YearCloseMerge.isMergedId(p.id)) {
          viewModel.showDialog(AppDialogRequest("Action Not Allowed", "Merged opening balance records cannot be edited directly.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
        } else {
          val retOwner = if (p.isReturn) state.settlements.firstOrNull { !it.isDeleted && it.returnEntryId == p.id } else null
          if (retOwner != null) {
            viewModel.showDialog(AppDialogRequest("Action Not Allowed", "This return belongs to ${retOwner.repName}'s Calculator settlement (${retOwner.dateStr}). Delete that Calculator settlement to edit or remove it.", tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
          } else {
            editingEntryId = p.id
            selectedDate = p.dateEpoch
            selectedStoreKey = p.storeKey
            grossWeight = p.grossWeightKg.toString()
            containerWeight = p.containerWeightKg.toString()
            formulaUnits = p.formulaUnitsUsed.toString()
            attachedPhotos = photos
            topView = ProdTopView.STORE_ENTRY
            scope.launch { listState.animateScrollToItem(0) }
          }
        }
      },
      onDelete = {
        val blockReason = SarimLinkEngine.getProductionDeleteBlockReason(
          entry = p,
          production = state.productionEntries,
          settlements = state.settlements,
          stockTransfers = state.stockTransfers,
          sales = state.sales,
        )
        if (blockReason != null) {
          viewModel.showDialog(AppDialogRequest("Action Not Allowed", blockReason, tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
        } else {
          val dateKey = SarimFormat.dateInput(p.dateEpoch)
          val salesOnDate = state.sales.count {
            !it.isDeleted && !it.isRepSale && !it.isRepReturn && !it.isRepTransfer &&
              it.mode == "SALE" && it.storeKey.equals(p.storeKey, ignoreCase = true) &&
              SarimFormat.dateInput(it.dateEpoch) == dateKey
          }
          val msg = buildString {
            if (p.isReturn) {
              append("Remove this stock return record?")
              append("\nStore: ${p.storeName}")
              append("\nDate: $dateKey")
              append("\nQty Returned: ${SarimFormat.formatKg(p.netWeightKg)}")
              if (!p.returnLogId.isNullOrBlank()) {
                append("\n\nNote: This will decrease available stock by ${SarimFormat.formatKg(p.netWeightKg)} on $dateKey (its return log is removed with it).")
              } else {
                append("\n\nNo return log is attached to this record.")
              }
              if (salesOnDate > 0) append("\n\nWarning: $salesOnDate sale(s) exist on this date — those records may be affected.")
            } else {
              append("Permanently delete this production record?")
              append("\nStore: ${p.storeName}")
              append("\nDate: $dateKey")
              append("\nNet Qty: ${SarimFormat.formatKg(p.netWeightKg)}")
              if (p.grossWeightKg > 0.0) {
                append("\nGross / Tare: ${SarimFormat.formatKg(p.grossWeightKg)} / ${SarimFormat.formatKg(p.containerWeightKg)}")
              }
              append("\n\nNote: ${SarimFormat.formatKg(p.netWeightKg)} will be removed from $dateKey inventory.")
              if (salesOnDate > 0) {
                append("\n\nWarning: $salesOnDate sale(s) on this date for ${p.storeName} will remain on record, but available stock will drop.")
              }
            }
            append("\n\nThis cannot be undone.")
          }
          viewModel.showDialog(
            AppDialogRequest(
              title = if (p.isReturn) "Remove Return" else "Delete Production",
              body = msg,
              tone = DialogTone.PERMANENT,
              confirmLabel = if (p.isReturn) "Remove" else "Delete",
              onConfirm = {
                viewModel.launchSafely(
                  errorTitle = "Delete Failed",
                  successMessage = if (p.isReturn) "Return removed" else "Production entry deleted",
                ) {
                  viewModel.repository.deleteProductionEntry(p.id)
                }
              },
            )
          )
        }
      },
    )
  }
}


/** Web `sxBreakdown`: collapsible "Sold by customer" list; rows open the customer. */
@Composable
private fun SoldByCustomerBreakdown(
  entries: List<SarimStoreSummary.CustomerSold>,
  onCustomerClick: (String) -> Unit,
) {
  val palette = LocalSarimPalette.current
  var open by remember { mutableStateOf(false) }
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 6.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text("Sold by customer", color = palette.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
      Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("${entries.size}", color = palette.textMuted, fontSize = 12.sp)
        Icon(
          imageVector = if (open) SolarIcons.KeyboardArrowUp else SolarIcons.KeyboardArrowDown,
          contentDescription = if (open) "Collapse" else "Expand",
          tint = palette.textMuted,
          modifier = Modifier.size(16.dp),
        )
      }
    }
    if (open) {
      if (entries.isEmpty()) {
        Text("No sales in this period.", color = palette.textMuted, fontSize = 12.sp)
      }
      entries.forEach { e ->
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .then(if (e.customerId.isNotBlank()) Modifier.clickable { onCustomerClick(e.customerId) } else Modifier)
            .padding(vertical = 4.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(e.name, color = if (e.customerId.isNotBlank()) palette.cyan else palette.textMuted, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
          Text(SarimFormat.formatKg(e.kg), color = palette.textPrimary, style = TabularNumberStyle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold))
        }
      }
    }
  }
}

/** Day-by-day list for Week / Month: made, returned, sold, what was left that day and who bought it. */
@Composable
private fun DayByDayBreakdown(rows: List<SarimStoreSummary.DayRow>) {
  val palette = LocalSarimPalette.current
  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text("Day by day", color = palette.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    rows.forEach { r ->
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
          Text(SarimFormat.formatDate(r.dayEpoch), color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
          Text("${SarimFormat.formatKg(r.remaining)} left", color = if (r.remaining > 0.0) palette.green else palette.amber, style = TabularNumberStyle.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold))
        }
        val parts = buildList {
          if (r.opening > 0.0001) add("${SarimFormat.formatKg(r.opening)} from before")
          if (r.production > 0.0001) add("${SarimFormat.formatKg(r.production)} made")
          if (r.returns > 0.0001) add("${SarimFormat.formatKg(r.returns)} returned")
          add("${SarimFormat.formatKg(r.sold)} sold")
        }
        Text(parts.joinToString(" · "), color = palette.textMuted, fontSize = 11.5.sp)
        if (r.customers.isNotEmpty()) {
          val shown = r.customers.take(4).joinToString(" · ") { "${it.name} ${SarimFormat.formatKg(it.kg)}" }
          val more = r.customers.size - 4
          Text(
            "Sold to: $shown" + if (more > 0) " · +$more more" else "",
            color = palette.textMuted, fontSize = 11.5.sp,
          )
        }
      }
    }
  }
}

/** Flat per-store / "Total combined" section inside All Stores Overview wide card. */
@Composable
private fun StoreSummarySection(
  summary: SarimStoreSummary.StoreSummary,
  accent: androidx.compose.ui.graphics.Color,
  periodLabel: String,
  hideMoney: Boolean,
  onCustomerClick: (String) -> Unit,
  isTotal: Boolean = false,
) {
  val palette = LocalSarimPalette.current
  val money = { v: Double -> SarimFormat.formatRs(v, false, hideMoney) }
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(modifier = Modifier.width(4.dp).height(18.dp).clip(RoundedCornerShape(2.dp)).background(accent))
        Text(summary.name, color = accent, fontFamily = FrauncesFontFamily, fontWeight = FontWeight.Bold, fontSize = 16.sp)
      }
      SarimChip(periodLabel, palette.textMuted)
    }
    if (isTotal) {
      val margin = summary.marginPercent
      Text("Net profit", color = palette.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
      Text(money(summary.profit), color = if (summary.profit >= 0) palette.emerald else palette.red, fontFamily = FrauncesFontFamily, fontSize = 26.sp, fontWeight = FontWeight.Bold)
      Text(
        "on ${money(summary.value)} total value" + (margin?.let { " · $it% margin" } ?: ""),
        color = palette.textMuted, fontSize = 11.5.sp,
      )
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SarimStatTile("Total value", money(summary.value), Modifier.weight(1f), palette.green)
        SarimStatTile("Total cost", money(summary.cost), Modifier.weight(1f), palette.red)
      }
    }
    Text(if (isTotal) "Total remaining" else "Remaining stock", color = palette.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
      Text(SarimFormat.formatKg(summary.remaining), color = palette.textPrimary, fontFamily = FrauncesFontFamily, fontSize = 24.sp, fontWeight = FontWeight.Bold)
      summary.percentLeft?.let { SarimChip("$it% left", if (summary.remaining > 0) palette.green else palette.amber) }
    }
    Text(
      "${SarimFormat.formatKg(summary.totalIn)} in · ${SarimFormat.formatKg(summary.sold)} sold",
      color = palette.textMuted, fontSize = 11.5.sp,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      SarimStatTile(if (isTotal) "Fresh production" else "Produced", SarimFormat.formatKg(summary.production), Modifier.weight(1f), palette.green)
      if (summary.returns > 0.0) {
        SarimStatTile(if (isTotal) "Total returns" else "Returns received", SarimFormat.formatKg(summary.returns), Modifier.weight(1f), palette.amber)
      }
      SarimStatTile(if (isTotal) "Total sold" else "Sold (Sales tab)", SarimFormat.formatKg(summary.sold), Modifier.weight(1f), palette.red)
    }
    SoldByCustomerBreakdown(summary.soldByCustomer, onCustomerClick)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      SarimStatTile("Formula units", SarimFormat.formatQty(summary.formulaUnits, 2), Modifier.weight(1f), palette.amber)
      SarimStatTile("Formula cost", money(summary.formulaCost), Modifier.weight(1f), palette.red)
    }
    if (!isTotal) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SarimStatTile("Total value", money(summary.value), Modifier.weight(1f), palette.green)
        SarimStatTile(
          "Net profit", money(summary.profit), Modifier.weight(1f), palette.emerald,
          subText = summary.marginPercent?.let { "$it% margin" },
        )
      }
    }
  }
}

/** All production entries of one store on one day, shown as a single history row. */
private data class ProdDayGroup(val id: String, val entries: List<ProductionEntryEntity>) {
  val dateEpoch: Long get() = entries.first().dateEpoch
  val grossWeightKg: Double get() = entries.sumOf { it.grossWeightKg }
  val containerWeightKg: Double get() = entries.sumOf { it.containerWeightKg }
  val netWeightKg: Double get() = entries.sumOf { it.netWeightKg }
  val formulaUnitsUsed: Double get() = entries.sumOf { it.formulaUnitsUsed }
  val totalFormulaCost: Double get() = entries.sumOf { it.totalFormulaCost }
  val totalValue: Double get() = entries.sumOf { it.totalValue }
  val totalProfit: Double get() = entries.sumOf { it.totalProfit }
}

/**
 * Port of web `prodPhotoStripHtml`: a "Photo ×N" badge (opens the viewer) and a mark box — tap to mark the
 * entry for sharing, hold 3 seconds to share it straight away.
 */
@Composable
private fun ProdPhotoActions(
  photoCount: Int,
  marked: Boolean,
  onView: () -> Unit,
  onToggle: () -> Unit,
  onHoldShare: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Surface(
      shape = RoundedCornerShape(50),
      color = palette.cyan.copy(alpha = 0.14f),
      border = BorderStroke(1.dp, palette.cyan.copy(alpha = 0.36f)),
      modifier = Modifier
        .defaultMinSize(minHeight = 40.dp)
        .clip(RoundedCornerShape(50))
        .testTag("prod_row_photo_badge")
        .clickable(onClick = onView),
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(SolarIcons.Visibility, contentDescription = null, tint = palette.cyan, modifier = Modifier.size(16.dp))
        Text(
          if (photoCount > 1) "$photoCount Photos" else "Photo",
          color = palette.cyan,
          fontSize = 12.5.sp,
          fontWeight = FontWeight.Bold,
        )
      }
    }
    ProdPhotoMarkBox(marked = marked, onToggle = onToggle, onHoldShare = onHoldShare)
  }
}

private const val PROD_PHOTO_HOLD_MS = 3000L

@Composable
private fun ProdPhotoMarkBox(marked: Boolean, onToggle: () -> Unit, onHoldShare: () -> Unit) {
  val palette = LocalSarimPalette.current
  val haptic = LocalHapticFeedback.current
  val scope = rememberCoroutineScope()
  val progress = remember { Animatable(0f) }
  val currentToggle by rememberUpdatedState(onToggle)
  val currentHold by rememberUpdatedState(onHoldShare)
  val ring = palette.green
  val track = palette.textMuted.copy(alpha = 0.5f)
  Box(
    modifier = Modifier
      .size(40.dp)
      .testTag("prod_photo_mark_box")
      .pointerInput(Unit) {
        awaitEachGesture {
          val down = awaitFirstDown()
          down.consume()
          val anim = scope.launch {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(PROD_PHOTO_HOLD_MS.toInt(), easing = LinearEasing))
          }
          var timedOut = true
          val up = withTimeoutOrNull(PROD_PHOTO_HOLD_MS) {
            val r = waitForUpOrCancellation()
            timedOut = false
            r
          }
          anim.cancel()
          scope.launch { progress.snapTo(0f) }
          when {
            timedOut -> {
              haptic.performHapticFeedback(HapticFeedbackType.LongPress)
              currentHold()
              waitForUpOrCancellation()
            }
            up != null -> {
              up.consume()
              currentToggle()
            }
          }
        }
      },
    contentAlignment = Alignment.Center,
  ) {
    Canvas(Modifier.fillMaxSize()) {
      val inset = 4.dp.toPx()
      val boxSize = Size(size.width - inset * 2, size.height - inset * 2)
      val corner = CornerRadius(8.dp.toPx())
      if (marked) {
        drawRoundRect(ring, Offset(inset, inset), boxSize, corner)
      } else {
        drawRoundRect(track, Offset(inset, inset), boxSize, corner, style = Stroke(2.dp.toPx()))
      }
      if (progress.value > 0f) {
        drawArc(
          color = ring,
          startAngle = -90f,
          sweepAngle = 360f * progress.value,
          useCenter = false,
          topLeft = Offset(1.dp.toPx(), 1.dp.toPx()),
          size = Size(size.width - 2.dp.toPx(), size.height - 2.dp.toPx()),
          style = Stroke(3.dp.toPx()),
        )
      }
    }
    if (marked) {
      Icon(
        imageVector = SolarIcons.Check,
        contentDescription = "Marked",
        tint = contrastInkOn(ring),
        modifier = Modifier.size(20.dp),
      )
    }
  }
}
