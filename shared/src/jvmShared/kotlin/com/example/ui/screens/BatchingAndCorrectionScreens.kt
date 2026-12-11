package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.FormulaEntity
import com.example.data.local.SavedMixCalcEntity
import com.example.data.repository.FormulaCalculator
import com.example.data.repository.MixIngredient
import com.example.data.repository.SarimFormulaEngine
import com.example.data.repository.SarimMixCalcRecords
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.AppDialogRequest
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel

private const val LIMIT_MESSAGE = "You can keep up to ${SarimFormulaEngine.MAX_SAVED_CALCS} saved calculations per formula. Delete an old one first."

private fun fmtAmt(v: Double, unit: String): String = SarimFormat.formatQty(v, if (unit == "g") 1 else 3)

private fun modeLabel(mode: String) = when (mode) {
  SarimFormulaEngine.MODE_UNITS -> "Units"
  SarimFormulaEngine.MODE_INGREDIENT -> "Ingredient"
  else -> "Weight"
}

/** Flattened (links expanded) mix ingredients for a formula, exactly like web `resolveAll` + `formulaIngredients`. */
private fun mixIngredientsOf(
  formula: FormulaEntity?,
  engFormulas: Map<String, com.example.data.repository.EngineFormula>,
  engMaterials: Map<String, com.example.data.repository.EngineMaterial>,
): List<MixIngredient> {
  if (formula == null) return emptyList()
  val flat = SarimFormulaEngine.flatten(FormulaCalculator.toEngine(formula), engFormulas, engMaterials)
  return SarimFormulaEngine.mixIngredients(flat.items)
}

private fun calcRows(calc: SavedMixCalcEntity): List<Triple<String, Double, Boolean>> {
  val isFix = calc.kind == SarimMixCalcRecords.KIND_FIX
  val raw = SarimMixCalcRecords.details(calc)["rows"] as? List<*> ?: return emptyList()
  return raw.mapNotNull { r ->
    val m = r as? Map<*, *> ?: return@mapNotNull null
    Triple(m["n"]?.toString().orEmpty(), SarimMixCalcRecords.num(if (isFix) m["a"] else m["t"]), isFix)
  }
}

/**
 * Saved batches and corrections use the same year / month / day history ledger as every other history
 * list in the app: tap a row to open the entry sheet, which carries the Edit and Delete actions.
 */
@Composable
private fun SavedCalcCard(
  title: String,
  emptyText: String,
  deleteTitle: String,
  deleteBody: String,
  deletedMessage: String,
  calcs: List<SavedMixCalcEntity>,
  viewModel: SarimViewModel,
  onOpen: (SavedMixCalcEntity) -> Unit,
  onDeleted: (String) -> Unit,
) {
  val palette = LocalSarimPalette.current
  val records = calcs.map { calc ->
    val d = SarimMixCalcRecords.details(calc)
    val isFix = calc.kind == SarimMixCalcRecords.KIND_FIX
    val tone = if (isFix) palette.amber else palette.cyan
    val unit = calc.unit
    fun amt(v: Any?) = "${fmtAmt(SarimMixCalcRecords.num(v), unit)} $unit"
    val rows = calcRows(calc)
    val units = SarimMixCalcRecords.num(d["units"])
    val metrics = buildList {
      if (d.isNotEmpty()) {
        if (isFix) {
          add("Remaining batch" to amt(d["remaining"]))
          add("New total" to amt(d["requiredTotal"]))
          add("Total to add" to amt(d["addTotal"]))
          if (units > 0.0) add("Units" to SarimFormat.formatQty(units, 3))
        } else {
          add("Units" to SarimFormat.formatQty(units, 3))
          add("Total batch weight" to amt(d["totalWeight"] ?: calc.inputValue))
        }
        rows.forEach { (n, v, fix) -> add(n to "${if (fix && v > 0.0) "+" else ""}${fmtAmt(v, unit)} $unit") }
      }
    }
    HistoryRecordDisplay(
      item = calc,
      dateEpoch = calc.updatedAt,
      title = calc.name,
      subtitle = calc.formulaName,
      amountText = if (isFix) amt(d["addTotal"] ?: 0.0) else amt(d["totalWeight"] ?: calc.inputValue),
      amountColor = tone,
      chipText = if (isFix) "CORRECTION" else "BATCH",
      chipColor = tone,
      showStripe = isFix,
      showDots = !isFix,
      detailMetrics = metrics,
      detailNote = if (d.isEmpty()) calc.summaryText else "",
    )
  }
  SarimCard {
    SarimSectionHeader(
      title = title,
      icon = SolarIcons.History,
      accent = palette.cyan,
      badge = if (calcs.isNotEmpty()) "${calcs.size}" else null,
      uppercase = true,
    )
    if (calcs.isEmpty()) {
      SarimEmptyState(
        title = emptyText,
        subtitle = "Saved calculations will appear here.",
        icon = SolarIcons.Scale,
      )
    } else {
      AccordionHistoryList(
        records = records,
        yearSummary = { items -> "${items.size} saved" },
        monthSummary = { items -> "${items.size} saved" },
        daySummary = { items -> items.joinToString(" · ") { it.amountText } },
        itemKey = { it.id },
        actions = HistoryRecordActions(
          onEdit = { calc -> onOpen(calc) },
          onDelete = { calc ->
            viewModel.showDialog(
              AppDialogRequest(
                title = deleteTitle,
                body = "$deleteBody (${calc.name})?",
                tone = DialogTone.PERMANENT,
                confirmLabel = "Delete",
                onConfirm = {
                  viewModel.launchSafely(errorTitle = "Delete Failed", successMessage = deletedMessage) {
                    viewModel.repository.deleteMixCalc(calc.id)
                    onDeleted(calc.id)
                  }
                },
              )
            )
          },
        ),
      )
    }
  }
}

