package com.example.ui.tabs

import com.example.platform.epochMillis

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import com.example.data.local.FactoryBatchEntity
import com.example.data.local.FormulaEntity
import com.example.data.local.codec.JsonCodecs
import com.example.data.model.StandaloneScreen
import com.example.data.model.TimePeriod
import com.example.data.repository.FormulaCalculator
import com.example.data.repository.summary.SarimFactorySummary
import com.example.data.repository.SarimLinkEngine
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.ui.theme.SarimLayout
import com.example.ui.theme.SarimShapes
import com.example.util.feedback.AppDialogRequest
import com.example.util.feedback.DialogTone
import com.example.util.format.SarimDisplayNames
import com.example.util.format.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.launch
import com.example.ui.components.dialogs.*
import com.example.ui.components.ledger.*

private enum class InventorySort(val label: String) {
  MATERIAL("Material"),
  TOTAL_VALUE("Total Value"),
}

private data class IngredientLine(
  val id: String,
  val name: String,
  val kg: Double,
  val cost: Double,
  val missing: Boolean,
  val shortKg: Double,
)

/** Nothing -> "No formula", one -> plain label, 2+ -> toggle. */
@Composable
private fun FormulaChoice(
  options: List<FormulaEntity>,
  selected: FormulaEntity?,
  testTagPrefix: String = "factory_formula",
  onSelect: (FormulaEntity) -> Unit,
) {
  val palette = LocalSarimPalette.current
  when {
    options.isEmpty() || selected == null -> Text("No formula", color = palette.textMuted, fontSize = 13.sp)
    options.size == 1 -> Text(options.first().name, color = palette.green, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    else -> SarimToggleGroup(
      options = options,
      selected = selected,
      labelOf = { it.name },
      onSelect = onSelect,
      testTagPrefix = testTagPrefix,
    )
  }
}

@Composable
fun FactoryTab(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()
  val listState = rememberLazyListState()
  val snap = state.snapshot
  val hideMoney = state.hideMoneyFigures
  val hideIngredients = state.hideFormulaIngredients

  var factoryDate by remember { mutableLongStateOf(epochMillis()) }
  var selectedFormulaId by remember { mutableStateOf("") }
  var unitsText by remember { mutableStateOf("1") }
  var availFormulaId by remember { mutableStateOf("") }
  var invSort by remember { mutableStateOf(InventorySort.MATERIAL) }
  var invAsc by remember { mutableStateOf(true) }
  var summaryPeriod by remember { mutableStateOf(TimePeriod.DAILY) }
  var showMaterialsBreakdown by remember { mutableStateOf(false) }
  var editingBatchId by remember { mutableStateOf<String?>(null) }
  var sheetBatch by remember { mutableStateOf<FactoryBatchEntity?>(null) }
  var prevDayRef by remember { mutableLongStateOf(state.currentLocalDayEpoch) }

  LaunchedEffect(state.currentLocalDayEpoch) {
    val newDay = state.currentLocalDayEpoch
    if (newDay != prevDayRef) {
      factoryDate = SarimLinkEngine.rolloverDateIfUnedited(factoryDate, prevDayRef, newDay, editingBatchId != null)
      prevDayRef = newDay
    }
  }

  val liveFormulas = remember(state.formulas) { state.formulas.filter { !it.isDeleted } }
  val liveMaterials = remember(state.rawMaterials) { state.rawMaterials.filter { !it.isDeleted } }
  val liveBatches = remember(state.factoryBatches) { state.factoryBatches.filter { !it.isDeleted } }
  val liveProduction = remember(state.productionEntries) { state.productionEntries.filter { !it.isDeleted } }
  val pools = remember(liveBatches, liveProduction) {
    SarimLinkEngine.computeUnitPools(liveBatches, liveProduction)
  }

  // Only formulas selected on a store in Store Manager can be produced.
  val usedFormulaIds = remember(state.stores) {
    state.stores.filter { !it.isDeleted && it.formulaId.isNotBlank() }.map { it.formulaId }.toSet()
  }
  val editingFormulaId = editingBatchId?.let { id -> liveBatches.firstOrNull { it.id == id }?.formulaId }
  val entryFormulas = remember(liveFormulas, usedFormulaIds, editingFormulaId) {
    liveFormulas.filter { it.id in usedFormulaIds || it.id == editingFormulaId }
  }
  // Units Available also keeps formulas that still have stock even if no store uses them any more.
  val availFormulas = remember(liveFormulas, usedFormulaIds, pools) {
    liveFormulas.filter { it.id in usedFormulaIds || (pools[it.id]?.available ?: it.unitsAvailable) > 0.0 }
  }

  LaunchedEffect(entryFormulas, editingBatchId) {
    if (entryFormulas.isEmpty()) {
      if (editingBatchId == null) selectedFormulaId = ""
    } else if (entryFormulas.none { it.id == selectedFormulaId }) {
      selectedFormulaId = (
        entryFormulas.firstOrNull { JsonCodecs.decodeIngredients(it.ingredientsJson).isNotEmpty() }
          ?: entryFormulas.first()
        ).id
    }
  }
  LaunchedEffect(availFormulas) {
    if (availFormulas.isEmpty()) {
      availFormulaId = ""
    } else if (availFormulas.none { it.id == availFormulaId }) {
      availFormulaId = (
        availFormulas.firstOrNull { JsonCodecs.decodeIngredients(it.ingredientsJson).isNotEmpty() }
          ?: availFormulas.first()
        ).id
    }
  }

  val selectedFormula = entryFormulas.firstOrNull { it.id == selectedFormulaId }
    ?: entryFormulas.firstOrNull { JsonCodecs.decodeIngredients(it.ingredientsJson).isNotEmpty() }
    ?: entryFormulas.firstOrNull()
  LaunchedEffect(selectedFormula?.id) {
    val fid = selectedFormula?.id
    if (!fid.isNullOrBlank() && availFormulas.any { it.id == fid }) {
      availFormulaId = fid
    }
  }
  val selectedSummary = selectedFormula?.let { snap?.formulaSummaries?.get(it.id) }
  val unitsInt = (SarimFormat.parseSafeDouble(unitsText)?.toInt() ?: 0).coerceAtLeast(0)
  val previewUnits = unitsInt.coerceAtLeast(1)
  val batchTotalCost = (selectedSummary?.totalCostPerUnit ?: 0.0) * previewUnits
  val flattenedAdditionalPerUnit = selectedFormula?.let { sf ->
    val fromSummary = ((selectedSummary?.totalCostPerUnit ?: 0.0) - (selectedSummary?.rawMaterialCostPerUnit ?: 0.0))
      .coerceAtLeast(0.0)
    if (selectedSummary != null) fromSummary else sf.additionalCostPerUnit
  } ?: 0.0

  val ingredientLines = remember(selectedFormula, previewUnits, liveFormulas, liveMaterials) {
    if (selectedFormula == null) emptyList() else {
      val mats = liveMaterials.associateBy { it.id }
      val formulasById = liveFormulas.associateBy { it.id }
      FormulaCalculator.flattenRawMaterials(selectedFormula, previewUnits.toDouble(), formulasById, mats)
        .map { (matId, kg) ->
          val mat = mats[matId]
          IngredientLine(
            id = matId,
            name = mat?.name?.takeIf { it.isNotBlank() }
              ?: SarimDisplayNames.materialName(matId, "", liveMaterials, liveFormulas),
            kg = kg,
            cost = kg * (mat?.avgCostPerKg ?: 0.0),
            missing = mat == null,
            shortKg = if (mat != null && mat.stockKg + 1e-6 < kg) kg - mat.stockKg else 0.0,
          )
        }
    }
  }

  LazyColumn(
    state = listState,
    modifier = Modifier.fillMaxSize().testTag("factory_list"),
    contentPadding = sarimTabContentPadding(),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    // The formula picker sits right under the app header.
    item {
      FormulaChoice(entryFormulas, selectedFormula, testTagPrefix = "factory_formula") { selectedFormulaId = it.id }
    }

    // 1. Factory Production Entry
    item {
      SarimCard {
        SarimSectionHeader(
          shimmer = true,
          title = if (editingBatchId == null) "Factory" else "Edit Factory Batch",
          icon = SolarIcons.Factory,
          accent = palette.green,
          trailing = {
            if (editingBatchId != null) {
              val origBatch = liveBatches.firstOrNull { it.id == editingBatchId }
              val hasEdits = origBatch == null ||
                selectedFormulaId != origBatch.formulaId ||
                unitsInt != origBatch.unitsProduced.toInt().coerceAtLeast(1) ||
                SarimFormat.dateInput(factoryDate) != (origBatch.dateStr.ifBlank { SarimFormat.dateInput(origBatch.dateEpoch) })
              TextButton(
                onClick = {
                  viewModel.requestCancelEdit(hasEdits) {
                    editingBatchId = null
                    unitsText = "1"
                    factoryDate = epochMillis()
                  }
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
              ) {
                Text("Cancel Edit", color = palette.amber)
              }
            }
            SarimDatePickerField("", factoryDate, onDateSelected = { factoryDate = it }, modifier = Modifier.width(140.dp), testTag = "factory_date")
          },
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
          SarimTextField(
            value = unitsText,
            onValueChange = { unitsText = it.filter { ch -> ch.isDigit() } },
            label = "Units to Produce",
            keyboardType = KeyboardType.Number,
            modifier = Modifier.weight(1f),
            testTag = "factory_production_units",
          )
          if (!hideMoney) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
              SarimFieldLabel("Total Cost")
              SarimCallout(
                text = SarimFormat.formatRs(batchTotalCost, true, false),
                toneColor = palette.red,
                icon = null,
                modifier = Modifier.defaultMinSize(minHeight = SarimFieldDefaults.MinHeight),
              )
            }
          }
        }

        // Formula preview (flattened through sub-formulas, live cost + stock check)
        val previewAccent = if (selectedFormula != null) palette.green else palette.textMuted
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clip(SarimShapes.Small)
            .background(lerp(MaterialTheme.colorScheme.surfaceContainerHigh, previewAccent, if (selectedFormula != null) 0.08f else 0.03f))
            .height(IntrinsicSize.Min),
        ) {
          Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(previewAccent))
          Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (selectedFormula == null) {
              Text(
                "No formula selected. Choose a formula for a store in Store Manager first.",
                color = palette.textMuted,
                fontSize = 12.5.sp,
              )
            } else {
              Text(
                "${selectedFormula.name} Formula ($previewUnits ${if (previewUnits == 1) "Unit" else "Units"})",
                color = palette.green,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
              )
              if (hideIngredients) {
                val hasShortage = ingredientLines.any { it.missing || it.shortKg > 0.0 }
                Text(
                  if (hasShortage) "Formula ingredients and cost details are hidden. Required inventory is short for this batch."
                  else "Formula ingredients and cost details are hidden for your role.",
                  color = if (hasShortage) palette.amber else palette.textMuted,
                  fontSize = 12.sp,
                )
              } else if (ingredientLines.isEmpty()) {
                Text("No ingredients configured yet. Edit in Formula Store.", color = palette.textMuted, fontSize = 12.sp)
                TextButton(
                  onClick = { viewModel.openStandalone(StandaloneScreen.FormulaEdit(selectedFormula.id)) },
                  modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                  contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                ) {
                  Text("Edit ${selectedFormula.name} in Formula Store", color = palette.cyan, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
              } else {
                ingredientLines.forEach { line ->
                  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                      Text("${line.name} (${SarimFormat.formatKg(line.kg)})", color = palette.textPrimary, fontSize = 12.sp)
                      when {
                        line.missing -> Text("(not in inventory)", color = palette.red, fontSize = 11.sp)
                        line.shortKg > 0.0 -> Text("(short ${SarimFormat.formatKg(line.shortKg)})", color = palette.amber, fontSize = 11.sp)
                      }
                    }
                    Text(
                      SarimFormat.formatRs(line.cost, true, hideMoney),
                      color = palette.textPrimary,
                      style = TabularNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                    )
                  }
                }
                if (flattenedAdditionalPerUnit > 0.0) {
                  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                      "Additional Cost (${SarimFormat.formatRs(flattenedAdditionalPerUnit, false, hideMoney)} per unit)",
                      color = palette.red,
                      fontSize = 12.sp,
                      modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    Text(
                      SarimFormat.formatRs(flattenedAdditionalPerUnit * previewUnits, true, hideMoney),
                      color = palette.red,
                      style = TabularNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                    )
                  }
                }
              }
            }
          }
        }

        SarimPrimaryButton(
          text = if (editingBatchId == null) "Save Factory Production" else "Update Factory Production",
          icon = if (editingBatchId == null) SolarIcons.Save else SolarIcons.Check,
          testTag = "btn_save_factory",
          onClick = {
            if (SarimFormat.isFutureDate(factoryDate)) {
              viewModel.showDialog(AppDialogRequest("Invalid Date", "Future dates are not allowed.", confirmLabel = "OK", cancelLabel = null))
              return@SarimPrimaryButton
            }
            if (selectedFormula == null) {
              viewModel.showDialog(AppDialogRequest("No Formula", "Select a formula for a store in Store Manager before saving production.", confirmLabel = "OK", cancelLabel = null))
              return@SarimPrimaryButton
            }
            if (unitsInt < 1) {
              viewModel.showDialog(AppDialogRequest("Invalid Units", "Units to produce must be at least 1.", confirmLabel = "OK", cancelLabel = null))
              return@SarimPrimaryButton
            }
            val editId = editingBatchId
            val origBatch = editId?.let { id -> liveBatches.firstOrNull { it.id == id } }
            val matsById = liveMaterials.associateBy { it.id }
            val formulasById = liveFormulas.associateBy { it.id }
            val restoredByMatId = origBatch?.let { ob ->
              JsonCodecs.decodeFormulaMaterialsUsed(ob.materialsUsedJson)
                .groupBy { it.id }
                .mapValues { (_, list) -> list.sumOf { it.quantity } }
            }.orEmpty()
            val neededFlattened = FormulaCalculator.flattenRawMaterials(selectedFormula, unitsInt.toDouble(), formulasById, matsById)
            if (neededFlattened.isEmpty()) {
              viewModel.showDialog(
                AppDialogRequest(
                  "No Formula Configured",
                  "No formula configured for this store. Assign a formula to it in Store Manager first.",
                  tone = DialogTone.WARNING,
                  confirmLabel = "OK",
                  cancelLabel = null,
                )
              )
              return@SarimPrimaryButton
            }
            val missingMats = neededFlattened.keys.filter { matsById[it] == null }
            val shortageText = if (missingMats.isNotEmpty()) {
              if (hideIngredients) {
                "Cannot produce: required raw materials are missing from inventory. Ask an admin to update inventory."
              } else {
                val names = missingMats.joinToString(", ") { "\"${SarimDisplayNames.materialName(it, "", liveMaterials, liveFormulas)}\"" }
                "Cannot produce: $names ${if (missingMats.size == 1) "is" else "are"} not in Raw Material Inventory. " +
                  "Add ${if (missingMats.size == 1) "it" else "them"} with the Add Raw Material button first."
              }
            } else {
              val shortList = neededFlattened.mapNotNull { (matId, needKg) ->
                val mat = matsById.getValue(matId)
                val available = mat.stockKg + (restoredByMatId[matId] ?: 0.0)
                if (available + 1e-6 < needKg) Triple(mat.name, available, needKg) else null
              }
              if (shortList.isNotEmpty() && hideIngredients) {
                "Cannot produce: insufficient raw material stock for this batch. Ask an admin to restock."
              } else {
                SarimLinkEngine.factoryShortageMessage(shortList)
              }
            }
            if (shortageText != null) {
              viewModel.showDialog(
                AppDialogRequest(
                  title = "Something went wrong",
                  body = shortageText,
                  tone = DialogTone.ERROR,
                  confirmLabel = "OK",
                  cancelLabel = null,
                )
              )
              return@SarimPrimaryButton
            }

            val saveSummary = FormulaCalculator.computeFormulaSummary(selectedFormula, formulasById, matsById)
            val saveTotalCost = saveSummary.totalCostPerUnit * unitsInt
            val saveCostPerUnit = if (unitsInt > 0) saveTotalCost / unitsInt else 0.0
            val lowAfter = if (!hideIngredients) {
              neededFlattened.mapNotNull { (matId, needKg) ->
                val mat = matsById[matId] ?: return@mapNotNull null
                val remaining = (mat.stockKg + (restoredByMatId[matId] ?: 0.0) - needKg).coerceAtLeast(0.0)
                if (remaining + 1e-6 < needKg) "${mat.name} (${SarimFormat.formatKg(remaining)} left)" else null
              }
            } else emptyList()
            val confirmDetails = buildList {
              add("Formula" to selectedFormula.name)
              add("Date" to SarimFormat.formatDate(factoryDate))
              add("Units Produced" to unitsInt.toString())
              if (!hideMoney) {
                add("Total Cost" to SarimFormat.formatRs(saveTotalCost, false, false))
                add("Cost Per Unit" to SarimFormat.formatRs(saveCostPerUnit, false, false))
              }
            }
            val lowWarning = if (lowAfter.isNotEmpty()) {
              "Low stock after this batch: ${lowAfter.joinToString(", ")}. You cannot repeat a batch of this size."
            } else null

            viewModel.confirmSave(
              "Production",
              confirmDetails,
              isUpdate = editId != null,
              warning = lowWarning,
            ) {
              viewModel.launchSafely(
                errorTitle = "Batch Save Failed",
                successMessage = if (editId == null) "Factory batch saved for ${selectedFormula.name}" else "Factory batch updated for ${selectedFormula.name}",
                onSuccess = { editingBatchId = null; unitsText = "1" },
              ) {
                viewModel.repository.saveFactoryBatch(factoryDate, selectedFormula, unitsInt.toDouble(), editingId = editId)
              }
            }
          },
        )
      }
    }

    // 2. Unified Units & Performance Summary + Raw Material Inventory + Recent Production Activity (admin only)
    if (state.isAdmin) {
      item {
        val summaryFormula = availFormulas.firstOrNull { it.id == availFormulaId }
          ?: selectedFormula
          ?: availFormulas.firstOrNull { JsonCodecs.decodeIngredients(it.ingredientsJson).isNotEmpty() }
          ?: availFormulas.firstOrNull()
        val fSum = summaryFormula?.let { snap?.formulaSummaries?.get(it.id) }
        val unitsStats = remember(summaryFormula, fSum, pools, liveProduction) {
          summaryFormula?.let { SarimFactorySummary.computeUnitsAvailable(it, fSum, pools, liveProduction) }
        }
        val perf = remember(summaryFormula?.id, summaryPeriod, factoryDate, liveBatches, liveProduction, liveFormulas, liveMaterials, snap?.formulaSummaries, pools) {
          SarimFactorySummary.computePerformanceSummary(
            formulaId = summaryFormula?.id,
            period = summaryPeriod,
            anchorEpoch = factoryDate,
            factoryBatches = liveBatches,
            productionEntries = liveProduction,
            formulas = liveFormulas,
            materials = liveMaterials,
            formulaSummaries = snap?.formulaSummaries.orEmpty(),
            pools = pools,
          )
        }
        val periodLabel = if (summaryPeriod == TimePeriod.ALL_TIME) "All Times" else summaryPeriod.label
        val summarySubtitle = listOfNotNull(summaryFormula?.name, periodLabel).joinToString(" · ")

        SarimCard(
          tonalAccent = palette.purple,
          modifier = Modifier.testTag("factory_summary_card"),
        ) {
          SarimSectionHeader(
            title = "Units & Performance Summary",
            icon = SolarIcons.Analytics,
            subtitle = summarySubtitle,
            accent = palette.purple,
          )
          FormulaChoice(availFormulas, summaryFormula, testTagPrefix = "factory_avail_formula") { availFormulaId = it.id }
          SarimToggleGroup(
            options = TimePeriod.entries,
            selected = summaryPeriod,
            labelOf = { if (it == TimePeriod.ALL_TIME) "All Times" else it.label },
            onSelect = { summaryPeriod = it },
            testTagPrefix = "factory_summary_period",
          )

          // Hero Profit & Available Stock Strip
          val heroAccent = if (perf.totalProfit >= 0.0) palette.emerald else palette.red
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clip(SarimShapes.Tile)
              .background(lerp(MaterialTheme.colorScheme.surfaceContainerHigh, heroAccent, 0.10f))
              .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(
              modifier = Modifier.weight(1f),
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Text(
                "TOTAL PROFIT",
                color = palette.textMuted,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp,
              )
              Text(
                SarimFormat.formatRs(perf.totalProfit, false, hideMoney),
                color = heroAccent,
                style = TabularNumberStyle.copy(fontSize = 22.sp, fontWeight = FontWeight.ExtraBold),
              )
              Text(
                "${SarimFormat.formatRs(perf.avgProfitPerKg, false, hideMoney)}/kg average",
                color = palette.textMuted,
                fontSize = 11.5.sp,
              )
            }
            if (unitsStats != null) {
              Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
              ) {
                Text(
                  "AVAILABLE STOCK",
                  color = palette.textMuted,
                  fontSize = 10.sp,
                  fontWeight = FontWeight.SemiBold,
                  letterSpacing = 0.6.sp,
                )
                Text(
                  "${SarimFormat.formatQty(unitsStats.availableUnits, 2)} units",
                  color = palette.green,
                  style = TabularNumberStyle.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold),
                )
                Text(
                  SarimFormat.formatRs(unitsStats.totalCostValue, false, hideMoney),
                  color = palette.textMuted,
                  style = TabularNumberStyle.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium),
                )
              }
            }
          }

          val isAllTime = summaryPeriod == TimePeriod.ALL_TIME
          val availQty = unitsStats?.availableUnits ?: perf.availableUnits
          SarimFieldLabel("UNITS")
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SarimStatTile("Available", SarimFormat.formatQty(availQty, 2), Modifier.weight(1f), palette.green, subText = "in stock")
            SarimStatTile(
              "Used",
              SarimFormat.formatQty(perf.usedUnits, 2),
              Modifier.weight(1f),
              palette.amber,
              subText = if (!isAllTime && unitsStats != null) "all-time ${SarimFormat.formatQty(unitsStats.usedUnits, 2)}" else null,
            )
            SarimStatTile("Cost / day", SarimFormat.formatRs(perf.avgAdditionalCostPerDay, false, hideMoney), Modifier.weight(1f), palette.red, subText = "average extra")
          }

          SarimFieldLabel("OUTPUT")
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SarimStatTile(
              "Quantity",
              SarimFormat.formatKg(perf.outputQuantityKg),
              Modifier.weight(1f),
              palette.green,
              subText = if (!isAllTime && unitsStats != null) "all-time ${SarimFormat.formatKg(unitsStats.outputQuantityKg)}" else null,
            )
            SarimStatTile(
              "Raw used",
              SarimFormat.formatKg(perf.rawUsedKg),
              Modifier.weight(1f),
              palette.cyan,
              subText = if (!isAllTime && unitsStats != null) "all-time ${SarimFormat.formatKg(unitsStats.rawMaterialsUsedKg)}" else null,
            )
          }

          if (perf.rawBreakdown.isNotEmpty()) {
            TextButton(
              onClick = { showMaterialsBreakdown = !showMaterialsBreakdown },
              modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("factory_raw_breakdown_btn"),
            ) {
              Text("MATERIALS BREAKDOWN (${perf.rawBreakdown.size})", color = palette.cyan, fontWeight = FontWeight.Bold)
            }
            AnimatedVisibility(visible = showMaterialsBreakdown) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .clip(SarimShapes.Small)
                  .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f))
                  .height(IntrinsicSize.Min),
              ) {
                Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(palette.cyan))
                Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                  perf.rawBreakdown.forEachIndexed { idx, m ->
                    if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                      Text(m.name, color = palette.textMuted, fontSize = 12.sp, modifier = Modifier.weight(1f).padding(end = 8.dp))
                      Text(
                        "${SarimFormat.formatKg(m.qtyKg)} · ${SarimFormat.formatRs(m.cost, true, hideMoney)}",
                        color = palette.textPrimary,
                        style = TabularNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                      )
                    }
                  }
                }
              }
            }
          }

          val displayUnitCost = if (perf.costPerUnit > 0.0) perf.costPerUnit else (unitsStats?.costPerUnit ?: 0.0)
          SarimFieldLabel("COST & STOCK VALUE")
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SarimStatTile("Per unit", SarimFormat.formatRs(displayUnitCost, false, hideMoney), Modifier.weight(1f), palette.red)
            SarimStatTile(
              "Period cost",
              SarimFormat.formatRs(perf.totalCost, false, hideMoney),
              Modifier.weight(1f),
              palette.amber,
              subText = unitsStats?.let { "stock ${SarimFormat.formatRs(it.totalCostValue, false, hideMoney)}" },
            )
            SarimStatTile(
              "Materials",
              SarimFormat.formatRs(perf.materialsValue, false, hideMoney),
              Modifier.weight(1f),
              palette.red,
              subText = if (!isAllTime && unitsStats != null) "all-time ${SarimFormat.formatRs(unitsStats.materialsValue, false, hideMoney)}" else null,
            )
          }
        }
      }

      // 3. Raw Material Inventory
      item {
        val sortedMats = remember(liveMaterials, invSort, invAsc) {
          val comparator = when (invSort) {
            InventorySort.MATERIAL -> Comparator<com.example.data.local.RawMaterialEntity> { a, b ->
              SarimFactorySummary.naturalNameCompare(a.name, b.name)
            }
            InventorySort.TOTAL_VALUE -> Comparator<com.example.data.local.RawMaterialEntity> { a, b ->
              val valCmp = (a.stockKg * a.avgCostPerKg).compareTo(b.stockKg * b.avgCostPerKg)
              if (valCmp != 0) valCmp else SarimFactorySummary.naturalNameCompare(a.name, b.name)
            }
          }
          if (invAsc) liveMaterials.sortedWith(comparator) else liveMaterials.sortedWith(comparator.reversed())
        }

        SarimCard {
          SarimSectionHeader("Raw Material Inventory", icon = SolarIcons.Inventory2, accent = palette.cyan)
          SarimToggleGroup(
            options = InventorySort.entries,
            selected = invSort,
            labelOf = { s ->
              val arrow = if (s == invSort) (if (invAsc) " ▲" else " ▼") else " ⇅"
              "${s.label}$arrow"
            },
            onSelect = { s ->
              if (s == invSort) invAsc = !invAsc else { invSort = s; invAsc = true }
            },
            testTagPrefix = "factory_inv_sort",
          )
          SarimRecordTable(
            rows = sortedMats.map { mat ->
              val totalVal = mat.stockKg * mat.avgCostPerKg
              val out = mat.stockKg <= 0.0
              RecordRow(
                key = mat.id,
                name = mat.name,
                showAvatar = false,
                flag = if (out) "Out of stock" else null,
                details = listOf(
                  RecordDetail(SarimFactorySummary.stockDisplayText(mat), color = palette.textPrimary, bold = true),
                  RecordDetail("Collected ${SarimFormat.formatKg(mat.collectedKg)}"),
                ),
                amount = SarimFormat.formatRs(totalVal, true, hideMoney),
                amountColor = if (out) palette.red else palette.textPrimary,
                onClick = { viewModel.openStandalone(StandaloneScreen.AddRawMaterial(mat.id)) },
              )
            },
            stats = listOf(
              RecordStat("Total collected weight", SarimFormat.formatKg(liveMaterials.sumOf { it.collectedKg })),
              RecordStat("Total inventory value", SarimFormat.formatRs(liveMaterials.sumOf { it.stockKg * it.avgCostPerKg }, true, hideMoney)),
            ),
            emptyTitle = "No raw materials yet",
            emptyHint = "Add a material from the menu to start tracking stock.",
            emptyIcon = SolarIcons.Inventory2,
            emptyAccent = palette.cyan,
          )
        }
      }

      // 5. Recent Production Activity Accordion (filtered by active top formula)
      item {
        SarimSectionHeader("Recent Production Activity", icon = SolarIcons.History, accent = palette.amber)
        Spacer(Modifier.height(6.dp))
        val filteredBatches = remember(liveBatches, selectedFormula?.id) {
          val fid = selectedFormula?.id
          if (fid.isNullOrBlank()) liveBatches else liveBatches.filter { it.formulaId.equals(fid, ignoreCase = true) }
        }
        // Cached: only rebuilt when the batches or a display input changes.
        val records = remember(filteredBatches, hideMoney, palette) {
        filteredBatches.map { b ->
          val perUnit = if (b.unitsProduced > 0.0001) b.totalCost / b.unitsProduced else b.costPerUnit
          HistoryRecordDisplay(
            item = b,
            dateEpoch = b.dateEpoch,
            createdTimeText = SarimFormat.formatDisplayTime(b.timeStr, b.createdAt),
            title = b.formulaName,
            subtitle = "${SarimFormat.formatQty(b.unitsProduced, 1)} units · ${SarimFormat.formatKg(b.outputKg)}",
            amountText = SarimFormat.formatRs(b.totalCost, true, hideMoney),
            amountColor = palette.red,
            badges = recordBadges(isMerged = YearCloseMerge.isMergedId(b.id)),
            showDots = true,
            detailMetrics = listOf(
              "Units Produced" to SarimFormat.formatQty(b.unitsProduced, 2),
              "Output kg" to SarimFormat.formatKg(b.outputKg),
              "Raw Used kg" to SarimFormat.formatKg(b.rawUsedKg),
              "Materials Cost" to SarimFormat.formatRs(b.materialsCost, false, hideMoney),
              "Additional Cost" to SarimFormat.formatRs(b.additionalCost, false, hideMoney),
              "Cost / Unit" to SarimFormat.formatRs(perUnit, false, hideMoney),
            ),
          )
        }
        }
        AccordionHistoryList(
          records = records,
          yearSummary = { items -> "Cost ${SarimFormat.formatRs(items.sumOf { it.item.totalCost }, false, hideMoney)}" },
          monthSummary = { items -> "Cost ${SarimFormat.formatRs(items.sumOf { it.item.totalCost }, false, hideMoney)}" },
          daySummary = { items -> "Cost ${SarimFormat.formatRs(items.sumOf { it.item.totalCost }, false, hideMoney)}" },
          emptyTitle = if (liveBatches.isNotEmpty() && selectedFormula != null) "No production for this formula." else "No recent activity",
          emptyIcon = SolarIcons.Factory,
          itemKey = { it.id },
          focusRecordKey = state.pendingRecordFocus?.takeIf { it.targetKey == "factory" }?.recordId,
          onFocusConsumed = { viewModel.consumePendingRecordFocus() },
          onItemClick = { rec -> sheetBatch = rec.item },
        )
      }
    }
  }

  sheetBatch?.let { b ->
    val usedMats = remember(b, liveFormulas, liveMaterials) {
      SarimFactorySummary.resolveBatchMaterialLines(b, liveFormulas, liveMaterials)
    }
    val sheetTime = SarimFormat.formatDisplayTime(b.timeStr, b.createdAt)
    val perUnit = if (b.unitsProduced > 0.0001) b.totalCost / b.unitsProduced else b.costPerUnit
    SarimRecordBottomSheet(
      title = b.formulaName,
      subtitle = listOfNotNull(
        SarimFormat.formatDate(b.dateEpoch),
        sheetTime.takeIf { it.isNotBlank() },
      ).joinToString(" · "),
      amountText = SarimFormat.formatRs(b.totalCost, true, hideMoney),
      amountColor = palette.red,
      metrics = listOf(
        "Units Produced" to SarimFormat.formatQty(b.unitsProduced, 2),
        "Output kg" to SarimFormat.formatKg(b.outputKg),
        "Raw Used kg" to SarimFormat.formatKg(b.rawUsedKg),
        "Materials Cost" to SarimFormat.formatRs(b.materialsCost, false, hideMoney),
        "Additional Cost" to SarimFormat.formatRs(b.additionalCost, false, hideMoney),
        "Cost Per Unit" to SarimFormat.formatRs(perUnit, false, hideMoney),
      ),
      extraContent = if (usedMats.isNotEmpty()) {
        {
          SarimCollapsibleDropdownSection(
            title = "MATERIALS BREAKDOWN",
            accentColor = palette.cyan,
            countText = "${usedMats.size}",
          ) {
            usedMats.forEach { mat ->
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(mat.name, color = palette.textMuted, fontSize = 12.sp, modifier = Modifier.weight(1f).padding(end = 8.dp))
                Text(
                  "${SarimFormat.formatKg(mat.qtyKg)} · ${SarimFormat.formatRs(mat.cost, true, hideMoney)}",
                  color = palette.textPrimary,
                  style = TabularNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                )
              }
            }
          }
        }
      } else null,
      onDismiss = { sheetBatch = null },
      onEdit = {
        val blockReason = when {
          YearCloseMerge.isMergedId(b.id) -> "Merged opening balance records cannot be edited directly."
          else -> SarimLinkEngine.getFactoryBatchEditBlockReason(b, liveBatches, liveProduction)
        }
        if (blockReason != null) {
          viewModel.showDialog(AppDialogRequest("Action Not Allowed", blockReason, tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
        } else {
          editingBatchId = b.id
          factoryDate = b.dateEpoch
          selectedFormulaId = b.formulaId
          unitsText = b.unitsProduced.toInt().coerceAtLeast(1).toString()
          scope.launch { listState.animateScrollToItem(0) }
        }
      },
      deleteLabel = "Delete & Restore",
      onDelete = {
        val formula = liveFormulas.firstOrNull { it.id == b.formulaId }
        val blockReason = when {
          YearCloseMerge.isMergedId(b.id) -> "Merged opening balance records cannot be deleted."
          else -> SarimLinkEngine.getFactoryBatchDeleteBlockReason(b, formula, liveBatches, liveProduction)
        }
        if (blockReason != null) {
          viewModel.showDialog(AppDialogRequest("Action Not Allowed", blockReason, tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
        } else {
          val restoreLines = usedMats.joinToString("\n") { mat ->
            " • ${mat.name}: ${SarimFormat.formatKg(mat.qtyKg)} restored"
          }
          val msg = buildString {
            append("Delete this factory production batch permanently?")
            append("\nFormula: ${b.formulaName}")
            append("\nDate: ${SarimFormat.dateInput(b.dateEpoch)}")
            append("\nUnits Produced: ${SarimFormat.formatQty(b.unitsProduced, 1)}")
            if (b.totalCost > 0.0) append("\nTotal Cost: ${SarimFormat.formatRs(b.totalCost, false, hideMoney)}")
            if (restoreLines.isNotBlank()) {
              append("\n\nNote: Raw materials restored to inventory:\n$restoreLines")
            } else {
              append("\n\nNote: Raw materials used in this batch will be restored to inventory.")
            }
            append("\n\nWarning: Sales already made from this batch will NOT be reversed — but available stock will change.")
            append("\n\nThis cannot be undone.")
          }
          viewModel.showDialog(
            AppDialogRequest(
              title = "Delete Factory Production",
              body = msg,
              tone = DialogTone.PERMANENT,
              confirmLabel = "Delete",
              onConfirm = {
                viewModel.launchSafely(
                  errorTitle = "Delete Failed",
                  successMessage = "Deleted factory batch",
                ) {
                  viewModel.repository.deleteFactoryBatch(b.id)
                }
              },
            )
          )
        }
      },
    )
  }
}
