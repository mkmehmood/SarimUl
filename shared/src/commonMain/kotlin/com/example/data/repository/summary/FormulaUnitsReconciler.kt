package com.example.data.repository.summary

import com.example.platform.epochMillis

import com.example.data.local.SarimDao
import com.example.data.repository.SarimLinkEngine

/**
 * A formula's available / used units are never edited by hand, they are worked out
 * from the factory batches and production entries (`computeUnitPools`). The Android entity still keeps the two
 * numbers so screens stay cheap, but they are recomputed locally from the records after every change and sync,
 * without dirtying `syncPending` or overwriting `updatedAt` / `formulas_timestamp` (which would otherwise block
 * incoming remote formula updates or re-upload incomplete state after a device restart).
 */
object FormulaUnitsReconciler {
  private const val EPS = 1e-9

  /** Returns how many formulas changed locally. */
  @Suppress("UNUSED_PARAMETER")
  suspend fun reconcile(dao: SarimDao, now: Long = epochMillis()): Int {
    val pools = SarimLinkEngine.computeUnitPools(dao.getAllFactoryBatches(), dao.getAllProductionEntries())
    var changed = 0
    dao.getAllFormulas().filter { !it.isDeleted }.forEach { f ->
      val pool = pools[f.id]
      val available = pool?.available ?: 0.0
      val used = pool?.consumed ?: 0.0
      if (kotlin.math.abs(f.unitsAvailable - available) > EPS || kotlin.math.abs(f.unitsUsed - used) > EPS) {
        dao.upsertFormula(f.copy(unitsAvailable = available, unitsUsed = used))
        changed++
      }
    }
    return changed
  }
}
