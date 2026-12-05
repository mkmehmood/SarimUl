package com.example.data.repository

import com.example.data.local.*
import com.example.data.remote.SarimWebSchema
import com.example.data.remote.UuidSyncRegistry

internal object OperatingCategoriesHelper {
  const val DEFAULT_CATEGORY = "Operating Expense"
  val DEFAULT_FIELD_EXPENSE_CATEGORIES = listOf("Fuel", "Food", "Toll", "Repair", "Loading")
  val DEFAULT_COMMISSION_CATEGORIES = listOf("Standard Commission")

  /**
   * Filters [expenses] down to live operating expense records that are NOT orphaned mirrors of a
   * deleted [PaymentTransactionEntity].
   */
  fun liveExpensesOnly(
    payments: List<PaymentTransactionEntity>,
    expenses: List<ExpenseRecordEntity>,
  ): List<ExpenseRecordEntity> {
    val activeTxIds = HashSet<String>(payments.size)
    val activeTxExpenseIds = HashSet<String>(payments.size)
    val activeTxLedgerIds = HashSet<String>()
    val deletedTxIds = HashSet<String>()
    val deletedTxExpenseIds = HashSet<String>()
    val deletedTxLedgerIds = HashSet<String>()
    payments.forEach { tx ->
      if (!tx.isDeleted) {
        activeTxIds += tx.id
        tx.expenseId?.takeIf { it.isNotBlank() }?.let { activeTxExpenseIds += it }
        tx.ledgerId?.takeIf { it.isNotBlank() }?.let { activeTxLedgerIds += it }
      } else {
        deletedTxIds += tx.id
        tx.expenseId?.takeIf { it.isNotBlank() }?.let { deletedTxExpenseIds += it }
        tx.ledgerId?.takeIf { it.isNotBlank() }?.let { deletedTxLedgerIds += it }
      }
    }
    return expenses.filter { exp ->
      if (exp.isDeleted) return@filter false
      if (exp.category.equals("IN", ignoreCase = true) || exp.category.equals("OUT", ignoreCase = true)) return@filter false
      val linkedToDeletedTx =
        (exp.id in deletedTxExpenseIds && exp.id !in activeTxExpenseIds) ||
          (exp.id in deletedTxIds && exp.id !in activeTxIds) ||
          (!exp.ledgerId.isNullOrBlank() && exp.ledgerId in deletedTxLedgerIds && exp.ledgerId !in activeTxLedgerIds)
      !linkedToDeletedTx
    }
  }

  /**
   * Authoritative dropdown list for Payments -> NAME/ENTITY -> Expense options.
   * Only keeps [DEFAULT_CATEGORY] plus categories backed by live non-orphaned expenses.
   */
  fun liveExpenseDropdownNames(
    categories: List<String>,
    payments: List<PaymentTransactionEntity>,
    expenses: List<ExpenseRecordEntity>,
  ): List<String> {
    val liveNames = mutableListOf<String>()
    fun collect(raw: String?) {
      val clean = JsonCodecs.extractDisplayLabel(raw).trim()
      if (clean.isNotBlank() && !JsonCodecs.isCashFlowCategoryEntry(null, clean)) {
        liveNames += clean
      }
    }
    payments.forEach { tx ->
      if (!tx.isDeleted && (tx.type == "EXPENSE" || tx.isExpense)) {
        collect(tx.entityOrExpenseName)
        collect(tx.category)
      }
    }
    liveExpensesOnly(payments, expenses).forEach { exp ->
      collect(exp.name)
      val cat = JsonCodecs.extractDisplayLabel(exp.category).trim()
      if (cat.isNotBlank() && !cat.equals("operating", ignoreCase = true) && !JsonCodecs.isCashFlowCategoryEntry(null, cat)) {
        liveNames += cat
      }
    }
    val liveLower = liveNames.mapTo(hashSetOf(DEFAULT_CATEGORY.lowercase())) { it.lowercase() }
    val liveCategories = categories
      .map { it.trim() }
      .filter { it.isNotBlank() && (it.equals(DEFAULT_CATEGORY, ignoreCase = true) || it.lowercase() in liveLower) }
    return JsonCodecs.extractNamedStrings(liveCategories + liveNames, excludeCashFlowTypes = true)
  }

