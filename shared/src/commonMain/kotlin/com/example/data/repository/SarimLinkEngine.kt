package com.example.data.repository

import com.example.platform.epochMillis

import com.example.data.backup.YearCloseMerge
import com.example.data.local.CalculatorSettlementEntity
import com.example.data.local.isMaterialSale
import com.example.data.local.CustomerEntity
import com.example.data.local.DailyLedgerEntity
import com.example.data.local.ExpenseRecordEntity
import com.example.data.local.FactoryBatchEntity
import com.example.data.local.FormulaEntity
import com.example.data.local.codec.JsonCodecs
import com.example.data.local.PaymentEntityRecord
import com.example.data.local.PaymentTransactionEntity
import com.example.data.local.PaymentTransferEntity
import com.example.data.local.ProductionEntryEntity
import com.example.data.local.RawMaterialDistributionEntity
import com.example.data.local.RawMaterialEntity
import com.example.data.local.RawMaterialPurchaseEntity
import com.example.data.local.ReturnLogEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.local.StockTransferEntity
import com.example.data.local.StoreEntity
import com.example.util.format.SarimFormat
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.math.sign
import com.example.data.repository.summary.DayStockSnapshot
import com.example.data.repository.summary.SarimStockCheck

/**
 * Pure deterministic transaction-link graph: balances, ledger deltas, link guards, repair and audit rules.
 */
object SarimLinkEngine {

  /**
   * `Math.round((n + sign(n) * EPSILON) * 100) / 100`, i.e. ties round UP. `kotlin.math.round` rounds ties
   * to even, which made totals such as 1.5 kg x 333.33 differ by one paisa.
   */
  fun round2(v: Double): Double {
    if (!v.isFinite()) return 0.0
    val n = v + sign(v) * 2.220446049250313E-16
    return floor(n * 100.0 + 0.5) / 100.0
  }

  /** True when an Admin sale (`!isRepSale`) is delivered to a Rep ("Sales Representative (For Calculator Link)"). */
  fun isRepLinkedAdminSale(s: SaleTransactionEntity): Boolean {
    if (s.isRepSale || s.isDeleted) return false
    val rep = s.repName.trim()
    return rep.isNotBlank() &&
      !rep.equals("Direct", ignoreCase = true) &&
      !rep.equals("NONE", ignoreCase = true) &&
      !rep.equals("ADMIN", ignoreCase = true)
  }

  fun reconciledRepReturnIds(
    settlements: List<CalculatorSettlementEntity>,
    excludeCalcId: String? = null,
  ): Set<String> {
    val ids = linkedSetOf<String>()
    settlements.forEach { h ->
      if (!h.isDeleted && h.id != excludeCalcId) {
        JsonCodecs.decodeStrings(h.linkedRepReturnIdsJson).forEach { if (it.isNotBlank()) ids += it }
      }
    }
    return ids
  }

  fun reconciledAdminSalesIds(
    settlements: List<CalculatorSettlementEntity>,
    excludeCalcId: String? = null,
  ): Set<String> {
    val ids = linkedSetOf<String>()
    settlements.forEach { h ->
      if (!h.isDeleted && h.id != excludeCalcId) {
        JsonCodecs.decodeStrings(h.linkedSalesIdsJson).forEach { if (it.isNotBlank()) ids += it }
      }
    }
    return ids
  }

  fun reconciledRepSalesIds(
    settlements: List<CalculatorSettlementEntity>,
    excludeCalcId: String? = null,
  ): Set<String> {
    val ids = linkedSetOf<String>()
    settlements.forEach { h ->
      if (!h.isDeleted && h.id != excludeCalcId) {
        JsonCodecs.decodeStrings(h.linkedRepSalesIdsJson).forEach { if (it.isNotBlank()) ids += it }
      }
    }
    return ids
  }

  /**
   * Change in what a party owes for one row.
   * Note: When a Collection has `allocations`, only unallocated excess cash & expired goods credit remain on
   * the collection row so allocated credit sales (`partialPaymentReceived`) are not double-subtracted.
   */
  fun debtDelta(sale: SaleTransactionEntity, reconciledReturnIds: Set<String> = emptySet()): Double {
    if (sale.isDeleted) return 0.0
    if (sale.isRepReturn || sale.paymentType == "REP_RETURN") {
      val v = round2(sale.returnValue.coerceAtLeast(0.0))
      if (v <= 0.0) return 0.0
      return if (sale.id in reconciledReturnIds) 0.0 else -v
    }
    if (sale.mode == "OLD_DEBT" || sale.transactionType == "OLD_DEBT") {
      return if (sale.creditReceived) 0.0 else round2((sale.totalValue - sale.partialPaymentReceived).coerceAtLeast(0.0))
    }
    if (sale.mode == "SALE" && sale.paymentType == "CREDIT") {
      return if (sale.creditReceived) 0.0 else round2((sale.totalValue - sale.partialPaymentReceived).coerceAtLeast(0.0))
    }
    if (sale.mode == "COLLECTION" || sale.isCollection) {
      val allocs = JsonCodecs.decodeAllocations(sale.allocationsJson)
      val cashCollected = when {
        sale.collectedAmount > 0.0 -> sale.collectedAmount
        sale.amountReceived > 0.0 -> sale.amountReceived
        else -> sale.totalValue
      }
      if (allocs.isNotEmpty()) {
        val totalAlloc = allocs.sumOf { it.amount }
        val cashPaid = minOf(cashCollected, totalAlloc)
        val cashLeft = round2((cashCollected - cashPaid).coerceAtLeast(0.0))
        val creditAllocated = maxOf(sale.expiredAllocated, round2((totalAlloc - cashPaid).coerceAtLeast(0.0)))
        val expLeft = round2((sale.expiredValue - creditAllocated).coerceAtLeast(0.0))
        return round2(-(cashLeft + expLeft))
      }
      val expLeft = round2((sale.expiredValue - sale.expiredAllocated).coerceAtLeast(0.0))
      return round2(-(cashCollected.coerceAtLeast(0.0) + expLeft))
    }
    if (sale.mode == "MONEY_OUT" || sale.isMoneyOut) {
      val amt = sale.totalValue.takeIf { it > 0.0 } ?: sale.amountReceived
      return round2(amt.coerceAtLeast(0.0))
    }
    return 0.0
  }

  fun partyOutstanding(
    name: String,
    sales: List<SaleTransactionEntity>,
    isRepProfile: Boolean = false,
    settlements: List<CalculatorSettlementEntity> = emptyList(),
    excludeSaleId: String? = null,
  ): Double {
    val clean = name.trim()
    if (clean.isBlank()) return 0.0
    val reconciledReturns = reconciledRepReturnIds(settlements)
    var total = 0.0
    sales.forEach { s ->
      if (!s.isDeleted &&
        s.isRepSale == isRepProfile &&
        s.id != excludeSaleId &&
        s.customerName.equals(clean, ignoreCase = true)
      ) {
        total = round2(total + debtDelta(s, reconciledReturns))
      }
    }
    return total.coerceAtLeast(0.0)
  }

  /**
   * Live "Balance after" per sale row: each party's rows are walked oldest → newest and the
   * running total of [debtDelta] after each row is recorded. Negative values mean the party is in credit.
   * Returns saleId → balance after that row.
   */
  /** Live debt per customer straight from their transactions, key = "isRep|name". Never floored; callers floor for display. */
  fun liveBalances(sales: List<SaleTransactionEntity>, settlements: List<CalculatorSettlementEntity> = emptyList()): Map<String, Double> {
    val reconciledReturns = reconciledRepReturnIds(settlements)
    val totals = HashMap<String, Double>()
    sales.forEach { s ->
      if (s.isDeleted || s.customerName.isBlank()) return@forEach
      val key = "${s.isRepSale}|${s.customerName.trim().lowercase()}"
      totals[key] = round2((totals[key] ?: 0.0) + debtDelta(s, reconciledReturns))
    }
    return totals
  }

  /** True for a sales-side row that sends value out (money out, returns), so it shows "−"; everything else "+". */
  fun isOutgoingSaleRow(s: SaleTransactionEntity): Boolean =
    s.mode == "MONEY_OUT" || s.mode == "RETURN" || s.isRepReturn

  // =====================================================================
  // Live entity balances (derived on every render, never stored)
  // =====================================================================

  /** One `inventory` document: a material or a purchase lot. Only the fields the payable maths needs. */
  data class InventoryDoc(
    val id: String,
    val supplierId: String?,
    val paymentStatus: String,
    val totalPayable: Double,
    val isLot: Boolean,
    val purchasesTracked: Boolean,
  )

  /** Materials and purchase lots live in the same `inventory` collection; so do the payable rules. */
  fun inventoryDocs(materials: List<RawMaterialEntity>, lots: List<RawMaterialPurchaseEntity>): List<InventoryDoc> =
    materials.filter { !it.isDeleted }.map {
      InventoryDoc(it.id, it.supplierId, it.paymentStatus, it.pendingSupplierAmount, isLot = false, purchasesTracked = it.purchasesTracked)
    } + lots.filter { !it.isDeleted }.map {
      InventoryDoc(it.id, it.supplierId, it.paymentStatus, it.totalPayable, isLot = true, purchasesTracked = true)
    }

  /** Material / lot ids a transaction points at. */
  fun txMaterialIds(t: PaymentTransactionEntity): Set<String> {
    val ids = linkedSetOf<String>()
    t.materialId?.takeIf { it.isNotBlank() }?.let { ids += it }
    runCatching { JsonCodecs.decodeStrings(t.materialIdsJson) }.getOrDefault(emptyList()).forEach { if (it.isNotBlank()) ids += it }
    return ids
  }

  /** A payable row whose material/lot no longer belongs to that supplier. */
  /**
   * Cheap in-memory check behind the supplier-entity repair: which materials / lots name a supplier that has no
   * payee entity ("missing") or point at a different id than the entity found ("repoint")? Empty = nothing to repair.
   * Matching mirrors SarimRepository.syncSuppliersToEntities (exact payee name, or entity id == supplierId).
   */
  fun supplierEntityGaps(
    materials: List<com.example.data.local.RawMaterialEntity>,
    lots: List<com.example.data.local.RawMaterialPurchaseEntity>,
    entities: List<PaymentEntityRecord>,
  ): Set<String> {
    val live = entities.filter { !it.isDeleted }
    val byPayeeName = HashMap<String, Int>()
    val byId = HashMap<String, Int>()
    live.forEachIndexed { i, e ->
      // putIfAbsent is JVM-only; keep the first index for each key using common Kotlin.
      if (e.type == "payee" && e.name !in byPayeeName) byPayeeName[e.name] = i
      if (e.id !in byId) byId[e.id] = i
    }
    val gaps = LinkedHashSet<String>()
    fun check(kind: String, id: String, name: String?, sid: String?) {
      if (name.isNullOrBlank()) return
      val a = byPayeeName[name]
      val b = sid?.takeIf { it.isNotBlank() }?.let { byId[it] }
      val idx = listOfNotNull(a, b).minOrNull()
      when {
        idx == null -> gaps += "missing:$name:${sid.orEmpty()}"
        !sid.isNullOrBlank() && live[idx].id != sid -> gaps += "repoint:$kind:$id"
      }
    }
    materials.forEach { if (!it.isDeleted) check("material", it.id, it.supplierName, it.supplierId) }
    lots.forEach { if (!it.isDeleted) check("lot", it.id, it.supplierName, it.supplierId) }
    return gaps
  }

  fun isOrphanSupplierTx(t: PaymentTransactionEntity, docs: List<InventoryDoc>): Boolean {
    if (!t.isPayable) return false
    val ids = txMaterialIds(t)
    if (ids.isEmpty()) return false
    return docs.none { d -> d.id in ids && !d.supplierId.isNullOrBlank() && d.supplierId == t.entityId }
  }

  /** A payable PAYMENT_IN of that supplier still points at the material/lot. */
  fun hasLiveSupplierInvoice(d: InventoryDoc, payments: List<PaymentTransactionEntity>): Boolean {
    val sid = d.supplierId?.takeIf { it.isNotBlank() } ?: return false
    return payments.any { t -> !t.isDeleted && t.isPayable && t.type == "PAYMENT_IN" && t.entityId == sid && d.id in txMaterialIds(t) }
  }

  /** Signed opening balance as it is stored: positive = payable (credit), negative = receivable (debit). */
  fun signedOpening(e: PaymentEntityRecord): Double =
    if (e.openingType == "DEBIT") -abs(e.openingAmount) else abs(e.openingAmount)

  /**
   * An entity balance is never stored; it is derived on every render:
   * opening + pending supplier invoices + supplier credit for raw-material suppliers (their payment rows are
   * skipped), and opening + IN - OUT for everyone else (orphan supplier rows skipped). Positive = Payable,
   * negative = Receivable. Returned entities carry that live figure in `currentBalance`, so every screen reads
   * the same number instead of a stale stored one.
   */
  fun withLiveEntityBalances(
    entities: List<PaymentEntityRecord>,
    materials: List<RawMaterialEntity>,
    lots: List<RawMaterialPurchaseEntity>,
    payments: List<PaymentTransactionEntity>,
    distributions: List<RawMaterialDistributionEntity> = emptyList(),
    paymentTransfers: List<PaymentTransferEntity> = emptyList(),
  ): List<PaymentEntityRecord> {
    if (entities.isEmpty()) return entities
    val liveLots = lots.filter { !it.isDeleted }
    val liveDistributions = distributions.filter { !it.isDeleted }
    val distIds = liveDistributions.mapTo(hashSetOf()) { it.id }
    val matIdsWithLots = liveLots.mapTo(hashSetOf()) { it.materialId }
    val docs = inventoryDocs(materials, liveLots)
    val live = payments.filter { !it.isDeleted }
    val supplierIds = hashSetOf<String>()
    val docSuppliersById = HashMap<String, HashSet<String>>(docs.size)
    docs.forEach { d ->
      val sid = d.supplierId?.takeIf { it.isNotBlank() } ?: return@forEach
      supplierIds += sid
      docSuppliersById.getOrPut(d.id) { hashSetOf() } += sid
    }
    val invoiceDocIdsBySupplier = HashMap<String, HashSet<String>>()
    val txMatIdsCache = HashMap<String, Set<String>>(live.size)
    live.forEach { t ->
      val eid = t.entityId
      if (t.isPayable) {
        val mIds = txMaterialIds(t)
        if (mIds.isNotEmpty()) txMatIdsCache[t.id] = mIds
        if (t.type == "PAYMENT_IN" && !eid.isNullOrBlank() && mIds.isNotEmpty()) {
          invoiceDocIdsBySupplier.getOrPut(eid) { hashSetOf() }.addAll(mIds)
        }
        if ((t.type == "PAYMENT_IN" || t.type == "PAYMENT_OUT") && t.supplierCreditAmount > 0.0 && eid != null) {
          supplierIds += eid
        }
      }
    }
    val balances = HashMap<String, Double>()
    entities.forEach { e -> if (!e.isDeleted && !e.isExpenseEntity) balances[e.id] = signedOpening(e) }
    docs.forEach { d ->
      if (!d.isLot && d.id in matIdsWithLots) return@forEach
      val sid = d.supplierId?.takeIf { it.isNotBlank() } ?: return@forEach
      val counts = if (d.isLot) true else (invoiceDocIdsBySupplier[sid]?.contains(d.id) == true)
      if ((d.paymentStatus == "pending" || d.paymentStatus.isBlank()) && d.totalPayable > 0.0 && counts) {
        balances[sid]?.let { balances[sid] = it + d.totalPayable }
      }
    }
    live.forEach { t ->
      if (t.isExpense || t.type == "EXPENSE") return@forEach
      val eid = t.entityId ?: return@forEach
      if (eid in supplierIds) return@forEach
      if (t.isPayable) {
        val mIds = txMatIdsCache[t.id]
        if (!mIds.isNullOrEmpty() && mIds.none { id -> docSuppliersById[id]?.contains(eid) == true }) return@forEach
      }
      if (t.isMaterialSale && !t.materialId.isNullOrBlank() && t.materialId in distIds) return@forEach
      val cur = balances[eid] ?: return@forEach
      balances[eid] = when (t.type) {
        "PAYMENT_OUT" -> cur - t.amount
        "PAYMENT_IN" -> cur + t.amount
        else -> cur
      }
    }
    liveDistributions.forEach { d ->
      val bid = d.buyerId?.takeIf { it.isNotBlank() } ?: return@forEach
      if (bid in supplierIds) return@forEach
      balances[bid]?.let { balances[bid] = it - d.totalAmount }
    }
    paymentTransfers.filter { !it.isDeleted }.forEach { tr ->
      balances[tr.fromEntityId]?.let { balances[tr.fromEntityId] = it - tr.amount }
      balances[tr.toEntityId]?.let { balances[tr.toEntityId] = it + tr.amount }
    }
    live.forEach { t ->
      if (!t.isPayable || t.supplierCreditAmount <= 0.0) return@forEach
      val eid = t.entityId ?: return@forEach
      // IN row: credit the business owes the supplier. OUT row: advance the supplier owes back (reduces what is payable).
      if (t.type == "PAYMENT_IN") balances[eid]?.let { balances[eid] = it + t.supplierCreditAmount }
      else if (t.type == "PAYMENT_OUT") balances[eid]?.let { balances[eid] = it - t.supplierCreditAmount }
    }
    return entities.map { e -> balances[e.id]?.let { e.copy(currentBalance = round2(it)) } ?: e }
  }

  const val LOT_PROJ_PREFIX = "lot_proj_"
  const val TRF_OUT_PROJ_PREFIX = "trf_out_"
  const val TRF_IN_PROJ_PREFIX = "trf_in_"
  const val OPENING_PROJ_PREFIX = "opening_proj_"

