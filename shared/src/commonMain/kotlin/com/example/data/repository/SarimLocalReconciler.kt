package com.example.data.repository

import com.example.data.local.JsonCodecs
import com.example.data.local.MATERIAL_SALE_CATEGORY
import com.example.data.local.PaymentTransactionEntity
import com.example.data.local.ProductionEntryEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.local.SarimDao
import com.example.data.local.isMaterialSale
import com.example.platform.epochMillis
import com.example.util.CostIndex
import com.example.util.DefaultStore
import com.example.util.SarimFormat
import kotlin.math.abs

/**
 * Local-only deterministic reconciliation engine.
 *
 * Each user save action writes and syncs ONLY its single canonical original record to the cloud.
 * Everything derived from those records (material stock/avgCost/pending payables, FIFO supplier
 * credit settlements, entity balances, customer debts/totals, formula unit pools, settlement
 * delivery/rep-sale/return projections, distribution buyer-ledger rows, and production-day sale
 * costing) is recomputed locally here with `syncPending = false` and zero outbox writes.
 */
object SarimLocalReconciler {
  private const val EPS = 0.005

  suspend fun reconcileAllLocal(dao: SarimDao, now: Long = epochMillis()): Int {
    var changed = 0
    changed += FormulaUnitsReconciler.reconcile(dao, now)
    changed += reconcileSupplierPayables(dao)
    changed += reconcileRawMaterials(dao)
    changed += reconcileDistributionBuyerRows(dao)
    changed += reconcileSettlementProjections(dao, now)
    changed += reconcileCustomerStats(dao)
    changed += reconcileEntityBalances(dao)
    return changed
  }