@Composable
fun BatchingScreen(
  savedId: String?,
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val formulas = remember(state.formulas) { state.formulas.filter { !it.isDeleted } }
  val formulasMap = remember(formulas) { formulas.associateBy { it.id } }
  val materialsMap = remember(state.rawMaterials) { state.rawMaterials.filter { !it.isDeleted }.associateBy { it.id } }
  val engFormulas = remember(formulasMap) { FormulaCalculator.engineFormulas(formulasMap) }
  val engMaterials = remember(materialsMap) { FormulaCalculator.engineMaterials(materialsMap) }
  val allCalcs = remember(state.mixCalcs) { state.mixCalcs.filter { !it.isDeleted } }

  var editingCalcId by remember(savedId) { mutableStateOf(savedId) }
  var loadedFor by remember(savedId) { mutableStateOf<String?>(null) }
  var selectedFormulaId by remember { mutableStateOf("") }
  var unit by remember { mutableStateOf("kg") }
  var mode by remember { mutableStateOf(SarimFormulaEngine.MODE_TOTAL) }
  var selectedIngId by remember { mutableStateOf("") }
  var valueText by remember { mutableStateOf("") }
  var saveName by remember { mutableStateOf("") }

  val scrollState = rememberScrollState()
  val scope = rememberCoroutineScope()

  fun openSaved(calc: SavedMixCalcEntity) {
    val d = SarimMixCalcRecords.details(calc)
    editingCalcId = calc.id
    // Web scrolls the form back into view when a saved calculation is opened for editing.
    scope.launch { scrollState.animateScrollTo(0) }
    selectedFormulaId = formulas.firstOrNull { it.id == calc.formulaId }?.id.orEmpty()
    unit = if (calc.unit == "g") "g" else "kg"
    mode = SarimFormulaEngine.normalizeMode(d["mode"]?.toString() ?: calc.mode)
    selectedIngId = d["ingredientId"]?.toString().orEmpty()
    valueText = SarimMixCalcRecords.text(d["value"] ?: calc.inputValue)
    saveName = calc.name
  }

  LaunchedEffect(savedId, allCalcs, formulas) {
    if (savedId != null && loadedFor != savedId) {
      allCalcs.firstOrNull { it.id == savedId && it.kind == SarimMixCalcRecords.KIND_BATCH }?.let {
        openSaved(it)
        loadedFor = savedId
      }
    }
  }

  val formulaOptions = remember(formulas) { listOf("" to "Select formula") + formulas.map { it.id to it.name } }
  val selectedFormula = formulas.firstOrNull { it.id == selectedFormulaId }
  val ings = remember(selectedFormula, engFormulas, engMaterials) { mixIngredientsOf(selectedFormula, engFormulas, engMaterials) }
  val mult = if (unit == "g") 1000.0 else 1.0
  val rawValue = SarimFormat.parseSafeDouble(valueText)
  val valueForPlan = rawValue?.let { if (mode == SarimFormulaEngine.MODE_UNITS) it else it / mult }
  val plan = remember(ings, mode, valueForPlan, selectedIngId) { SarimFormulaEngine.planBatch(ings, mode, valueForPlan, selectedIngId) }
  val savedList = remember(allCalcs, selectedFormula) {
    allCalcs.filter { it.kind == SarimMixCalcRecords.KIND_BATCH && (selectedFormula == null || it.formulaId == selectedFormula.id) }
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(scrollState)
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    // Card 1: Formula Selection + Weigh Amounts + Save Calculation
    SarimEntryComposerCard(
      badge = "BATCH MIX",
      title = if (editingCalcId != null) "Edit Batch Calculation" else "Batch Mix Calculator",
      subtitle = "Scale exact raw weights by batch weight, units, or hand stock",
      accent = palette.cyan,
      icon = SolarIcons.Scale,
      isEditing = editingCalcId != null,
      footer = {
        SarimTextField(
          value = saveName,
          onValueChange = { saveName = it },
          label = "Name (optional)",
          placeholder = "e.g. Morning batch",
          maxLength = 60,
          testTag = "bm_save_name",
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          if (editingCalcId != null) {
            SarimSecondaryButton(
              text = "Cancel Edit",
              icon = SolarIcons.Close,
              modifier = Modifier.weight(1f),
              onClick = { editingCalcId = null; valueText = ""; saveName = "" },
            )
          }
          SarimPrimaryButton(
            text = if (editingCalcId != null) "Update Calculation" else "Save Calculation",
            icon = SolarIcons.Save,
            modifier = Modifier.weight(1f),
            onClick = {
              if (selectedFormula == null || plan.units <= 0.0) {
                viewModel.showDialog(AppDialogRequest("Incomplete Calculation", "Enter a value to build the batch first.", tone = DialogTone.ERROR, cancelLabel = null))
                return@SarimPrimaryButton
              }
              val editing = editingCalcId?.let { id -> allCalcs.firstOrNull { it.id == id } }
              if (editing == null && allCalcs.count { it.formulaId == selectedFormula.id } >= SarimFormulaEngine.MAX_SAVED_CALCS) {
                viewModel.showDialog(AppDialogRequest("Limit Reached", LIMIT_MESSAGE, tone = DialogTone.WARNING, cancelLabel = null))
                return@SarimPrimaryButton
              }
              val now = System.currentTimeMillis()
              val title = saveName.trim().ifBlank { SarimFormulaEngine.defaultCalcName(selectedFormula.name, false, SarimFormat.dateInput(now)) }
              val details = linkedMapOf<String, Any?>(
                "mode" to mode,
                "value" to valueText.trim(),
                "ingredientId" to selectedIngId,
                "units" to SarimMixCalcRecords.round6(plan.units),
                "unitWeight" to SarimMixCalcRecords.round6(plan.unitWeight * mult),
                "totalWeight" to SarimMixCalcRecords.round6(plan.totalWeight * mult),
                "rows" to plan.rows.map {
                  linkedMapOf<String, Any?>(
                    "n" to it.name,
                    "p" to SarimMixCalcRecords.round6(it.perUnit * mult),
                    "t" to SarimMixCalcRecords.round6(it.total * mult),
                  )
                },
              )
              val totalInUnit = SarimMixCalcRecords.round6(plan.totalWeight * mult)
              viewModel.launchSafely(
                errorTitle = "Save Calculation Failed",
                successMessage = if (editing != null) "Calculation updated" else "Calculation saved",
                onSuccess = {
                  editingCalcId = null
                  saveName = ""
                },
              ) {
                viewModel.repository.saveMixCalc(
                  SavedMixCalcEntity(
                    id = editing?.id ?: com.example.data.model.SarimUuid.generateUUID(com.example.data.model.SarimUuid.PREFIX_MIX),
                    kind = SarimMixCalcRecords.KIND_BATCH,
                    name = title,
                    formulaId = selectedFormula.id,
                    formulaName = selectedFormula.name,
                    unit = unit,
                    mode = mode,
                    inputValue = totalInUnit,
                    summaryText = SarimMixCalcRecords.summaryOf(false, unit, totalInUnit, 0.0, plan.units) { fmtAmt(it, unit) },
                    detailsJson = SarimMixCalcRecords.detailsJsonOf(details),
                    createdAt = editing?.createdAt ?: now,
                  )
                )
              }
            },
          )
        }
      },
    ) {
      SarimContextWell(accent = palette.cyan, label = "Formula & Scaling") {
        val fOpts = formulaOptions
        SarimPopoverSelector(
          label = "Formula",
          selectedText = fOpts.firstOrNull { it.first == selectedFormulaId }?.second ?: "Select formula",
          options = fOpts.map { it.second },
          onSelect = { idx, _ -> selectedFormulaId = fOpts.getOrNull(idx)?.first.orEmpty(); selectedIngId = "" },
          testTag = "bm_formula_btn",
        )
        if (selectedFormula != null) {
          Text(
            "1 Unit = ${SarimFormat.formatKg(plan.unitWeight)} across ${ings.size} base ingredient(s)",
            color = palette.cyan,
            fontSize = 12.sp,
            modifier = Modifier.testTag("bmFormulaInfo"),
          )
        }

        SarimFieldLabel("Unit")
        SarimToggleGroup(
          options = listOf("g", "kg"),
          selected = unit,
          labelOf = { it },
          onSelect = { next ->
            if (next != unit) {
              if (mode != SarimFormulaEngine.MODE_UNITS) valueText = SarimMixCalcRecords.convertText(valueText, unit, next)
              unit = next
            }
          },
        )

        SarimFieldLabel("Mode")
        SarimToggleGroup(
          options = listOf(SarimFormulaEngine.MODE_TOTAL, SarimFormulaEngine.MODE_UNITS, SarimFormulaEngine.MODE_INGREDIENT),
          selected = mode,
          labelOf = { modeLabel(it) },
          onSelect = { mode = it },
        )

        if (mode == SarimFormulaEngine.MODE_INGREDIENT && ings.isNotEmpty()) {
          val ingOpts = ings
          val picked = ingOpts.firstOrNull { it.id == selectedIngId } ?: ingOpts.first()
          SarimPopoverSelector(
            label = "Ingredient",
            selectedText = picked.name,
            options = ingOpts.map { it.name },
            onSelect = { idx, _ -> selectedIngId = ingOpts.getOrNull(idx)?.id.orEmpty() },
            testTag = "bm_ing_btn",
          )
        }

        val valLabel = when (mode) {
          SarimFormulaEngine.MODE_UNITS -> "Number of Units"
          SarimFormulaEngine.MODE_INGREDIENT -> "Ingredient on Hand ($unit)"
          else -> "Total Batch Weight ($unit)"
        }
        SarimTextField(
          value = valueText,
          onValueChange = { valueText = it },
          label = valLabel,
          placeholder = "0",
          keyboardType = KeyboardType.Decimal,
          testTag = "bm_value",
        )
      }

      if (selectedFormula == null) {
        Text("Choose a formula above to calculate exact ingredient weights.", color = palette.textMuted, fontSize = 12.5.sp)
      } else if (plan.units <= 0.0) {
        Text("Enter a value above to build the batch.", color = palette.textMuted, fontSize = 12.5.sp)
      } else {
        SarimPerforatedReceiptWell(
          title = "Weigh Amounts",
          accent = palette.green,
          trailingTag = "${plan.rows.size} ingredients",
          lines = listOf(
            ReceiptMetricLine("Units", String.format(java.util.Locale.US, "%.3f", plan.units)),
            ReceiptMetricLine("Weight per Unit", "${fmtAmt(plan.unitWeight * mult, unit)} $unit"),
            ReceiptMetricLine("Total Batch Weight", "${fmtAmt(plan.totalWeight * mult, unit)} $unit", palette.green, emphasized = true),
          ),
          extraContent = {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            plan.rows.forEach { r ->
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(r.name, color = palette.textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                  Text("${fmtAmt(r.perUnit * mult, unit)} $unit per unit", color = palette.textMuted, fontSize = 11.sp)
                }
                Text(
                  "${fmtAmt(r.total * mult, unit)} $unit",
                  color = palette.green,
                  style = TabularNumberStyle.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Bold),
                )
              }
            }
          },
        )
      }
    }

    SavedCalcCard(
      title = "Saved Calculations",
      emptyText = "No saved calculations yet.",
      deleteTitle = "Delete Calculation",
      deleteBody = "Delete this saved calculation",
      deletedMessage = "Calculation deleted",
      calcs = savedList,
      viewModel = viewModel,
      onOpen = { openSaved(it) },
      onDeleted = { id -> if (editingCalcId == id) { editingCalcId = null; saveName = "" } },
    )
    Spacer(Modifier.height(24.dp))
  }
}