  /** `type` of the derived "old balance" row of an entity ledger. It moves no money and never changes a balance. */
  const val OPENING_ROW_TYPE = "OPENING_BALANCE"

  fun isOpeningRow(t: PaymentTransactionEntity): Boolean = t.type == OPENING_ROW_TYPE

  /**
   * Builds the full, non-deleted ledger list for display, statements, and day invoices by combining real
   * [payments] with deterministic local-only display rows derived from canonical single-record:
   *  - supplier credit purchases ([lots]) when no legacy `PAYMENT_IN` invoice already links the lot
   *  - payment transfers ([paymentTransfers]) when no legacy `outDocId` / `inDocId` leg already exists
   *  - vendor distributions ([distributions]) when no local `ms_` / legacy material-sale row already exists
   *
   * Zero DB or cloud writes: purely derived in memory so Entity Details, Payments History, PDF statements,
   * and Day Invoice images always match pre-update output while the cloud stores only the single original record.
   */
  fun entityLedgerTransactions(
    payments: List<PaymentTransactionEntity>,
    lots: List<RawMaterialPurchaseEntity> = emptyList(),
    paymentTransfers: List<PaymentTransferEntity> = emptyList(),
    distributions: List<RawMaterialDistributionEntity> = emptyList(),
    entity: PaymentEntityRecord? = null,
    includeOpeningRow: Boolean = false,
  ): List<PaymentTransactionEntity> {
    val livePayments = payments.filter { !it.isDeleted }
    val legacyInvoiceLotIds = hashSetOf<String>()
    val existingTxIds = hashSetOf<String>()
    val existingDistIds = hashSetOf<String>()
    livePayments.forEach { t ->
      existingTxIds += t.id
      if (t.isPayable && t.type == "PAYMENT_IN") {
        legacyInvoiceLotIds.addAll(txMaterialIds(t))
      }
      if (t.isMaterialSale && !t.materialId.isNullOrBlank()) {
        existingDistIds += t.materialId
      }
    }

    fun matchesEntity(eid: String?, name: String?): Boolean {
      if (entity == null) return true
      return eid == entity.id || (!name.isNullOrBlank() && name.equals(entity.name, ignoreCase = true))
    }

    val out = ArrayList<PaymentTransactionEntity>(livePayments.size + lots.size + paymentTransfers.size * 2 + distributions.size)
    livePayments.forEach { t ->
      if (matchesEntity(t.entityId, t.entityOrExpenseName)) out += t
    }

    lots.forEach { lot ->
      if (lot.isDeleted || lot.supplierId.isNullOrBlank() || lot.totalAmount <= 0.0) return@forEach
      if (lot.id in legacyInvoiceLotIds) return@forEach
      if (!matchesEntity(lot.supplierId, lot.supplierName)) return@forEach
      val unitsText = com.example.util.format.SarimFormat.formatQty(lot.unitsBought, 2)
      val kgText = com.example.util.format.SarimFormat.formatQty(lot.totalKg, 2)
      out += PaymentTransactionEntity(
        id = "$LOT_PROJ_PREFIX${lot.id}",
        dateEpoch = lot.dateEpoch,
        type = "PAYMENT_IN",
        entityOrExpenseName = lot.supplierName.orEmpty(),
        entityId = lot.supplierId,
        amount = lot.totalAmount,
        description = "Credit purchase: ${lot.materialName} ($unitsText ${lot.unitName} · $kgText kg)",
        addToLedger = false,
        dateStr = lot.purchaseDate.ifBlank { com.example.util.format.SarimFormat.dateInput(lot.dateEpoch) },
        timeStr = com.example.util.format.SarimFormat.formatTime(lot.createdAt),
        isExpense = false,
        isPayable = true,
        entityType = "payee",
        materialId = lot.id,
        materialIdsJson = com.example.data.local.codec.JsonCodecs.encodeStrings(listOf(lot.id)),
        syncPending = false,
        createdAt = lot.createdAt,
        updatedAt = lot.updatedAt,
      )
    }

    paymentTransfers.forEach { tr ->
      if (tr.isDeleted || tr.amount <= 0.0) return@forEach
      val dateStr = tr.dateStr.ifBlank { com.example.util.format.SarimFormat.dateInput(tr.dateEpoch) }
      val timeStr = com.example.util.format.SarimFormat.formatTime(tr.createdAt)
      if (tr.outDocId !in existingTxIds && matchesEntity(tr.fromEntityId, tr.fromEntityName)) {
        out += PaymentTransactionEntity(
          id = "$TRF_OUT_PROJ_PREFIX${tr.id}",
          dateEpoch = tr.dateEpoch,
          type = "PAYMENT_OUT",
          entityOrExpenseName = tr.fromEntityName,
          entityId = tr.fromEntityId,
          amount = tr.amount,
          description = tr.note.ifBlank { "Transfer to ${tr.toEntityName}" },
          photoUri = tr.photoUri,
          addToLedger = false,
          dateStr = dateStr,
          timeStr = timeStr,
          isExpense = false,
          isPayable = false,
          syncPending = false,
          createdAt = tr.createdAt,
          updatedAt = tr.updatedAt,
        )
      }
      if (tr.inDocId !in existingTxIds && matchesEntity(tr.toEntityId, tr.toEntityName)) {
        out += PaymentTransactionEntity(
          id = "$TRF_IN_PROJ_PREFIX${tr.id}",
          dateEpoch = tr.dateEpoch,
          type = "PAYMENT_IN",
          entityOrExpenseName = tr.toEntityName,
          entityId = tr.toEntityId,
          amount = tr.amount,
          description = tr.note.ifBlank { "Transfer from ${tr.fromEntityName}" },
          photoUri = tr.photoUri,
          addToLedger = false,
          dateStr = dateStr,
          timeStr = timeStr,
          isExpense = false,
          isPayable = false,
          syncPending = false,
          createdAt = tr.createdAt,
          updatedAt = tr.updatedAt,
        )
      }
    }

    distributions.forEach { d ->
      if (d.isDeleted || d.buyerId.isNullOrBlank() || d.totalAmount <= 0.0) return@forEach
      if (d.id in existingDistIds) return@forEach
      if (!matchesEntity(d.buyerId, d.buyerName)) return@forEach
      out += PaymentTransactionEntity(
        id = "ms_${d.id}",
        dateEpoch = d.dateEpoch,
        type = "PAYMENT_OUT",
        entityOrExpenseName = d.buyerName.orEmpty(),
        entityId = d.buyerId,
        amount = d.totalAmount,
        description = "Material sale: ${d.materialName} · ${com.example.util.format.SarimFormat.dateInput(d.dateEpoch)}",
        addToLedger = false,
        dateStr = d.dateStr.ifBlank { com.example.util.format.SarimFormat.dateInput(d.dateEpoch) },
        timeStr = com.example.util.format.SarimFormat.formatTime(d.createdAt),
        isExpense = false,
        isPayable = false,
        entityType = "payor",
        materialId = d.id,
        materialIdsJson = com.example.data.local.codec.JsonCodecs.encodeStrings(listOf(d.id)),
        category = com.example.data.local.MATERIAL_SALE_CATEGORY,
        syncPending = false,
        createdAt = d.createdAt,
        updatedAt = d.updatedAt,
      )
    }

    // The entity's old balance, shown as the first entry of its own history (like a customer's "Old Debt" row).
    // Derived in memory only: the amount stays stored on the entity, so no balance, total or sync ever sees it twice.
    // A saved opening row (see SarimRepository.syncEntityOpeningTransaction) is shown through this same row, so it is
    // always placed first and always matches the entity, and the screen never lists it twice.
    out.removeAll { isOpeningRow(it) }
    if (includeOpeningRow && entity != null && !entity.isDeleted && abs(entity.openingAmount) > 0.005) {
      val firstDay = out.minOfOrNull { it.dateEpoch }?.let { minOf(it, entity.createdAt) } ?: entity.createdAt
      out += PaymentTransactionEntity(
        id = "$OPENING_PROJ_PREFIX${entity.id}",
        dateEpoch = firstDay,
        type = OPENING_ROW_TYPE,
        entityOrExpenseName = entity.name,
        entityId = entity.id,
        amount = abs(entity.openingAmount),
        description = "Previous balance",
        addToLedger = false,
        dateStr = com.example.util.format.SarimFormat.dateInput(firstDay),
        timeStr = com.example.util.format.SarimFormat.formatTime(entity.createdAt),
        isExpense = false,
        isPayable = false,
        entityType = if (entity.openingType == "DEBIT") "payor" else "payee",
        syncPending = false,
        // Oldest createdAt so it sorts ahead of every other entry of that day.
        createdAt = 0L,
        updatedAt = entity.updatedAt,
      )
    }

    return out
  }

  /** Set of all entity IDs linked as raw-material or lot suppliers (or holding supplier credits). */
  fun supplierIdSet(
    entities: List<PaymentEntityRecord>,
    materials: List<RawMaterialEntity>,
    lots: List<RawMaterialPurchaseEntity>,
    payments: List<PaymentTransactionEntity>,
  ): Set<String> {
    val ids = hashSetOf<String>()
    entities.forEach { e -> if (!e.isDeleted && !e.isExpenseEntity && e.isSupplier) ids += e.id }
    materials.forEach { m -> if (!m.isDeleted) m.supplierId?.takeIf { it.isNotBlank() }?.let { ids += it } }
    lots.forEach { l -> if (!l.isDeleted) l.supplierId?.takeIf { it.isNotBlank() }?.let { ids += it } }
    payments.forEach { t ->
      if (!t.isDeleted && t.isPayable && t.type == "PAYMENT_IN" && t.supplierCreditAmount > 0.0) {
        t.entityId?.takeIf { it.isNotBlank() }?.let { ids += it }
      }
    }
    return ids
  }

  /**
   * Impact summary when deleting a payable
   * PAYMENT_IN invoice (lists unlinked materials/lots and any exclusive PAYMENT_OUT payouts that cascade).
   */
  fun describeSupplierLinkImpact(
    tx: PaymentTransactionEntity,
    materials: List<RawMaterialEntity>,
    lots: List<RawMaterialPurchaseEntity>,
    payments: List<PaymentTransactionEntity>,
  ): Pair<List<String>, List<PaymentTransactionEntity>> {
    if (!tx.isPayable || tx.type != "PAYMENT_IN" || tx.entityId.isNullOrBlank()) {
      return emptyList<String>() to emptyList()
    }
    val ids = txMaterialIds(tx)
    val affectedNames = linkedSetOf<String>()
    val unlinkedTargetIds = hashSetOf<String>()
    lots.filter { !it.isDeleted && it.supplierId == tx.entityId && it.id in ids }.forEach { lot ->
      affectedNames += lot.materialName
      unlinkedTargetIds += lot.id
    }
    materials.filter { !it.isDeleted && it.supplierId == tx.entityId && it.id in ids }.forEach { mat ->
      affectedNames += mat.name
      unlinkedTargetIds += mat.id
    }
    if (unlinkedTargetIds.isEmpty()) return emptyList<String>() to emptyList()
    val liveOuts = payments.filter { other ->
      if (other.isDeleted || other.id == tx.id || !other.isPayable || other.type != "PAYMENT_OUT" || other.entityId != tx.entityId) {
        return@filter false
      }
      val oIds = txMaterialIds(other)
      oIds.isNotEmpty() && oIds.all { it in unlinkedTargetIds }
    }
    return affectedNames.toList() to liveOuts
  }

  /**
   * Every customer with their debt taken from live transactions (never below zero), so every screen, report and
   * metric reads the same figure. Until the first sales arrive on this device the stored values are kept.
   */
  fun withLiveDebt(
    customers: List<com.example.data.local.CustomerEntity>,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity> = emptyList(),
  ): List<com.example.data.local.CustomerEntity> {
    if (sales.isEmpty()) return customers
    val live = liveBalances(sales, settlements)
    // Quantity / sales / received per customer from the actual rows (same definitions the save path used to add up).
    class Agg { var qty = 0.0; var sale = 0.0; var received = 0.0; var rows = 0 }
    val agg = HashMap<String, Agg>()
    val keysWithDeletedSales = HashSet<String>()
    sales.forEach { t ->
      if (t.isMerged || t.customerName.isBlank()) return@forEach
      val k = liveKey(t.customerName, t.isRepSale)
      if (t.isDeleted) {
        keysWithDeletedSales += k
        return@forEach
      }
      val a = agg.getOrPut(k) { Agg() }
      a.rows++
      when {
        t.mode == "SALE" -> {
          a.qty += t.quantityKg
          a.sale += t.totalValue
          if (t.paymentType == "CASH") a.received += t.totalValue
          else if (t.paymentType == "CREDIT" && t.creditReceived && com.example.data.local.codec.JsonCodecs.decodeCollectionAllocs(t.collectionAllocsJson).isEmpty()) {
            a.received += t.totalValue
          }
        }
        t.isRepReturn || t.paymentType == "REP_RETURN" -> a.received += t.returnValue.coerceAtLeast(0.0)
        t.mode == "COLLECTION" || t.isCollection -> {
          val collected = if (t.collectedAmount > 0.0) t.collectedAmount else if (t.amountReceived > 0.0) t.amountReceived else t.totalValue
          a.received += collected.coerceAtLeast(0.0) + t.expiredValue.coerceAtLeast(0.0)
        }
      }
    }
    return customers.map { c ->
      val key = liveKey(c.name, c.isRepCustomer)
      var out = c
      if (key in live || c.currentCredit < -0.01 || key in keysWithDeletedSales) {
        val debt = (live[key] ?: 0.0).coerceAtLeast(0.0)
        if (kotlin.math.abs(debt - c.currentCredit) > 0.001) out = out.copy(currentCredit = debt)
      }
      val a = agg[key]
      if (a != null) {
        val qty = round2(a.qty); val sale = round2(a.sale); val rec = round2(a.received)
        if (kotlin.math.abs(qty - out.totalQuantityKg) > 0.001 || kotlin.math.abs(sale - out.totalSaleValue) > 0.001 ||
          kotlin.math.abs(rec - out.totalReceived) > 0.001
        ) out = out.copy(totalQuantityKg = qty, totalSaleValue = sale, totalReceived = rec)
      } else if (key in keysWithDeletedSales) {
        if (kotlin.math.abs(out.totalQuantityKg) > 0.001 || kotlin.math.abs(out.totalSaleValue) > 0.001 ||
          kotlin.math.abs(out.totalReceived) > 0.001
        ) out = out.copy(totalQuantityKg = 0.0, totalSaleValue = 0.0, totalReceived = 0.0)
      }
      out
    }
  }

  /**
   * (total sale, total received, money out) for a customer's rows, so Debt = Total Sale + Money Out - Received.
   * Old debt is the customer's earlier credit purchase: it counts as a sale, and as received only if actually paid.
   */
  fun periodTotals(rows: List<SaleTransactionEntity>): Triple<Double, Double, Double> {
    var sale = 0.0
    var received = 0.0
    var moneyOut = 0.0
    rows.forEach { t ->
      if (t.isDeleted || t.isMerged) return@forEach
      if (t.mode == "MONEY_OUT" || t.isMoneyOut) {
        // Cash paid out to the customer: it adds to what they owe but is neither a sale nor a receipt.
        moneyOut += (t.totalValue.takeIf { it > 0.0 } ?: t.amountReceived).coerceAtLeast(0.0)
        return@forEach
      }
      if (t.isRepReturn || t.paymentType == "REP_RETURN") {
        received += t.returnValue.coerceAtLeast(0.0)
        return@forEach
      }
      if (t.mode == "COLLECTION" || t.isCollection) {
        val collected = when {
          t.collectedAmount > 0.0 -> t.collectedAmount
          t.amountReceived > 0.0 -> t.amountReceived
          else -> t.totalValue
        }
        received += collected.coerceAtLeast(0.0) + t.expiredValue.coerceAtLeast(0.0)
        return@forEach
      }
      val v = t.totalValue.coerceAtLeast(0.0)
      sale += v
      if (t.paymentType == "CASH") received += v
      else if (t.paymentType == "CREDIT" && t.creditReceived && com.example.data.local.codec.JsonCodecs.decodeCollectionAllocs(t.collectionAllocsJson).isEmpty()) received += v
    }
    return Triple(round2(sale), round2(received), round2(moneyOut))
  }

  private fun isOpeningRow(t: SaleTransactionEntity): Boolean =
    t.isMerged || t.mode == "OLD_DEBT" || t.transactionType == "OLD_DEBT"

  private fun isRepReturnRow(t: SaleTransactionEntity): Boolean = t.isRepReturn || t.paymentType == "REP_RETURN"

  private fun isMoneyOutRow(t: SaleTransactionEntity): Boolean =
    t.mode == "MONEY_OUT" || t.isMoneyOut || t.paymentType == "MONEY_OUT"

  /** Kg a row sold. Opening rows, returns, money-out and collections sold nothing. */
  fun soldQuantity(t: SaleTransactionEntity): Double {
    if (isOpeningRow(t)) return 0.0
    if (isRepReturnRow(t) || isMoneyOutRow(t) || isCollectionRow(t) || t.paymentType == "PARTIAL_PAYMENT") return 0.0
    return t.quantityKg.coerceAtLeast(0.0)
  }

  /** Kg a rep return took back, or the expired kg a collection settled. */
  fun returnedQuantity(t: SaleTransactionEntity): Double {
    if (isOpeningRow(t)) return 0.0
    if (isRepReturnRow(t)) return t.returnedQtyKg.coerceAtLeast(0.0) + t.expiredQtyKg.coerceAtLeast(0.0)
    if (isCollectionRow(t) || t.paymentType == "PARTIAL_PAYMENT") return t.expiredQtyKg.coerceAtLeast(0.0)
    return 0.0
  }

