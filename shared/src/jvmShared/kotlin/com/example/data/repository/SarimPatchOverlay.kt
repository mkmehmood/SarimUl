package com.example.data.repository

import com.example.data.local.SarimDao
import com.example.data.remote.SarimWebSchema

/**
 * Edits sync as PATCHES (only the fields that changed, e.g. a rename carries just the new name). Applying a patch by
 * rebuilding a whole row from it would zero everything the patch did not mention, so a patch is first laid over the
 * local row's own document map. Full documents pass through untouched: every field they carry overrides the old one.
 */
object PatchOverlay {
  /** One key every FULL document of the collection has; a map without it is a partial patch. */
  private fun coreKey(col: String): String? = when (col) {
    SarimWebSchema.COL_SALES, SarimWebSchema.COL_REP -> "paymentType"
    SarimWebSchema.COL_TRANSACTIONS, SarimWebSchema.COL_EXPENSES -> "amount"
    SarimWebSchema.COL_INVENTORY -> "name"
    else -> null // customers/clients/entities have their own merge functions
  }

  fun isPartial(col: String, m: Map<String, Any?>): Boolean {
    val key = coreKey(col) ?: return false
    return !m.containsKey(key)
  }

  /**
   * The map to apply for [docId]: the patch laid over the local row when it is partial, or null when a partial patch has
   * no local row to land on (nothing to merge into, and a half-empty row must not be created from it).
   */
  suspend fun resolve(dao: SarimDao, col: String, docId: String, patch: Map<String, Any?>): Map<String, Any?>? {
    if (!isPartial(col, patch)) return patch
    val base: Map<String, Any?>? = when (col) {
      SarimWebSchema.COL_SALES, SarimWebSchema.COL_REP ->
        dao.getAllSales().firstOrNull { it.id == docId }?.let { SarimWebSchema.saleToMap(it) }
      SarimWebSchema.COL_TRANSACTIONS ->
        dao.getAllPaymentTransactions().firstOrNull { it.id == docId }?.let { SarimWebSchema.transactionToMap(it) }
      SarimWebSchema.COL_EXPENSES ->
        dao.getAllExpenses().firstOrNull { it.id == docId }?.let { SarimWebSchema.expenseToMap(it) }
      SarimWebSchema.COL_INVENTORY ->
        dao.getAllRawMaterials().firstOrNull { it.id == docId }?.let { SarimWebSchema.materialToMap(it) }
          ?: dao.getAllPurchases().firstOrNull { it.id == docId }?.let { SarimWebSchema.purchaseLotToMap(it) }
      else -> null
    }
    return base?.let { LinkedHashMap(it).apply { putAll(patch) } }
  }
}
