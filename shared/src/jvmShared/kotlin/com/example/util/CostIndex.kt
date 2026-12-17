package com.example.util

import com.example.data.local.FormulaEntity
import com.example.data.local.ProductionEntryEntity
import com.example.data.local.RawMaterialEntity
import com.example.data.local.StoreEntity
import com.example.data.repository.FormulaCalculator

/**
 * Port of web `profit-cost.js` (`buildCostIndex` / `costPerKgFromIndex`) and `factory-core.js` (`getCostPriceDetail`):
 * the cost per kg of a sale is:
 *   1. store's production cost for the SAME DAY ("production-day"),
 *   2. store's overall production average ("store-average"),
 *   3. store's assigned formula estimate ("formula-estimate").
 * Records with no net weight or no cost, deleted records and returns are ignored, exactly like the web app.
 */
class CostIndex private constructor(
  private val byStoreDate: Map<String, Pair<Double, Double>>,
  private val byStore: Map<String, Pair<Double, Double>>,
) {
  data class CostDetail(val perKg: Double, val source: String)

  private fun perKg(e: Pair<Double, Double>?): Double = if (e != null && e.first > 0.0) e.second / e.first else 0.0

  /** Production-day cost per kg, falling back to the store average; 0 when the store has no costed production. */
  fun costPerKg(storeKey: String, dateStr: String): Double {
    if (storeKey.isBlank()) return 0.0
    val dated = if (dateStr.isNotBlank()) perKg(byStoreDate["$storeKey|$dateStr"]) else 0.0
    return if (dated > 0.0) dated else perKg(byStore[storeKey])
  }

  /** Full cost resolution matching web `getCostPriceDetail(store, date)`. */
  fun detail(
    storeKey: String,
    dateStr: String,
    stores: List<StoreEntity> = emptyList(),
    production: List<ProductionEntryEntity> = emptyList(),
    formulas: List<FormulaEntity> = emptyList(),
    materials: List<RawMaterialEntity> = emptyList(),
  ): CostDetail {
    if (storeKey.isBlank()) return CostDetail(0.0, "none")
    val dated = if (dateStr.isNotBlank()) perKg(byStoreDate["$storeKey|$dateStr"]) else 0.0
    if (dated > 0.0) return CostDetail(dated, "production-day")
    val avg = perKg(byStore[storeKey])
    if (avg > 0.0) return CostDetail(avg, "store-average")

    val formulaId = stores.firstOrNull { !it.isDeleted && it.storeKey.equals(storeKey, ignoreCase = true) }?.formulaId
      ?.takeIf { it.isNotBlank() } ?: return CostDetail(0.0, "none")
    val formulaMap = formulas.filter { !it.isDeleted }.associateBy { it.id }
    val formula = formulaMap[formulaId] ?: return CostDetail(0.0, "none")
    val materialMap = materials.filter { !it.isDeleted }.associateBy { it.id }
    val summary = FormulaCalculator.computeFormulaSummary(formula, formulaMap, materialMap)
    val perUnit = summary.salesCalcCost
    if (!(perUnit > 0.0)) return CostDetail(0.0, "none")

    var totalUnits = 0.0
    var totalNet = 0.0
    production.forEach { p ->
      if (p.isDeleted || p.isReturn || !p.storeKey.equals(storeKey, ignoreCase = true)) return@forEach
      if (p.formulaId.isNotBlank() && p.formulaId != formulaId) return@forEach
      if (p.formulaUnitsUsed > 0.0 && p.netWeightKg > 0.0) {
        totalUnits += p.formulaUnitsUsed
        totalNet += p.netWeightKg
      }
    }
    val kgPerUnit = when {
      totalUnits > 0.0 -> totalNet / totalUnits
      summary.unitWeightKg > 0.0 -> summary.unitWeightKg
      else -> 0.0
    }
    val est = if (kgPerUnit > 0.0) perUnit / kgPerUnit else 0.0
    return if (est > 0.0) CostDetail(est, "formula-estimate") else CostDetail(0.0, "none")
  }

  fun costPerKgOrFormula(
    storeKey: String,
    dateStr: String,
    stores: List<StoreEntity> = emptyList(),
    production: List<ProductionEntryEntity> = emptyList(),
    formulas: List<FormulaEntity> = emptyList(),
    materials: List<RawMaterialEntity> = emptyList(),
  ): Double = detail(storeKey, dateStr, stores, production, formulas, materials).perKg

  companion object {
    fun build(production: List<ProductionEntryEntity>): CostIndex {
      val byDate = HashMap<String, Pair<Double, Double>>()
      val byStore = HashMap<String, Pair<Double, Double>>()
      fun add(map: HashMap<String, Pair<Double, Double>>, key: String, net: Double, cost: Double) {
        val cur = map[key] ?: (0.0 to 0.0)
        map[key] = (cur.first + net) to (cur.second + cost)
      }
      production.forEach { p ->
        if (p.isDeleted || p.isReturn) return@forEach
        val net = p.netWeightKg
        val cost = if (p.totalFormulaCost > 0.0) p.totalFormulaCost else p.costPerKg * net
        if (!(net > 0.0) || !(cost > 0.0) || p.storeKey.isBlank()) return@forEach
        add(byStore, p.storeKey, net, cost)
        if (p.dateStr.isNotBlank() && !p.isMerged) add(byDate, "${p.storeKey}|${p.dateStr}", net, cost)
      }
      return CostIndex(byDate, byStore)
    }
  }
}

