package com.example.data.repository

import com.example.data.backup.YearCloseMerge
import com.example.data.local.FactoryBatchEntity
import com.example.data.local.FormulaEntity
import com.example.data.local.JsonCodecs
import com.example.data.local.ProductionEntryEntity
import com.example.data.local.RawMaterialEntity
import com.example.data.model.TimePeriod
import com.example.util.SarimDisplayNames
import com.example.util.SarimFormat
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class UnitsAvailableStats(
  val availableUnits: Double,
  val usedUnits: Double,
  val outputQuantityKg: Double,
  val rawMaterialsUsedKg: Double,
  val costPerUnit: Double,
  val totalCostValue: Double,
  val materialsValue: Double,
  val totalProfit: Double,
  val profitPerKg: Double,
)

data class FactoryMaterialUsageLine(
  val name: String,
  val qtyKg: Double,
  val cost: Double,
)

data class FactoryPerformanceSummary(
  val totalProfit: Double,
  val avgProfitPerKg: Double,
  val availableUnits: Double,
  val usedUnits: Double,
  val avgAdditionalCostPerDay: Double,
  val outputQuantityKg: Double,
  val rawUsedKg: Double,
  val costPerUnit: Double,
  val totalCost: Double,
  val materialsValue: Double,
  val rawBreakdown: List<FactoryMaterialUsageLine>,
)

/**
 * Pure Kotlin port of the web app's `#tab-factory` calculations (`modules/utilities-sales.js`,
 * `modules/factory-core.js`, `modules/factory.js`, and `modules/link-graph.js`).
 */
object SarimFactorySummary {

  fun costPerUnit(
    formula: FormulaEntity?,
    formulaSummary: FormulaCostSummary?,
    pool: SarimLinkEngine.UnitPool?,
  ): Double {
    val hasRecipe = formula != null && JsonCodecs.decodeIngredients(formula.ingredientsJson).isNotEmpty()
    if (hasRecipe && formulaSummary != null) return formulaSummary.totalCostPerUnit
    if (formulaSummary != null && formulaSummary.totalCostPerUnit > 0.0) return formulaSummary.totalCostPerUnit
    val history = pool?.costHistory.orEmpty()
    if (history.isNotEmpty()) {
      var weighted = 0.0
      var totalUnits = 0.0
      for ((_, cpu, units) in history) {
        weighted += cpu * units
        totalUnits += units
      }
      if (totalUnits > 0.0) return weighted / totalUnits
    }
    return 0.0
  }

  fun recordUnitWeight(entry: ProductionEntryEntity, fallbackWeightKg: Double): Double {
    val frozen = JsonCodecs.decodeFormulaMaterialsUsed(entry.formulaMaterialsJson)
    return if (frozen.isNotEmpty()) frozen.sumOf { it.quantity } else fallbackWeightKg
  }

  private fun productionEntryCost(entry: ProductionEntryEntity): Double =
    if (entry.totalFormulaCost > 0.0) entry.totalFormulaCost else entry.netWeightKg * entry.costPerKg

  fun computeUnitsAvailable(
    formula: FormulaEntity,
    formulaSummary: FormulaCostSummary?,
    pools: Map<String, SarimLinkEngine.UnitPool>,
    productionEntries: List<ProductionEntryEntity>,
  ): UnitsAvailableStats {
    val pool = pools[formula.id] ?: SarimLinkEngine.UnitPool()
    val costPerUnit = costPerUnit(formula, formulaSummary, pool)
    val weightPerUnit = formulaSummary?.unitWeightKg ?: 0.0
    val data = productionEntries.filter { !it.isDeleted && !it.isReturn && it.formulaId == formula.id }
    val outputQuantityKg = data.sumOf { it.netWeightKg }
    val totalProfit = data.sumOf { it.totalProfit }
    val rawMaterialsUsedKg = data.sumOf { entry ->
      recordUnitWeight(entry, weightPerUnit) * entry.formulaUnitsUsed
    }
    val materialsValue = data.sumOf(::productionEntryCost)
    val totalCostValue = costPerUnit * pool.available
    val profitPerKg = if (outputQuantityKg > 0.0) totalProfit / outputQuantityKg else 0.0
    return UnitsAvailableStats(
      availableUnits = pool.available,
      usedUnits = pool.consumed,
      outputQuantityKg = outputQuantityKg,
      rawMaterialsUsedKg = rawMaterialsUsedKg,
      costPerUnit = costPerUnit,
      totalCostValue = totalCostValue,
      materialsValue = materialsValue,
      totalProfit = totalProfit,
      profitPerKg = profitPerKg,
    )
  }