  /**
   * Re-runs FIFO settlement between each supplier's original purchase lots (and `PAYMENT_IN` credits)
   * and their `PAYMENT_OUT` payments purely locally without modifying `syncPending` or `updatedAt`.
   */
  suspend fun reconcileSupplierPayables(dao: SarimDao): Int {
    val liveLots = dao.getAllPurchases().filter { !it.isDeleted }
    if (liveLots.isEmpty()) return 0
    val liveTxs = dao.getAllPaymentTransactions().filter { !it.isDeleted }
    val liveMats = dao.getAllRawMaterials().filter { !it.isDeleted }
    val liveEntities = dao.getAllPaymentEntities().filter { !it.isDeleted }
    val supplierIds = linkedSetOf<String>()
    liveEntities.filter { it.isSupplier }.forEach { supplierIds += it.id }
    liveLots.mapNotNull { it.supplierId?.takeIf { s -> s.isNotBlank() } }.forEach { supplierIds += it }

    var changed = 0
    val lotPayableMap = liveLots.associate { it.id to it.totalPayable }.toMutableMap()
    val txCreditMap = liveTxs.associate { it.id to it.supplierCreditAmount }.toMutableMap()

    for (sid in supplierIds) {
      val supLots = liveLots
        .filter { it.supplierId == sid }
        .sortedWith(compareBy({ it.dateEpoch }, { it.createdAt }, { it.id }))
      if (supLots.isEmpty()) continue
      val supLotIds = supLots.mapTo(hashSetOf()) { it.id }
      val supOuts = liveTxs
        .filter { it.entityId == sid && it.type == "PAYMENT_OUT" && !it.isMaterialSale }
        .sortedWith(compareBy({ it.dateEpoch }, { it.createdAt }, { it.id }))
      val supIns = liveTxs
        .filter {
          it.entityId == sid &&
            it.type == "PAYMENT_IN" &&
            !it.isExpense &&
            SarimLinkEngine.txMaterialIds(it).none { mid -> mid in supLotIds }
        }
        .sortedWith(compareBy({ it.dateEpoch }, { it.createdAt }, { it.id }))

      // Start from gross original amounts on lots & non-synthetic PAYMENT_IN rows.
      supLots.forEach { lotPayableMap[it.id] = it.totalAmount.coerceAtLeast(0.0) }
      supIns.forEach { txCreditMap[it.id] = it.amount.coerceAtLeast(0.0) }

      val legacyMats = liveMats.filter { !it.purchasesTracked && it.supplierId == sid && it.pendingSupplierAmount > 0.0 }
      val matRem = legacyMats.associate { it.id to it.pendingSupplierAmount }.toMutableMap()

      for (out in supOuts) {
        var rem = out.amount.coerceAtLeast(0.0)
        // 1. FIFO against purchase lots
        for (lot in supLots) {
          if (rem <= EPS) break
          val open = lotPayableMap[lot.id] ?: 0.0
          if (open <= EPS) continue
          val take = minOf(rem, open)
          lotPayableMap[lot.id] = SarimLinkEngine.round2((open - take).coerceAtLeast(0.0))
          rem = SarimLinkEngine.round2(rem - take)
        }
        // 2. Legacy non-lot material payables
        if (rem > EPS) {
          for (m in legacyMats) {
            if (rem <= EPS) break
            val open = matRem[m.id] ?: 0.0
            if (open <= EPS) continue
            val take = minOf(rem, open)
            matRem[m.id] = SarimLinkEngine.round2((open - take).coerceAtLeast(0.0))
            rem = SarimLinkEngine.round2(rem - take)
          }
        }
        // 3. FIFO against supplier PAYMENT_IN credits
        if (rem > EPS) {
          for (inTx in supIns) {
            if (rem <= EPS) break
            val open = txCreditMap[inTx.id] ?: 0.0
            if (open <= EPS) continue
            val take = minOf(rem, open)
            txCreditMap[inTx.id] = SarimLinkEngine.round2((open - take).coerceAtLeast(0.0))
            rem = SarimLinkEngine.round2(rem - take)
          }
        }
        val advance = rem.coerceAtLeast(0.0)
        if (abs((txCreditMap[out.id] ?: 0.0) - advance) > EPS) {
          txCreditMap[out.id] = advance
        }
      }
    }

    liveLots.forEach { lot ->
      if (lot.supplierId.isNullOrBlank()) return@forEach
      val targetPayable = lotPayableMap[lot.id] ?: lot.totalPayable
      val targetStatus = if (targetPayable > EPS) "pending" else "paid"
      if (abs(lot.totalPayable - targetPayable) > EPS || lot.paymentStatus != targetStatus) {
        dao.upsertPurchase(lot.copy(totalPayable = targetPayable, paymentStatus = targetStatus, syncPending = lot.syncPending))
        changed++
      }
    }

    liveTxs.forEach { tx ->
      if (tx.entityId.isNullOrBlank() || tx.entityId !in supplierIds) return@forEach
      val targetCredit = txCreditMap[tx.id] ?: return@forEach
      if (abs(tx.supplierCreditAmount - targetCredit) > EPS) {
        dao.upsertPaymentTransaction(tx.copy(supplierCreditAmount = targetCredit, syncPending = tx.syncPending))
        changed++
      }
    }
    return changed
  }