  /**
   * In-memory twin of [activeNamesLower] for UI state: keeps the default category plus saved
   * categories still backed by a live (non-deleted, non-orphaned) record. Inputs may include
   * deleted rows; they are ignored, so a deleted expense's name can never reappear from the saved
   * `categories` list.
   */
  fun liveOnly(
    categories: List<String>,
    payments: List<PaymentTransactionEntity>,
    @Suppress("UNUSED_PARAMETER") entities: List<PaymentEntityRecord>,
    expenses: List<ExpenseRecordEntity>,
  ): List<String> {
    val live = hashSetOf(DEFAULT_CATEGORY.lowercase())
    fun add(raw: String?) {
      val clean = JsonCodecs.extractDisplayLabel(raw).trim()
      if (clean.isNotBlank() && !JsonCodecs.isCashFlowCategoryEntry(null, clean)) live += clean.lowercase()
    }
    payments.forEach { if (!it.isDeleted && (it.type == "EXPENSE" || it.isExpense)) { add(it.entityOrExpenseName); add(it.category) } }
    liveExpensesOnly(payments, expenses).forEach { exp ->
      add(exp.name)
      val cat = JsonCodecs.extractDisplayLabel(exp.category).trim()
      if (cat.isNotBlank() && !cat.equals("operating", true) && !JsonCodecs.isCashFlowCategoryEntry(null, cat)) {
        live += cat.lowercase()
      }
    }
    return categories.map { it.trim() }.filter { it.isNotBlank() && it.lowercase() in live }
  }

  fun settlementCategoryNames(s: CalculatorSettlementEntity, isFieldExpense: Boolean): Set<String> {
    val json = if (isFieldExpense) s.expenseItemsJson else s.commissionItemsJson
    return JsonCodecs.decodeLineItems(json)
      .mapNotNull { JsonCodecs.extractDisplayLabel(it.category).trim().takeIf { c -> c.isNotBlank() } }
      .toSet()
  }

  fun liveSettlementCategoriesOnly(
    categories: List<String>,
    settlements: List<CalculatorSettlementEntity>,
    isFieldExpense: Boolean,
  ): List<String> {
    val defaults = if (isFieldExpense) DEFAULT_FIELD_EXPENSE_CATEGORIES else DEFAULT_COMMISSION_CATEGORIES
    val defaultLower = defaults.mapTo(hashSetOf()) { it.lowercase() }
    val activeLower = hashSetOf<String>()
    val deletedLower = hashSetOf<String>()
    settlements.forEach { s ->
      settlementCategoryNames(s, isFieldExpense).forEach { name ->
        val lower = name.lowercase()
        if (s.isDeleted) deletedLower += lower else activeLower += lower
      }
    }
    val deletedOnlyLower = deletedLower - activeLower - defaultLower
    return categories.map { it.trim() }.filter { it.isNotBlank() && it.lowercase() !in deletedOnlyLower }
  }

  suspend fun deletedOnlySettlementCategoryNamesLower(
    dao: SarimDao,
    isFieldExpense: Boolean,
    extraRemovedLower: Set<String> = emptySet(),
  ): Set<String> {
    val defaults = if (isFieldExpense) DEFAULT_FIELD_EXPENSE_CATEGORIES else DEFAULT_COMMISSION_CATEGORIES
    val protectedLower = defaults.mapTo(hashSetOf()) { it.lowercase() }
    val deletedLower = HashSet<String>(extraRemovedLower)
    dao.getAllSettlements().forEach { s ->
      val names = settlementCategoryNames(s, isFieldExpense)
      if (s.isDeleted) {
        names.forEach { deletedLower += it.lowercase() }
      } else {
        names.forEach { protectedLower += it.lowercase() }
      }
    }
    return deletedLower - protectedLower
  }