  private fun resolveEpoch(dateStr: String, fallbackEpoch: Long): Long =
    dateStr.trim().takeIf { it.length >= 10 }?.let { SarimFormat.parseDateInput(it.take(10)) } ?: fallbackEpoch

  fun isDateInPeriod(
    dateStr: String,
    dateEpoch: Long,
    period: TimePeriod,
    anchorEpoch: Long,
  ): Boolean {
    if (period == TimePeriod.ALL_TIME) return true
    val entryEpoch = resolveEpoch(dateStr, dateEpoch)
    if (entryEpoch <= 0L) return false
    val anchorKey = SarimFormat.dateInput(anchorEpoch)
    val entryKey = dateStr.trim().takeIf { it.length >= 10 }?.take(10) ?: SarimFormat.dateInput(entryEpoch)
    return when (period) {
      TimePeriod.DAILY -> entryKey == anchorKey
      TimePeriod.WEEKLY -> {
        val cal = Calendar.getInstance().apply {
          timeInMillis = anchorEpoch
          add(Calendar.DAY_OF_YEAR, -6)
        }
        val start = SarimFormat.startOfDay(cal.timeInMillis)
        val end = SarimFormat.endOfDay(anchorEpoch)
        entryEpoch in start..end
      }
      TimePeriod.MONTHLY -> {
        val selCal = Calendar.getInstance().apply { timeInMillis = anchorEpoch }
        val entCal = Calendar.getInstance().apply { timeInMillis = entryEpoch }
        entCal.get(Calendar.YEAR) == selCal.get(Calendar.YEAR) &&
          entCal.get(Calendar.MONTH) == selCal.get(Calendar.MONTH)
      }
      TimePeriod.YEARLY -> {
        val selCal = Calendar.getInstance().apply { timeInMillis = anchorEpoch }
        val entCal = Calendar.getInstance().apply { timeInMillis = entryEpoch }
        entCal.get(Calendar.YEAR) == selCal.get(Calendar.YEAR)
      }
      TimePeriod.ALL_TIME -> true
    }
  }