  /**
   * Derives `stockKg`, `collectedKg`, `avgCostPerKg`, `pendingSupplierAmount`, `paymentStatus`,
   * `supplierId` / `supplierName` for tracked raw materials strictly from original events
   * (purchase lots, factory batches, vendor distributions, and CHORA expired returns).
   */
  suspend fun reconcileRawMaterials(dao: SarimDao): Int {
    val liveMats = dao.getAllRawMaterials().filter { !it.isDeleted }
    if (liveMats.isEmpty()) return 0
    val liveLots = dao.getAllPurchases().filter { !it.isDeleted }
    val liveBatches = dao.getAllFactoryBatches().filter { !it.isDeleted }
    val liveDists = dao.getAllDistributions().filter { !it.isDeleted }
    val liveFormulas = dao.getAllFormulas().filter { !it.isDeleted }.associateBy { it.id }
    val matMap = liveMats.associateBy { it.id }
    val liveSales = dao.getAllSales().filter { !it.isDeleted }
    val liveSettlements = dao.getAllSettlements().filter { !it.isDeleted }

    val batchUsageByMat = HashMap<String, Double>()
    data class Move(val day: Long, val isOut: Boolean, val createdAt: Long, val kg: Double, val cost: Double)
    val movesByMat = HashMap<String, MutableList<Move>>()

    liveLots.forEach { lot ->
      movesByMat.getOrPut(lot.materialId) { mutableListOf() } +=
        Move(SarimFormat.startOfDay(lot.dateEpoch), false, lot.createdAt, lot.totalKg, lot.totalAmount)
    }

    liveBatches.forEach { b ->
      val used = JsonCodecs.decodeFormulaMaterialsUsed(b.materialsUsedJson)
      if (used.isNotEmpty()) {
        used.forEach { u ->
          if (u.quantity > 0.0) {
            batchUsageByMat[u.id] = (batchUsageByMat[u.id] ?: 0.0) + u.quantity
            movesByMat.getOrPut(u.id) { mutableListOf() } +=
              Move(SarimFormat.startOfDay(b.dateEpoch), true, b.createdAt, u.quantity, 0.0)
          }
        }
      } else {
        liveFormulas[b.formulaId]?.let { f ->
          FormulaCalculator.flattenRawMaterials(f, b.unitsProduced, liveFormulas, matMap).forEach { (mid, kg) ->
            if (kg > 0.0) {
              batchUsageByMat[mid] = (batchUsageByMat[mid] ?: 0.0) + kg
              movesByMat.getOrPut(mid) { mutableListOf() } +=
                Move(SarimFormat.startOfDay(b.dateEpoch), true, b.createdAt, kg, 0.0)
            }
          }
        }
      }
    }

    val distByMat = HashMap<String, Double>()
    liveDists.forEach { d ->
      if (d.totalKg > 0.0) {
        distByMat[d.materialId] = (distByMat[d.materialId] ?: 0.0) + d.totalKg
        movesByMat.getOrPut(d.materialId) { mutableListOf() } +=
          Move(SarimFormat.startOfDay(d.dateEpoch), true, d.createdAt, d.totalKg, 0.0)
      }
    }

    val choraExpiredKg = liveSales
      .filter { (it.mode == "COLLECTION" || it.isCollection) && !it.isRepReturn && it.mode != "REP_RETURN" && it.expiredQtyKg > 0.0 }
      .sumOf { it.expiredQtyKg } +
      liveSettlements.filter { it.expiredApplied && it.expiredKg > 0.0 }.sumOf { it.expiredKg }

    var changed = 0
    for (mat in liveMats) {
      val lots = liveLots.filter { it.materialId == mat.id }
      val isChora = mat.name.equals("CHORA", ignoreCase = true)
      if (!mat.purchasesTracked && lots.isEmpty() && !isChora) continue
      val lotsKg = lots.sumOf { it.totalKg }
      val usedKg = batchUsageByMat[mat.id] ?: 0.0
      val soldKg = distByMat[mat.id] ?: 0.0
      val extraIn = if (isChora) choraExpiredKg else 0.0
      val targetStock = if (mat.purchasesTracked || lots.isNotEmpty()) {
        (lotsKg + extraIn - usedKg - soldKg).coerceAtLeast(0.0)
      } else {
        // Legacy CHORA without purchase lots: only track expired inflows minus usage/sales
        (extraIn - usedKg - soldKg).coerceAtLeast(0.0)
      }
      val targetCollected = if (mat.purchasesTracked || lots.isNotEmpty()) lotsKg + extraIn else extraIn
      val targetPending = if (mat.purchasesTracked || lots.isNotEmpty()) lots.sumOf { it.totalPayable.coerceAtLeast(0.0) } else mat.pendingSupplierAmount
      val targetStatus = if (targetPending > EPS) "pending" else "paid"
      val targetAvg = when {
        targetStock <= 0.0001 -> 0.0
        lots.isEmpty() -> mat.avgCostPerKg
        else -> {
          val moves = movesByMat[mat.id].orEmpty().sortedWith(compareBy({ it.day }, { it.isOut }, { it.createdAt }))
          var poolKg = 0.0
          var poolVal = 0.0
          moves.forEach { m ->
            if (!m.isOut) {
              poolKg += m.kg
              poolVal += m.cost
            } else {
              val avg = if (poolKg > 0.0001) poolVal / poolKg else 0.0
              val take = minOf(m.kg, poolKg.coerceAtLeast(0.0))
              poolVal = (poolVal - take * avg).coerceAtLeast(0.0)
              poolKg = (poolKg - m.kg).coerceAtLeast(0.0)
            }
          }
          if (poolKg > 0.0001 && poolVal >= 0.0) poolVal / poolKg
          else {
            val totVal = lots.sumOf { it.totalAmount }
            if (lotsKg > 0.0001) totVal / lotsKg else mat.avgCostPerKg
          }
        }
      }
      val supLot = lots.firstOrNull { !it.supplierId.isNullOrBlank() }
      val targetSupId = if (mat.purchasesTracked || lots.isNotEmpty()) supLot?.supplierId else mat.supplierId
      val targetSupName = if (mat.purchasesTracked || lots.isNotEmpty()) supLot?.supplierName else mat.supplierName

      if (abs(mat.stockKg - targetStock) > EPS ||
        abs(mat.collectedKg - targetCollected) > EPS ||
        abs(mat.avgCostPerKg - targetAvg) > EPS ||
        abs(mat.pendingSupplierAmount - targetPending) > EPS ||
        mat.paymentStatus != targetStatus ||
        mat.supplierId != targetSupId ||
        mat.supplierName != targetSupName
      ) {
        dao.upsertRawMaterial(
          mat.copy(
            stockKg = targetStock,
            collectedKg = targetCollected,
            avgCostPerKg = targetAvg,
            pendingSupplierAmount = targetPending,
            paymentStatus = targetStatus,
            supplierId = targetSupId,
            supplierName = targetSupName,
            syncPending = mat.syncPending,
          )
        )
        changed++
      }
    }
    return changed
  }

