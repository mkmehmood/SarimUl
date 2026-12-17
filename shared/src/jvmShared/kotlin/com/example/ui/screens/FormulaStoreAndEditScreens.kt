package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.FormulaEntity
import com.example.data.local.JsonCodecs
import com.example.data.model.FormulaIngredient
import com.example.data.model.StandaloneScreen
import com.example.data.repository.FormRow
import com.example.data.repository.FormulaCalculator
import com.example.data.repository.SarimFormulaEngine
import com.example.data.repository.SarimLinkEngine
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.ui.theme.contrastInkOn
import com.example.util.AppDialogRequest
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.launch

@Composable
fun FormulaStoreScreen(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val formulas = remember(state.formulas) { state.formulas.filter { !it.isDeleted } }
  val formulasMap = remember(formulas) { formulas.associateBy { it.id } }
  val materialsMap = remember(state.rawMaterials) {
    state.rawMaterials.filter { !it.isDeleted }.associateBy { it.id }
  }
  val stores = remember(state.stores) { state.stores.filter { !it.isDeleted } }
  val engFormulas = remember(formulasMap) { FormulaCalculator.engineFormulas(formulasMap) }
  val engMaterials = remember(materialsMap) { FormulaCalculator.engineMaterials(materialsMap) }
  var fabExpanded by remember { mutableStateOf(false) }

  Box(modifier = Modifier.fillMaxSize()) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .verticalScroll(rememberScrollState())
        .padding(SarimLayout.ScreenPadding),
      verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
    ) {
      if (formulas.isEmpty()) {
        SarimEmptyState(
          title = "No formulas saved",
          subtitle = "Tap Add to create a manufacturing formula.",
          icon = SolarIcons.Science,
          accent = palette.green,
        )
      } else {
        SarimCard {
          formulas.forEachIndexed { idx, formula ->
            if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            val desc = remember(formula, engFormulas, engMaterials) {
              SarimFormulaEngine.describe(engFormulas.getValue(formula.id), engFormulas, engMaterials)
            }
            val ingredients = remember(formula.ingredientsJson) { JsonCodecs.decodeIngredients(formula.ingredientsJson) }
            val usedByStores = remember(stores, formula.id) { stores.filter { it.formulaId == formula.id }.map { it.name } }
            val linkedInFormulas = remember(engFormulas, formula.id) {
              SarimFormulaEngine.formulaUsers(engFormulas.values, formula.id).map { it.name.ifBlank { "Untitled" } }
            }
            fun rs(v: Double) = SarimFormat.formatRs(v, privacyHidden = state.hideMoneyFigures)
            val toneColor = if (desc.problems.isNotEmpty()) palette.red else palette.green

            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .border(1.dp, toneColor.copy(alpha = 0.24f), RoundedCornerShape(16.dp))
                .clickable { viewModel.openStandalone(StandaloneScreen.FormulaEdit(formula.id)) }
                .height(IntrinsicSize.Min)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
              Box(modifier = Modifier.width(3.dp).fillMaxHeight().background(toneColor))
              Spacer(Modifier.width(10.dp))
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                  InitialsAvatar(formula.name.ifBlank { "Untitled" }, toneColor, sizeDp = 36.dp)
                  Text(
                    text = "${formula.name.ifBlank { "Untitled" }} (1 Unit)",
                    color = palette.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.5.sp,
                    modifier = Modifier.weight(1f),
                  )
                  SarimChip("${SarimFormat.formatQty(formula.unitsAvailable, 1)} avail", toneColor)
                }

                if (ingredients.isEmpty()) {
                  Text("No ingredients.", color = palette.textMuted, fontSize = 12.5.sp)
                }
                ingredients.forEach { ing ->
                  if (ing.refType.equals("FORMULA", ignoreCase = true)) {
                    val sub = engFormulas[ing.refId]
                    if (sub == null) {
                      CardLine("${ing.refName} · sub formula (removed)", "—", palette.red, valueColor = palette.red)
                    } else {
                      val sd = SarimFormulaEngine.describe(sub, engFormulas, engMaterials)
                      val q = ing.qtyKg
                      val scale = if (sd.weight > 0.0) q / sd.weight else 0.0
                      CardLine("${sub.name.ifBlank { "Untitled" }} · sub formula (${SarimFormat.formatKg(q)})", rs(scale * sd.perUnit), palette.textPrimary, bold = true)
                      sd.items.forEach { m ->
                        CardLine("${m.name} (${SarimFormat.formatKg(m.quantity * scale)})", rs(m.costPerKg * m.quantity * scale), palette.textMuted, small = true, indented = true)
                      }
                      if (sd.additionalCost > 0.0) {
                        CardLine("Additional cost", rs(sd.additionalCost * scale), palette.textMuted, small = true, indented = true)
                      }
                    }
                  } else {
                    val mat = engMaterials[ing.refId]
                      ?: engMaterials.values.firstOrNull { ing.refName.isNotBlank() && it.name.trim().equals(ing.refName.trim(), ignoreCase = true) }
                    val label = (mat?.name ?: ing.refName).ifBlank { "Untitled" }
                    CardLine("$label (${SarimFormat.formatKg(ing.qtyKg)})", rs((mat?.costPerKg ?: 0.0) * ing.qtyKg), palette.textMuted)
                  }
                }

                if (desc.ownAdditionalCost > 0.0) {
                  CardLine("Additional Cost (${rs(desc.ownAdditionalCost)} per unit)", rs(desc.ownAdditionalCost), palette.red, valueColor = palette.red)
                }
                if (desc.problems.isNotEmpty()) {
                  val names = desc.problems.map { "${it.name} (${if (it.type == "cycle") "circular" else "removed"})" }.distinct().joinToString(", ")
                  Text("Check linked formulas: $names", color = palette.red, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                SummaryLine("Unit Weight", SarimFormat.formatKg(desc.weight))
                SummaryLine("Raw Material Cost per Unit", rs(desc.raw))
                if (desc.extraCost > 0.0) SummaryLine("Additional cost from linked formulas", rs(desc.extraCost))
                SummaryLine("Total Cost per Unit", rs(desc.perUnit), bold = true, valueColor = palette.green)
                SummaryLine("Cost per kg (Sales/Calc)", rs(desc.perKg))

                val footerParts = buildList {
                  if (usedByStores.isNotEmpty()) add("Used by ${usedByStores.joinToString(", ")}")
                  if (linkedInFormulas.isNotEmpty()) add("Linked in ${linkedInFormulas.joinToString(", ")}")
                  add("Tap to edit")
                }
                Text(footerParts.joinToString(" · "), color = palette.textMuted, fontSize = 11.sp)
              }
            }
          }
        }
      }
      Spacer(Modifier.height(84.dp))
    }

    // FAB speed dial bottom-right
    Column(
      modifier = Modifier
        .align(Alignment.BottomEnd)
        .navigationBarsPadding()
        .padding(18.dp),
      horizontalAlignment = Alignment.End,
      verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
    ) {
      AnimatedVisibility(visible = fabExpanded) {
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
          SmallFabRow("Correction", SolarIcons.Tune, palette.amber) {
            fabExpanded = false
            viewModel.openStandalone(StandaloneScreen.BatchCorrection())
          }
          SmallFabRow("Batching", SolarIcons.Scale, palette.cyan) {
            fabExpanded = false
            viewModel.openStandalone(StandaloneScreen.Batching())
          }
          SmallFabRow("Formula", SolarIcons.Science, palette.green) {
            fabExpanded = false
            viewModel.openStandalone(StandaloneScreen.FormulaEdit(null))
          }
        }
      }

      FloatingActionButton(
        onClick = { fabExpanded = !fabExpanded },
        containerColor = palette.green,
        contentColor = contrastInkOn(palette.green),
        modifier = Modifier.testTag("formulaFabDial"),
      ) {
        Icon(if (fabExpanded) SolarIcons.Close else SolarIcons.Add, contentDescription = "Formula actions")
      }
    }
  }
}

