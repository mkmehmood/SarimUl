package com.example.data.repository.summary

import com.example.data.local.FactoryBatchEntity
import com.example.data.local.ProductionEntryEntity
import com.example.util.format.SarimFormat
/**
 * Inventory costing for the formula-unit pool: MOVING AVERAGE of what the units actually cost to make.
 *
 * The pool is replayed in date order. A factory batch adds its `units` at its `totalCost`; a production entry takes
 * its units out at the pool's average cost AT THAT MOMENT. The average of what is left is what the next entry is costed at.
 *
 * The cost recorded on a past production entry is deliberately NOT used. Entries saved before this costing existed were
 * costed at the material prices of their day, and "all batch cost ever made minus all entry cost ever recorded" turns a
 * 1-2% drift on hundreds of units into a 20%+ error on the handful of units left. Replaying the pool keeps the result
 * correct however old the history is, and it follows edits and deletes automatically (nothing extra is stored).
 */
object FormulaPool {
  private const val EPS = 1e-9

  private class Move(val day: Long, val isTake: Boolean, val createdAt: Long, val units: Double, val cost: Double)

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
    val made = batches.filter { !it.isDeleted && it.formulaId == formulaId && it.unitsProduced > EPS }
    if (made.isEmpty()) return null
    val taken = entries.filter {
      !it.isDeleted && !it.isReturn && it.formulaId == formulaId && it.id != excludeEntryId && it.formulaUnitsUsed != 0.0
    }
    val moves = made.map { Move(SarimFormat.startOfDay(it.dateEpoch), false, it.createdAt, it.unitsProduced, it.totalCost) } +
      taken.map { Move(SarimFormat.startOfDay(it.dateEpoch), true, it.createdAt, it.formulaUnitsUsed, 0.0) }

    var units = 0.0
    var value = 0.0
    // Same day: what was made is available to what is used, so batches are replayed before entries.
    moves.sortedWith(compareBy({ it.day }, { it.isTake }, { it.createdAt })).forEach { m ->
      if (!m.isTake) {
        units += m.units
        value += m.cost
      } else {
        val avg = if (units > EPS) value / units else 0.0
        if (m.units > 0.0) {
          // Units out at the current average (never more value or units than the pool holds).
          value -= minOf(m.units, maxOf(units, 0.0)) * avg
          units = (units - m.units).coerceAtLeast(0.0)
        } else {
          // A negative use hands units back at the current average.
          value += -m.units * avg
          units -= m.units
        }
      }
    }
    if (units <= EPS || value <= EPS) return null
    return value / units
  }
}
