package com.example.data.repository.recycle

import com.example.data.local.CalculatorSettlementEntity
import com.example.data.local.CustomerEntity
import com.example.data.local.DailyLedgerEntity
import com.example.data.local.ExpenseRecordEntity
import com.example.data.local.FactoryBatchEntity
import com.example.data.local.PaymentEntityRecord
import com.example.data.local.PaymentTransactionEntity
import com.example.data.local.PaymentTransferEntity
import com.example.data.local.ProductionEntryEntity
import com.example.data.local.RawMaterialDistributionEntity
import com.example.data.local.ReturnLogEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.local.StockTransferEntity
import com.example.util.format.PhoneNumbers
import com.example.util.format.SarimFormat
import com.example.data.repository.SarimLinkEngine
/** One labelled line of the original record shown in the Recycle Bin. [isMoney] lines are masked when figures are hidden. */
data class RecycleDetail(val label: String, val value: String, val isMoney: Boolean = false)

/** What the Recycle Bin shows for one deleted record: headline, original date and every saved field worth reviewing. */
data class RecycleInfo(
  val title: String,
  val subtitle: String,
  val amountText: String,
  val occurredOn: String,
  val details: List<RecycleDetail>,
)

private class DetailList {
  val items = mutableListOf<RecycleDetail>()
  fun text(label: String, value: String?) { if (!value.isNullOrBlank()) items += RecycleDetail(label, value.trim()) }
  fun money(label: String, v: Double, always: Boolean = false) {
    if (always || v != 0.0) items += RecycleDetail(label, SarimFormat.formatRs(v), isMoney = true)
  }
  fun kg(label: String, v: Double, always: Boolean = false) {
    if (always || v != 0.0) items += RecycleDetail(label, SarimFormat.formatKg(v))
  }
  fun qty(label: String, v: Double, unit: String, always: Boolean = false) {
    if (always || v != 0.0) items += RecycleDetail(label, "${SarimFormat.formatQty(v)} $unit".trim())
  }
  fun yes(label: String, on: Boolean) { if (on) items += RecycleDetail(label, "Yes") }
}

private fun String.nice(): String = replace("_", " ").trim()
private fun dateOf(text: String, epoch: Long): String = if (epoch > 0L) SarimFormat.formatDate(epoch) else text
private fun phones(raw: String?): String = PhoneNumbers.split(raw).joinToString(", ")

/** Builds the Recycle Bin text for each kind of deleted record, from the saved (original) record. */
object RecycleBinDetails {
  fun sale(s: SaleTransactionEntity): RecycleInfo {
    val d = DetailList()
    val date = dateOf(s.dateStr, s.dateEpoch)
    val isRepReturn = s.isRepReturn || s.mode == "REP_RETURN" || s.paymentType == "REP_RETURN"
    val isCollection = !isRepReturn && s.mode == "COLLECTION"
    val isMoneyOut = !isRepReturn && s.mode == "MONEY_OUT"
    // The amount that matters for this kind of entry (same rule the Sales tab uses).
    val amount = when {
      isRepReturn || isCollection || isMoneyOut -> SarimLinkEngine.ledgerAmount(s)
      else -> s.totalValue
    }
    d.text("Date", date); d.text("Time", s.timeStr)
    d.text(
      "Type",
      when {
        isRepReturn -> "Rep return"
        isCollection -> "Collection"
        isMoneyOut -> "Money out"
        s.isRepTransfer -> "Rep transfer"
        else -> s.transactionType?.nice()?.ifBlank { null } ?: s.mode.nice()
      },
    )
    if (isRepReturn) {
      d.text("Rep", s.repName.ifBlank { s.customerName })
      d.text("Store", s.storeName)
      d.kg("Returned quantity", s.returnedQtyKg, always = true)
      d.money("Return unit price", s.returnUnitPrice)
      d.money("Goods credit", s.returnValue, always = true)
      d.kg("Expired quantity", s.expiredQtyKg, always = true)
      d.money("Expired unit price", s.expiredUnitPrice)
      d.money("Expired value", s.expiredValue)
      d.money("Balance after", s.balanceAfter, always = true)
    } else if (isCollection || isMoneyOut) {
      d.text(if (isMoneyOut) "Paid to" else "Customer", s.customerName); d.text("Phone", phones(s.customerPhone))
      if (s.isRepSale) d.text("Rep", s.repName)
      d.money(if (isMoneyOut) "Amount paid" else "Amount collected", amount, always = true)
      d.kg("Expired quantity", s.expiredQtyKg); d.money("Expired value", s.expiredValue)
      d.text("Payment", s.paymentType.nice())
      d.money("Balance after", s.balanceAfter, always = true)
    } else {
      d.text("Customer", s.customerName); d.text("Phone", phones(s.customerPhone))
      if (s.isRepSale) d.text("Rep", s.repName)
      if (s.isRepTransfer) d.text("Transferred from", s.repTransferFrom)
      d.text("Store", s.storeName)
      d.kg("Quantity", s.quantityKg, always = true)
      d.money("Price per kg", s.pricePerKg)
      d.money("Total value", s.totalValue, always = true)
      d.text("Payment", s.paymentType.nice())
      d.money("Amount received", s.amountReceived)
      d.money("Balance after", s.balanceAfter, always = true)
      d.kg("Returned", s.returnedQtyKg); d.kg("Expired", s.expiredQtyKg)
      d.money("Profit", s.profit)
    }
    d.yes("Posted to ledger", s.addToLedger); d.yes("Edited", s.isEdited)
    d.text("Notes", s.notes); d.text("Created by", s.createdBy)
    val subtitle = when {
      isRepReturn -> "Returned ${SarimFormat.formatKg(s.returnedQtyKg)} · Expired ${SarimFormat.formatKg(s.expiredQtyKg)}"
      isCollection -> "Collection · ${s.paymentType.nice()}"
      isMoneyOut -> "Money out · ${s.paymentType.nice()}"
      else -> "${SarimFormat.formatKg(s.quantityKg)} · ${s.paymentType.nice()}"
    }
    return RecycleInfo(
      title = if (isRepReturn) "Rep Return: ${s.repName.ifBlank { s.customerName }}" else "${s.mode.nice()}: ${s.customerName}",
      subtitle = subtitle,
      amountText = SarimFormat.formatRs(amount),
      occurredOn = date, details = d.items,
    )
  }

