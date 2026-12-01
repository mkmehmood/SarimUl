package com.example.data.repository

import com.example.data.local.*
import com.example.data.remote.SarimWebSchema
import com.example.data.remote.UuidSyncRegistry

internal object OperatingCategoriesHelper {
  const val DEFAULT_CATEGORY = "Operating Expense"

  suspend fun activeNamesLower(dao: SarimDao): Set<String> {
    val active = hashSetOf(DEFAULT_CATEGORY.lowercase())
    dao.getAllPaymentTransactions().forEach { tx ->
      if (!tx.isDeleted && (tx.type == "EXPENSE" || tx.isExpense)) {
        tx.entityOrExpenseName.trim().takeIf { it.isNotBlank() }?.let { active += it.lowercase() }
        tx.category?.trim()?.takeIf { it.isNotBlank() }?.let { active += it.lowercase() }
      }
    }
    dao.getAllPaymentEntities().forEach { ent ->
      if (!ent.isDeleted && ent.isExpenseEntity) {
        ent.name.trim().takeIf { it.isNotBlank() }?.let { active += it.lowercase() }
        ent.category.trim().takeIf { it.isNotBlank() }?.let { active += it.lowercase() }
      }
    }
    dao.getAllExpenses().forEach { exp ->
      if (!exp.isDeleted && !exp.category.equals("IN", ignoreCase = true) && !exp.category.equals("OUT", ignoreCase = true)) {
        exp.name.trim().takeIf { it.isNotBlank() }?.let { active += it.lowercase() }
        val cat = exp.category.trim()
        if (cat.isNotBlank() && !cat.equals("operating", ignoreCase = true)) {
          active += cat.lowercase()
        }
      }
    }
    return active
  }

  suspend fun append(
    dao: SarimDao,
    safeReader: SafeSqliteCacheReader,
    uuidRegistry: UuidSyncRegistry?,
    categoryName: String,
    now: Long = System.currentTimeMillis(),
  ) {
    val clean = categoryName.trim()
    if (clean.isBlank()) return
    val existing = safeReader.getKvByUserKeyOnce(SarimWebSchema.COL_CATEGORIES)
    val list = JsonCodecs.decodeStrings(existing?.value ?: "[]").toMutableList()
    if (list.none { it.equals(clean, ignoreCase = true) }) {
      list += clean
      writeCategoriesKv(dao, uuidRegistry, existing, list, now, markDirty = true)
    }
  }

  suspend fun prune(
    dao: SarimDao,
    safeReader: SafeSqliteCacheReader,
    uuidRegistry: UuidSyncRegistry?,
    now: Long = System.currentTimeMillis(),
    markDirty: Boolean = true,
  ): Boolean {
    val existing = safeReader.getKvByUserKeyOnce(SarimWebSchema.COL_CATEGORIES) ?: return false
    val currentList = JsonCodecs.decodeStrings(existing.value ?: "[]")
    if (currentList.isEmpty()) return false
    val active = activeNamesLower(dao)
    val pruned = currentList
      .map { it.trim() }
      .filter { it.isNotBlank() && it.lowercase() in active }
      .distinctBy { it.lowercase() }
      .ifEmpty { listOf(DEFAULT_CATEGORY) }
    val unchanged = pruned.size == currentList.size &&
      pruned.zip(currentList).all { (a, b) -> a.equals(b.trim(), ignoreCase = true) }
    if (unchanged) return false
    writeCategoriesKv(dao, uuidRegistry, existing, pruned, now, markDirty = markDirty)
    return true
  }

  suspend fun filterAgainstActive(dao: SarimDao, candidates: List<String>): List<String> {
    val active = activeNamesLower(dao)
    return candidates
      .map { it.trim() }
      .filter { it.isNotBlank() && it.lowercase() in active }
      .distinctBy { it.lowercase() }
      .ifEmpty { listOf(DEFAULT_CATEGORY) }
  }

  private suspend fun writeCategoriesKv(
    dao: SarimDao,
    uuidRegistry: UuidSyncRegistry?,
    existing: KvStoreEntity?,
    list: List<String>,
    now: Long,
    markDirty: Boolean,
  ) {
    val key = SarimWebSchema.COL_CATEGORIES
    dao.upsertKv(
      KvStoreEntity(
        fullKey = key,
        userKey = key,
        collection = key,
        rowType = "settings",
        value = JsonCodecs.encodeStrings(list),
        ts = now,
        createdAt = existing?.createdAt ?: now,
      )
    )
    dao.upsertKv(
      KvStoreEntity(
        fullKey = "${key}_timestamp",
        userKey = "${key}_timestamp",
        collection = key,
        rowType = "meta",
        value = now.toString(),
        ts = now,
        createdAt = now,
      )
    )
    uuidRegistry?.markLocalModified(key, null, now)
    if (markDirty) {
      dao.upsertKv(
        KvStoreEntity(
          fullKey = "${key}_dirty",
          userKey = "${key}_dirty",
          collection = key,
          rowType = "meta",
          value = "1",
          ts = now,
          createdAt = now,
        )
      )
    }
  }
}