  fun computePerformanceSummary(
    formulaId: String?,
    period: TimePeriod,
    anchorEpoch: Long,
    factoryBatches: List<FactoryBatchEntity>,
    productionEntries: List<ProductionEntryEntity>,
    formulas: List<FormulaEntity>,
    materials: List<RawMaterialEntity>,
    formulaSummaries: Map<String, FormulaCostSummary>,
    pools: Map<String, SarimLinkEngine.UnitPool>,
  ): FactoryPerformanceSummary {
    val matchFormula: (String) -> Boolean = { fid ->
      formulaId.isNullOrBlank() || fid.equals(formulaId, ignoreCase = true)
    }
    val matchedBatches = factoryBatches.filter { !it.isDeleted && matchFormula(it.formulaId) }
    val matchedProd = productionEntries.filter { !it.isDeleted && !it.isReturn && matchFormula(it.formulaId) }

    // All-time recomputed available units across matched formulas (matches updateFactorySummaryCard)
    val availProduced = linkedMapOf<String, Double>()
    val availConsumed = linkedMapOf<String, Double>()
    for (b in matchedBatches) {
      if (b.formulaId.isNotBlank()) {
        availProduced[b.formulaId] = (availProduced[b.formulaId] ?: 0.0) + b.unitsProduced
      }
    }
    for (p in matchedProd) {
      if (p.formulaId.isNotBlank()) {
        availConsumed[p.formulaId] = (availConsumed[p.formulaId] ?: 0.0) + p.formulaUnitsUsed
      }
    }
    val totalAvailable = (availProduced.keys + availConsumed.keys).sumOf { fid ->
      max(0.0, (availProduced[fid] ?: 0.0) - (availConsumed[fid] ?: 0.0))
    }

    val formulasMap = formulas.filter { !it.isDeleted }.associateBy { it.id }
    val matsMap = materials.filter { !it.isDeleted }.associateBy { it.id }
    val unitCostCache = hashMapOf<String, Double>()
    fun unitCostFor(fid: String): Double =
      unitCostCache.getOrPut(fid) {
        if (fid.isBlank()) 0.0
        else costPerUnit(formulasMap[fid], formulaSummaries[fid], pools[fid])
      }

    var totalConsumed = 0.0
    var totalCost = 0.0
    var totalOutput = 0.0
    var totalProfit = 0.0
    var totalRawMatCost = 0.0
    var totalRawUsed = 0.0
    var frozenUnitCostTotal = 0.0
    val rawTotals = linkedMapOf<String, Pair<Double, Double>>() // name -> (qty, cost)

    for (entry in matchedProd) {
      if (!isDateInPeriod(entry.dateStr, entry.dateEpoch, period, anchorEpoch)) continue
      val fid = entry.formulaId
      val units = entry.formulaUnitsUsed
      val fCost = productionEntryCost(entry)
      frozenUnitCostTotal += if (entry.totalFormulaCost > 0.0 && units > 0.0) {
        entry.totalFormulaCost
      } else {
        units * unitCostFor(fid)
      }
      totalConsumed += units
      totalOutput += entry.netWeightKg
      totalCost += fCost
      totalProfit += entry.totalProfit
      totalRawMatCost += fCost
      val fallbackWeight = formulaSummaries[fid]?.unitWeightKg ?: 0.0
      totalRawUsed += recordUnitWeight(entry, fallbackWeight) * units

      val frozenMats = JsonCodecs.decodeFormulaMaterialsUsed(entry.formulaMaterialsJson)
      if (frozenMats.isNotEmpty()) {
        for (m in frozenMats) {
          val matName = m.name.ifBlank { SarimDisplayNames.materialName(m.id, "", materials, formulas) }.ifBlank { "Unknown" }
          val qtyUsed = m.quantity * units
          val matCost = m.cost * qtyUsed
          val cur = rawTotals[matName] ?: (0.0 to 0.0)
          rawTotals[matName] = (cur.first + qtyUsed) to (cur.second + matCost)
        }
      } else if (fid.isNotBlank()) {
        val f = formulasMap[fid]
        if (f != null) {
          val flat = FormulaCalculator.flattenRawMaterials(f, units, formulasMap, matsMap)
          for ((matId, qtyUsed) in flat) {
            val inv = matsMap[matId]
            val matName = inv?.name?.ifBlank { null }
              ?: SarimDisplayNames.materialName(matId, "", materials, formulas).ifBlank { "Unknown" }
            val matCost = (inv?.avgCostPerKg ?: 0.0) * qtyUsed
            val cur = rawTotals[matName] ?: (0.0 to 0.0)
            rawTotals[matName] = (cur.first + qtyUsed) to (cur.second + matCost)
          }
        }
      }
    }

    val avgCostPerUnit = if (totalConsumed > 0.0) frozenUnitCostTotal / totalConsumed else 0.0
    val avgProfitPerKg = if (totalOutput > 0.0) totalProfit / totalOutput else 0.0

    var totalAdditionalCostProd = 0.0
    for (batch in matchedBatches) {
      if (YearCloseMerge.isMergedId(batch.id)) continue
      if (!isDateInPeriod(batch.dateStr, batch.dateEpoch, period, anchorEpoch)) continue
      totalAdditionalCostProd += batch.additionalCost
    }

    val selCal = Calendar.getInstance().apply { timeInMillis = anchorEpoch }
    val periodDays = when (period) {
      TimePeriod.DAILY -> 1
      TimePeriod.WEEKLY -> 7
      TimePeriod.MONTHLY -> selCal.getActualMaximum(Calendar.DAY_OF_MONTH).coerceAtLeast(1)
      TimePeriod.YEARLY -> selCal.getActualMaximum(Calendar.DAY_OF_YEAR).coerceAtLeast(365)
      TimePeriod.ALL_TIME -> {
        val batchDays = matchedBatches.mapNotNull { b ->
          resolveEpoch(b.dateStr, b.dateEpoch).takeIf { it > 0L }?.let { SarimFormat.startOfDay(it) }
        }
        if (batchDays.size > 1) {
          val minD = batchDays.min()
          val maxD = batchDays.max()
          max(1, ((maxD - minD).toDouble() / 86_400_000.0).roundToInt() + 1)
        } else {
          1
        }
      }
    }
    val avgAdditionalCostPerDay = if (totalAdditionalCostProd > 0.0) totalAdditionalCostProd / periodDays else 0.0

    val breakdown = rawTotals.entries
      .map { (name, pair) -> FactoryMaterialUsageLine(name = name, qtyKg = pair.first, cost = pair.second) }
      .sortedByDescending { it.qtyKg }

    return FactoryPerformanceSummary(
      totalProfit = totalProfit,
      avgProfitPerKg = avgProfitPerKg,
      availableUnits = totalAvailable,
      usedUnits = totalConsumed,
      avgAdditionalCostPerDay = avgAdditionalCostPerDay,
      outputQuantityKg = totalOutput,
      rawUsedKg = totalRawUsed,
      costPerUnit = avgCostPerUnit,
      totalCost = totalCost,
      materialsValue = totalRawMatCost,
      rawBreakdown = breakdown,
    )
  }

