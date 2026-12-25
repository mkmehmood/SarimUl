package com.example.data.backup

import com.example.data.remote.firestore.SarimFirestorePullMappers
import com.example.data.remote.firestore.SarimFirestoreSchema
import com.example.platform.SarimJsonObject

/**
 * Rejects backups made before the single-record cloud migration. Those files still carry the
 * legacy shapes the migration removed (split transfer docs, synthetic payable invoices, mirror
 * expenses, duplicate return logs); restoring them would re-upload that data and corrupt the cloud again.
 * Current exports never contain these shapes, so a clean backup always passes.
 */
object LegacyBackupGuard {
  const val USER_MESSAGE =
    "This backup was made before the single-record cloud migration and cannot be restored. " +
      "Use a backup created after the migration."

  /** Human-readable findings; empty when the backup is current. */
  fun findLegacyShapes(root: SarimJsonObject): List<String> {
    fun docs(col: String) = SarimFirestorePullMappers.jsonObjectToMapList(root.optJSONArray(col))
      .filter { !SarimFirestoreSchema.bool(it["isDeleted"]) }
    fun ids(list: List<Map<String, Any?>>) = list.map { SarimFirestoreSchema.str(it["id"]) }.filter { it.isNotBlank() }.toSet()

    val found = mutableListOf<String>()
    fun isSplit(m: Map<String, Any?>): Boolean {
      val dir = SarimFirestoreSchema.str(m["transferDirection"]).lowercase()
      return SarimFirestoreSchema.bool(m["isTransfer"]) && (dir == "out" || dir == "in")
    }

    val production = docs(SarimFirestoreSchema.COL_PRODUCTION)
    val transactions = docs(SarimFirestoreSchema.COL_TRANSACTIONS)
    val inventory = docs(SarimFirestoreSchema.COL_INVENTORY)
    val expenses = docs(SarimFirestoreSchema.COL_EXPENSES)
    val returns = docs(SarimFirestoreSchema.COL_RETURNS)
    val calculator = docs(SarimFirestoreSchema.COL_CALCULATOR)

    val splitStock = production.count(::isSplit)
    if (splitStock > 0) found += "$splitStock split stock-transfer records"
    val splitPay = transactions.count(::isSplit)
    if (splitPay > 0) found += "$splitPay split payment-transfer records"

    val lotIds = ids(inventory.filter { SarimFirestoreSchema.bool(it["isPurchaseLot"]) })
    val syntheticInvoices = transactions.count { m ->
      if (SarimFirestoreSchema.bool(m["isTransfer"]) || !SarimFirestoreSchema.bool(m["isPayable"])) return@count false
      val typ = SarimFirestoreSchema.str(m["type"])
      if (!typ.equals("IN", true) && !typ.equals("PAYMENT_IN", true)) return@count false
      val mats = (m["materialIds"] as? List<*>).orEmpty().mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
      mats.isNotEmpty() && mats.all { it in lotIds }
    }
    if (syntheticInvoices > 0) found += "$syntheticInvoices synthetic payable invoices"

    val expenseIds = ids(expenses)
    val mirrorLinks = transactions.count { m ->
      !SarimFirestoreSchema.bool(m["isTransfer"]) &&
        SarimFirestoreSchema.str(m["expenseId"]).trim().let { it.isNotBlank() && it in expenseIds }
    }
    if (mirrorLinks > 0) found += "$mirrorLinks mirror expense records"

    val returnIds = ids(returns)
    val dupReturns = calculator.count { m ->
      SarimFirestoreSchema.str(m["returnLogId"]).trim().let { it.isNotBlank() && it in returnIds }
    }
    if (dupReturns > 0) found += "$dupReturns duplicate return logs"
    return found
  }
}