  suspend fun activeNamesLower(dao: SarimDao): Set<String> {
    val active = hashSetOf(DEFAULT_CATEGORY.lowercase())
    fun addClean(raw: Any?) {
      val clean = JsonCodecs.extractDisplayLabel(raw).trim()
      if (clean.isNotBlank() && !JsonCodecs.isCashFlowCategoryEntry(null, clean)) {
        active += clean.lowercase()
      }
    }
    val allPayments = dao.getAllPaymentTransactions()
    allPayments.forEach { tx ->
      if (!tx.isDeleted && (tx.type == "EXPENSE" || tx.isExpense)) {
        addClean(tx.entityOrExpenseName)
        addClean(tx.category)
      }
    }
    liveExpensesOnly(allPayments, dao.getAllExpenses()).forEach { exp ->
      addClean(exp.name)
      val cat = JsonCodecs.extractDisplayLabel(exp.category).trim()
      if (cat.isNotBlank() && !cat.equals("operating", ignoreCase = true) && !JsonCodecs.isCashFlowCategoryEntry(null, cat)) {
        active += cat.lowercase()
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
    val clean = JsonCodecs.extractNamedStrings(listOf(categoryName), excludeCashFlowTypes = true).firstOrNull() ?: return
    val existing = safeReader.getKvByUserKeyOnce(SarimWebSchema.COL_CATEGORIES)
    val rawStrings = JsonCodecs.decodeStrings(existing?.value ?: "[]")
    val list = JsonCodecs.decodeNamedStrings(existing?.value ?: "[]", excludeCashFlowTypes = true).toMutableList()
    val added = list.none { it.equals(clean, ignoreCase = true) }
    if (added) {
      list += clean
    }
    if (added || rawStrings != list) {
      writeCategoriesKv(dao, uuidRegistry, existing, list, now, markDirty = true)
    }
  }

  suspend fun appendSettlementCategory(
    dao: SarimDao,
    safeReader: SafeSqliteCacheReader,
    uuidRegistry: UuidSyncRegistry?,
    catCol: String,
    categoryName: String,
    now: Long = System.currentTimeMillis(),
  ) {
    if (catCol != SarimWebSchema.COL_FIELD_EXP_CATS && catCol != SarimWebSchema.COL_COMM_CATS) return
    val clean = JsonCodecs.extractNamedStrings(listOf(categoryName), excludeCashFlowTypes = false).firstOrNull() ?: return
    val existing = safeReader.getKvByUserKeyOnce(catCol)
    val rawStrings = JsonCodecs.decodeStrings(existing?.value ?: "[]")
    val list = JsonCodecs.decodeNamedStrings(existing?.value ?: "[]", excludeCashFlowTypes = false).toMutableList()
    val added = list.none { it.equals(clean, ignoreCase = true) }
    if (added) {
      list += clean
    }
    if (added || rawStrings != list) {
      writeCategoryListKv(dao, uuidRegistry, catCol, existing, list, now, markDirty = true)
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
    val rawStrings = JsonCodecs.decodeStrings(existing.value ?: "[]")
    val currentList = JsonCodecs.decodeNamedStrings(existing.value ?: "[]", excludeCashFlowTypes = true)
    if (rawStrings.isEmpty() && currentList.isEmpty()) return false
    val active = activeNamesLower(dao)
    val pruned = currentList
      .map { it.trim() }
      .filter { it.isNotBlank() && !JsonCodecs.isCashFlowCategoryEntry(null, it) && it.lowercase() in active }
      .distinctBy { it.lowercase() }
      .ifEmpty { listOf(DEFAULT_CATEGORY) }
    val unchanged = pruned.size == rawStrings.size &&
      pruned.zip(rawStrings).all { (a, b) -> a == b.trim() }
    if (unchanged) return false
    writeCategoriesKv(dao, uuidRegistry, existing, pruned, now, markDirty = markDirty)
    return true
  }

  suspend fun pruneSettlementCategories(
    dao: SarimDao,
    safeReader: SafeSqliteCacheReader,
    uuidRegistry: UuidSyncRegistry?,
    now: Long = System.currentTimeMillis(),
    markDirty: Boolean = true,
    extraRemovedFieldLower: Set<String> = emptySet(),
    extraRemovedCommLower: Set<String> = emptySet(),
  ): Boolean {
    var anyChanged = false
    val settlements = dao.getAllSettlements()
    val specs = listOf(
      Triple(SarimWebSchema.COL_FIELD_EXP_CATS, true, extraRemovedFieldLower),
      Triple(SarimWebSchema.COL_COMM_CATS, false, extraRemovedCommLower),
    )
    for ((catCol, isFieldExpense, extraRemoved) in specs) {
      val existing = safeReader.getKvByUserKeyOnce(catCol) ?: continue
      val rawStrings = JsonCodecs.decodeStrings(existing.value ?: "[]")
      val currentList = JsonCodecs.decodeNamedStrings(existing.value ?: "[]", excludeCashFlowTypes = false)
      if (rawStrings.isEmpty() && currentList.isEmpty()) continue
      val defaults = if (isFieldExpense) DEFAULT_FIELD_EXPENSE_CATEGORIES else DEFAULT_COMMISSION_CATEGORIES
      val protectedLower = defaults.mapTo(hashSetOf()) { it.lowercase() }
      val deletedLower = HashSet<String>(extraRemoved)
      settlements.forEach { s ->
        val names = settlementCategoryNames(s, isFieldExpense)
        if (s.isDeleted) {
          names.forEach { deletedLower += it.lowercase() }
        } else {
          names.forEach { protectedLower += it.lowercase() }
        }
      }
      val removeLower = deletedLower - protectedLower
      val pruned = currentList
        .map { it.trim() }
        .filter { it.isNotBlank() && it.lowercase() !in removeLower }
        .distinctBy { it.lowercase() }
      val unchanged = pruned.size == rawStrings.size &&
        pruned.zip(rawStrings).all { (a, b) -> a == b.trim() }
      if (!unchanged) {
        writeCategoryListKv(dao, uuidRegistry, catCol, existing, pruned, now, markDirty = markDirty)
        anyChanged = true
      }
    }
    return anyChanged
  }

  suspend fun sanitizeAuxLists(
    dao: SarimDao,
    safeReader: SafeSqliteCacheReader,
    now: Long = System.currentTimeMillis(),
  ) {
    val keys = listOf(
      SarimWebSchema.COL_FIELD_EXP_CATS to SarimWebSchema.COL_FIELD_EXP_CATS,
      SarimWebSchema.COL_COMM_CATS to SarimWebSchema.COL_COMM_CATS,
      "reps" to SarimWebSchema.COL_SETTINGS,
    )
    for ((userKey, col) in keys) {
      val existing = safeReader.getKvByUserKeyOnce(userKey) ?: continue
      val rawStrings = JsonCodecs.decodeStrings(existing.value ?: "[]")
      val cleaned = JsonCodecs.decodeNamedStrings(existing.value ?: "[]", excludeCashFlowTypes = false)
      val unchanged = cleaned.size == rawStrings.size &&
        cleaned.zip(rawStrings).all { (a, b) -> a == b.trim() }
      if (!unchanged) {
        dao.upsertKv(
          KvStoreEntity(
            fullKey = userKey,
            userKey = userKey,
            collection = col,
            rowType = "settings",
            value = JsonCodecs.encodeStrings(cleaned),
            ts = maxOf(existing.ts, now),
            createdAt = existing.createdAt,
          )
        )
      }
    }
  }

  suspend fun filterAgainstActive(dao: SarimDao, candidates: List<String>): List<String> {
    val active = activeNamesLower(dao)
    return JsonCodecs.extractNamedStrings(candidates, excludeCashFlowTypes = true)
      .filter { it.lowercase() in active }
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
    writeCategoryListKv(dao, uuidRegistry, SarimWebSchema.COL_CATEGORIES, existing, list, now, markDirty)
  }

  private suspend fun writeCategoryListKv(
    dao: SarimDao,
    uuidRegistry: UuidSyncRegistry?,
    key: String,
    existing: KvStoreEntity?,
    list: List<String>,
    now: Long,
    markDirty: Boolean,
  ) {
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