  /** Kg sold net of returned and expired kg. */
  fun netSoldQuantity(t: SaleTransactionEntity): Double = round2(soldQuantity(t) - returnedQuantity(t))

  /**
   * The "kg sold" the customer and rep ledgers show for a period, net of
   * returned and expired goods and never below zero. Deleted rows are skipped (they are filtered before this point).
   */
  fun periodQuantity(rows: List<SaleTransactionEntity>): Double =
    round2(rows.filterNot { it.isDeleted }.sumOf { netSoldQuantity(it) }).coerceAtLeast(0.0)

  fun liveKey(name: String, isRep: Boolean): String = "$isRep|${name.trim().lowercase()}"

  /** Signed party balance: > 0 debt, ~0 settled, < 0 credit. Unlike [partyOutstanding] it is never floored at zero. */
  fun partyBalance(
    name: String,
    sales: List<SaleTransactionEntity>,
    isRepProfile: Boolean = false,
    settlements: List<CalculatorSettlementEntity> = emptyList(),
    excludeSaleId: String? = null,
  ): Double {
    val clean = name.trim()
    if (clean.isBlank()) return 0.0
    val reconciledReturns = reconciledRepReturnIds(settlements)
    var total = 0.0
    sales.forEach { s ->
      if (!s.isDeleted &&
        s.isRepSale == isRepProfile &&
        s.id != excludeSaleId &&
        s.customerName.equals(clean, ignoreCase = true)
      ) {
        total = round2(total + debtDelta(s, reconciledReturns))
      }
    }
    return total
  }

  /** Where a rep's Sales-tab balance comes from. The parts add up to [partyBalance] for the same rep. */
  data class RepBalanceBreakdown(
    /** Unpaid credit deliveries the Calculator can still pick up ("Awaiting Calc"). */
    val awaitingCalc: Double,
    /** Unpaid credit deliveries the Calculator skips because an existing settlement links or stamps them. */
    val linkedButUnpaid: Double,
    /** Opening / old-debt records. */
    val openingDebt: Double,
    val moneyOut: Double,
    /** Rep returns and collections that reduce the balance (negative). */
    val returnsAndCollections: Double,
  ) {
    val total: Double get() = round2(awaitingCalc + linkedButUnpaid + openingDebt + moneyOut + returnsAndCollections)
  }

  fun repBalanceBreakdown(
    name: String,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity> = emptyList(),
    excludeSaleId: String? = null,
  ): RepBalanceBreakdown {
    val clean = name.trim()
    val reconciledReturns = reconciledRepReturnIds(settlements)
    val pendingIds = getPendingRepDeliveries(clean, sales, settlements).mapTo(hashSetOf()) { it.id }
    var awaiting = 0.0
    var linked = 0.0
    var opening = 0.0
    var moneyOut = 0.0
    var returnsAndCollections = 0.0
    sales.forEach { s ->
      if (s.isDeleted || s.isRepSale || s.id == excludeSaleId || !s.customerName.equals(clean, ignoreCase = true)) return@forEach
      val d = debtDelta(s, reconciledReturns)
      when {
        s.mode == "OLD_DEBT" || s.transactionType == "OLD_DEBT" -> opening += d
        s.isRepReturn || s.paymentType == "REP_RETURN" || s.mode == "COLLECTION" || s.isCollection -> returnsAndCollections += d
        s.mode == "MONEY_OUT" || s.isMoneyOut -> moneyOut += d
        s.id in pendingIds -> awaiting += d
        else -> linked += d
      }
    }
    return RepBalanceBreakdown(round2(awaiting), round2(linked), round2(opening), round2(moneyOut), round2(returnsAndCollections))
  }

  enum class BalanceStatus { DEBT, SETTLED, CREDIT }

  /** Debt (> 0), Settled (0) or Credit (< 0) with a half-paisa tolerance. */
  fun balanceStatus(balance: Double): BalanceStatus = when {
    balance > 0.005 -> BalanceStatus.DEBT
    balance < -0.005 -> BalanceStatus.CREDIT
    else -> BalanceStatus.SETTLED
  }

  /** A change that would push a party into credit, with the lowest running balance it would reach. */
  data class CreditBlock(val party: String, val lowestBalance: Double)

  private data class BalRow(val rank: Int, val day: Long, val created: Long, val idx: Int, val delta: Double)

  private val balRowOrder = compareBy<BalRow>({ it.rank }, { it.day }, { it.created }, { it.idx })

  private fun lowestRunning(rows: List<BalRow>): Double {
    var run = 0.0
    var low = Double.MAX_VALUE
    rows.sortedWith(balRowOrder).forEach { r ->
      run = round2(run + r.delta)
      if (run < low) low = run
    }
    return if (low == Double.MAX_VALUE) 0.0 else low
  }

  /**
   * Would saving ([newDelta] != null) or deleting ([newDelta] == null) a transaction push [partyName]
   * from debt or zero into credit at any point of its dated running balance? Returns the lowest running
   * balance reached, or null when the change is fine. Parties already in credit before the change are
   * only blocked when the change makes the credit deeper.
   */
  private fun creditLowAfter(
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    partyName: String,
    isRepProfile: Boolean,
    editingSaleId: String?,
    newDateEpoch: Long,
    newDelta: Double?,
  ): Double? {
    val clean = partyName.trim()
    if (clean.isBlank()) return null
    val reconciled = reconciledRepReturnIds(settlements)
    val party = sales.withIndex().filter {
      !it.value.isDeleted && it.value.isRepSale == isRepProfile && it.value.customerName.equals(clean, ignoreCase = true)
    }
    fun rowOf(iv: IndexedValue<SaleTransactionEntity>) = BalRow(
      openingRank(iv.value),
      com.example.util.format.SarimFormat.startOfDay(iv.value.dateEpoch),
      iv.value.createdAt,
      iv.index,
      debtDelta(iv.value, reconciled),
    )
    val before = lowestRunning(party.map { rowOf(it) }).coerceAtMost(0.0)
    val rest = party.filter { it.value.id != editingSaleId }.map { rowOf(it) }.toMutableList()
    if (newDelta != null) {
      val orig = party.firstOrNull { it.value.id == editingSaleId }
      rest += BalRow(
        2,
        com.example.util.format.SarimFormat.startOfDay(newDateEpoch),
        orig?.value?.createdAt ?: Long.MAX_VALUE,
        orig?.index ?: Int.MAX_VALUE,
        newDelta,
      )
    }
    val after = lowestRunning(rest)
    return if (after < -0.01 && after < before - 0.005) after else null
  }

  /**
   * Credit guard for the Sales and Rep Sales tabs: blocks any save/edit/delete that moves a party from
   * debt or zero into credit. [original] is the stored transaction being edited or deleted (null for a new one);
   * [newParty] is null for a delete; [newDelta] is the signed debt change of the saved transaction
   * (+ adds debt, - reduces it).
   */
  fun creditBlockForChange(
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    original: SaleTransactionEntity?,
    newParty: String?,
    newIsRep: Boolean,
    newDateEpoch: Long,
    newDelta: Double?,
  ): CreditBlock? {
    if (original != null && !original.isDeleted) {
      val moved = newParty == null ||
        !original.customerName.trim().equals(newParty.trim(), ignoreCase = true) ||
        original.isRepSale != newIsRep
      if (moved) {
        creditLowAfter(sales, settlements, original.customerName, original.isRepSale, original.id, original.dateEpoch, null)
          ?.let { return CreditBlock(original.customerName.trim(), it) }
      }
    }
    if (newParty != null && newDelta != null) {
      creditLowAfter(sales, settlements, newParty, newIsRep, original?.id, newDateEpoch, newDelta)
        ?.let { return CreditBlock(newParty.trim(), it) }
    }
    return null
  }

  fun runningBalances(
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity> = emptyList(),
  ): Map<String, Double> {
    val reconciledReturns = reconciledRepReturnIds(settlements)
    // Every row moves the balance by exactly its ledger debit minus credit, so
    // "balance after previous row" + "this row's amount" always equals "balance after this row".
    val honor = allocHonor(sales)
    val out = HashMap<String, Double>(sales.size * 2)
    sales.withIndex()
      .filter { !it.value.isDeleted && it.value.customerName.isNotBlank() }
      .groupBy { it.value.isRepSale to it.value.customerName.trim().lowercase() }
      .values
      .forEach { rows ->
        var run = 0.0
        rows.sortedWith(
          compareBy<IndexedValue<SaleTransactionEntity>>(
            { openingRank(it.value) },
            { com.example.util.format.SarimFormat.startOfDay(it.value.dateEpoch) },
            { it.value.createdAt },
            { it.index },
          ),
        ).forEach { (_, s) ->
          run = round2(run + ledgerDelta(s, reconciledReturns, honor))
          out[s.id] = run
        }
      }
    return out
  }

  /** Collection rows: bulk collections and partial payments. */
  private fun isCollectionRow(t: SaleTransactionEntity): Boolean = t.mode == "COLLECTION" || t.isCollection

  /**
   * A collection that was allocated to credit sales stores only its
   * unapplied cash, while each paid sale stores what it received. To show every row with its FULL amount
   * (like a paper ledger) the allocated part is added back to the sale row and taken off the collection row.
   * [bySale] / [byCol] always hold the same total, so they cancel out in the party's closing balance.
   */
  class AllocHonor(val bySale: Map<String, Double>, val byCol: Map<String, Double>) {
    fun toSale(id: String): Double = bySale[id] ?: 0.0
    fun fromCollection(id: String): Double = byCol[id] ?: 0.0
  }

  fun allocHonor(records: List<SaleTransactionEntity>): AllocHonor {
    val list = records.filter { !it.isDeleted && it.id.isNotBlank() }
    val byId = list.associateBy { it.id }
    val perSale = LinkedHashMap<String, MutableList<Pair<String, Double>>>()
    list.forEach { c ->
      if (!isCollectionRow(c)) return@forEach
      JsonCodecs.decodeAllocations(c.allocationsJson).forEach { a ->
        val sale = byId[a.saleId] ?: return@forEach
        val entry = JsonCodecs.decodeCollectionAllocs(sale.collectionAllocsJson).firstOrNull { it.cid == c.id }
          ?: return@forEach
        perSale.getOrPut(sale.id) { mutableListOf() }
          .add(c.id to minOf(a.amount.coerceAtLeast(0.0), entry.amount.coerceAtLeast(0.0)))
      }
    }
    val bySale = HashMap<String, Double>()
    val byCol = HashMap<String, Double>()
    perSale.forEach { (saleId, pairs) ->
      val sale = byId[saleId] ?: return@forEach
      val cap = if (sale.creditReceived) {
        if (sale.totalValue > 0.0) sale.totalValue else Double.POSITIVE_INFINITY
      } else sale.partialPaymentReceived.coerceAtLeast(0.0)
      val sum = pairs.sumOf { it.second }
      val factor = if (sum > cap && sum > 0.0) cap / sum else 1.0
      pairs.forEach { (cid, amt) ->
        val h = round2(amt * factor)
        bySale[saleId] = round2((bySale[saleId] ?: 0.0) + h)
        byCol[cid] = round2((byCol[cid] ?: 0.0) + h)
      }
    }
    return AllocHonor(bySale, byCol)
  }

  /** The row's change in what the party owes, with allocations honored. */
  fun ledgerDelta(
    t: SaleTransactionEntity,
    reconciledReturnIds: Set<String> = emptySet(),
    honor: AllocHonor? = null,
  ): Double {
    val d = debtDelta(t, reconciledReturnIds)
    if (honor == null) return d
    if (isCollectionRow(t)) return round2(d - honor.fromCollection(t.id))
    if (t.isRepReturn || t.paymentType == "REP_RETURN" || t.isMerged) return d
    return round2(d + honor.toSale(t.id))
  }

  class LedgerSplit(val debit: Double, val credit: Double, val delta: Double)

  /**
   * A sale shows its full value as debit and the part already paid as
   * credit; collections, returns and money-out follow their change in debt. debit - credit == delta.
   */
  fun ledgerSplit(
    t: SaleTransactionEntity,
    grossValue: Double,
    reconciledReturnIds: Set<String> = emptySet(),
    honor: AllocHonor? = null,
  ): LedgerSplit {
    val delta = ledgerDelta(t, reconciledReturnIds, honor)
    val flowRow = t.isRepReturn || t.paymentType == "REP_RETURN" || t.mode == "MONEY_OUT" || t.isMoneyOut || isCollectionRow(t)
    if (flowRow) return LedgerSplit(if (delta > 0.0) delta else 0.0, if (delta < 0.0) -delta else 0.0, delta)
    val gross = grossValue.coerceAtLeast(0.0)
    val credit = round2((gross - delta).coerceAtLeast(0.0))
    return LedgerSplit(round2(delta + credit), credit, delta)
  }

  /**
   * The amount a ledger row shows. A collection shows cash received plus any expired-goods credit,
   * which is exactly how far it lowers the balance once its allocations are honored.
   */
  fun ledgerAmount(t: SaleTransactionEntity): Double = when {
    t.isRepReturn || t.paymentType == "REP_RETURN" -> t.returnValue.takeIf { it > 0.0 } ?: t.totalValue
    isCollectionRow(t) -> {
      val pay = when {
        t.collectedAmount > 0.0 -> t.collectedAmount
        t.amountReceived > 0.0 -> t.amountReceived
        else -> t.totalValue
      }
      round2(pay + t.expiredValue.coerceAtLeast(0.0))
    }
    t.mode == "MONEY_OUT" || t.isMoneyOut -> t.amountReceived.takeIf { it > 0.0 } ?: t.totalValue
    else -> t.totalValue
  }

  /** Merged opening rows first, then old debt, then everything else. */
  private fun openingRank(s: SaleTransactionEntity): Int = when {
    s.isMerged -> 0
    s.mode == "OLD_DEBT" || s.transactionType == "OLD_DEBT" -> 1
    else -> 2
  }

  fun goodsCreditUnitPrice(
    name: String,
    sales: List<SaleTransactionEntity>,
    fallbackPrice: Double = 0.0,
    isRepProfile: Boolean = false,
    excludeSaleId: String? = null,
    cutoffEpoch: Long = Long.MAX_VALUE,
  ): Double {
    val clean = name.trim()
    if (clean.isBlank()) return fallbackPrice
    val maxEpoch = if (cutoffEpoch == Long.MAX_VALUE) Long.MAX_VALUE else SarimFormat.endOfDay(cutoffEpoch)
    val allMatches = sales.filter { s ->
      !s.isDeleted &&
        s.isRepSale == isRepProfile &&
        s.id != excludeSaleId &&
        s.customerName.equals(clean, ignoreCase = true) &&
        s.paymentType == "CREDIT" &&
        s.mode != "OLD_DEBT" &&
        s.transactionType != "OLD_DEBT" &&
        !s.isRepTransfer &&
        s.quantityKg > 0.0
    }
    val matches = allMatches.filter { it.dateEpoch <= maxEpoch }.ifEmpty { allMatches }
    fun weightedPrice(list: List<SaleTransactionEntity>): Double {
      val totQty = list.sumOf { it.quantityKg }
      val totVal = list.sumOf { it.totalValue }
      return if (totQty > 0.0001 && totVal > 0.0) round2(totVal / totQty) else 0.0
    }
    val unpaid = weightedPrice(matches.filter { !it.creditReceived })
    if (unpaid > 0.0) return unpaid
    val latest = matches.sortedWith(
      compareByDescending<SaleTransactionEntity> { it.dateStr.ifBlank { SarimFormat.dateInput(it.dateEpoch) } }
        .thenByDescending { it.dateEpoch }
    ).take(1)
    val latestPrice = weightedPrice(latest)
    if (latestPrice > 0.0) return latestPrice
    return fallbackPrice
  }

  data class GoodsCreditPlan(val value: Double, val capped: Boolean)

  fun planGoodsCredit(qtyKg: Double, unitPrice: Double, owed: Double): GoodsCreditPlan {
    if (qtyKg <= 0.0 || unitPrice <= 0.0) return GoodsCreditPlan(0.0, false)
    val raw = round2(qtyKg * unitPrice)
    if (owed < 0.0) return GoodsCreditPlan(raw, false)
    if (owed <= 0.001) return GoodsCreditPlan(0.0, true)
    val cappedVal = minOf(raw, round2(owed))
    return GoodsCreditPlan(cappedVal, raw > owed + 0.001)
  }

  /**
   * Only rep sales whose paymentType is CREDIT or COLLECTION are linked:
   * cash sales and partial-payment children never carry `usedInCalcId`.
   */
  /** Rep sub-sale on credit that a Calculator settlement can mark as received. */
  fun isRepCreditSale(s: SaleTransactionEntity): Boolean =
    s.isRepSale && s.mode == "SALE" && s.paymentType == "CREDIT"

  /** Credit state after a Calculator settlement stops covering [s] (delete / edit): paid only if collections fully cover it. */
  fun creditReceivedWithoutCalc(s: SaleTransactionEntity): Boolean =
    s.totalValue > 0.0 && s.partialPaymentReceived >= s.totalValue - 0.01

  fun isCalcLinkableRepSale(s: SaleTransactionEntity): Boolean {
    val isCollection = (s.mode == "COLLECTION" || s.isCollection) && s.relatedSaleId.isNullOrBlank()
    val isCreditSale = s.mode == "SALE" && s.paymentType == "CREDIT"
    return isCollection || isCreditSale
  }

  /**
   * A `usedInCalcId` blocks a row only while that settlement still exists. A stamp left behind by a deleted or
   * missing settlement is stale: no settlement covers the row, so it is pending again.
   */
  fun isCalcLinkFree(usedInCalcId: String?, excludeCalcId: String?, settlements: List<CalculatorSettlementEntity>): Boolean {
    if (usedInCalcId.isNullOrBlank() || usedInCalcId == excludeCalcId) return true
    return settlements.none { !it.isDeleted && it.id == usedInCalcId }
  }