@Composable
private fun BatchLine(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color, bold: Boolean = false) {
  val palette = LocalSarimPalette.current
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    Text(label, color = palette.textMuted, fontSize = 12.5.sp)
    Text(value, color = valueColor, style = TabularNumberStyle.copy(fontSize = 13.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold))
  }
}

@Composable
fun BatchCorrectionScreen(
  savedId: String?,
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val formulas = remember(state.formulas) { state.formulas.filter { !it.isDeleted } }
  val formulasMap = remember(formulas) { formulas.associateBy { it.id } }
  val materialsMap = remember(state.rawMaterials) { state.rawMaterials.filter { !it.isDeleted }.associateBy { it.id } }
  val engFormulas = remember(formulasMap) { FormulaCalculator.engineFormulas(formulasMap) }
  val engMaterials = remember(materialsMap) { FormulaCalculator.engineMaterials(materialsMap) }
  val allCalcs = remember(state.mixCalcs) { state.mixCalcs.filter { !it.isDeleted } }

  var editingCalcId by remember(savedId) { mutableStateOf(savedId) }
  var loadedFor by remember(savedId) { mutableStateOf<String?>(null) }
  var selectedFormulaId by remember { mutableStateOf("") }
  var unit by remember { mutableStateOf("g") }
  var originalText by remember { mutableStateOf("") }
  var usedText by remember { mutableStateOf("") }
  var showActual by remember { mutableStateOf(false) }
  val actualAmounts = remember { mutableStateMapOf<String, String>() }
  var saveName by remember { mutableStateOf("") }
  // The batch was mixed with the selected (base) formula. A typed per-unit amount overrides the base one for
  // this correction; the biggest untyped ingredient adjusts itself to keep the formula's weight per unit.
  val newPerUnitText = remember { mutableStateMapOf<String, String>() }
  // Ingredients picked to adjust automatically. Empty = the biggest ingredient left blank adjusts.
  val autoIds = remember { mutableStateListOf<String>() }

  val scrollState = rememberScrollState()
  val scope = rememberCoroutineScope()

  fun openSaved(calc: SavedMixCalcEntity) {
    val d = SarimMixCalcRecords.details(calc)
    editingCalcId = calc.id
    // Web scrolls the form back into view when a saved calculation is opened for editing.
    scope.launch { scrollState.animateScrollTo(0) }
    selectedFormulaId = formulas.firstOrNull { it.id == calc.formulaId }?.id.orEmpty()
    unit = if (calc.unit == "kg") "kg" else "g"
    if (d["original"] != null) {
      originalText = SarimMixCalcRecords.text(d["original"])
      usedText = SarimMixCalcRecords.text(d["used"])
    } else {
      // Older Android saves only kept the remaining batch: treat it as the original with nothing used.
      originalText = SarimMixCalcRecords.text(calc.inputValue)
      usedText = ""
    }
    actualAmounts.clear()
    (d["actual"] as? List<*>).orEmpty().forEach { a ->
      val m = a as? Map<*, *> ?: return@forEach
      val key = m["i"]?.toString().orEmpty()
      if (key.isNotBlank()) actualAmounts[key] = SarimMixCalcRecords.text(m["v"])
    }
    showActual = actualAmounts.isNotEmpty()
    autoIds.clear()
    (d["auto"] as? List<*>).orEmpty().forEach { id -> id?.toString()?.takeIf { it.isNotBlank() }?.let { autoIds.add(it) } }
    newPerUnitText.clear()
    (d["newPerUnit"] as? List<*>).orEmpty().forEach { r ->
      val m = r as? Map<*, *> ?: return@forEach
      val key = m["i"]?.toString().orEmpty()
      if (key.isNotBlank()) newPerUnitText[key] = SarimMixCalcRecords.text(m["v"])
    }
    saveName = calc.name
  }

  LaunchedEffect(savedId, allCalcs, formulas) {
    if (savedId != null && loadedFor != savedId) {
      allCalcs.firstOrNull { it.id == savedId && it.kind == SarimMixCalcRecords.KIND_FIX }?.let {
        openSaved(it)
        loadedFor = savedId
      }
    }
  }

  val formulaOptions = remember(formulas) { listOf("" to "Select formula") + formulas.map { it.id to it.name } }
  val selectedFormula = formulas.firstOrNull { it.id == selectedFormulaId }
  val ings = remember(selectedFormula, engFormulas, engMaterials) { mixIngredientsOf(selectedFormula, engFormulas, engMaterials) }

  val originalVal = SarimFormat.parseSafeDouble(originalText)
  val usedVal = SarimFormat.parseSafeDouble(usedText) ?: 0.0
  val actualParsed = ings.mapNotNull { i ->
    SarimFormat.parseSafeDouble(actualAmounts[i.id].orEmpty())?.let { i.id to it }
  }.toMap()
  val autoSet = autoIds.filter { id -> ings.any { it.id == id } }.toSet()
  val newPerUnitParsed = ings.mapNotNull { i ->
    if (i.id in autoSet) null else SarimFormat.parseSafeDouble(newPerUnitText[i.id].orEmpty())?.let { i.id to it }
  }.toMap()
  val plan = SarimFormulaEngine.planUpgrade(
    ings, originalVal, usedVal, actualParsed, newPerUnitParsed, autoSet,
    amountFactor = if (unit == "g") 1000.0 else 1.0,
  )
  val remainingShown = if ((originalVal ?: 0.0) > 0.0) maxOf(0.0, (originalVal ?: 0.0) - usedVal) else 0.0
  val savedList = remember(allCalcs, selectedFormula) {
    allCalcs.filter { it.kind == SarimMixCalcRecords.KIND_FIX && (selectedFormula == null || it.formulaId == selectedFormula.id) }
  }
  fun clearEdits() { actualAmounts.clear(); newPerUnitText.clear(); autoIds.clear() }
  val divider = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(scrollState)
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    // ---- Card 1: what the batch is and what the formula should become
    SarimEntryComposerCard(
      badge = "FORMULA CORRECTION",
      title = "Batch Adjustment",
      subtitle = "Re-balance remaining batch to target formula weights",
      accent = palette.amber,
      icon = SolarIcons.Tune,
      isEditing = editingCalcId != null,
    ) {
      SarimContextWell(accent = palette.amber, label = "Batch Status") {
        SarimPopoverSelector(
          label = "Formula",
          selectedText = formulaOptions.firstOrNull { it.first == selectedFormulaId }?.second ?: "Select formula",
          options = formulaOptions.map { it.second },
          onSelect = { idx, _ -> selectedFormulaId = formulaOptions.getOrNull(idx)?.first.orEmpty(); clearEdits() },
          testTag = "bf_formula_btn",
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimTextField(
            value = originalText,
            onValueChange = { originalText = it },
            label = "Batch made ($unit)",
            placeholder = "0",
            keyboardType = KeyboardType.Decimal,
            modifier = Modifier.weight(1f),
            testTag = "bf_original",
          )
          SarimTextField(
            value = usedText,
            onValueChange = { usedText = it },
            label = "Used / lost ($unit)",
            placeholder = "0",
            keyboardType = KeyboardType.Decimal,
            modifier = Modifier.weight(1f),
            testTag = "bf_used",
          )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
          Column {
            Text("REMAINING", color = palette.textMuted, fontSize = 10.5.sp, letterSpacing = 0.8.sp, fontWeight = FontWeight.SemiBold)
            Text(
              "${fmtAmt(remainingShown, unit)} $unit",
              color = palette.textPrimary,
              style = TabularNumberStyle.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold),
              modifier = Modifier.testTag("bfRemaining"),
            )
          }
          Box(modifier = Modifier.width(128.dp)) {
            SarimToggleGroup(
              options = listOf("g", "kg"),
              selected = unit,
              labelOf = { it },
              onSelect = { next ->
                if (next != unit) {
                  originalText = SarimMixCalcRecords.convertText(originalText, unit, next)
                  usedText = SarimMixCalcRecords.convertText(usedText, unit, next)
                  actualAmounts.keys.toList().forEach { k -> actualAmounts[k] = SarimMixCalcRecords.convertText(actualAmounts[k].orEmpty(), unit, next) }
                  unit = next
                }
              },
            )
          }
        }
      }

      if (selectedFormula != null) {
        SarimContextWell(label = "New Formula Calibration") {
          Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("NEW FORMULA", color = palette.textMuted, fontSize = 10.5.sp, letterSpacing = 0.8.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text("kg per unit", color = palette.textMuted, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(112.dp))
            Spacer(Modifier.width(8.dp + 60.dp))
          }
          ings.forEach { ing ->
            val row = plan.rows.firstOrNull { it.id == ing.id }
            val isAuto = row?.isAuto == true
            val picked = ing.id in autoSet
            Row(
              modifier = Modifier.fillMaxWidth().testTag("bfIngRow_${ing.id}"),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(ing.name, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(
                  if (isAuto) "adjusts automatically" else "was ${SarimFormat.formatQty(ing.quantity, 3)}",
                  color = if (isAuto) palette.cyan else palette.textMuted,
                  fontSize = 10.5.sp,
                )
              }
              SarimTextField(
                value = if (picked) SarimFormat.formatQty(row?.newPerUnit ?: ing.quantity, 3) else newPerUnitText[ing.id].orEmpty(),
                onValueChange = { newPerUnitText[ing.id] = it },
                label = "",
                placeholder = SarimFormat.formatQty(row?.newPerUnit ?: ing.quantity, 3),
                readOnly = picked,
                dashedReadOnly = picked,
                keyboardType = KeyboardType.Decimal,
                modifier = Modifier.width(112.dp),
                testTag = "bfPerUnit_${ing.id}",
              )
              Text(
                "Auto",
                color = if (picked) palette.cyan else palette.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier
                  .width(60.dp)
                  .clip(RoundedCornerShape(50))
                  .background((if (picked) palette.cyan else palette.textMuted).copy(alpha = 0.14f))
                  .clickable { if (picked) autoIds.remove(ing.id) else autoIds.add(ing.id) }
                  .padding(vertical = 8.dp)
                  .testTag("bfAuto_${ing.id}"),
              )
            }
          }
          if (plan.ok) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text("Weight per unit", color = palette.textMuted, fontSize = 12.sp)
              Text(
                "${SarimFormat.formatQty(plan.unitWeight, 3)} kg" +
                  if (kotlin.math.abs(plan.newUnitWeight - plan.unitWeight) > 0.0005) "  to  ${SarimFormat.formatQty(plan.newUnitWeight, 3)} kg" else "",
                color = palette.textPrimary,
                style = TabularNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
              )
            }
            Text(
              if (plan.overflowPerUnit > 0.0)
                "The typed amounts are ${SarimFormat.formatQty(plan.overflowPerUnit, 3)} kg per unit over the formula weight, so the automatic ingredients drop to 0."
              else "Type the new amount where it changes. Tap Auto on the ingredients that should adjust to keep the weight per unit; with none picked, the biggest one left blank adjusts.",
              color = if (plan.overflowPerUnit > 0.0) palette.red else palette.textMuted,
              fontSize = 11.sp,
            )
          }

          Row(
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 40.dp)
              .clip(RoundedCornerShape(12.dp))
              .clickable { showActual = !showActual },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text("Batch not mixed exactly to the formula?", color = palette.cyan, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            Icon(if (showActual) SolarIcons.ExpandLess else SolarIcons.ExpandMore, contentDescription = null, tint = palette.cyan)
          }
          AnimatedVisibility(visible = showActual) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Text("Enter what is really in the batch. Blank ingredients count as 0.", color = palette.textMuted, fontSize = 11.sp)
              ings.forEach { ing ->
                SarimTextField(
                  value = actualAmounts[ing.id] ?: "",
                  onValueChange = { actualAmounts[ing.id] = it },
                  label = "${ing.name} ($unit)",
                  placeholder = "Formula default",
                  keyboardType = KeyboardType.Decimal,
                )
              }
            }
          }
        }
      }
    }

    // ---- Card 2: the answer, then save
    if (selectedFormula != null) {
      SarimEntryComposerCard(
        badge = "CORRECTION PLAN",
        title = "Add to Remaining ${fmtAmt(plan.remaining, unit)} $unit",
        subtitle = "Incremental additions to restore formula ratio",
        accent = palette.amber,
        icon = SolarIcons.Science,
        isEditing = editingCalcId != null,
        footer = {
          SarimTextField(
            value = saveName,
            onValueChange = { saveName = it },
            label = "Name (optional)",
            placeholder = "e.g. Batch #4 recovery",
            maxLength = 60,
            testTag = "bf_save_name",
          )
          Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (editingCalcId != null) {
              SarimSecondaryButton(
                text = "Cancel Edit",
                icon = SolarIcons.Close,
                modifier = Modifier.weight(1f),
                onClick = { editingCalcId = null; originalText = ""; usedText = ""; saveName = ""; clearEdits() },
              )
            }
            SarimPrimaryButton(
              text = if (editingCalcId != null) "Update Correction" else "Save Correction",
              icon = SolarIcons.Save,
              modifier = Modifier.weight(1f),
              onClick = {
                if (!plan.ok) {
                  viewModel.showDialog(AppDialogRequest("Incomplete Correction", "Enter the original batch weight first.", tone = DialogTone.ERROR, cancelLabel = null))
                  return@SarimPrimaryButton
                }
                val editing = editingCalcId?.let { id -> allCalcs.firstOrNull { it.id == id } }
                if (editing == null && allCalcs.count { it.formulaId == selectedFormula.id } >= SarimFormulaEngine.MAX_SAVED_CALCS) {
                  viewModel.showDialog(AppDialogRequest("Limit Reached", LIMIT_MESSAGE, tone = DialogTone.WARNING, cancelLabel = null))
                  return@SarimPrimaryButton
                }
                val now = System.currentTimeMillis()
                val title = saveName.trim().ifBlank { SarimFormulaEngine.defaultCalcName(selectedFormula.name, true, SarimFormat.dateInput(now)) }
                val details = linkedMapOf<String, Any?>(
                  "original" to originalText.trim(),
                  "used" to usedText.trim(),
                  "actual" to actualAmounts.filter { it.value.isNotBlank() }.map { linkedMapOf<String, Any?>("i" to it.key, "v" to it.value) },
                  "remaining" to SarimMixCalcRecords.round6(plan.remaining),
                  "requiredTotal" to SarimMixCalcRecords.round6(plan.finalTotal),
                  "addTotal" to SarimMixCalcRecords.round6(plan.addTotal),
                  "rows" to plan.rows.map {
                    linkedMapOf<String, Any?>(
                      "n" to it.name,
                      "p" to SarimMixCalcRecords.round6(it.present),
                      "a" to SarimMixCalcRecords.round6(it.add),
                      "t" to SarimMixCalcRecords.round6(it.finalAmount),
                    )
                  },
                  "newPerUnit" to newPerUnitParsed.map { (k, v) -> linkedMapOf<String, Any?>("i" to k, "v" to SarimMixCalcRecords.round6(v)) },
                  "units" to SarimMixCalcRecords.round6(plan.units),
                  "auto" to autoSet.toList(),
                  "binding" to plan.rows.firstOrNull { it.isBinding }?.name,
                )
                viewModel.launchSafely(
                  errorTitle = "Save Correction Failed",
                  successMessage = if (editing != null) "Correction updated" else "Correction saved",
                  onSuccess = {
                    editingCalcId = null
                    saveName = ""
                  },
                ) {
                  viewModel.repository.saveMixCalc(
                    SavedMixCalcEntity(
                      id = editing?.id ?: com.example.data.model.SarimUuid.generateUUID(com.example.data.model.SarimUuid.PREFIX_MIX),
                      kind = SarimMixCalcRecords.KIND_FIX,
                      name = title,
                      formulaId = selectedFormula.id,
                      formulaName = selectedFormula.name,
                      unit = unit,
                      mode = "CORRECTION",
                      inputValue = SarimMixCalcRecords.round6(plan.remaining),
                      summaryText = SarimMixCalcRecords.summaryOf(true, unit, plan.finalTotal, plan.addTotal, 0.0) { fmtAmt(it, unit) },
                      detailsJson = SarimMixCalcRecords.detailsJsonOf(details),
                      createdAt = editing?.createdAt ?: now,
                    )
                  )
                }
              },
            )
          }
        },
      ) {
        if (!plan.ok) {
          Text(
            if (plan.error == "nothing-left") "Used / lost must be less than the batch made." else "Enter the batch weight to see what to add.",
            color = if (plan.error == "nothing-left") palette.red else palette.textMuted,
            fontSize = 12.5.sp,
          )
        } else {
          val toAdd = plan.rows.filter { it.add > 0.0 }
          val binding = plan.rows.firstOrNull { it.isBinding }
          if (toAdd.isEmpty()) {
            Text("Nothing to add. Type a new per-unit amount above.", color = palette.textMuted, fontSize = 12.5.sp)
          } else {
            SarimPerforatedReceiptWell(
              title = "Required Additions",
              accent = palette.amber,
              lines = listOf(
                ReceiptMetricLine("Total to add", "${fmtAmt(plan.addTotal, unit)} $unit", palette.amber, emphasized = true),
                ReceiptMetricLine("Batch after", "${fmtAmt(plan.finalTotal, unit)} $unit", palette.green, emphasized = true),
                ReceiptMetricLine("Units", "${SarimFormat.formatQty(plan.unitsBefore, 3)} to ${SarimFormat.formatQty(plan.units, 3)}"),
              ),
              extraContent = {
                HorizontalDivider(color = divider)
                toAdd.forEach { r ->
                  Row(modifier = Modifier.fillMaxWidth().testTag("bfAddRow_${r.id}"), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(r.name, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text("+ ${fmtAmt(r.add, unit)} $unit", color = palette.amber, style = TabularNumberStyle.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold))
                  }
                }
                if (binding != null) {
                  Text("${binding.name} sets the batch size. Nothing is added to it and nothing is removed.", color = palette.textMuted, fontSize = 11.sp)
                }
              },
            )
          }
        }
      }
    }

    SavedCalcCard(
      title = "Saved Corrections",
      emptyText = "No saved corrections yet.",
      deleteTitle = "Delete Correction",
      deleteBody = "Delete this saved correction",
      deletedMessage = "Correction deleted",
      calcs = savedList,
      viewModel = viewModel,
      onOpen = { openSaved(it) },
      onDeleted = { id -> if (editingCalcId == id) { editingCalcId = null; saveName = "" } },
    )
    Spacer(Modifier.height(24.dp))
  }
}