@Composable
private fun SmallFabRow(
  label: String,
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  color: Color,
  onClick: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Surface(
      shape = RoundedCornerShape(16.dp),
      color = MaterialTheme.colorScheme.surfaceContainerLow,
      border = BorderStroke(1.dp, color.copy(alpha = 0.42f)),
      modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick),
    ) {
      Text(label, color = palette.textPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
    }
    SmallFloatingActionButton(
      onClick = onClick,
      containerColor = color,
      contentColor = contrastInkOn(color),
    ) {
      Icon(icon, contentDescription = label, modifier = Modifier.size(18.dp))
    }
  }
}

@Composable
private fun CardLine(
  label: String,
  value: String,
  labelColor: Color,
  bold: Boolean = false,
  small: Boolean = false,
  indented: Boolean = false,
  valueColor: Color? = null,
) {
  val palette = LocalSarimPalette.current
  Row(
    modifier = Modifier.fillMaxWidth().padding(start = if (indented) 10.dp else 0.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Row(
      modifier = Modifier.weight(1f),
      horizontalArrangement = Arrangement.spacedBy(4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (indented) {
        Icon(
          imageVector = SolarIcons.SubdirectoryArrowRight,
          contentDescription = null,
          tint = labelColor,
          modifier = Modifier.size(13.dp),
        )
      }
      Text(
        label,
        color = labelColor,
        fontSize = if (small) 11.5.sp else 13.sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
      )
    }
    Text(
      value,
      color = valueColor ?: if (small) palette.textMuted else palette.textPrimary,
      style = TabularNumberStyle.copy(fontSize = if (small) 11.5.sp else 12.5.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold),
    )
  }
}

@Composable
private fun SummaryLine(label: String, value: String, bold: Boolean = false, valueColor: Color? = null) {
  val palette = LocalSarimPalette.current
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    Text(label, color = if (bold) palette.textPrimary else palette.textMuted, fontSize = 12.5.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
    Text(value, color = valueColor ?: palette.textPrimary, style = TabularNumberStyle.copy(fontSize = 12.5.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold))
  }
}

@Composable
fun FormulaEditScreen(
  formulaId: String?,
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val allFormulas = remember(state.formulas) { state.formulas.filter { !it.isDeleted } }
  val allMaterials = remember(state.rawMaterials) { state.rawMaterials.filter { !it.isDeleted } }
  val existing = remember(formulaId, allFormulas) { formulaId?.let { id -> allFormulas.firstOrNull { it.id == id } } }

  var hydratedFormulaId by remember(formulaId) { mutableStateOf<String?>(if (existing != null) existing.id else null) }
  var name by remember(formulaId) { mutableStateOf(existing?.name ?: "") }
  var additionalCostText by remember(formulaId) {
    mutableStateOf(
      existing?.additionalCostPerUnit?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } ?: "0"
    )
  }
  var costFactorText by remember(formulaId) {
    mutableStateOf(
      existing?.costAdjustmentFactor?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } ?: "1"
    )
  }
  var nextRowKey by remember(formulaId) { mutableLongStateOf(1L) }
  val rows = remember(formulaId) {
    val init = existing?.let { JsonCodecs.decodeIngredients(it.ingredientsJson) } ?: emptyList()
    mutableStateListOf<FormulaIngredient>().apply { addAll(init) }
  }
  val rowKeys = remember(formulaId) {
    mutableStateListOf<Long>().apply {
      repeat(rows.size) { add(nextRowKey++) }
    }
  }
  LaunchedEffect(existing?.id) {
    val loaded = existing ?: return@LaunchedEffect
    if (hydratedFormulaId != loaded.id) {
      hydratedFormulaId = loaded.id
      name = loaded.name
      additionalCostText = if (loaded.additionalCostPerUnit % 1.0 == 0.0) loaded.additionalCostPerUnit.toLong().toString() else loaded.additionalCostPerUnit.toString()
      costFactorText = if (loaded.costAdjustmentFactor % 1.0 == 0.0) loaded.costAdjustmentFactor.toLong().toString() else loaded.costAdjustmentFactor.toString()
      rows.clear()
      rowKeys.clear()
      val init = JsonCodecs.decodeIngredients(loaded.ingredientsJson)
      rows.addAll(init)
      repeat(init.size) { rowKeys.add(nextRowKey++) }
    }
  }

  val formulasMap = remember(allFormulas) { allFormulas.associateBy { it.id } }
  val materialsMap = remember(allMaterials) { allMaterials.associateBy { it.id } }
  val addCostVal = SarimFormat.parseSafeDouble(additionalCostText) ?: 0.0
  val factorVal = SarimFormat.parseSafeDouble(costFactorText) ?: 1.0
  val draftFormula = FormulaEntity(
    id = existing?.id ?: "draft",
    name = name,
    additionalCostPerUnit = addCostVal,
    costAdjustmentFactor = factorVal,
    ingredientsJson = JsonCodecs.encodeIngredients(rows),
  )
  val liveSummary = FormulaCalculator.computeFormulaSummary(draftFormula, formulasMap, materialsMap)

  val engFormulasAll = remember(formulasMap) { FormulaCalculator.engineFormulas(formulasMap) }
  val candidateOptions = remember(allMaterials, allFormulas, existing, engFormulasAll) {
    allMaterials.map { SarimDropdownOption(id = "MATERIAL|${it.id}", label = "[Mat] ${it.name}", filterText = it.name) } +
      allFormulas
        .filter { cand -> cand.id != existing?.id && (existing == null || SarimFormulaEngine.canLink(engFormulasAll, existing.id, cand.id)) }
        .map { SarimDropdownOption(id = "FORMULA|${it.id}", label = "[Formula] ${it.name}", filterText = it.name) }
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    // Consolidated Formula Name/Costs + Ingredients + Live Cost Summary card
    SarimCard {
      SarimSectionHeader(
        title = if (existing == null) "New Formula" else "Edit Formula",
        icon = SolarIcons.Science,
        accent = palette.green,
      )
      SarimTextField(
        value = name,
        onValueChange = { name = it },
        label = "Formula Name",
        placeholder = "e.g. Premium Blend",
        maxLength = 60,
        testTag = "fs_edit_name",
      )
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SarimTextField(
          value = additionalCostText,
          onValueChange = { additionalCostText = it },
          label = "Additional Cost (Per Unit)",
          placeholder = "0",
          prefixText = "Rs",
          keyboardType = KeyboardType.Decimal,
          modifier = Modifier.weight(1f),
          testTag = "fs_additional_cost",
        )
        SarimTextField(
          value = costFactorText,
          onValueChange = { costFactorText = it },
          label = "Cost Adjustment for Sales & Calc (X)",
          placeholder = "1",
          keyboardType = KeyboardType.Decimal,
          modifier = Modifier.weight(1f),
          testTag = "fs_cost_factor",
        )
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

      SarimSectionHeader(
        title = "Ingredients & Cost",
        icon = SolarIcons.Inventory2,
        accent = palette.cyan,
      )

      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Material", color = palette.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.4f))
        Text("Cost/kg", color = palette.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.7f))
        Text("Qty (kg)", color = palette.textMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.8f))
      }

      rows.forEachIndexed { idx, row ->
        val stableRowKey = rowKeys.getOrElse(idx) { idx.toLong() }
        key(stableRowKey) {
          var qtyInput by remember(stableRowKey) { mutableStateOf(if (row.qtyKg == 0.0) "" else row.qtyKg.toString()) }
          var searchLabel by remember(stableRowKey) { mutableStateOf(row.refName) }

          val unitCost = if (row.refType == "FORMULA") {
            val sub = formulasMap[row.refId]
            val subSum = sub?.let { FormulaCalculator.computeFormulaSummary(it, formulasMap, materialsMap) }
            if ((subSum?.unitWeightKg ?: 0.0) > 0.0001) subSum!!.totalCostPerUnit / subSum.unitWeightKg else 0.0
          } else {
            materialsMap[row.refId]?.avgCostPerKg ?: 0.0
          }

          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              Box(modifier = Modifier.weight(1.4f)) {
                val selectedOptionId = row.refId.takeIf { it.isNotBlank() }?.let { "${row.refType}|$it" }
                // Web dropdown: typing a name that is not in inventory offers it as a custom material.
                val typedName = searchLabel.trim()
                val typedIsKnown = typedName.isBlank() || allMaterials.any { it.name.trim().equals(typedName, ignoreCase = true) } ||
                  row.refId.isNotBlank()
                val rowOptions = if (typedIsKnown) candidateOptions else {
                  candidateOptions + SarimDropdownOption(id = "CUSTOM|$typedName", label = "Create \"$typedName\" (not in inventory)", filterText = typedName)
                }
                SarimIdSearchFieldWithDropdown(
                  value = searchLabel,
                  selectedId = selectedOptionId,
                  onValueChange = { v ->
                    searchLabel = v
                    val curIdx = rowKeys.indexOf(stableRowKey)
                    if (curIdx in rows.indices) {
                      val r = rows[curIdx]
                      rows[curIdx] = when {
                        r.refId.isNotBlank() && !r.refName.equals(v.trim(), ignoreCase = true) ->
                          r.copy(refType = "MATERIAL", refId = "", refName = v)
                        r.refId.isBlank() -> {
                          // Web blur handler: an exact inventory name links to that material straight away.
                          val inv = allMaterials.firstOrNull { it.name.trim().equals(v.trim(), ignoreCase = true) && v.isNotBlank() }
                          if (inv != null) r.copy(refType = "MATERIAL", refId = inv.id, refName = inv.name) else r.copy(refName = v)
                        }
                        else -> r
                      }
                    }
                  },
                  label = "",
                  placeholder = "Material or Formula",
                  options = rowOptions,
                  onOptionSelected = { opt ->
                    val curIdx = rowKeys.indexOf(stableRowKey)
                    val sep = opt.id.indexOf('|')
                    if (curIdx in rows.indices && sep > 0 && opt.id.startsWith("CUSTOM|")) {
                      val customName = opt.id.substring(sep + 1)
                      val stamp = java.lang.Long.toString(System.currentTimeMillis(), 36)
                      searchLabel = customName
                      rows[curIdx] = rows[curIdx].copy(refType = "MATERIAL", refId = "custom_${stamp}_$curIdx", refName = customName)
                    } else if (curIdx in rows.indices && sep > 0) {
                      val refType = opt.id.substring(0, sep)
                      val refId = opt.id.substring(sep + 1)
                      val resolvedName = if (refType == "FORMULA") {
                        formulasMap[refId]?.name
                      } else {
                        materialsMap[refId]?.name
                      }
                      if (resolvedName != null) {
                        if (refType == "FORMULA") {
                          val alreadyLinked = rows.withIndex().any { (i, r) -> i != curIdx && r.refType == "FORMULA" && r.refId == refId }
                          val subWeight = formulasMap[refId]
                            ?.let { FormulaCalculator.computeFormulaSummary(it, formulasMap, materialsMap).unitWeightKg } ?: 0.0
                          when {
                            alreadyLinked -> viewModel.showDialog(AppDialogRequest("Already Linked", "\"$resolvedName\" is already linked here. Change its quantity instead.", tone = DialogTone.WARNING, cancelLabel = null))
                            !(subWeight > 0.0) -> viewModel.showDialog(AppDialogRequest("Nothing To Link", "\"$resolvedName\" has no materials to link.", tone = DialogTone.WARNING, cancelLabel = null))
                            else -> {
                              // Web `_pickFormula`: a linked formula starts at its own full weight.
                              val w6 = Math.round(subWeight * 1e6) / 1e6
                              searchLabel = resolvedName
                              qtyInput = if (w6 % 1.0 == 0.0) w6.toLong().toString() else w6.toString()
                              rows[curIdx] = rows[curIdx].copy(refType = refType, refId = refId, refName = resolvedName, qtyKg = w6)
                            }
                          }
                        } else {
                          searchLabel = resolvedName
                          rows[curIdx] = rows[curIdx].copy(refType = refType, refId = refId, refName = resolvedName)
                        }
                      }
                    }
                  },
                )
              }
              Text(
                SarimFormat.formatRs(unitCost, showSymbol = false, privacyHidden = state.hideMoneyFigures),
                color = palette.textMuted,
                style = TabularNumberStyle.copy(fontSize = 12.sp),
                modifier = Modifier.weight(0.65f),
              )
              SarimTextField(
                value = qtyInput,
                onValueChange = { v ->
                  qtyInput = v
                  val num = SarimFormat.parseSafeDouble(v) ?: 0.0
                  val curIdx = rowKeys.indexOf(stableRowKey)
                  if (curIdx in rows.indices) {
                    rows[curIdx] = rows[curIdx].copy(qtyKg = num)
                  }
                },
                label = "",
                placeholder = "0",
                keyboardType = KeyboardType.Decimal,
                modifier = Modifier.weight(0.75f),
              )
              IconButton(
                onClick = {
                  val curIdx = rowKeys.indexOf(stableRowKey)
                  if (curIdx in rows.indices) {
                    rows.removeAt(curIdx)
                    if (curIdx in rowKeys.indices) rowKeys.removeAt(curIdx)
                  }
                },
                modifier = Modifier.size(48.dp),
              ) {
                Icon(SolarIcons.Delete, contentDescription = "Remove row", tint = palette.red, modifier = Modifier.size(18.dp))
              }
            }
            if (row.refId.isBlank() && row.refName.isNotBlank()) {
              Text(
                "Not in inventory: saved as a custom material (cost 0).",
                color = palette.amber,
                fontSize = 11.sp,
              )
            }
            // Web `_refreshChildren`: show the linked formula's own materials scaled to this quantity.
            if (row.refType == "FORMULA" && row.qtyKg > 0.0) {
              val sub = formulasMap[row.refId]
              val d = sub?.let { FormulaCalculator.describe(it, formulasMap, materialsMap) }
              if (d != null && d.weight > 0.0) {
                val scale = row.qtyKg / d.weight
                d.items.forEach { m ->
                  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("\u21B3 ${m.name}", color = palette.textMuted, fontSize = 12.sp, modifier = Modifier.weight(1.4f), maxLines = 1)
                    Text(
                      SarimFormat.formatRs(m.costPerKg, showSymbol = false, privacyHidden = state.hideMoneyFigures),
                      color = palette.textMuted,
                      style = TabularNumberStyle.copy(fontSize = 12.sp),
                      modifier = Modifier.weight(0.65f),
                    )
                    Text(
                      (Math.round(m.quantity * scale * 1e6) / 1e6).toString(),
                      color = palette.textMuted,
                      style = TabularNumberStyle.copy(fontSize = 12.sp),
                      modifier = Modifier.weight(0.75f),
                    )
                    Spacer(Modifier.width(48.dp))
                  }
                }
              }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
          }
        }
      }

      SarimSecondaryButton(
        text = "Add Ingredient Row",
        icon = SolarIcons.Add,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
          rowKeys.add(nextRowKey++)
          rows.add(FormulaIngredient())
        },
      )
      Text(
        "Tip: search a material, or link a Formula so its materials follow any later changes to it.",
        color = palette.textMuted,
        fontSize = 11.5.sp,
      )

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

      SummaryLine("Unit Weight", SarimFormat.formatKg(liveSummary.unitWeightKg))
      SummaryLine("Raw Material Cost per Unit", SarimFormat.formatRs(liveSummary.rawMaterialCostPerUnit, privacyHidden = state.hideMoneyFigures))
      if (liveSummary.linkedAdditionalCost > 0.0) {
        SummaryLine("Additional cost from linked formulas", SarimFormat.formatRs(liveSummary.linkedAdditionalCost, privacyHidden = state.hideMoneyFigures))
      }
      SummaryLine("Total Cost per Unit", SarimFormat.formatRs(liveSummary.totalCostPerUnit, privacyHidden = state.hideMoneyFigures), bold = true, valueColor = palette.green)
      SummaryLine("Cost per kg (Sales/Calc)", SarimFormat.formatRs(liveSummary.salesCalcCost, privacyHidden = state.hideMoneyFigures))
    }

    if (existing != null) {
      val history = remember(existing.editHistoryJson) { JsonCodecs.decodeEditHistory(existing.editHistoryJson) }
      FormulaEditHistorySection(
        entries = history,
        createdAt = existing.createdAt,
        onDeleteEntry = { idx, entry -> viewModel.deleteFormulaEditHistoryEntry(existing.id, idx, entry) },
      )
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      if (existing != null) {
        SarimDangerButton(
          text = "Delete Formula",
          icon = SolarIcons.DeleteOutline,
          modifier = Modifier.weight(1f),
          onClick = {
            val blockMsg = SarimLinkEngine.getFormulaDeleteBlockReason(existing, state.stores, state.formulas)
            if (blockMsg != null) {
              viewModel.showDialog(AppDialogRequest("Cannot Delete Formula", blockMsg, tone = DialogTone.WARNING, confirmLabel = "OK", cancelLabel = null))
            } else {
              val batchCount = state.factoryBatches.count { !it.isDeleted && it.formulaId == existing.id }
              val prodCount = state.productionEntries.count { !it.isDeleted && it.formulaId == existing.id }
              val historyNote = if (batchCount > 0 || prodCount > 0) {
                "\n\nExisting records ($batchCount factory batch(es), $prodCount production entry(s)) will keep their saved names."
              } else ""
              viewModel.showDialog(
                AppDialogRequest(
                  title = "Delete Formula",
                  body = "Move formula ${existing.name} to Recycle Bin?$historyNote",
                  tone = DialogTone.PERMANENT,
                  confirmLabel = "Delete",
                  onConfirm = {
                    viewModel.launchSafely(
                      errorTitle = "Delete Formula Failed",
                      successMessage = "Deleted formula ${existing.name}",
                      onSuccess = {
                        viewModel.platform.notifyStatus("Formula deleted. \"${existing.name}\" was removed from your formulas.")
                        viewModel.closeStandalone()
                      },
                    ) {
                      viewModel.repository.deleteFormula(existing.id)
                    }
                  },
                )
              )
            }
          },
        )
      }
      SarimPrimaryButton(
        text = "Save Formula",
        icon = SolarIcons.Save,
        modifier = Modifier.weight(1f),
        testTag = "save_formula_btn",
        onClick = {
          val clean = name.trim()
          if (clean.isEmpty() || clean.length > 60) {
            viewModel.showDialog(AppDialogRequest("Invalid Name", "Formula name is required (max 60 characters).", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }
          if (clean.any { it.code < 32 }) {
            viewModel.showDialog(AppDialogRequest("Invalid Name", "Formula name contains characters that are not allowed.", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }
          if (addCostVal !in 0.0..100_000_000.0) {
            viewModel.showDialog(AppDialogRequest("Invalid Cost", "Additional cost must be between 0 and 100,000,000.", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }
          if (factorVal <= 0.0 || factorVal > 100.0) {
            viewModel.showDialog(AppDialogRequest("Invalid Cost Factor", "Cost adjustment factor must be > 0 and at most 100.", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }
          val dupFormula = state.formulas.any { !it.isDeleted && it.id != existing?.id && it.name.equals(clean, ignoreCase = true) }
          if (dupFormula) {
            viewModel.showDialog(AppDialogRequest("Duplicate Formula", "A formula named \"$clean\" already exists. Choose a different name or edit that formula.", tone = DialogTone.WARNING, cancelLabel = null))
            return@SarimPrimaryButton
          }
          // Web editor: a typed name that matches inventory links to it; otherwise it becomes a custom material.
          val invByName = allMaterials.associateBy { it.name.trim().lowercase() }
          val stamp = java.lang.Long.toString(System.currentTimeMillis(), 36)
          val saveRows = rows.mapIndexed { idx, r ->
            if (r.refId.isNotBlank() || r.refName.isBlank()) r else {
              val inv = invByName[r.refName.trim().lowercase()]
              if (inv != null) r.copy(refType = "MATERIAL", refId = inv.id, refName = inv.name)
              else r.copy(refType = "MATERIAL", refId = "custom_${stamp}_$idx", refName = r.refName.trim())
            }
          }
          val formRows = saveRows.map { r ->
            FormRow(
              label = r.refName,
              qtyText = if (r.qtyKg == 0.0) "" else r.qtyKg.toString(),
              linked = r.refId.isNotBlank(),
              isFormula = r.refType.equals("FORMULA", ignoreCase = true),
              refId = r.refId,
            )
          }
          val rowIssue = SarimFormulaEngine.formIssue(formRows)
          if (rowIssue.isNotEmpty()) {
            viewModel.showDialog(AppDialogRequest("Check Ingredients", rowIssue, tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }
          val validRows = saveRows.filter { it.refId.isNotBlank() }
          if (validRows.isEmpty()) {
            viewModel.showDialog(AppDialogRequest("Ingredients Required", "Add at least one ingredient with quantity.", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }
          if (validRows.any { it.qtyKg !in 0.001..1_000_000.0 }) {
            viewModel.showDialog(AppDialogRequest("Invalid Quantity", "Ingredient quantity must be between 0.001 and 1,000,000 kg.", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }
          val circular = existing != null && validRows.any {
            it.refType.equals("FORMULA", ignoreCase = true) && !SarimFormulaEngine.canLink(engFormulasAll, existing.id, it.refId)
          }
          if (circular) {
            viewModel.showDialog(AppDialogRequest("Circular Link", "A linked formula already uses this formula. Remove that link to avoid a loop.", tone = DialogTone.ERROR, cancelLabel = null))
            return@SarimPrimaryButton
          }
          viewModel.confirmSave(
"Formula",
listOf("Name" to clean),
isUpdate = existing != null,
) {
viewModel.launchSafely(
            errorTitle = "Save Formula Failed",
            successMessage = "Formula saved",
            onSuccess = {
              viewModel.platform.notifyStatus(
                "${if (existing != null) "Formula updated" else "Formula created"}. \"$clean\" was saved with ${validRows.size} ingredient${if (validRows.size == 1) "" else "s"}."
              )
              viewModel.closeStandalone()
            },
          ) {
            viewModel.repository.saveFormula(existing?.id, clean, addCostVal, factorVal, validRows, actor = state.signedInDisplayName.ifBlank { "Admin" })
          }
}
        },
      )
    }
    Spacer(Modifier.height(24.dp))
  }
}