  fun production(p: ProductionEntryEntity): RecycleInfo {
    val d = DetailList()
    val date = dateOf(p.dateStr, p.dateEpoch)
    d.text("Date", date); d.text("Time", p.timeStr)
    d.text("Store", p.storeName); d.text("Formula", p.formulaName)
    d.kg("Gross weight", p.grossWeightKg); d.kg("Container weight", p.containerWeightKg)
    d.kg("Net weight", p.netWeightKg, always = true)
    d.qty("Formula units used", p.formulaUnitsUsed, "units")
    d.money("Cost per kg", p.costPerKg); d.money("Sale price per kg", p.salePricePerKg)
    d.money("Total value", p.totalValue, always = true); d.money("Total profit", p.totalProfit)
    d.text("Payment status", p.paymentStatus.nice())
    d.yes("Return", p.isReturn); d.text("Returned by", p.returnedBy); d.text("Return note", p.returnNote)
    d.yes("Edited", p.isEdited); d.text("Created by", p.createdBy)
    return RecycleInfo(
      title = "Production: ${p.storeName}",
      subtitle = "${SarimFormat.formatKg(p.netWeightKg)} · ${p.formulaName}",
      amountText = SarimFormat.formatRs(p.totalValue),
      occurredOn = date, details = d.items,
    )
  }

  fun settlement(s: CalculatorSettlementEntity): RecycleInfo {
    val d = DetailList()
    val date = dateOf(s.dateStr, s.dateEpoch)
    d.text("Date", date)
    if (s.fromDateEpoch > 0L && s.toDateEpoch > 0L) {
      d.text("Period", "${SarimFormat.formatDate(s.fromDateEpoch)} to ${SarimFormat.formatDate(s.toDateEpoch)}")
    }
    d.text("Rep", s.repName)
    d.kg("Total sold", s.totalSoldKg); d.kg("Returned", s.returnedKg); d.kg("Expired", s.expiredKg)
    d.kg("Net sold", s.netSoldKg, always = true)
    d.money("Gross revenue", s.grossRevenue); d.money("Commission payable", s.commissionPayable)
    d.money("Commission paid", s.commissionPaid); d.money("Field expenses", s.fieldExpenses)
    d.money("Recovered credit", s.recoveredCredit)
    d.money("Expected cash", s.expectedCash, always = true)
    d.money("Received cash", s.receivedCash, always = true)
    d.money("Difference", s.statusDiff); d.text("Status", s.status.nice())
    d.money("Net profit", s.netProfit)
    d.yes("Posted to ledger", s.addToLedger); d.yes("Edited", s.isEdited)
    return RecycleInfo(
      title = "Settlement: ${s.repName}",
      subtitle = "${s.status.nice()} · ${SarimFormat.formatKg(s.netSoldKg)}",
      amountText = SarimFormat.formatRs(s.receivedCash),
      occurredOn = date, details = d.items,
    )
  }

