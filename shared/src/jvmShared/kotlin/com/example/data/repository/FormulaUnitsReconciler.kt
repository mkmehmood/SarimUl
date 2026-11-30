package com.example.data.repository

import com.example.data.local.KvStoreEntity
import com.example.data.local.SarimDao

/**
 * Web `updateFormulaInventory`: a formula's available / used units are never edited by hand, they are worked out
 * from the factory batches and production entries (`computeUnitPools`). The Android entity still keeps the two
 * numbers so screens stay cheap, but they are recomputed from the records after every change and sync, so they
 * cannot drift from what the web shows.
 */
object FormulaUnitsReconciler {
  private const val EPS = 1e-9

  /** Returns how many formulas changed. */
  suspend fun reconcile(dao: SarimDao, now: Long = System.currentTimeMillis()): Int {
    val pools = SarimLinkEngine.computeUnitPools(dao.getAllFactoryBatches(), dao.getAllProductionEntries())
    var changed = 0
    dao.getAllFormulas().filter { !it.isDeleted }.forEach { f ->
      val pool = pools[f.id]
      val available = pool?.available ?: 0.0
      val used = pool?.consumed ?: 0.0
      if (kotlin.math.abs(f.unitsAvailable - available) > EPS || kotlin.math.abs(f.unitsUsed - used) > EPS) {
        dao.upsertFormula(f.copy(unitsAvailable = available, unitsUsed = used, syncPending = true, updatedAt = now))
        changed++
      }
    }
    if (changed > 0) {
      dao.upsertKv(
        KvStoreEntity(
          fullKey = "formulas_timestamp", userKey = "formulas_timestamp", collection = "formulas",
          rowType = "meta", value = now.toString(), ts = now, createdAt = now,
        )
      )
    }
    return changed
  }
}