  /**
   * Ensures every vendor distribution booked to a buyer entity has a local-only display row in
   * `payment_transactions` (`syncPending = false`, never uploaded to cloud) so entity ledgers and
   * statements show "Credit sale" immediately even when pulled as a single `vendor_distributions` doc.
   */
  suspend fun reconcileDistributionBuyerRows(dao: SarimDao): Int {
    val allDists = dao.getAllDistributions()
    val liveDists = allDists.filter { !it.isDeleted && !it.buyerId.isNullOrBlank() }
    val allTxs = dao.getAllPaymentTransactions()
    val distById = liveDists.associateBy { it.id }
    var changed = 0

    // Soft-hide stale local-only mirror rows whose distribution was deleted or moved to cash
    allTxs.filter { !it.isDeleted && it.isMaterialSale && !it.materialId.isNullOrBlank() && it.materialId !in distById }.forEach { tx ->
      dao.upsertPaymentTransaction(tx.copy(isDeleted = true, deletedAt = tx.updatedAt, syncPending = false))
      changed++
    }

    val liveByDistId = allTxs.filter { it.category == MATERIAL_SALE_CATEGORY && !it.materialId.isNullOrBlank() }
      .associateBy { it.materialId!! }

    liveDists.forEach { d ->
      val existing = liveByDistId[d.id]
      val desc = "Material sale: ${d.materialName} · ${SarimFormat.dateInput(d.dateEpoch)}"
      if (existing == null ||
        existing.isDeleted ||
        existing.entityId != d.buyerId ||
        existing.entityOrExpenseName != d.buyerName.orEmpty() ||
        abs(existing.amount - d.totalAmount) > EPS ||
        existing.dateStr != d.dateStr
      ) {
        dao.upsertPaymentTransaction(
          PaymentTransactionEntity(
            id = existing?.id ?: "ms_${d.id}",
            dateEpoch = d.dateEpoch,
            type = "PAYMENT_OUT",
            entityOrExpenseName = d.buyerName.orEmpty(),
            entityId = d.buyerId,
            amount = d.totalAmount,
            description = desc,
            addToLedger = false,
            dateStr = d.dateStr,
            timeStr = existing?.timeStr?.takeIf { it.isNotBlank() } ?: SarimFormat.formatTime(d.createdAt),
            isExpense = false,
            isPayable = false,
            entityType = "payor",
            materialId = d.id,
            materialIdsJson = JsonCodecs.encodeStrings(listOf(d.id)),
            category = MATERIAL_SALE_CATEGORY,
            createdBy = existing?.createdBy ?: "Admin",
            isDeleted = false,
            deletedAt = null,
            syncPending = false,
            createdAt = d.createdAt,
            updatedAt = d.updatedAt,
          )
        )
        changed++
      }
    }
    return changed
  }