  fun factoryBatch(b: FactoryBatchEntity): RecycleInfo {
    val d = DetailList()
    val date = dateOf(b.dateStr, b.dateEpoch)
    d.text("Date", date); d.text("Time", b.timeStr)
    d.text("Formula", b.formulaName); d.text("Store", b.store)
    d.qty("Units produced", b.unitsProduced, "units", always = true)
    d.kg("Raw used", b.rawUsedKg); d.kg("Output", b.outputKg)
    d.money("Materials cost", b.materialsCost); d.money("Additional cost", b.additionalCost)
    d.money("Total cost", b.totalCost, always = true); d.money("Cost per unit", b.costPerUnit)
    return RecycleInfo(
      title = "Factory Batch: ${b.formulaName}",
      subtitle = "${SarimFormat.formatQty(b.unitsProduced)} units",
      amountText = SarimFormat.formatRs(b.totalCost),
      occurredOn = date, details = d.items,
    )
  }

  fun payment(p: PaymentTransactionEntity): RecycleInfo {
    val d = DetailList()
    val date = dateOf(p.dateStr, p.dateEpoch)
    d.text("Date", date); d.text("Time", p.timeStr)
    d.text("Type", p.type.nice()); d.text(if (p.isExpense) "Expense" else "Party", p.entityOrExpenseName)
    d.money("Amount", p.amount, always = true)
    d.text("Category", p.category); d.text("Description", p.description)
    d.money("Supplier credit", p.supplierCreditAmount)
    d.yes("Payable", p.isPayable); d.yes("Posted to ledger", p.addToLedger); d.yes("Edited", p.isEdited)
    d.text("Created by", p.createdBy)
    return RecycleInfo(
      title = "${p.type.nice()}: ${p.entityOrExpenseName}",
      subtitle = p.description.ifBlank { "Payment entry" },
      amountText = SarimFormat.formatRs(p.amount),
      occurredOn = date, details = d.items,
    )
  }

  fun expense(e: ExpenseRecordEntity): RecycleInfo {
    val d = DetailList()
    val date = dateOf(e.date, e.dateEpoch)
    d.text("Date", date); d.text("Expense", e.name); d.text("Category", e.category)
    d.money("Amount", e.amount, always = true); d.text("Description", e.description)
    d.yes("Edited", e.isEdited); d.text("Created by", e.createdBy)
    return RecycleInfo(
      title = "Expense: ${e.name}",
      subtitle = e.description.ifBlank { e.category },
      amountText = SarimFormat.formatRs(e.amount),
      occurredOn = date, details = d.items,
    )
  }

  fun returnLog(r: ReturnLogEntity): RecycleInfo {
    val d = DetailList()
    val date = dateOf(r.date, r.dateEpoch)
    d.text("Date", date); d.text("Time", r.time)
    d.text("Returned by", r.seller); d.text("Returned to store", r.store.uppercase())
    d.kg("Quantity", r.quantity, always = true)
    return RecycleInfo(
      title = "Return: ${r.seller}",
      subtitle = "${SarimFormat.formatKg(r.quantity)} -> ${r.store.uppercase()}",
      amountText = SarimFormat.formatKg(r.quantity),
      occurredOn = date, details = d.items,
    )
  }

  fun distribution(x: RawMaterialDistributionEntity): RecycleInfo {
    val d = DetailList()
    val date = dateOf(x.dateStr, x.dateEpoch)
    d.text("Date", date); d.text("Material", x.materialName)
    d.qty("Units sold", x.unitsSold, x.unitName, always = true)
    d.kg("Weight per unit", x.weightPerUnitKg); d.kg("Total weight", x.totalKg)
    d.money("Price per unit", x.pricePerUnit); d.money("Total amount", x.totalAmount, always = true)
    d.text("Buyer type", x.buyerMode.nice()); d.text("Buyer", x.buyerName)
    return RecycleInfo(
      title = "Distribution: ${x.materialName}",
      subtitle = "${SarimFormat.formatQty(x.unitsSold)} ${x.unitName} · ${SarimFormat.formatKg(x.totalKg)}",
      amountText = SarimFormat.formatRs(x.totalAmount),
      occurredOn = date, details = d.items,
    )
  }