  fun getPendingRepDeliveries(
    repName: String,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    excludeCalcId: String? = null,
  ): List<SaleTransactionEntity> {
    val clean = repName.trim()
    if (clean.isBlank() || clean.equals("COMPARISON", true) || clean.equals("COMBINED", true)) return emptyList()
    val taken = reconciledAdminSalesIds(settlements, excludeCalcId)
    val ownIds = excludeCalcId?.let { id ->
      settlements.firstOrNull { !it.isDeleted && it.id == id }
        ?.let { JsonCodecs.decodeStrings(it.linkedSalesIdsJson).toSet() }
    }.orEmpty()
    return sales.filter { s ->
      !s.isDeleted &&
        !s.isRepSale &&
        s.customerName.equals(clean, ignoreCase = true) &&
        s.mode == "SALE" &&
        s.transactionType != "OLD_DEBT" &&
        (
          (s.paymentType == "CREDIT" && !s.creditReceived && s.id !in taken &&
            isCalcLinkFree(s.usedInCalcId, excludeCalcId, settlements)) ||
            s.id in ownIds
          )
    }.sortedBy { it.dateEpoch }
  }

  fun getPendingRepReturns(
    repName: String,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    toDateStr: String? = null,
    excludeCalcId: String? = null,
  ): List<SaleTransactionEntity> {
    val clean = repName.trim()
    if (clean.isBlank()) return emptyList()
    val done = reconciledRepReturnIds(settlements, excludeCalcId)
    return sales.filter { s ->
      !s.isDeleted &&
        !s.isRepSale &&
        (s.isRepReturn || s.paymentType == "REP_RETURN") &&
        s.customerName.equals(clean, ignoreCase = true) &&
        s.id !in done &&
        (toDateStr.isNullOrBlank() || s.dateStr.ifBlank { SarimFormat.dateInput(s.dateEpoch) } <= toDateStr)
    }.sortedBy { it.dateEpoch }
  }

  private fun findExactCoverSubset(
    items: List<SaleTransactionEntity>,
    targetR: Long,
    targetE: Long,
  ): List<SaleTransactionEntity>? {
    val n = items.size
    if (n == 0 || n > 24) return null
    val rVals = LongArray(n) { (items[it].returnedQtyKg.coerceAtLeast(0.0) * 100.0).roundToLong() }
    val eVals = LongArray(n) { (items[it].expiredQtyKg.coerceAtLeast(0.0) * 100.0).roundToLong() }
    val sufR = LongArray(n + 1)
    val sufE = LongArray(n + 1)
    for (i in n - 1 downTo 0) {
      sufR[i] = sufR[i + 1] + rVals[i]
      sufE[i] = sufE[i + 1] + eVals[i]
    }
    if (sufR[0] < targetR || sufE[0] < targetE) return null

    var steps = 0
    val chosen = ArrayList<SaleTransactionEntity>(n)
    fun dfs(idx: Int, curR: Long, curE: Long): Boolean {
      if (++steps > 200_000) return false
      if (curR == targetR && curE == targetE) return true
      if (idx >= n) return false
      if (curR + sufR[idx] < targetR || curE + sufE[idx] < targetE) return false

      val nextR = curR + rVals[idx]
      val nextE = curE + eVals[idx]
      if (nextR <= targetR && nextE <= targetE) {
        chosen.add(items[idx])
        if (dfs(idx + 1, nextR, nextE)) return true
        chosen.removeAt(chosen.lastIndex)
      }
      return dfs(idx + 1, curR, curE)
    }
    return if (dfs(0, 0L, 0L)) chosen.toList() else null
  }

  /**
   * Picks which pending returns a settlement covers:
   * 1. Exact chronological subset-sum match up to 24 pending returns (200k step cap).
   * 2. Otherwise a greedy chronological fit that skips any return which would push the
   *    linked returned/expired totals above the targets (0.0001 tolerance).
   * There is no further "remainder" pass, so returns that do not fit stay pending for a later settlement.
   */
  fun pickReturnsCovered(
    pending: List<SaleTransactionEntity>,
    retTarget: Double,
    expTarget: Double,
  ): List<SaleTransactionEntity> {
    val cleanR = retTarget.coerceAtLeast(0.0)
    val cleanE = expTarget.coerceAtLeast(0.0)
    if (cleanR <= 1e-6 && cleanE <= 1e-6) return emptyList()

    val sorted = pending.filter {
      it.returnedQtyKg.coerceAtLeast(0.0) > 0.0 || it.expiredQtyKg.coerceAtLeast(0.0) > 0.0
    }.sortedWith(
      compareBy<SaleTransactionEntity> { it.dateStr.ifBlank { SarimFormat.dateInput(it.dateEpoch) } }
        .thenBy { it.dateEpoch }
    )
    if (sorted.isEmpty()) return emptyList()

    val exact = findExactCoverSubset(
      sorted,
      (cleanR * 100.0).roundToLong(),
      (cleanE * 100.0).roundToLong(),
    )
    if (exact != null) return exact

    val eps = 1e-4
    var usedR = 0.0
    var usedE = 0.0
    val chosen = mutableListOf<SaleTransactionEntity>()
    for (p in sorted) {
      val nextR = usedR + p.returnedQtyKg.coerceAtLeast(0.0)
      val nextE = usedE + p.expiredQtyKg.coerceAtLeast(0.0)
      if (nextR > cleanR + eps || nextE > cleanE + eps) continue
      usedR = nextR
      usedE = nextE
      chosen += p
    }
    return chosen
  }

  // ---- Settlement marking (shared by the Calculator save and the history alignment) ----

  /** A rep delivery (Sales tab, credit to a rep) settled by a Calculator cycle: becomes paid and is stamped with the settlement. */
  fun markDeliveryReconciled(d: SaleTransactionEntity, calcId: String, settleDate: String, settleTime: String, now: Long): SaleTransactionEntity {
    val isDeliverySale = d.mode == "SALE" && d.transactionType != "OLD_DEBT"
    return d.copy(
      paymentType = if (isDeliverySale) "CASH" else d.paymentType,
      amountReceived = if (isDeliverySale) d.totalValue else d.amountReceived,
      creditReceived = true,
      creditReceivedDate = settleDate,
      creditReceivedTime = settleTime,
      creditReceivedManually = true,
      usedInCalcId = calcId,
      syncPending = true,
      updatedAt = now,
    )
  }

  /** A Rep Sales tab row in the cycle: credit sales become received; collections keep their state; both carry the settlement stamp. */
  fun markRepSaleReconciled(r: SaleTransactionEntity, calcId: String, settleDate: String, settleTime: String, now: Long): SaleTransactionEntity {
    val markPaid = isRepCreditSale(r)
    return r.copy(
      usedInCalcId = calcId,
      creditReceived = if (markPaid) true else r.creditReceived,
      creditReceivedDate = if (markPaid) settleDate else r.creditReceivedDate,
      creditReceivedTime = if (markPaid) settleTime else r.creditReceivedTime,
      creditReceivedManually = if (markPaid) true else r.creditReceivedManually,
      syncPending = true,
      updatedAt = now,
    )
  }

  /** A rep return covered by a settlement carries the link on the row. */
  fun stampReturnReconciled(r: SaleTransactionEntity, calcId: String, now: Long): SaleTransactionEntity =
    r.copy(usedInCalcId = calcId, syncPending = true, updatedAt = now)

  data class AlignmentLine(
    val settlementId: String,
    val repName: String,
    val deliveries: Int,
    val deliveryKg: Double,
    val returns: Int,
    val returnKg: Double,
    val repCreditSales: Int,
    val collections: Int,
  )

  data class SettlementAlignmentPlan(
    val updatedSales: List<SaleTransactionEntity>,
    val updatedSettlements: List<CalculatorSettlementEntity>,
    val lines: List<AlignmentLine>,
  ) {
    val isEmpty: Boolean get() = updatedSales.isEmpty() && updatedSettlements.isEmpty()
  }

  /**
   * Re-applies every live settlement's From–To period to the records it should have marked: the rep's credit
   * deliveries (Sales tab), rep returns (Sales tab), and the rep's credit sales and collections (Rep Sales tab) that
   * fall inside the period and are not claimed by another settlement. Oldest settlement first, so each period claims
   * its own rows. Nothing is changed for rows that are already marked by that settlement.
   */
  fun planSettlementAlignment(
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    now: Long,
  ): SettlementAlignmentPlan {
    var work = sales.associateBy { it.id }
    val workSettlements = settlements.associateBy { it.id }.toMutableMap()
    val changedSales = linkedMapOf<String, SaleTransactionEntity>()
    val changedSettlements = linkedMapOf<String, CalculatorSettlementEntity>()
    val lines = mutableListOf<AlignmentLine>()

    settlements.filter { !it.isDeleted && it.repName.isNotBlank() }
      .sortedWith(compareBy({ it.dateEpoch }, { it.createdAt }))
      .forEach { original ->
        val cur = workSettlements[original.id] ?: return@forEach
        val settleDate = cur.dateStr.ifBlank { SarimFormat.dateInput(cur.dateEpoch) }
        val settleTime = SarimFormat.formatTime(now)

        // Step 1: anything this settlement already links or stamps but that still shows unpaid credit was never
        // marked (lost marking). It is settled by this settlement, wherever its date falls.
        val linkedIds = (JsonCodecs.decodeStrings(cur.linkedSalesIdsJson) + JsonCodecs.decodeStrings(cur.linkedRepSalesIdsJson)).toSet()
        val lostMarking = work.values.filter { s ->
          !s.isDeleted && !s.creditReceived && s.mode == "SALE" && s.paymentType == "CREDIT" &&
            s.transactionType != "OLD_DEBT" && (s.id in linkedIds || s.usedInCalcId == cur.id)
        }
        val lostDeliveries = lostMarking.filter { !it.isRepSale }
          .map { markDeliveryReconciled(it, cur.id, settleDate, settleTime, now) }
        val lostRepSales = lostMarking.filter { it.isRepSale }
          .map { markRepSaleReconciled(it, cur.id, settleDate, settleTime, now) }
        work = work + (lostDeliveries + lostRepSales).associateBy { it.id }

        // Step 2: everything else inside the From–To period that no other settlement claims.
        val cycle = getCalcCycleSelection(
          repName = cur.repName,
          sales = work.values.toList(),
          settlements = workSettlements.values.toList(),
          manualFromEpoch = cur.fromDateEpoch,
          toEpoch = cur.toDateEpoch,
          excludeCalcId = cur.id,
        )

        val newDeliveries = lostDeliveries + cycle.selectedDeliveries.filter { !(it.usedInCalcId == cur.id && it.creditReceived) }
          .map { markDeliveryReconciled(it, cur.id, settleDate, settleTime, now) }
        val newReturns = cycle.pendingReturns.filter { it.usedInCalcId != cur.id }
          .map { stampReturnReconciled(it, cur.id, now) }
        val newRepSales = lostRepSales + cycle.pendingRepSales.filter { r ->
          r.usedInCalcId != cur.id || (isRepCreditSale(r) && !r.creditReceived)
        }.map { markRepSaleReconciled(it, cur.id, settleDate, settleTime, now) }

        val touched = (newDeliveries + newReturns + newRepSales).associateBy { it.id }.values.toList()
        if (touched.isEmpty()) return@forEach
        touched.forEach { changedSales[it.id] = it }
        work = work + touched.associateBy { it.id }

        fun union(json: String, add: List<SaleTransactionEntity>): String =
          JsonCodecs.encodeStrings((JsonCodecs.decodeStrings(json) + add.map { it.id }).distinct())
        val updated = cur.copy(
          linkedSalesIdsJson = union(cur.linkedSalesIdsJson, newDeliveries),
          linkedRepSalesIdsJson = union(cur.linkedRepSalesIdsJson, newRepSales),
          linkedRepReturnIdsJson = union(cur.linkedRepReturnIdsJson, newReturns),
          syncPending = true,
          updatedAt = now,
        )
        workSettlements[cur.id] = updated
        changedSettlements[cur.id] = updated
        lines += AlignmentLine(
          settlementId = cur.id,
          repName = cur.repName,
          deliveries = newDeliveries.size,
          deliveryKg = round2(newDeliveries.sumOf { it.quantityKg }),
          returns = newReturns.size,
          returnKg = round2(newReturns.sumOf { it.returnedQtyKg + it.expiredQtyKg }),
          repCreditSales = newRepSales.count { isRepCreditSale(it) },
          collections = newRepSales.count { !isRepCreditSale(it) },
        )
      }
    return SettlementAlignmentPlan(changedSales.values.toList(), changedSettlements.values.toList(), lines)
  }

  data class CalcCycleSelection(
    val effectiveFromEpoch: Long,
    val effectiveToEpoch: Long,
    val selectedDeliveries: List<SaleTransactionEntity>,
    val pendingReturns: List<SaleTransactionEntity>,
    val coveredReturnIds: List<String>,
    val pendingRepSales: List<SaleTransactionEntity>,
    val totalSoldKg: Double,
    val returnedKg: Double,
    val expiredKg: Double,
    val creditSalesQty: Double,
    val recoveredCredit: Double,
    val totalCost: Double,
    val avgUnitPrice: Double,
  )

  fun getCalcCycleSelection(
    repName: String,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    manualFromEpoch: Long?,
    toEpoch: Long,
    fallbackUnitPrice: Double = 400.0,
    excludeCalcId: String? = null,
  ): CalcCycleSelection {
    val pendingDeliveries = getPendingRepDeliveries(repName, sales, settlements, excludeCalcId)
    val toDateStr = SarimFormat.dateInput(toEpoch)
    fun saleDayStr(s: SaleTransactionEntity): String = s.dateStr.ifBlank { SarimFormat.dateInput(s.dateEpoch) }
    val earliestPending = pendingDeliveries
      .filter { saleDayStr(it) <= toDateStr }
      .minByOrNull { saleDayStr(it) }
    val effectiveFrom = when {
      manualFromEpoch != null -> minOf(SarimFormat.startOfDay(manualFromEpoch), SarimFormat.startOfDay(toEpoch))
      earliestPending != null -> SarimFormat.startOfDay(earliestPending.dateEpoch)
      else -> SarimFormat.startOfDay(toEpoch)
    }
    val fromDateStr = minOf(SarimFormat.dateInput(effectiveFrom), toDateStr)

    val deliveriesInWindow = pendingDeliveries.filter { saleDayStr(it) in fromDateStr..toDateStr }
    val allPendingReturns = getPendingRepReturns(repName, sales, settlements, toDateStr, excludeCalcId)
    val pendingReturns = if (manualFromEpoch != null) {
      allPendingReturns.filter { saleDayStr(it) in fromDateStr..toDateStr }
    } else {
      allPendingReturns
    }

    val takenRepSales = reconciledRepSalesIds(settlements, excludeCalcId)
    val ownRepIds = excludeCalcId?.let { id ->
      settlements.firstOrNull { !it.isDeleted && it.id == id }
        ?.let { JsonCodecs.decodeStrings(it.linkedRepSalesIdsJson).toSet() }
    }.orEmpty()
    val pendingRepSales = sales.filter { s ->
      !s.isDeleted &&
        s.isRepSale &&
        isCalcLinkableRepSale(s) &&
        s.repName.equals(repName, ignoreCase = true) &&
        (
          (
            s.id !in takenRepSales &&
              isCalcLinkFree(s.usedInCalcId, excludeCalcId, settlements) &&
              ((s.mode == "SALE" && s.transactionType != "OLD_DEBT" && s.paymentType == "CREDIT") || s.mode == "COLLECTION" || s.isCollection) &&
              saleDayStr(s) in fromDateStr..toDateStr
            ) || s.id in ownRepIds
          )
    }

    val totalSoldKg = round2(deliveriesInWindow.sumOf { it.quantityKg })
    val totalDelivValue = deliveriesInWindow.sumOf { it.totalValue }
    val totalCost = round2(deliveriesInWindow.sumOf { it.totalCost })
    val avgPrice = if (totalSoldKg > 0.0001 && totalDelivValue > 0.0) round2(totalDelivValue / totalSoldKg) else fallbackUnitPrice
    val returnedKg = round2(pendingReturns.sumOf { it.returnedQtyKg })
    val expiredKg = round2(pendingReturns.sumOf { it.expiredQtyKg })
    val creditSalesQty = round2(pendingRepSales.filter { it.mode == "SALE" && it.paymentType == "CREDIT" }.sumOf { it.quantityKg })
    // Recovered cash is the collection's totalValue.
    val recoveredCredit = round2(
      pendingRepSales.filter { it.mode == "COLLECTION" || it.isCollection }
        .sumOf { s -> s.collectedAmount.takeIf { it > 0.0 } ?: s.amountReceived.takeIf { it > 0.0 } ?: s.totalValue }
    )
    val coveredReturnIds = pickReturnsCovered(pendingReturns, returnedKg, expiredKg).map { it.id }

    return CalcCycleSelection(
      effectiveFromEpoch = effectiveFrom,
      effectiveToEpoch = toEpoch,
      selectedDeliveries = deliveriesInWindow,
      pendingReturns = pendingReturns,
      coveredReturnIds = coveredReturnIds,
      pendingRepSales = pendingRepSales,
      totalSoldKg = totalSoldKg,
      returnedKg = returnedKg,
      expiredKg = expiredKg,
      creditSalesQty = creditSalesQty,
      recoveredCredit = recoveredCredit,
      totalCost = totalCost,
      avgUnitPrice = avgPrice,
    )
  }

