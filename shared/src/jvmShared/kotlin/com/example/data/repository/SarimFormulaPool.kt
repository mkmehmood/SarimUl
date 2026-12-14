package com.example.data.repository

import com.example.data.local.FactoryBatchEntity
import com.example.data.local.ProductionEntryEntity

/**
 * Inventory costing for the formula-unit pool: MOVING AVERAGE of what the units actually cost to make.
 *
 * Each factory batch adds `units` at its `totalCost`; each production entry takes units out at the pool's average at
 * that moment. Pool value = batch cost made - cost already taken out, pool units = units made - units used, so the
 * average needs no extra stored column and follows edits and deletes automatically. Costing production at today's
 * material prices instead (the old behaviour) made profit swing with the market after the units were already made.
 */
object FormulaPool {
  private const val EPS = 1e-9

  /**
   * Average cost of one unit currently in the pool of [formulaId], or null when the pool cannot tell (no batches yet, an
   * empty pool, or history that does not add up), in which case callers fall back to the live formula cost.
   * [excludeEntryId] leaves one production entry out, for editing it.
   */
  fun averageUnitCost(
    formulaId: String,
    batches: List<FactoryBatchEntity>,
    entries: List<ProductionEntryEntity>,
    excludeEntryId: String? = null,
  ): Double? {
    val made = batches.filter { !it.isDeleted && it.formulaId == formulaId }
    if (made.isEmpty()) return null
    val taken = entries.filter { !it.isDeleted && !it.isReturn && it.formulaId == formulaId && it.id != excludeEntryId }
    val units = made.sumOf { it.unitsProduced } - taken.sumOf { it.formulaUnitsUsed }
    val value = made.sumOf { it.totalCost } - taken.sumOf { it.totalFormulaCost }
    if (units <= EPS || value <= EPS) return null
    return value / units
  }
}