  /**
   * Projects canonical `CalculatorSettlementEntity` rows onto local-only `sales`, `rep`,
   * `production` return rows, and rep-transfer rows (`syncPending = false`, zero cloud writes).
   */
  suspend fun reconcileSettlementProjections(dao: SarimDao, now: Long = epochMillis()): Int {
    val liveSettlements = dao.getAllSettlements().filter { !it.isDeleted }
    if (liveSettlements.isEmpty()) return 0
    val allSales = dao.getAllSales().associateBy { it.id }.toMutableMap()
    val allProds = dao.getAllProductionEntries().associateBy { it.id }
    val allStores = dao.getAllStores().filter { !it.isDeleted }
    val allFormulas = dao.getAllFormulas().filter { !it.isDeleted }
    val allMats = dao.getAllRawMaterials().filter { !it.isDeleted }
    var changed = 0

    for (s in liveSettlements) {
      val settleDate = s.dateStr.ifBlank { SarimFormat.dateInput(s.dateEpoch) }
      val settleTime = SarimFormat.formatTime(s.updatedAt.takeIf { it > 0L } ?: now)

      JsonCodecs.decodeStrings(s.linkedSalesIdsJson).forEach { sid ->
        val cur = allSales[sid] ?: return@forEach
        if (!cur.isDeleted && cur.usedInCalcId != s.id) {
          val upd = SarimLinkEngine.markDeliveryReconciled(cur, s.id, settleDate, settleTime, cur.updatedAt)
            .copy(syncPending = cur.syncPending)
          dao.upsertSale(upd)
          allSales[upd.id] = upd
          changed++
        }
      }
      JsonCodecs.decodeStrings(s.linkedRepSalesIdsJson).forEach { rid ->
        val cur = allSales[rid] ?: return@forEach
        if (!cur.isDeleted && cur.usedInCalcId != s.id) {
          val upd = SarimLinkEngine.markRepSaleReconciled(cur, s.id, settleDate, settleTime, cur.updatedAt)
            .copy(syncPending = cur.syncPending)
          dao.upsertSale(upd)
          allSales[upd.id] = upd
          changed++
        }
      }
      JsonCodecs.decodeStrings(s.linkedRepReturnIdsJson).forEach { retId ->
        val cur = allSales[retId] ?: return@forEach
        if (!cur.isDeleted && cur.usedInCalcId != s.id) {
          val upd = SarimLinkEngine.stampReturnReconciled(cur, s.id, cur.updatedAt)
            .copy(syncPending = cur.syncPending)
          dao.upsertSale(upd)
          allSales[upd.id] = upd
          changed++
        }
      }

      // Materialize local-only return ProductionEntryEntity if settlement carries returnedKg without a local copy
      val retEntryId = s.returnEntryId?.takeIf { it.isNotBlank() }
      if (retEntryId != null && !s.returnType.equals("TRANSFER", true) && s.returnedKg > 0.0 && s.returnStoreKey.isNotBlank()) {
        if (allProds[retEntryId] == null) {
          val retStore = allStores.firstOrNull { it.storeKey == s.returnStoreKey }
          val retSalePrice = retStore?.salePricePerKg ?: 0.0
          val retCostPerKg = CostIndex.build(allProds.values.filter { !it.isDeleted }).costPerKgOrFormula(
            storeKey = s.returnStoreKey,
            dateStr = settleDate,
            stores = allStores,
            production = allProds.values.filter { !it.isDeleted },
            formulas = allFormulas,
            materials = allMats,
          )
          val retTotalCost = SarimLinkEngine.round2(s.returnedKg * retCostPerKg)
          val retTotalValue = SarimLinkEngine.round2(s.returnedKg * retSalePrice)
          dao.upsertProductionEntry(
            ProductionEntryEntity(
              id = retEntryId,
              dateEpoch = s.dateEpoch,
              storeKey = s.returnStoreKey,
              storeName = retStore?.name ?: s.returnStoreKey.uppercase(),
              formulaId = retStore?.formulaId ?: "",
              formulaName = "Return",
              grossWeightKg = s.returnedKg,
              containerWeightKg = 0.0,
              netWeightKg = s.returnedKg,
              formulaUnitsUsed = 0.0,
              formulaUnitCost = 0.0,
              totalFormulaCost = retTotalCost,
              costPerKg = retCostPerKg,
              salePricePerKg = retSalePrice,
              profitPerKg = SarimLinkEngine.round2(retSalePrice - retCostPerKg),
              totalValue = retTotalValue,
              totalProfit = SarimLinkEngine.round2(retTotalValue - retTotalCost),
              dateStr = settleDate,
              timeStr = settleTime,
              isReturn = true,
              returnedBy = s.repName,
              returnNote = "Returned by ${s.repName}",
              returnLogId = s.returnLogId,
              createdBy = "Admin",
              syncPending = false,
              createdAt = s.createdAt,
              updatedAt = s.updatedAt,
            )
          )
          changed++
        }
      }

      // Materialize local-only rep-transfer SaleTransactionEntity if missing
      val transferId = s.transferSaleId?.takeIf { it.isNotBlank() }
      val targetRep = s.returnRep?.trim().orEmpty()
      if (transferId != null && s.returnType.equals("TRANSFER", true) && targetRep.isNotBlank() && allSales[transferId] == null) {
        val fallbackStorePrice = allStores.firstOrNull { it.storeKey == s.returnStoreKey }?.salePricePerKg
          ?: DefaultStore.resolve(allStores, "")?.salePricePerKg
          ?: 0.0
        val transferTotal = SarimLinkEngine.round2(s.returnedKg * fallbackStorePrice)
        val unitCost = if (s.netSoldKg > 0.0001 && s.totalCost > 0.0) s.totalCost / s.netSoldKg else 0.0
        val transferCost = SarimLinkEngine.round2(s.returnedKg * unitCost)
        dao.upsertSale(
          SaleTransactionEntity(
            id = transferId,
            dateEpoch = s.dateEpoch,
            mode = "SALE",
            customerId = "",
            customerName = targetRep,
            repName = targetRep,
            storeKey = "",
            storeName = "",
            quantityKg = SarimLinkEngine.round2(s.returnedKg),
            pricePerKg = fallbackStorePrice,
            totalValue = transferTotal,
            totalCost = transferCost,
            profit = SarimLinkEngine.round2(transferTotal - transferCost),
            paymentType = "CREDIT",
            amountReceived = 0.0,
            dateStr = settleDate,
            supplyDate = settleDate,
            timeStr = settleTime,
            creditReceived = false,
            isRepSale = false,
            affectsInventory = false,
            isRepTransfer = true,
            repTransferFrom = s.repName,
            notes = "Transferred from ${s.repName}",
            transactionType = "SALE",
            syncPending = false,
            createdAt = s.createdAt,
            updatedAt = s.updatedAt,
          )
        )
        changed++
      }
    }
    return changed
  }