  /** Plans how much supplier credit a payment consumes. */
  fun planSupplierCreditConsumption(
    neededAmount: Double,
    entityInPayments: List<PaymentTransactionEntity>,
  ): List<JsonCodecs.ConsumedCreditItem> {
    var rem = round2(neededAmount.coerceAtLeast(0.0))
    if (rem <= 0.001) return emptyList()
    val candidates = entityInPayments
      .filter { !it.isDeleted && it.type == "PAYMENT_IN" && it.supplierCreditAmount > 0.001 }
      .sortedWith(compareBy<PaymentTransactionEntity> { it.dateEpoch }.thenBy { it.createdAt })
    val consumed = mutableListOf<JsonCodecs.ConsumedCreditItem>()
    for (p in candidates) {
      if (rem <= 0.001) break
      val take = round2(minOf(rem, p.supplierCreditAmount))
      if (take > 0.001) {
        consumed += JsonCodecs.ConsumedCreditItem(id = p.id, amount = take)
        rem = round2(rem - take)
      }
    }
    return consumed
  }

  // =====================================================================
  // Daily Ledger <-> Sales / Payments / Calculator Bidirectional Links
  // =====================================================================

  fun isTabOwnedLedgerRow(entry: DailyLedgerEntity): Boolean {
    val src = entry.sourceType.trim().uppercase()
    if (src in setOf("SALE", "PAYMENT", "CALCULATOR")) return true
    val link = JsonCodecs.decodeLedgerLink(entry.linkJson) ?: return false
    val kind = link["kind"]?.toString()?.trim()?.lowercase().orEmpty()
    // Tab-owned mirror links have sourceType SALE/PAYMENT/CALCULATOR; manual ledger->tab links have kind "entity"/"customer"/"expense".
    return kind.isEmpty() && (link.containsKey("saleId") || link.containsKey("calcId") || link.containsKey("txId"))
  }

  fun tabEntryNotice(entry: DailyLedgerEntity): String {
    val tabName = when (entry.sourceType.trim().uppercase()) {
      "SALE" -> "Sales"
      "PAYMENT" -> "Payments"
      "CALCULATOR" -> "Calculator"
      else -> {
        val link = JsonCodecs.decodeLedgerLink(entry.linkJson).orEmpty()
        when {
          link.containsKey("calcId") -> "Calculator"
          link.containsKey("txId") -> "Payments"
          else -> "Sales"
        }
      }
    }
    return "This entry comes from the $tabName tab. Edit or delete it there and the Daily Ledger updates automatically."
  }

  sealed interface LedgerLinkTarget {
    data object None : LedgerLinkTarget
    data class EntityTarget(val entity: PaymentEntityRecord) : LedgerLinkTarget
    data class CustomerTarget(val name: String, val customer: CustomerEntity?) : LedgerLinkTarget
    data class ExpenseTarget(val name: String, val expenseEntity: PaymentEntityRecord?) : LedgerLinkTarget
    data class AmbiguousTarget(
      val entity: PaymentEntityRecord,
      val customerName: String,
      val customer: CustomerEntity?,
    ) : LedgerLinkTarget
  }

  fun resolveLedgerTarget(
    type: String,
    scope: String,
    party: String,
    category: String,
    entities: List<PaymentEntityRecord>,
    customers: List<CustomerEntity>,
    sales: List<SaleTransactionEntity>,
    overrideChoice: String? = null, // null | "NONE" | "ENTITY" | "CUSTOMER" | "EXPENSE"
  ): LedgerLinkTarget {
    if (type.equals("TRANSFER", ignoreCase = true)) return LedgerLinkTarget.None
    if (overrideChoice.equals("NONE", ignoreCase = true)) return LedgerLinkTarget.None

    val cleanParty = party.trim()
    val cleanCat = category.trim()
    val cleanScope = scope.trim()
    if (type.equals("OUT", ignoreCase = true) &&
      (cleanScope.equals("Home", ignoreCase = true) || cleanScope.equals("Personal", ignoreCase = true))
    ) {
      return LedgerLinkTarget.None
    }

    val matchedEntity = if (cleanParty.isNotBlank()) {
      entities.firstOrNull { !it.isDeleted && it.name.equals(cleanParty, ignoreCase = true) }
    } else null

    val matchedCustomer = if (cleanParty.isNotBlank()) {
      customers.firstOrNull { !it.isDeleted && !it.isRepCustomer && it.name.equals(cleanParty, ignoreCase = true) }
    } else null

    val partyInDirectSales = cleanParty.isNotBlank() && sales.any {
      !it.isDeleted && !it.isRepSale && it.customerName.equals(cleanParty, ignoreCase = true)
    }
    val hasCustomerMatch = matchedCustomer != null || partyInDirectSales
    val effectiveCustName = matchedCustomer?.name ?: cleanParty

    when (overrideChoice?.uppercase()) {
      "ENTITY" -> {
        if (matchedEntity != null) return LedgerLinkTarget.EntityTarget(matchedEntity)
      }
      "CUSTOMER" -> {
        if (cleanParty.isNotBlank()) return LedgerLinkTarget.CustomerTarget(effectiveCustName, matchedCustomer)
      }
      "EXPENSE" -> {
        val expName = cleanParty.ifBlank { cleanCat.ifBlank { "General Expense" } }
        val expEnt = matchedEntity?.takeIf { it.isExpenseEntity }
        return LedgerLinkTarget.ExpenseTarget(expName, expEnt)
      }
    }

    if (matchedEntity != null && matchedEntity.isExpenseEntity && type.equals("OUT", ignoreCase = true)) {
      return LedgerLinkTarget.ExpenseTarget(matchedEntity.name, matchedEntity)
    }
    if (matchedEntity != null && hasCustomerMatch) {
      return LedgerLinkTarget.AmbiguousTarget(matchedEntity, effectiveCustName, matchedCustomer)
    }
    if (matchedEntity != null) {
      return LedgerLinkTarget.EntityTarget(matchedEntity)
    }
    if (hasCustomerMatch) {
      return LedgerLinkTarget.CustomerTarget(effectiveCustName, matchedCustomer)
    }

    if (type.equals("OUT", ignoreCase = true)) {
      val nonExpenseCats = setOf("Transfer", "Supplier Payment", "Home / Personal")
      if (cleanCat.isNotBlank() && nonExpenseCats.none { it.equals(cleanCat, ignoreCase = true) } &&
        (cleanScope.equals("Business", ignoreCase = true) || cleanScope.isBlank()) &&
        (cleanParty.isNotBlank() || !cleanCat.equals("General Expense", ignoreCase = true))
      ) {
        return LedgerLinkTarget.ExpenseTarget(cleanParty.ifBlank { cleanCat }, null)
      }
    }
    return LedgerLinkTarget.None
  }

  // =====================================================================
  // Reference / Delete / Edit Guards (Store, Formula, Batch, Lot, Sale)
  // =====================================================================