  fun ledger(l: DailyLedgerEntity): RecycleInfo {
    val d = DetailList()
    val date = dateOf(l.dateStr, l.dateEpoch)
    d.text("Date", date); d.text("Type", l.type.nice())
    d.text("Mode", if (l.toMode.isNotBlank()) "${l.mode.nice()} -> ${l.toMode.nice()}" else l.mode.nice())
    d.money("Amount", l.amount, always = true)
    d.text("Party", l.party); d.text("Reference", l.refNo); d.text("Category", l.category)
    d.text("Note", l.note); d.text("Source", l.sourceType.nice())
    return RecycleInfo(
      title = "Ledger ${l.type.nice()}: ${l.mode.nice()}",
      subtitle = l.party.ifBlank { l.note },
      amountText = SarimFormat.formatRs(l.amount),
      occurredOn = date, details = d.items,
    )
  }

  fun stockTransfer(t: StockTransferEntity): RecycleInfo {
    val d = DetailList()
    val date = dateOf(t.dateStr, t.dateEpoch)
    d.text("Date", date); d.text("From store", t.fromStoreName); d.text("To store", t.toStoreName)
    d.kg("Quantity", t.quantityKg, always = true); d.text("Note", t.note)
    return RecycleInfo(
      title = "Stock Transfer: ${t.fromStoreName} -> ${t.toStoreName}",
      subtitle = t.note.ifBlank { "Inter-store transfer" },
      amountText = SarimFormat.formatKg(t.quantityKg),
      occurredOn = date, details = d.items,
    )
  }

  fun paymentTransfer(t: PaymentTransferEntity): RecycleInfo {
    val d = DetailList()
    val date = dateOf(t.dateStr, t.dateEpoch)
    d.text("Date", date); d.text("From", t.fromEntityName); d.text("To", t.toEntityName)
    d.money("Amount", t.amount, always = true); d.text("Note", t.note)
    return RecycleInfo(
      title = "Payment Transfer: ${t.fromEntityName} -> ${t.toEntityName}",
      subtitle = t.note.ifBlank { "Balance transfer" },
      amountText = SarimFormat.formatRs(t.amount),
      occurredOn = date, details = d.items,
    )
  }

  fun customer(c: CustomerEntity): RecycleInfo {
    val d = DetailList()
    d.text("Name", c.name); d.text("Phone", phones(c.phone)); d.text("Address", c.address)
    d.text("Ledger page", c.ledgerPage); if (c.isRepCustomer) d.text("Rep", c.repName)
    d.money("Opening debit", c.oldDebit); d.money("Current credit", c.currentCredit, always = true)
    d.kg("Total quantity", c.totalQuantityKg); d.money("Total sales", c.totalSaleValue)
    d.money("Total received", c.totalReceived)
    c.customSalePrice?.let { d.money("Custom price per kg", it) }
    return RecycleInfo(
      title = "Customer: ${c.name}",
      subtitle = PhoneNumbers.primary(c.phone).ifBlank { "Credit: ${SarimFormat.formatRs(c.currentCredit)}" },
      amountText = SarimFormat.formatRs(c.currentCredit),
      occurredOn = "", details = d.items,
    )
  }

  fun paymentEntity(e: PaymentEntityRecord): RecycleInfo {
    val d = DetailList()
    d.text("Name", e.name); d.text("Type", e.type.nice()); d.text("Phone", phones(e.phone))
    d.text("Address", e.address); d.text("Wallet", e.wallet); d.text("Ledger page", e.ledgerPage)
    d.text("Category", e.category)
    if (e.openingAmount != 0.0) d.money("Opening balance (${e.openingType.nice()})", e.openingAmount)
    d.money("Current balance", e.currentBalance, always = true); d.text("Notes", e.notes)
    return RecycleInfo(
      title = "Entity: ${e.name}",
      subtitle = PhoneNumbers.primary(e.phone).ifBlank { e.type.nice() },
      amountText = SarimFormat.formatRs(e.currentBalance),
      occurredOn = "", details = d.items,
    )
  }
}
