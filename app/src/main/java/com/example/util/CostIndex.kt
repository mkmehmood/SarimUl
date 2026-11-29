package com.example.util

import com.example.data.local.ProductionEntryEntity

/**
 * Port of web `profit-cost.js` (`buildCostIndex` / `costPerKgFromIndex`): the cost per kg of a sale is the
 * store's production cost for the SAME DAY when it produced that day, otherwise the store's overall average.
 * Records with no net weight or no cost, deleted records and returns are ignored, exactly like the web app.
 */
class CostIndex private constructor(
  private val byStoreDate: Map<String, Pair<Double, Double>>,
  private val byStore: Map<String, Pair<Double, Double>>,
) {
  private fun perKg(e: Pair<Double, Double>?): Double = if (e != null && e.first > 0.0) e.second / e.first else 0.0

  /** Production-day cost per kg, falling back to the store average; 0 when the store has no costed production. */
  fun costPerKg(storeKey: String, dateStr: String): Double {
    if (storeKey.isBlank()) return 0.0
    val dated = if (dateStr.isNotBlank()) perKg(byStoreDate["$storeKey|$dateStr"]) else 0.0
    return if (dated > 0.0) dated else perKg(byStore[storeKey])
  }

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