  data class StoreUsage(
    val prodCount: Int = 0,
    val batchCount: Int = 0,
    val saleCount: Int = 0,
    val returnCount: Int = 0,
    val transferCount: Int = 0,
    val settlementCount: Int = 0,
  ) {
    val totalCount: Int get() = prodCount + batchCount + saleCount + returnCount + transferCount + settlementCount
    fun blockMessage(storeName: String): String? {
      if (totalCount == 0) return null
      fun pl(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
      val parts = buildList {
        if (prodCount > 0) add(pl(prodCount, "production entry", "production entries"))
        if (batchCount > 0) add(pl(batchCount, "factory batch", "factory batches"))
        if (saleCount > 0) add(pl(saleCount, "sale", "sales"))
        if (returnCount > 0) add(pl(returnCount, "return", "returns"))
        if (transferCount > 0) add(pl(transferCount, "stock transfer", "stock transfers"))
        if (settlementCount > 0) add(pl(settlementCount, "calculator settlement", "calculator settlements"))
      }
      return "\"$storeName\" still has ${parts.joinToString(", ")}. Delete or move those records first, so no stock is left without a store."
    }
  }

  fun storeUsage(
    storeKey: String,
    production: List<ProductionEntryEntity>,
    factoryBatches: List<FactoryBatchEntity>,
    sales: List<SaleTransactionEntity>,
    returns: List<ReturnLogEntity>,
    stockTransfers: List<StockTransferEntity>,
    settlements: List<CalculatorSettlementEntity> = emptyList(),
  ): StoreUsage {
    val clean = storeKey.trim()
    if (clean.isBlank()) return StoreUsage()
    return StoreUsage(
      prodCount = production.count { !it.isDeleted && it.storeKey.equals(clean, ignoreCase = true) },
      batchCount = factoryBatches.count { !it.isDeleted && it.store.equals(clean, ignoreCase = true) },
      saleCount = sales.count { !it.isDeleted && it.storeKey.equals(clean, ignoreCase = true) },
      returnCount = returns.count { !it.isDeleted && it.store.equals(clean, ignoreCase = true) },
      transferCount = stockTransfers.count {
        !it.isDeleted && (it.fromStoreKey.equals(clean, ignoreCase = true) || it.toStoreKey.equals(clean, ignoreCase = true))
      },
      settlementCount = settlements.count { !it.isDeleted && it.returnStoreKey.equals(clean, ignoreCase = true) },
    )
  }

  fun formulaUsers(
    formulaId: String,
    stores: List<StoreEntity>,
    formulas: List<FormulaEntity>,
  ): Pair<List<String>, List<String>> {
    val usedByStores = stores
      .filter { !it.isDeleted && it.formulaId == formulaId }
      .map { it.name.ifBlank { it.storeKey } }
    val usedByFormulas = formulas
      .filter { f ->
        !f.isDeleted && f.id != formulaId &&
          JsonCodecs.decodeIngredients(f.ingredientsJson).any {
            it.refType.equals("FORMULA", ignoreCase = true) && it.refId == formulaId
          }
      }
      .map { it.name }
    return usedByStores to usedByFormulas
  }

  fun getFormulaDeleteBlockReason(
    formula: FormulaEntity,
    stores: List<StoreEntity>,
    formulas: List<FormulaEntity>,
  ): String? {
    val (usedByStores, usedByFormulas) = formulaUsers(formula.id, stores, formulas)
    if (usedByStores.isNotEmpty()) {
      return "Cannot delete formula ${formula.name}: used by store(s) ${usedByStores.joinToString(", ")}."
    }
    if (usedByFormulas.isNotEmpty()) {
      return "Cannot delete formula ${formula.name}: referenced by formula(s) ${usedByFormulas.joinToString(", ")}."
    }
    if (formula.unitsAvailable > 0.0005) {
      return "Cannot delete formula ${formula.name}: ${round2(formula.unitsAvailable)} produced units remain available."
    }
    return null
  }

  /**
   * FIFO consumption of produced batch units by Production entries.
   */
  fun usedUnitsByBatch(
    factoryBatches: List<FactoryBatchEntity>,
    production: List<ProductionEntryEntity>,
  ): Map<String, Double> {
    val remainingUsedByFormula = linkedMapOf<String, Double>()
    production.filter { !it.isDeleted && !it.isReturn && it.formulaId.isNotBlank() && it.formulaUnitsUsed > 0.0 }
      .forEach { p ->
        remainingUsedByFormula[p.formulaId] = (remainingUsedByFormula[p.formulaId] ?: 0.0) + p.formulaUnitsUsed
      }
    val map = linkedMapOf<String, Double>()
    factoryBatches.filter { !it.isDeleted }
      .sortedWith(compareBy<FactoryBatchEntity> { it.dateEpoch }.thenBy { it.createdAt })
      .forEach { batch ->
        val poolLeft = remainingUsedByFormula[batch.formulaId] ?: 0.0
        val taken = minOf(batch.unitsProduced.coerceAtLeast(0.0), poolLeft.coerceAtLeast(0.0))
        map[batch.id] = round2(taken)
        remainingUsedByFormula[batch.formulaId] = (poolLeft - taken).coerceAtLeast(0.0)
      }
    return map
  }

  /** Per-formula produced / consumed / available plus the unit cost history. */
  data class UnitPool(
    val produced: Double = 0.0,
    val consumed: Double = 0.0,
    val costHistory: List<Triple<String, Double, Double>> = emptyList(), // dateStr, costPerUnit, units
  ) {
    val available: Double get() = maxOf(0.0, produced - consumed)
  }

  fun computeUnitPools(
    factoryBatches: List<FactoryBatchEntity>,
    production: List<ProductionEntryEntity>,
  ): Map<String, UnitPool> {
    val pools = linkedMapOf<String, UnitPool>()
    factoryBatches.filter { !it.isDeleted && it.unitsProduced > 0.0 && it.formulaId.isNotBlank() }.forEach { b ->
      val cur = pools[b.formulaId] ?: UnitPool()
      pools[b.formulaId] = cur.copy(
        produced = cur.produced + b.unitsProduced,
        costHistory = if (b.totalCost > 0.0) cur.costHistory + Triple(b.dateStr, b.totalCost / b.unitsProduced, b.unitsProduced) else cur.costHistory,
      )
    }
    production.filter { !it.isDeleted && !it.isReturn && it.formulaId.isNotBlank() && it.formulaUnitsUsed != 0.0 }.forEach { e ->
      val cur = pools[e.formulaId] ?: UnitPool()
      pools[e.formulaId] = cur.copy(consumed = cur.consumed + e.formulaUnitsUsed)
    }
    return pools
  }

  /** Any unit of this batch already consumed by production blocks edit / update / delete. */
  fun getFactoryBatchUsedBlockReason(
    batch: FactoryBatchEntity,
    factoryBatches: List<FactoryBatchEntity>,
    production: List<ProductionEntryEntity>,
    action: String,
  ): String? {
    val used = usedUnitsByBatch(factoryBatches, production)[batch.id] ?: 0.0
    if (used <= 0.0005) return null
    return "Cannot $action: ${fmtNum(used)} of this batch's ${fmtNum(batch.unitsProduced)} units are already used in production entries. Delete or reduce those production entries first."
  }

  /** Only the used-units rule applies when starting an edit. */
  fun getFactoryBatchEditBlockReason(
    batch: FactoryBatchEntity,
    factoryBatches: List<FactoryBatchEntity>,
    production: List<ProductionEntryEntity>,
  ): String? = getFactoryBatchUsedBlockReason(batch, factoryBatches, production, "edit")

  /** Used-units rule first, then the formula's remaining pool must still cover the batch. */
  fun getFactoryBatchDeleteBlockReason(
    batch: FactoryBatchEntity,
    formula: FormulaEntity?,
    factoryBatches: List<FactoryBatchEntity>,
    production: List<ProductionEntryEntity>,
  ): String? {
    getFactoryBatchUsedBlockReason(batch, factoryBatches, production, "delete")?.let { return it }
    if (formula != null && formula.unitsAvailable + 1e-9 < batch.unitsProduced) {
      val short = batch.unitsProduced - formula.unitsAvailable
      return "Cannot delete: ${fmtNum(short)} unit${if (short == 1.0) "" else "s"} of this batch already used in manufacturing entries. Delete those first."
    }
    return null
  }

  /** Factory save: one shortage gets the detailed line, several get a bulleted list. */
  fun factoryShortageMessage(shortages: List<Triple<String, Double, Double>>): String? = when {
    shortages.isEmpty() -> null
    shortages.size == 1 -> shortages[0].let { (n, have, need) ->
      "Insufficient \"$n\" in inventory! Available: ${fmtNum(have)} kg, Required: ${fmtNum(need)} kg. Shortage: ${fmtNum(need - have)} kg"
    }
    else -> "Insufficient inventory for ${shortages.size} materials:\n" + shortages.joinToString("\n") { (n, have, need) ->
      " \u2022 $n: ${fmtNum(have)} kg available, ${fmtNum(need)} kg required (short ${fmtNum(need - have)} kg)"
    }
  }

  /** Up to 2 decimals, trailing zeros dropped. */
  fun fmtNum(v: Double): String = com.example.platform.SarimNumberFormat.plainDecimal(round2(v), 2)

  fun getPurchaseLotDeleteBlockReason(
    lot: RawMaterialPurchaseEntity,
    material: RawMaterialEntity?,
  ): String? {
    if (material != null && !material.isDeleted && material.stockKg + 1e-6 < lot.totalKg) {
      val usedKg = round2((lot.totalKg - material.stockKg).coerceAtLeast(0.0))
      return "Cannot delete purchase lot: $usedKg kg from ${material.name} has already been consumed."
    }
    return null
  }

  /** @param ignoreChildren true when the linked collections are being deleted together with the sale (customer delete). */
  fun getSaleBlockReason(
    sale: SaleTransactionEntity,
    settlements: List<CalculatorSettlementEntity>,
    ignoreChildren: Boolean = false,
  ): String? {
    if (!isCalcLinkFree(sale.usedInCalcId, null, settlements)) {
      return "This transaction is reconciled in a Calculator settlement (${sale.usedInCalcId}). Delete or update that settlement first."
    }
    if (!sale.isRepSale && sale.id in reconciledAdminSalesIds(settlements)) {
      return "This sale is reconciled in the Calculator. Delete the Calculator settlement first."
    }
    if (sale.isRepSale && sale.id in reconciledRepSalesIds(settlements)) {
      return "This Rep sale is reconciled in the Calculator. Delete the Calculator settlement first."
    }
    if (sale.isRepReturn && sale.id in reconciledRepReturnIds(settlements)) {
      return "This return is already reconciled in the Calculator. Delete the Calculator settlement first."
    }
    val transferHolder = settlements.firstOrNull { !it.isDeleted && it.transferSaleId == sale.id }
    if (transferHolder != null) {
      return "This rep transfer belongs to a Calculator settlement for ${transferHolder.repName}. Delete that settlement first."
    }
    val isCreditOrOldDebt = sale.mode == "OLD_DEBT" || sale.transactionType == "OLD_DEBT" ||
      (sale.mode == "SALE" && sale.paymentType == "CREDIT")
    if (isCreditOrOldDebt && !ignoreChildren &&
      (JsonCodecs.decodeCollectionAllocs(sale.collectionAllocsJson).isNotEmpty() || sale.partialPaymentReceived > 0.01)
    ) {
      return "This credit sale already has collection payments applied. Delete the linked collection entries first."
    }
    return null
  }

  // ---- Link guards -------------------------------------------------------------

  /** An opening balance cannot be set below what was already collected against it. */
  fun getOldDebtEditIssue(newAmount: Double, collected: Double): String? =
    if (collected > 0.0 && newAmount + 0.01 < collected) {
      "${round2(collected)} has already been collected against this old balance, so it cannot be set below that. Delete those payment records first."
    } else null

  /**
   * A deleted collection can only be
   * recovered while every credit sale / opening balance it paid still exists, is still unpaid, and still has room.
   * [pendingSaleIds] are sales restored in the same batch (restored first, so they count as present).
   */
  fun getCollectionReapplyIssue(
    collection: SaleTransactionEntity,
    sales: List<SaleTransactionEntity>,
    pendingSaleIds: Set<String> = emptySet(),
  ): String? {
    val byId = sales.associateBy { it.id }
    JsonCodecs.decodeAllocations(collection.allocationsJson).forEach { a ->
      if (a.saleId in pendingSaleIds) return@forEach
      val parent = byId[a.saleId]?.takeIf { !it.isDeleted }
        ?: return "A sale this collection paid is no longer in your records. Recover that sale first, then recover the collection."
      if (parent.creditReceived) {
        return "A sale this collection paid has since been settled another way, so the collection cannot be recovered."
      }
      val next = round2(parent.partialPaymentReceived + a.amount)
      if (next > parent.totalValue + 0.01) {
        return "Recovering this payment would put $next against a sale worth ${round2(parent.totalValue)}. The sale was changed after the payment was deleted."
      }
    }
    return null
  }

  /** Only credit sales and opening balances can be marked paid / unpaid. */
  fun isSettleableSale(sale: SaleTransactionEntity): Boolean =
    sale.mode == "OLD_DEBT" || sale.transactionType == "OLD_DEBT" || (sale.mode == "SALE" && sale.paymentType == "CREDIT")

  /** Stock-overdraw guard. */
  fun getStockOverdrawIssue(label: String, qty: Double, availableNow: Double): String? {
    if (qty <= 0.0) return null
    if (availableNow - qty < -0.0001) {
      return "Recovering this would use ${round2(qty)} kg of $label stock but only ${round2(availableNow.coerceAtLeast(0.0))} kg is available on that date. Recover or add the stock first."
    }
    return null
  }

  /** Re-attach guard: a deleted part-payment can only return to a live credit sale with room for it. */
  fun getChildReattachIssue(child: SaleTransactionEntity, parent: SaleTransactionEntity?): String? {
    if (child.relatedSaleId.isNullOrBlank() || !(child.mode == "COLLECTION" || child.isCollection)) return null
    if (parent == null || parent.isDeleted) {
      return "The credit sale this payment belongs to is not in your records. Recover that sale first, then recover the payment."
    }
    val isCredit = parent.mode == "OLD_DEBT" || parent.transactionType == "OLD_DEBT" || (parent.mode == "SALE" && parent.paymentType == "CREDIT")
    if (!isCredit) return "The sale this payment belongs to is no longer a credit sale."
    val next = round2(parent.partialPaymentReceived + child.totalValue)
    if (parent.totalValue > 0.0 && next > parent.totalValue + 0.01) {
      return "Recovering this payment would put $next against a sale worth ${round2(parent.totalValue)}. The sale was changed after the payment was deleted."
    }
    return null
  }

  /** Cash-shortfall guard. */
  fun getCashShortIssue(need: Double, available: Double, what: String): String? {
    if (need <= 0.0 || available - need >= -0.0001) return null
    return "$what would take ${round2(need)} out of cash in hand, but only ${round2(available.coerceAtLeast(0.0))} is available. Record the money in first."
  }

  /** Money a restored payment takes out of cash (non-payable OUT / expense, not merged). */
  fun getRestoreCashNeed(tx: PaymentTransactionEntity): Double =
    if (!tx.isMerged && !tx.isPayable && !tx.isMaterialSale && (tx.type == "PAYMENT_OUT" || tx.type == "EXPENSE")) tx.amount.coerceAtLeast(0.0) else 0.0

  /** The supplier credit a payment used must still be there to re-consume. */
  fun getSupplierCreditReconsumeIssue(tx: PaymentTransactionEntity, livePayments: List<PaymentTransactionEntity>): String? {
    val consumed = JsonCodecs.decodeConsumedCredits(tx.consumedCreditsJson)
    if (consumed.isEmpty()) return null
    val byId = livePayments.filter { !it.isDeleted }.associateBy { it.id }
    val short = consumed.count { c ->
      val src = byId[c.id] ?: return@count false
      src.supplierCreditAmount + 0.01 < c.amount
    }
    return if (short > 0) {
      "The supplier credit this payment used has since been consumed by another payment, so recovering it would count that money twice. Delete the newer payment first."
    } else null
  }

  fun getCollectionDeleteBlockReason(
    sale: SaleTransactionEntity,
    rawMaterials: List<RawMaterialEntity>,
    allSales: List<SaleTransactionEntity> = emptyList(),
  ): String? {
    // A collection can be deleted even when newer collections were applied to the same sale(s) afterwards:
    // only this collection's allocation is removed, the newer ones stay and the balances are recomputed.
    if ((sale.mode == "COLLECTION" || sale.isCollection) && sale.expiredQtyKg > 0.0001 && !sale.isRepReturn) {
      val chora = rawMaterials.firstOrNull { !it.isDeleted && it.name.equals("CHORA", ignoreCase = true) }
      val choraStock = chora?.stockKg ?: 0.0
      if (choraStock + 1e-6 < sale.expiredQtyKg) {
        return "Cannot delete collection: ${round2(sale.expiredQtyKg)} kg expired Chora exceeds remaining CHORA stock (${round2(choraStock)} kg)."
      }
    }
    return null
  }

  fun getSaleEditLinkIssue(
    existing: SaleTransactionEntity,
    newMode: String,
    newPaymentType: String,
    newCustomerName: String,
    newTotalValue: Double,
    settlements: List<CalculatorSettlementEntity>,
  ): String? {
    if (!existing.usedInCalcId.isNullOrBlank() ||
      existing.id in reconciledAdminSalesIds(settlements) ||
      existing.id in reconciledRepSalesIds(settlements) ||
      existing.id in reconciledRepReturnIds(settlements) ||
      settlements.any { !it.isDeleted && it.transferSaleId == existing.id }
    ) {
      return "Reconciled Calculator transactions cannot be edited directly. Delete the Calculator settlement first."
    }
    val hasPartialOrAllocs = existing.partialPaymentReceived > 0.01 ||
      JsonCodecs.decodeCollectionAllocs(existing.collectionAllocsJson).isNotEmpty()
    val isCreditOrOldDebt = existing.mode == "OLD_DEBT" || existing.transactionType == "OLD_DEBT" ||
      (existing.mode == "SALE" && existing.paymentType == "CREDIT")
    if (isCreditOrOldDebt && hasPartialOrAllocs) {
      if (!existing.customerName.equals(newCustomerName.trim(), ignoreCase = true)) {
        return "Cannot change customer on a credit sale that already has collections applied."
      }
      if (newMode == "SALE" && newPaymentType.equals("CASH", ignoreCase = true)) {
        return "Cannot convert a credit sale with collections applied to Cash."
      }
      if (newTotalValue + 0.01 < existing.partialPaymentReceived) {
        return "Total sale value cannot be less than already collected amount (${round2(existing.partialPaymentReceived)})."
      }
    }
    if (existing.paymentType == "PARTIAL_PAYMENT" && !existing.relatedSaleId.isNullOrBlank() &&
      abs(newTotalValue - existing.totalValue) > 0.01
    ) {
      return "Partial payment amount cannot be changed directly; delete it and re-enter."
    }
    return null
  }

  /** Reason a calculation cannot be edited, if any (also enforces delete guards). */
  fun getCalcEditBlockReason(
    entry: CalculatorSettlementEntity,
    settlements: List<CalculatorSettlementEntity>,
    sales: List<SaleTransactionEntity>,
    production: List<ProductionEntryEntity>,
    stockTransfers: List<StockTransferEntity>,
    rawMaterials: List<RawMaterialEntity>,
  ): String? {
    if (YearCloseMerge.isMergedId(entry.id) || entry.isMerged) {
      return "Merged opening balance records cannot be modified or deleted."
    }
    val choraStock = rawMaterials.firstOrNull { !it.isDeleted && it.name.equals("CHORA", ignoreCase = true) }?.stockKg ?: 0.0
    if (entry.expiredApplied && entry.expiredKg > 0.0001 && choraStock + 0.0001 < entry.expiredKg) {
      return "Only ${SarimFormat.formatKg(choraStock)} of CHORA is left, but this settlement added ${SarimFormat.formatKg(entry.expiredKg)}. Part of it has already been used, so it cannot be changed."
    }
    val transferSale = entry.transferSaleId?.takeIf { it.isNotBlank() }?.let { tid ->
      sales.firstOrNull { !it.isDeleted && it.id == tid }
    }
    if (transferSale != null && (
        settlements.any { !it.isDeleted && it.id != entry.id && (it.id == transferSale.usedInCalcId || transferSale.id in reconciledAdminSalesIds(listOf(it))) } ||
          transferSale.creditReceived ||
          transferSale.partialPaymentReceived > 0.01 ||
          JsonCodecs.decodeCollectionAllocs(transferSale.collectionAllocsJson).isNotEmpty()
      )
    ) {
      return "${entry.returnRep ?: "The receiving rep"} already has settlements or payments recorded against this transfer. Remove those first."
    }
    if (entry.returnedKg > 0.0001 && !entry.returnType.equals("TRANSFER", true) && entry.returnStoreKey.isNotBlank()) {
      val dateStr = entry.dateStr.ifBlank { SarimFormat.dateInput(entry.dateEpoch) }
      val daySnap = SarimStockCheck.snapshot(
        storeKey = entry.returnStoreKey,
        dateStr = dateStr,
        production = production,
        sales = sales,
        settlements = settlements,
        transfers = stockTransfers,
      )
      if (daySnap.availableKg - entry.returnedKg < -0.001) {
        return "${entry.returnStoreKey} stock on $dateStr was already sold. Changing the ${SarimFormat.formatKg(entry.returnedKg)} return would make stock negative."
      }
      val projected = projectedStoreStockAfterProductionDelete(
        storeKey = entry.returnStoreKey,
        excludingProdId = entry.returnEntryId,
        production = production,
        stockTransfers = stockTransfers,
        settlements = settlements.filter { it.id != entry.id },
        sales = sales,
      )
      if (projected < -0.001) {
        return "Store stock on ${entry.returnStoreKey} was already sold. Removing the ${SarimFormat.formatKg(entry.returnedKg)} return would leave it short by ${SarimFormat.formatKg(abs(projected))}."
      }
    }
    return null
  }

  fun projectedStoreStockAfterProductionDelete(
    storeKey: String,
    excludingProdId: String?,
    production: List<ProductionEntryEntity>,
    stockTransfers: List<StockTransferEntity>,
    settlements: List<CalculatorSettlementEntity>,
    sales: List<SaleTransactionEntity>,
  ): Double {
    val clean = storeKey.trim()
    val produced = production.filter {
      !it.isDeleted && !it.isReturn && it.storeKey.equals(clean, true) && it.id != excludingProdId
    }.sumOf { it.netWeightKg }
    val tIn = stockTransfers.filter { !it.isDeleted && it.toStoreKey.equals(clean, true) }.sumOf { it.quantityKg }
    val tOut = stockTransfers.filter { !it.isDeleted && it.fromStoreKey.equals(clean, true) }.sumOf { it.quantityKg }
    val returned = settlements.filter {
      !it.isDeleted && !it.returnType.equals("TRANSFER", true) && it.returnStoreKey.equals(clean, true)
    }.sumOf { it.returnedKg }
    val sold = sales.filter {
      !it.isDeleted && !it.isRepSale && !it.isRepReturn && !it.isRepTransfer &&
        it.mode == "SALE" && it.storeKey.equals(clean, true)
    }.sumOf { it.quantityKg }
    return round2(produced + tIn + returned - sold - tOut)
  }

  fun getProductionDeleteBlockReason(
    entry: ProductionEntryEntity,
    production: List<ProductionEntryEntity>,
    settlements: List<CalculatorSettlementEntity>,
    stockTransfers: List<StockTransferEntity>,
    sales: List<SaleTransactionEntity>,
  ): String? {
    if (YearCloseMerge.isMergedId(entry.id)) {
      return "Merged opening balance records cannot be deleted."
    }
    if (entry.isReturn) {
      val owner = settlements.firstOrNull { !it.isDeleted && it.returnEntryId == entry.id }
      if (owner != null) {
        return "This return belongs to ${owner.repName}'s Calculator settlement (${owner.dateStr}). Delete that Calculator settlement first."
      }
    }
    if (!entry.isReturn) {
      // Stock is checked per store per day, exactly like the Sales tab: only that day's production, returns and
      // transfers in can cover that day's sales and transfers out.
      val day = entry.dateStr.ifBlank { SarimFormat.dateInput(entry.dateEpoch) }
      val snap = SarimStockCheck.snapshot(
        storeKey = entry.storeKey,
        dateStr = day,
        production = production.filter { it.id != entry.id },
        sales = sales,
        settlements = settlements,
        transfers = stockTransfers,
      )
      if (snap.availableKg < -0.001) {
        return storeDayShortMessage("Cannot delete this production entry:", entry.storeName.ifBlank { entry.storeKey }, day, snap)
      }
    } else if (!entry.returnLogId.isNullOrBlank()) {
      val projected = projectedStoreStockAfterProductionDelete(
        storeKey = entry.storeKey,
        excludingProdId = entry.id,
        production = production,
        stockTransfers = stockTransfers,
        settlements = settlements,
        sales = sales,
      )
      if (projected < -0.001) {
        return "Cannot delete: removing ${SarimFormat.formatKg(entry.netWeightKg)} from ${entry.storeName} stock would leave it short by ${SarimFormat.formatKg(abs(projected))} because that stock was already sold or transferred. Delete those sales first."
      }
    }
    return null
  }

  /** Plain-language "why" for a store-day that would end below zero (shared by every per-day stock guard). */
  fun storeDayShortMessage(prefix: String, storeName: String, day: String, snap: DayStockSnapshot): String =
    "$prefix ${storeName.uppercase()} would be short by ${SarimFormat.formatKg(-snap.availableKg)} on $day. " +
      "That day it has ${SarimFormat.formatKg(snap.totalInKg)} in (production, returns, transfers in) but already " +
      "sold ${SarimFormat.formatKg(snap.soldKg)} and sent out ${SarimFormat.formatKg(snap.transferOutKg)}. " +
      "Stock is checked per store per day, so reduce, move or delete those sales/transfers first (or change their supply date)."

  fun getEntityDeleteBlockReason(
    entity: PaymentEntityRecord,
    allTxs: List<PaymentTransactionEntity>,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    factoryBatches: List<FactoryBatchEntity>,
    productions: List<ProductionEntryEntity>? = null,
  ): String? {
    val linked = allTxs.filter { !it.isDeleted && it.entityId == entity.id }
    if (linked.any { YearCloseMerge.isMergedId(it.id) }) {
      return "This entity has merged opening balance records and cannot be deleted."
    }
    val nonPayableIn = linked.filter { it.type == "PAYMENT_IN" && !it.isPayable }.sumOf { it.amount }
    if (nonPayableIn > 0.01) {
      val cashNow = computeCashInHandBreakdown(sales, settlements, allTxs, factoryBatches, productions = productions).netCash
      if (cashNow >= -0.01 && (cashNow - nonPayableIn) < -0.01) {
        return "Cannot delete entity ${entity.name}: reversing received payments (${SarimFormat.formatRs(nonPayableIn)}) would drop Cash in Hand below zero."
      }
    }
    return null
  }

  fun getPaymentTxDeleteBlockReason(
    tx: PaymentTransactionEntity,
    allTxs: List<PaymentTransactionEntity>,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    factoryBatches: List<FactoryBatchEntity>,
    productions: List<ProductionEntryEntity>? = null,
  ): String? {
    if (YearCloseMerge.isMergedId(tx.id)) {
      return "Merged opening balance records cannot be deleted."
    }
    // A raw material sale row can be deleted from any ledger, exactly like a credit purchase row: the repository
    // reverses the stock and the buyer's receivable together (see SarimRepository.deletePaymentTransaction).
    if (tx.type == "PAYMENT_IN") {
      val consumedByOut = allTxs.any { other ->
        !other.isDeleted && other.type == "PAYMENT_OUT" &&
          JsonCodecs.decodeConsumedCredits(other.consumedCreditsJson).any { it.id == tx.id }
      }
      if (consumedByOut) {
        return "This Payment IN has supplier credit already consumed by a Payment OUT. Delete that Payment OUT first."
      }
      if (!tx.isPayable) {
        val cashNow = computeCashInHandBreakdown(sales, settlements, allTxs, factoryBatches, productions = productions).netCash
        if (cashNow >= -0.01 && (cashNow - tx.amount) < -0.01) {
          return "Deleting this payment (${SarimFormat.formatRs(tx.amount)}) would drop Cash in Hand below zero (${SarimFormat.formatRs(cashNow.coerceAtLeast(0.0))} available)."
        }
      }
    }
    return null
  }

  fun getStockTransferDeleteBlockReason(
    transfer: StockTransferEntity,
    production: List<ProductionEntryEntity>,
    sales: List<SaleTransactionEntity>,
    stockTransfers: List<StockTransferEntity>,
    settlements: List<CalculatorSettlementEntity>,
  ): String? {
    // Per store per day (like the Sales tab): the destination's stock on the transfer day must still cover that
    // day's sales and transfers out once this transfer's quantity is taken away.
    val day = transfer.dateStr.ifBlank { SarimFormat.dateInput(transfer.dateEpoch) }
    val snap = SarimStockCheck.snapshot(
      storeKey = transfer.toStoreKey.trim(),
      dateStr = day,
      production = production,
      sales = sales,
      settlements = settlements,
      transfers = stockTransfers.filter { it.id != transfer.id },
    )
    if (snap.availableKg < -0.001) {
      return storeDayShortMessage("Cannot delete this transfer:", transfer.toStoreName, day, snap)
    }
    return null
  }

  fun getPaymentTransferDeleteBlockReason(
    transfer: PaymentTransferEntity,
    fromEntity: PaymentEntityRecord?,
    toEntity: PaymentEntityRecord?,
  ): String? {
    if (transfer.amount <= 0.0) return "Invalid transfer amount."
    fromEntity?.sizeHintOrUnused()
    toEntity?.sizeHintOrUnused()
    return null
  }

  private fun PaymentEntityRecord.sizeHintOrUnused() = id

  /** Returns (pendingDeliveredKg, alreadyPendingReturnKg, remainingAllowedKg). */
  fun getRepReturnAllowance(
    repName: String,
    excludeId: String?,
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
  ): Triple<Double, Double, Double> {
    val deliveredKg = round2(getPendingRepDeliveries(repName, sales, settlements).sumOf { it.quantityKg })
    val pendingRetKg = round2(
      getPendingRepReturns(repName, sales, settlements)
        .filter { it.id != excludeId }
        .sumOf { it.expiredQtyKg + it.returnedQtyKg }
    )
    val remaining = round2((deliveredKg - pendingRetKg).coerceAtLeast(0.0))
    return Triple(deliveredKg, pendingRetKg, remaining)
  }

  // =====================================================================
  // Cash-in-Hand Breakdown (Matches Payments Cash-in-Hand Tracker & Guard)
  // =====================================================================

  data class CashInHandBreakdown(
    val salesCash: Double,
    val collectionsCash: Double,
    val moneyOutCash: Double,
    val calcCash: Double,
    val paymentInCash: Double,
    val paymentOutCash: Double,
    val expensesCash: Double,
    val factoryAdditionalCost: Double,
    val netCash: Double,
    /** Production entries (excluding returns) in the window. */
    val productionValue: Double = 0.0,
    /** Production-return entries in the window. */
    val returnedStockValue: Double = 0.0,
    /** Sold stock value summed over sales rows in the window. */
    val soldStockValue: Double = 0.0,
  ) {
    /** "Net Production Cash" / stock movement term of the cash formula. */
    val productionStockNet: Double get() = productionValue - soldStockValue + returnedStockValue
  }

  /** Legacy rows only carry `paymentType`; Kotlin also flags cash-flow rows through `mode` / booleans. */
  private fun salePaymentType(s: SaleTransactionEntity): String = when {
    s.isCollection || s.mode == "COLLECTION" -> "COLLECTION"
    s.isMoneyOut || s.mode == "MONEY_OUT" -> "MONEY_OUT"
    else -> s.paymentType
  }

  /** A sale has a rep when `salesRep` is set and not 'NONE'; Kotlin stores "Direct" for direct sales. */
  private fun isRepLinkedSale(s: SaleTransactionEntity): Boolean =
    s.isRepSale || (s.repName.isNotBlank() && !s.repName.equals("Direct", true) && !s.repName.equals("NONE", true))

  /** A merged sale (`isMerged` with a `mergedSummary`) -> (cashSales, unpaidCredit), or null when not a merged sale. */
  private fun mergedSaleAmounts(s: SaleTransactionEntity): Pair<Double, Double>? {
    if (!s.isMerged || s.mergedSummaryJson.isBlank()) return null
    val m = JsonCodecs.decodeLedgerLink(s.mergedSummaryJson) ?: return null
    fun n(k: String) = (m[k] as? Number)?.toDouble() ?: m[k]?.toString()?.toDoubleOrNull() ?: 0.0
    return n("cashSales") to n("unpaidCredit")
  }

  /** Partial (non-full) allocations received against an unpaid credit sale. */
  private fun collectionPartialCash(s: SaleTransactionEntity): Double {
    if (s.creditReceived) return 0.0
    return round2(JsonCodecs.decodeCollectionAllocs(s.collectionAllocsJson).filter { !it.full }.sumOf { it.amount })
  }

  fun computeCashInHandBreakdown(
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    payments: List<PaymentTransactionEntity>,
    factoryBatches: List<FactoryBatchEntity> = emptyList(),
    cutoffEpoch: Long = 0L,
    endEpoch: Long = Long.MAX_VALUE,
    /**
     * Net cash / available cash in hand include production value minus the stock value
     * sold (plus returned stock). Pass the production entries to use that formula; null keeps the
     * cash-flow-only figure.
     */
    productions: List<ProductionEntryEntity>? = null,
    /**
     * Year-close merged operating expenses live in `expenses` (`isMerged = true, category = "operating"`),
     * while live operating expenses live in `payments` (`type = "EXPENSE"`). Pass `expenses` so merged
     * operating expenses are counted once without double-counting live transactions.
     */
    expenses: List<ExpenseRecordEntity> = emptyList(),
  ): CashInHandBreakdown {
    fun inRange(epoch: Long) = epoch >= cutoffEpoch && epoch <= endEpoch
    var productionValue = 0.0
    var returnedStockValue = 0.0
    var soldStockValue = 0.0
    if (productions != null) {
      productions.filter { !it.isDeleted && inRange(it.dateEpoch) }.forEach { p ->
        if (p.isReturn) returnedStockValue += p.totalValue else productionValue += p.totalValue
      }
    }
    productionValue = round2(productionValue)
    returnedStockValue = round2(returnedStockValue)
    // One pass over the sales rows that
    // yields sold-stock value and sales cash together. Collection rows add only the cash left after
    // allocation (their totalValue) minus expired credit; the allocated part already lives on the parent
    // credit sale as partial cash. Using the full collected amount here double counted cash.
    var salesCashRaw = 0.0
    soldStockValue = 0.0
    // Same as above: rep-customer rows would otherwise inflate sold stock value (their collections counted as stock sold).
    sales.filter { !it.isDeleted && !it.isRepSale && inRange(it.dateEpoch) }.forEach { s ->
      val v = s.totalValue
      val pt = salePaymentType(s)
      val repLinked = isRepLinkedSale(s)
      val merged = mergedSaleAmounts(s)
      when {
        merged != null -> {
          salesCashRaw += merged.first
          soldStockValue += merged.first + merged.second
        }
        // An opening balance (old debt) is a receivable carried in from before; it never came out of this stock, so it
        // must not reduce the stock value or the cash derived from it.
        s.mode == "OLD_DEBT" || s.transactionType == "OLD_DEBT" -> Unit
        pt == "CREDIT" && !s.creditReceived -> {
          salesCashRaw += collectionPartialCash(s)
          soldStockValue += v
        }
        repLinked -> soldStockValue += v
        (pt == "CASH" || s.creditReceived) && pt != "COLLECTION" && pt != "PARTIAL_PAYMENT" && pt != "MONEY_OUT" -> {
          salesCashRaw += v
          soldStockValue += v
        }
        pt == "COLLECTION" -> salesCashRaw += v - s.expiredAllocated
        pt == "PARTIAL_PAYMENT" -> salesCashRaw += v
        pt == "MONEY_OUT" -> salesCashRaw -= v
      }
    }
    soldStockValue = round2(soldStockValue)
    if (productions == null) soldStockValue = 0.0
    // Whole "sales cash" lives in salesCash; the two legacy fields stay 0 so callers that sum
    // salesCash + collectionsCash - moneyOutCash still get the full figure.
    val salesCash = round2(salesCashRaw)
    val collectionsCash = 0.0
    val moneyOutCash = 0.0
    val calcCash = round2(settlements.filter { !it.isDeleted && inRange(it.dateEpoch) }.sumOf { it.receivedCash })
    val activePay = payments.filter { !it.isDeleted && inRange(it.dateEpoch) }
    val paymentInCash = round2(activePay.filter { it.type == "PAYMENT_IN" && !it.isPayable }.sumOf { it.amount })
    val paymentOutCash = round2(activePay.filter { it.type == "PAYMENT_OUT" && !it.isMaterialSale }.sumOf { it.amount })
    // Operating expenses only: a payment row's `category` is its expense label (Rent, Equipment, ...),
    // so only the IN/OUT cash-flow categories are excluded, never named operating categories.
    // Non-merged expenses come from `payments`; year-close merged operating totals come from `expenses`.
    val txExpensesCash = activePay
      .filter {
        it.type == "EXPENSE" &&
          !it.isMerged &&
          !com.example.data.backup.YearCloseMerge.isMergedId(it.id) &&
          !it.category.equals("IN", true) &&
          !it.category.equals("OUT", true)
      }
      .sumOf { it.amount }
    val mergedExpensesCash = expenses
      .filter {
        !it.isDeleted &&
          inRange(it.dateEpoch) &&
          (it.isMerged || com.example.data.backup.YearCloseMerge.isMergedId(it.id)) &&
          it.category.equals("operating", true)
      }
      .sumOf { it.amount }
    val expensesCash = round2(txExpensesCash + mergedExpensesCash)
    // Year-close merged factory rows (`entry.isMerged`) are skipped when summing additional cost.
    val factoryAddCost = round2(
      factoryBatches.filter { !it.isDeleted && inRange(it.dateEpoch) && !com.example.data.backup.YearCloseMerge.isMergedId(it.id) }.sumOf { it.additionalCost }
    )
    val net = round2(
      productionValue - soldStockValue + returnedStockValue +
        salesCash + collectionsCash - moneyOutCash + calcCash + paymentInCash - paymentOutCash - expensesCash - factoryAddCost
    )
    return CashInHandBreakdown(
      salesCash = salesCash,
      collectionsCash = collectionsCash,
      moneyOutCash = moneyOutCash,
      calcCash = calcCash,
      paymentInCash = paymentInCash,
      paymentOutCash = paymentOutCash,
      expensesCash = expensesCash,
      factoryAdditionalCost = factoryAddCost,
      netCash = net,
      productionValue = productionValue,
      returnedStockValue = returnedStockValue,
      soldStockValue = soldStockValue,
    )
  }

  /**
   * How much of a new `PAYMENT_OUT` to [entityId]
   * settles pending raw-material supplier payables before counting as a net cash outflow in the guard.
   */
  fun computePaymentOutMaterialOffset(
    entityId: String?,
    amount: Double,
    purchases: List<RawMaterialPurchaseEntity>,
    materials: List<RawMaterialEntity>,
  ): Double {
    val cleanEntityId = entityId?.takeIf { it.isNotBlank() } ?: return 0.0
    if (!amount.isFinite() || amount <= 0.0) return 0.0
    var rem = amount
    var offset = 0.0
    val pendingLots = purchases
      .filter {
        !it.isDeleted &&
          it.supplierId == cleanEntityId &&
          (it.paymentStatus.equals("pending", true) || it.paymentStatus.isBlank()) &&
          it.totalPayable > 0.001
      }
      .sortedWith(compareBy<RawMaterialPurchaseEntity>({ it.dateEpoch }, { it.createdAt }))
    for (lot in pendingLots) {
      if (rem <= 0.001) break
      val take = minOf(rem, lot.totalPayable)
      offset += take
      rem -= take
    }
    if (rem > 0.001) {
      val pendingMats = materials.filter {
        !it.isDeleted &&
          !it.purchasesTracked &&
          it.supplierId == cleanEntityId &&
          (it.paymentStatus.equals("pending", true) || it.paymentStatus.isBlank()) &&
          it.pendingSupplierAmount > 0.001
      }
      for (mat in pendingMats) {
        if (rem <= 0.001) break
        val take = minOf(rem, mat.pendingSupplierAmount)
        offset += take
        rem -= take
      }
    }
    return round2(offset)
  }

  data class PaymentCashBlock(
    val availableCash: Double,
    val requiredCash: Double,
    val isEditExtra: Boolean,
  )

  /**
   * Cash checks:
   * - Edits compare signed cash impact delta (`newSigned - oldSigned`): reducing `PAYMENT_IN` or
   *   increasing `PAYMENT_OUT` / `EXPENSE` must not drop available cash below zero.
   * - New `EXPENSE` / `PAYMENT_OUT` subtracts any pending supplier material offset from required cash.
   */
  fun validatePaymentCashForSave(
    editingOriginal: PaymentTransactionEntity?,
    newType: String,
    newAmount: Double,
    availableCash: Double,
    entityId: String? = null,
    purchases: List<RawMaterialPurchaseEntity> = emptyList(),
    materials: List<RawMaterialEntity> = emptyList(),
  ): PaymentCashBlock? {
    if (!newAmount.isFinite() || newAmount <= 0.0) return null
    if (editingOriginal != null) {
      val oldSigned = if (editingOriginal.type == "PAYMENT_IN") editingOriginal.amount else -editingOriginal.amount
      val newSigned = if (newType == "PAYMENT_IN") newAmount else -newAmount
      val delta = round2(newSigned - oldSigned)
      if (delta < -0.001 && availableCash + delta < -0.01) {
        return PaymentCashBlock(
          availableCash = availableCash.coerceAtLeast(0.0),
          requiredCash = round2(-delta),
          isEditExtra = true,
        )
      }
      return null
    }
    if (newType == "EXPENSE" || newType == "PAYMENT_OUT") {
      val materialOffset = if (newType == "PAYMENT_OUT") {
        computePaymentOutMaterialOffset(entityId, newAmount, purchases, materials)
      } else 0.0
      val netOutflow = round2((newAmount - materialOffset).coerceAtLeast(0.0))
      if (availableCash < netOutflow - 0.01) {
        return PaymentCashBlock(
          availableCash = availableCash.coerceAtLeast(0.0),
          requiredCash = netOutflow,
          isEditExtra = false,
        )
      }
    }
    return null
  }

  /** "TOTAL OUTSTANDING CREDITS" card for one date window. */
  data class OutstandingCredits(
    val salesTabCredits: Double,
    val calculatorCredits: Double,
    val rawCalculatorCredits: Double = calculatorCredits,
  ) {
    val total: Double get() = round2(salesTabCredits + calculatorCredits)
    val rawTotal: Double get() = round2(salesTabCredits + rawCalculatorCredits)
  }

  fun computeOutstandingCredits(
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    cutoffEpoch: Long = 0L,
    endEpoch: Long = Long.MAX_VALUE,
  ): OutstandingCredits {
    fun inRange(epoch: Long) = epoch >= cutoffEpoch && epoch <= endEpoch
    var salesCredits = 0.0
    // Only the `sales` collection is read here; rep customers live in the separate `rep` collection. Android keeps
    // both in one table, so rep-customer rows (isRepSale) must be left out or their collections get ADDED as credit.
    sales.filter { !it.isDeleted && !it.isRepSale && inRange(it.dateEpoch) }.forEach { s ->
      val v = s.totalValue
      val pt = salePaymentType(s)
      val merged = mergedSaleAmounts(s)
      when {
        merged != null -> salesCredits += merged.second
        pt == "CREDIT" && !s.creditReceived -> salesCredits += (v - s.partialPaymentReceived).coerceAtLeast(0.0)
        isRepLinkedSale(s) -> if (!s.creditReceived) salesCredits += (v - s.partialPaymentReceived).coerceAtLeast(0.0)
        (pt == "CASH" || s.creditReceived) && pt != "COLLECTION" && pt != "PARTIAL_PAYMENT" && pt != "MONEY_OUT" -> Unit
        // Goods returned as expired settle debt too, so receivables here match the sum of the customers' balances.
        pt == "COLLECTION" -> salesCredits -= v + s.expiredValue
        pt == "PARTIAL_PAYMENT" -> salesCredits -= v
        pt == "MONEY_OUT" -> salesCredits += v
      }
    }
    // Raw = issued - recovered; net cash: max(0, issued - recovered)
    val rawCalc = settlements.filter { !it.isDeleted && inRange(it.dateEpoch) }
      .sumOf { it.creditIssuedValue - it.recoveredCredit }
    val calc = rawCalc.coerceAtLeast(0.0)
    return OutstandingCredits(
      salesTabCredits = round2(salesCredits),
      calculatorCredits = round2(calc),
      rawCalculatorCredits = round2(rawCalc),
    )
  }

  // =====================================================================
  // Link Audit & Repair
  // =====================================================================

  data class LinkIssue(
    val id: String,
    val kind: String, // col_unapplied, link_orphan
    val recordId: String,
    val title: String,
    val detail: String,
    val dateEpoch: Long,
    val severity: String, // WARNING, ERROR
  )

  fun auditLinks(
    sales: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity> = emptyList(),
  ): List<LinkIssue> {
    val activeSales = sales.filter { !it.isDeleted }
    val byId = activeSales.associateBy { it.id }
    val issues = mutableListOf<LinkIssue>()
    fun isCreditTarget(s: SaleTransactionEntity): Boolean =
      s.mode == "OLD_DEBT" || s.transactionType == "OLD_DEBT" || (s.mode == "SALE" && s.paymentType == "CREDIT")

    // 1. Check COLLECTION sales for broken or missing parent allocations or un-synced totals
    activeSales.filter { it.mode == "COLLECTION" || it.isCollection }.forEach { col ->
      val allocs = JsonCodecs.decodeAllocations(col.allocationsJson)
      if (allocs.isNotEmpty()) {
        val seenParents = hashSetOf<String>()
        val hasDuplicateOrBad = allocs.any { alloc ->
          !seenParents.add(alloc.saleId) || alloc.amount <= 0.0
        }
        val brokenLink = allocs.any { alloc ->
          val parent = byId[alloc.saleId]
          if (parent == null || !isCreditTarget(parent) ||
            parent.isRepSale != col.isRepSale ||
            !parent.customerName.equals(col.customerName, ignoreCase = true)
          ) true
          else {
            val parentAllocs = JsonCodecs.decodeCollectionAllocs(parent.collectionAllocsJson)
            parentAllocs.none { it.cid == col.id && abs(it.amount - alloc.amount) <= 0.05 }
          }
        }
        val cashCollected = col.collectedAmount.takeIf { it > 0.0 } ?: col.amountReceived
        val totalAlloc = allocs.sumOf { it.amount }
        val cashPaid = minOf(cashCollected, totalAlloc)
        val expectedCashLeft = round2((cashCollected - cashPaid).coerceAtLeast(0.0))
        val cashLeftMismatch = cashCollected > 0.0 && abs(col.totalValue - expectedCashLeft) > 0.05
        if (hasDuplicateOrBad || brokenLink || cashLeftMismatch) {
          issues += LinkIssue(
            id = "col_unapplied_${col.id}",
            kind = "col_unapplied",
            recordId = col.id,
            title = "Collection link mismatch · ${col.customerName}",
            detail = "One or more allocated credit sales are missing or out of sync with this collection.",
            dateEpoch = col.dateEpoch,
            severity = "WARNING",
          )
        }
      }
    }

    // 2. Check CREDIT / OLD_DEBT sales (and stray non-credit links) for orphan collectionAllocs or mismatched partialPaymentReceived
    val liveCollectionsByParent = linkedMapOf<String, Double>()
    activeSales.filter { it.mode == "COLLECTION" || it.isCollection }.forEach { col ->
      JsonCodecs.decodeAllocations(col.allocationsJson).forEach { alloc ->
        if (alloc.saleId in byId && alloc.amount > 0.0) {
          liveCollectionsByParent[alloc.saleId] = round2((liveCollectionsByParent[alloc.saleId] ?: 0.0) + alloc.amount)
        }
      }
    }

    activeSales.forEach { sale ->
      val colAllocs = JsonCodecs.decodeCollectionAllocs(sale.collectionAllocsJson)
      if (!isCreditTarget(sale)) {
        if (colAllocs.isNotEmpty() && sale.mode == "SALE") {
          issues += LinkIssue(
            id = "link_orphan_${sale.id}",
            kind = "link_orphan",
            recordId = sale.id,
            title = "Orphan payment link · ${sale.customerName}",
            detail = "Non-credit sale still holds collection link references.",
            dateEpoch = sale.dateEpoch,
            severity = "ERROR",
          )
        }
        return@forEach
      }
      val hasOrphan = colAllocs.any { ca ->
        val c = byId[ca.cid]
        c == null || !(c.mode == "COLLECTION" || c.isCollection)
      }
      val expectedPartial = if (liveCollectionsByParent.containsKey(sale.id) || colAllocs.isNotEmpty()) {
        liveCollectionsByParent[sale.id] ?: 0.0
      } else {
        sale.partialPaymentReceived
      }
      val partialMismatch = (liveCollectionsByParent.containsKey(sale.id) || colAllocs.isNotEmpty()) &&
        abs(expectedPartial - sale.partialPaymentReceived) > 0.05
      val overPaid = sale.partialPaymentReceived > sale.totalValue + 0.05
      val settledInCalcUnmarked = !sale.usedInCalcId.isNullOrBlank() && !sale.creditReceived
      if (hasOrphan || partialMismatch || overPaid || settledInCalcUnmarked) {
        issues += LinkIssue(
          id = "link_orphan_${sale.id}",
          kind = "link_orphan",
          recordId = sale.id,
          title = "Orphan payment link · ${sale.customerName}",
          detail = "Credit sale references deleted collection(s) or out-of-sync partial payment total.",
          dateEpoch = sale.dateEpoch,
          severity = "ERROR",
        )
      }
    }

    // Ignore unused parameter warning while keeping extension point clean
    settlements.size
    return issues
  }

  data class LinkRepairResult(
    val updatedSales: List<SaleTransactionEntity>,
    val collectionsFixed: Int,
    val parentsFixed: Int,
  )

  /** Cleans stale links only (deleted records dropped, partial totals rebuilt). It never applies collection cash to sales. */
  fun planLinkRepairs(sales: List<SaleTransactionEntity>, now: Long = epochMillis()): LinkRepairResult {
    val active = sales.filter { !it.isDeleted }
    val byId = active.associateBy { it.id }.toMutableMap()
    val updatedIds = linkedSetOf<String>()
    var collectionsFixed = 0
    var parentsFixed = 0

    fun isCreditTarget(p: SaleTransactionEntity): Boolean =
      p.mode == "OLD_DEBT" || p.transactionType == "OLD_DEBT" || (p.mode == "SALE" && p.paymentType == "CREDIT")

    val parentChildMap = linkedMapOf<String, MutableList<JsonCodecs.CollectionAllocItem>>()
    val parentAllocatedSoFar = hashMapOf<String, Double>()

    // First pass: normalize COLLECTION.allocations (remove deleted/non-credit/wrong-customer links, merge duplicates,
    // clamp against reduced parent totalValue, and sync totalValue / collectedAmount / expiredAllocated).
    active.filter { it.mode == "COLLECTION" || it.isCollection }
      .sortedWith(compareBy<SaleTransactionEntity>({ it.dateStr.ifBlank { SarimFormat.dateInput(it.dateEpoch) } }, { it.createdAt }))
      .forEach { col ->
        val origAllocs = JsonCodecs.decodeAllocations(col.allocationsJson)
        val mergedBySale = linkedMapOf<String, Pair<Double, Boolean>>()
        origAllocs.forEach { a ->
          val p = byId[a.saleId]
          if (p != null && isCreditTarget(p) &&
            p.isRepSale == col.isRepSale &&
            p.customerName.equals(col.customerName, ignoreCase = true) &&
            a.amount > 0.004
          ) {
            val prev = mergedBySale[a.saleId]
            val amt = round2((prev?.first ?: 0.0) + a.amount)
            mergedBySale[a.saleId] = amt to ((prev?.second == true) || a.full)
          }
        }
        val validAllocs = mutableListOf<JsonCodecs.AllocationItem>()
        mergedBySale.forEach { (saleId, pair) ->
          val parent = byId[saleId] ?: return@forEach
          val alreadyOnParent = parentAllocatedSoFar[saleId] ?: 0.0
          val cap = (parent.totalValue - alreadyOnParent).coerceAtLeast(0.0)
          val clampedAmt = round2(minOf(pair.first, cap))
          if (clampedAmt > 0.004) {
            val newTotalOnParent = round2(alreadyOnParent + clampedAmt)
            parentAllocatedSoFar[saleId] = newTotalOnParent
            val isFull = pair.second || newTotalOnParent >= parent.totalValue - 0.01
            validAllocs += JsonCodecs.AllocationItem(saleId = saleId, amount = clampedAmt, full = isFull)
            parentChildMap.getOrPut(saleId) { mutableListOf() } +=
              JsonCodecs.CollectionAllocItem(cid = col.id, amount = clampedAmt, full = isFull)
          }
        }
        val origAllocSum = origAllocs.sumOf { it.amount }
        val cashCollected = col.collectedAmount.takeIf { it > 0.0 }
          ?: col.amountReceived.takeIf { it > 0.0 }
          ?: round2(col.totalValue + origAllocSum)
        val totalAlloc = round2(validAllocs.sumOf { it.amount })
        val cashPaid = minOf(cashCollected, totalAlloc)
        val cashLeft = round2((cashCollected - cashPaid).coerceAtLeast(0.0))
        val expAllocated = round2((totalAlloc - cashPaid).coerceAtLeast(0.0))

        val needsColUpdate = validAllocs != origAllocs ||
          abs(col.totalValue - cashLeft) > 0.01 ||
          abs(col.profit - cashLeft) > 0.01 ||
          abs(col.expiredAllocated - expAllocated) > 0.01 ||
          abs(col.collectedAmount - cashCollected) > 0.01
        if (needsColUpdate) {
          val nextCol = col.copy(
            allocationsJson = JsonCodecs.encodeAllocations(validAllocs),
            collectedAmount = cashCollected,
            totalValue = if (validAllocs.isNotEmpty()) cashLeft else cashCollected,
            profit = if (validAllocs.isNotEmpty()) cashLeft else cashCollected,
            expiredAllocated = expAllocated,
            syncPending = true,
            updatedAt = now,
          )
          byId[col.id] = nextCol
          updatedIds += col.id
          collectionsFixed++
        }
      }

    // Second pass: rebuild collectionAllocs, partialPaymentReceived, and creditReceived on Credit / OLD_DEBT sales
    // and clear stray collectionAllocs on non-credit sales.
    active.forEach { sale ->
      val origAllocs = JsonCodecs.decodeCollectionAllocs(sale.collectionAllocsJson)
      if (!isCreditTarget(sale)) {
        if (origAllocs.isNotEmpty() && sale.mode == "SALE") {
          val cleaned = sale.copy(
            collectionAllocsJson = "[]",
            partialPaymentReceived = 0.0,
            creditReceived = if (sale.paymentType.equals("CASH", true)) true else sale.creditReceived,
            syncPending = true,
            updatedAt = now,
          )
          byId[sale.id] = cleaned
          updatedIds += sale.id
          parentsFixed++
        }
        return@forEach
      }
      val rebuiltAllocs = parentChildMap[sale.id].orEmpty()
      val newPartial = if (rebuiltAllocs.isNotEmpty()) {
        round2(rebuiltAllocs.sumOf { it.amount }).coerceAtMost(sale.totalValue)
      } else if (origAllocs.isNotEmpty()) {
        // Had allocations before, all pointed to deleted collections -> reset partial to 0
        0.0
      } else {
        sale.partialPaymentReceived.coerceAtMost(sale.totalValue)
      }
      val newCreditReceived = when {
        !sale.usedInCalcId.isNullOrBlank() -> true
        origAllocs.isNotEmpty() || rebuiltAllocs.isNotEmpty() -> newPartial >= sale.totalValue - 0.01
        else -> sale.creditReceived
      }
      val needsUpdate = origAllocs != rebuiltAllocs ||
        abs(sale.partialPaymentReceived - newPartial) > 0.01 ||
        sale.creditReceived != newCreditReceived

      if (needsUpdate) {
        val nextSale = sale.copy(
          collectionAllocsJson = JsonCodecs.encodeCollectionAllocs(rebuiltAllocs),
          partialPaymentReceived = newPartial,
          creditReceived = newCreditReceived,
          syncPending = true,
          updatedAt = now,
        )
        byId[sale.id] = nextSale
        updatedIds += sale.id
        parentsFixed++
      }
    }

    return LinkRepairResult(
      updatedSales = updatedIds.mapNotNull { byId[it] },
      collectionsFixed = collectionsFixed,
      parentsFixed = parentsFixed,
    )
  }

  /** Dependency rank for Recycle Bin recovery (parents before dependents). */
  fun restoreSortOrder(entityType: String, isCollectionSale: Boolean = false): Int = when (entityType) {
    "STORE", "CUSTOMER", "ENTITY", "MATERIAL", "FORMULA" -> 0
    "PURCHASE_LOT", "BATCH", "PRODUCTION", "RETURN", "EXPENSE", "MIX_CALC" -> 1
    "SALE" -> if (isCollectionSale) 3 else 2
    "PAYMENT", "LEDGER", "STOCK_TRANSFER", "PAYMENT_TRANSFER" -> 2
    "SETTLEMENT" -> 4
    else -> 5
  }

  /**
   * Automatically confirms a GPS address on a rep customer when at least 3 previous rep
   * visits with GPS lie within 150 m of the current visit, provided the customer has not
   * already confirmed location or entered a manual non-GPS address.
   */
  fun evaluateAutoLocationCluster(
    customer: CustomerEntity,
    allSales: List<SaleTransactionEntity>,
    currentLat: Double,
    currentLng: Double,
    now: Long = epochMillis(),
    radiusMeters: Double = com.example.util.format.GeoDistance.GPS_CLUSTER_RADIUS_METERS,
  ): Pair<Double, Double>? {
    if (customer.locationConfirmed) return null
    val addr = customer.address.trim()
    val isManualAddress = addr.length > 5 && !addr.startsWith("GPS:", ignoreCase = true)
    if (isManualAddress) return null

    val pastVisits = allSales
      .filter { sale ->
        !sale.isDeleted &&
          sale.isRepSale &&
          (sale.customerId == customer.id || sale.customerName.equals(customer.name, ignoreCase = true)) &&
          sale.latitude != null &&
          sale.longitude != null &&
          sale.updatedAt < now - 2_000L
      }
      .sortedByDescending { it.updatedAt }

    if (pastVisits.size < 3) return null

    var clusterCount = 0
    var clusterLat = 0.0
    var clusterLng = 0.0
    for (visit in pastVisits) {
      val vLat = visit.latitude ?: continue
      val vLng = visit.longitude ?: continue
      if (com.example.util.format.GeoDistance.haversineMeters(currentLat, currentLng, vLat, vLng) <= radiusMeters) {
        clusterCount++
        clusterLat += vLat
        clusterLng += vLng
        if (clusterCount >= 3) break
      }
    }
    if (clusterCount < 3) return null
    val avgLat = (clusterLat + currentLat) / (clusterCount + 1)
    val avgLng = (clusterLng + currentLng) / (clusterCount + 1)
    return avgLat to avgLng
  }

  /**
   * Compares `(fieldKey, label, before, after)` tuples and returns structured changes.
   */
  fun buildEditDiffs(
    fields: List<QuadrupleDiff>,
  ): List<com.example.data.model.EditHistoryChange> {
    return fields.mapNotNull { item ->
      val fromNorm = item.before.trim()
      val toNorm = item.after.trim()
      if (fromNorm == toNorm) null
      else com.example.data.model.EditHistoryChange(
        fieldKey = item.fieldKey,
        label = item.label,
        from = fromNorm.ifBlank { "—" },
        to = toNorm.ifBlank { "—" },
      )
    }
  }

  data class QuadrupleDiff(
    val fieldKey: String,
    val label: String,
    val before: String,
    val after: String,
  )

  /**
   * If the current date field is still pointing to [previousDayStartEpoch] (not manually
   * changed by the user) and we are not editing an old record, roll it forward to [newDayEpoch].
   */
  fun rolloverDateIfUnedited(
    currentFieldEpoch: Long,
    previousDayStartEpoch: Long,
    newDayStartEpoch: Long,
    isEditing: Boolean,
  ): Long {
    if (isEditing || previousDayStartEpoch == newDayStartEpoch) return currentFieldEpoch
    return if (SarimFormat.startOfDay(currentFieldEpoch) == previousDayStartEpoch) {
      newDayStartEpoch
    } else {
      currentFieldEpoch
    }
  }

  /** The dates a saved sale / collection carries: [recordEpoch] and [dateStr] order and group it, [supplyStr] feeds the inventory check. */
  data class RecordDates(val recordEpoch: Long, val dateStr: String, val supplyStr: String)

  /** [pickedEpoch]'s day at [existingEpoch]'s time of day: how an edit moves a record to another day without losing its time. */
  fun moveToDay(existingEpoch: Long, pickedEpoch: Long): Long =
    SarimFormat.startOfDay(pickedEpoch) + (existingEpoch - SarimFormat.startOfDay(existingEpoch))

  /** What an edit form shows in its date picker for a sale / collection: the supply date when there is one, else the record date. */
  fun editPickerEpoch(s: SaleTransactionEntity): Long =
    SarimFormat.parseDateInput(s.supplyDate) ?: s.dateEpoch

  /**
   * Which date a transaction is recorded on:
   * - a new customer sale is recorded on the device date and time, and the picked date is its supply date (what the
   *   inventory check and the All Stores Overview read);
   * - a new collection, money-out or rep-tab sale is recorded on the picked date at the current time of day, and its
   *   supply date equals its date;
   * - an edit feeds the picker with the supply date (see [editPickerEpoch]). Left alone, the record keeps its date and
   *   time. Changed on purpose, a customer sale moves its supply date and the other kinds move their record date
   *   (keeping the time of day).
   */
  fun recordDates(
    mode: String,
    isRepSale: Boolean,
    pickedEpoch: Long,
    nowMillis: Long,
    existingEpoch: Long?,
    existingDateStr: String?,
    existingSupplyStr: String? = null,
  ): RecordDates {
    val splitsSupplyDate = mode == "SALE" && !isRepSale
    val pickedStr = SarimFormat.dateInput(pickedEpoch)
    if (existingEpoch != null) {
      val exDate = existingDateStr?.takeIf { it.isNotBlank() } ?: SarimFormat.dateInput(existingEpoch)
      val exSupply = existingSupplyStr?.takeIf { it.isNotBlank() } ?: exDate
      val changed = pickedStr != exSupply
      if (splitsSupplyDate) return RecordDates(existingEpoch, exDate, if (changed) pickedStr else exSupply)
      if (!changed) return RecordDates(existingEpoch, exDate, exSupply)
      return RecordDates(moveToDay(existingEpoch, pickedEpoch), pickedStr, pickedStr)
    }
    val recordEpoch = if (splitsSupplyDate) nowMillis else {
      val pickedDay = SarimFormat.startOfDay(pickedEpoch)
      val nowDay = SarimFormat.startOfDay(nowMillis)
      if (pickedDay == nowDay) nowMillis else pickedDay + (nowMillis - nowDay)
    }
    val dateStr = SarimFormat.dateInput(recordEpoch)
    return RecordDates(recordEpoch, dateStr, if (splitsSupplyDate) pickedStr else dateStr)
  }
}