  suspend fun reconcileCustomerStats(dao: SarimDao): Int {
    val sales = dao.getAllSales()
    if (sales.isEmpty()) return 0
    val settlements = dao.getAllSettlements()
    val customers = dao.getAllCustomers()
    val live = SarimLinkEngine.withLiveDebt(customers, sales, settlements)
    var changed = 0
    customers.zip(live).forEach { (old, upd) ->
      if (!old.isDeleted && (
          abs(old.currentCredit - upd.currentCredit) > EPS ||
            abs(old.totalQuantityKg - upd.totalQuantityKg) > EPS ||
            abs(old.totalSaleValue - upd.totalSaleValue) > EPS ||
            abs(old.totalReceived - upd.totalReceived) > EPS
          )
      ) {
        dao.upsertCustomer(upd.copy(syncPending = old.syncPending))
        changed++
      }
    }
    return changed
  }

  suspend fun reconcileEntityBalances(dao: SarimDao): Int {
    val entities = dao.getAllPaymentEntities()
    if (entities.isEmpty()) return 0
    val live = SarimLinkEngine.withLiveEntityBalances(
      entities = entities,
      materials = dao.getAllRawMaterials(),
      lots = dao.getAllPurchases(),
      payments = dao.getAllPaymentTransactions(),
      distributions = dao.getAllDistributions(),
      paymentTransfers = dao.getAllPaymentTransfers(),
    )
    var changed = 0
    entities.zip(live).forEach { (old, upd) ->
      if (!old.isDeleted && abs(old.currentBalance - upd.currentBalance) > EPS) {
        dao.upsertPaymentEntity(upd.copy(syncPending = old.syncPending))
        changed++
      }
    }
    return changed
  }
}