  /** Resolves material lines for a saved factory batch (falling back to the recipe if frozen list is empty). */
  fun resolveBatchMaterialLines(
    batch: FactoryBatchEntity,
    formulas: List<FormulaEntity>,
    materials: List<RawMaterialEntity>,
  ): List<FactoryMaterialUsageLine> {
    val matsMap = materials.filter { !it.isDeleted }.associateBy { it.id }
    val matsByName = materials.filter { !it.isDeleted && it.name.isNotBlank() }
      .associateBy { it.name.trim().lowercase() }
    val frozen = JsonCodecs.decodeFormulaMaterialsUsed(batch.materialsUsedJson)
    if (frozen.isNotEmpty()) {
      return frozen.map { f ->
        val inv = matsMap[f.id] ?: f.name.trim().lowercase().takeIf { it.isNotEmpty() }?.let { matsByName[it] }
        val name = f.name.ifBlank { inv?.name ?: "" }
          .ifBlank { SarimDisplayNames.materialName(f.id, f.name, materials, formulas) }
          .ifBlank { "Material" }
        val unitCost = if (f.cost > 0.0) f.cost else (inv?.avgCostPerKg ?: 0.0)
        FactoryMaterialUsageLine(name = name, qtyKg = f.quantity, cost = unitCost * f.quantity)
      }
    }
    val formulasMap = formulas.filter { !it.isDeleted }.associateBy { it.id }
    val formula = formulasMap[batch.formulaId] ?: return emptyList()
    return FormulaCalculator.flattenRawMaterials(formula, batch.unitsProduced, formulasMap, matsMap)
      .map { (matId, qty) ->
        val inv = matsMap[matId]
        val name = inv?.name?.ifBlank { null }
          ?: SarimDisplayNames.materialName(matId, "", materials, formulas).ifBlank { "Material" }
        FactoryMaterialUsageLine(name = name, qtyKg = qty, cost = (inv?.avgCostPerKg ?: 0.0) * qty)
      }
  }

  /** Case-insensitive natural numeric comparison matching web `localeCompare(..., { sensitivity: 'base', numeric: true })`. */
  fun naturalNameCompare(a: String, b: String): Int {
    val la = a.lowercase()
    val lb = b.lowercase()
    var ia = 0
    var ib = 0
    while (ia < la.length && ib < lb.length) {
      val ca = la[ia]
      val cb = lb[ib]
      if (ca.isDigit() && cb.isDigit()) {
        var endA = ia
        while (endA < la.length && la[endA].isDigit()) endA++
        var endB = ib
        while (endB < lb.length && lb[endB].isDigit()) endB++
        val na = la.substring(ia, endA).trimStart('0').ifEmpty { "0" }
        val nb = lb.substring(ib, endB).trimStart('0').ifEmpty { "0" }
        val cmpLen = na.length.compareTo(nb.length)
        if (cmpLen != 0) return cmpLen
        val cmpNum = na.compareTo(nb)
        if (cmpNum != 0) return cmpNum
        ia = endA
        ib = endB
      } else {
        val cmp = ca.compareTo(cb)
        if (cmp != 0) return cmp
        ia++
        ib++
      }
    }
    val lenCmp = la.length.compareTo(lb.length)
    return if (lenCmp != 0) lenCmp else a.compareTo(b)
  }

  fun stockDisplayText(mat: RawMaterialEntity): String {
    val converted = abs(mat.conversionFactorKg - 1.0) > 1e-6 && mat.conversionFactorKg > 0.001
    return if (converted) {
      val unitsCount = mat.stockKg / mat.conversionFactorKg
      val unitLabel = mat.unitName.trim().ifBlank { "units" }
      "${SarimFormat.formatQty(unitsCount, 2)} $unitLabel (${SarimFormat.formatKg(mat.stockKg)})"
    } else {
      SarimFormat.formatKg(mat.stockKg)
    }
  }
}
