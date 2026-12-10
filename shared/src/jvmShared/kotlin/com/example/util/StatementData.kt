package com.example.util

import com.example.data.local.CalculatorSettlementEntity
import com.example.data.local.CustomerEntity
import com.example.data.local.PaymentEntityRecord
import com.example.data.local.PaymentTransactionEntity
import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import kotlin.math.abs

/** Everything the invoice picture needs for one day (web `invoicePaperHtml`). */
data class DayInvoiceData(
  val kind: StatementKind,
  val name: String,
  val phone: String,
  val dayKey: String,
  val dateLabel: String,
  val previous: String?,
  val lines: List<InvoiceLine>,
  val totals: List<InvoiceLine>,
  val dueLabel: String,
  val dueText: String,
  val dueNegative: Boolean,
  /** Opening balance, sold and received of the day: drive the dial arc (web `invoicePaperHtml`). */
  val opening: Double = 0.0,
  val sold: Double = 0.0,
  val got: Double = 0.0,
)

/**
 * Builds the account statements and day invoices of the three web ledgers (customer, rep customer,
 * payment entity) from Android records, and sends the invoice picture.
 */
object StatementData {
  fun rangeLabel(fromEpoch: Long, toEpoch: Long): String = when {
    fromEpoch <= 0L && toEpoch == Long.MAX_VALUE -> "All Time"
    fromEpoch > 0L && toEpoch != Long.MAX_VALUE && SarimFormat.startOfDay(fromEpoch) == SarimFormat.startOfDay(toEpoch) ->
      SarimFormat.formatDate(fromEpoch)
    else -> "${SarimFormat.formatDate(fromEpoch)} – ${SarimFormat.formatDate(toEpoch)}"
  }

  private fun endOfDay(epoch: Long): Long = SarimFormat.endOfDay(epoch)

  fun inRange(epoch: Long, from: Long, to: Long): Boolean = SarimFormat.isInDateRange(epoch, from, to)

  private fun rs(v: Double, hide: Boolean) = SarimFormat.formatRs(v, privacyHidden = hide)
  private fun amt(v: Double, hide: Boolean) = SarimFormat.formatRs(v, showSymbol = false, privacyHidden = hide)
  private fun ibalText(b: Double, hide: Boolean) = when {
    abs(b) < 0.01 -> "SETTLED"
    b > 0 -> amt(b, hide)
    else -> "${amt(-b, hide)} CR"
  }
  private fun kgNum(v: Double) = SarimFormat.formatQty(v, 3)
  private fun saleOrder(): Comparator<SaleTransactionEntity> = TxOrder.sales

  /**
   * Live running balance after each row, walked in statement order (web `_runBal`), instead of the
   * `balanceAfter` snapshot stored when the row was saved (which goes stale after edits / deletes).
   * Each row moves the balance by its ledger debit minus credit (allocations honored), so the previous
   * balance plus this row's amount always equals this row's balance.
   */
  private fun liveBalances(
    sorted: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
    honor: SarimLinkEngine.AllocHonor?,
  ): Map<String, Double> {
    val reconciled = SarimLinkEngine.reconciledRepReturnIds(settlements)
    var run = 0.0
    val out = HashMap<String, Double>(sorted.size * 2)
    sorted.forEach { t ->
      run = SarimLinkEngine.round2(run + SarimLinkEngine.ledgerDelta(t, reconciled, honor))
      out[t.id] = run
    }
    return out
  }
  /**
   * Paper-ledger allocation split, used only while it reproduces the live balance exactly. If the honored running
   * total ever differs from the live party balance (sum of each row's debt change) the statement falls back to the
   * plain per-row debt change, so the closing balance on the PDF, SMS and image always equals the live balance.
   */
  private fun reconciledHonor(
    sorted: List<SaleTransactionEntity>,
    settlements: List<CalculatorSettlementEntity>,
  ): SarimLinkEngine.AllocHonor? {
    val honor = SarimLinkEngine.allocHonor(sorted)
    val reconciled = SarimLinkEngine.reconciledRepReturnIds(settlements)
    var live = 0.0
    var honored = 0.0
    sorted.forEach { t ->
      live = SarimLinkEngine.round2(live + SarimLinkEngine.debtDelta(t, reconciled))
      honored = SarimLinkEngine.round2(honored + SarimLinkEngine.ledgerDelta(t, reconciled, honor))
    }
    return if (abs(live - honored) <= 0.01) honor else null
  }

  private fun payOrder() = compareBy<PaymentTransactionEntity>({ it.dateEpoch }, { it.createdAt })

  private fun isOldDebt(t: SaleTransactionEntity) = t.mode == "OLD_DEBT" || t.transactionType == "OLD_DEBT"

  private fun saleType(t: SaleTransactionEntity): String = when {
    t.isRepReturn -> "REP_RETURN"
    t.mode == "SALE" -> t.paymentType
    else -> t.mode
  }

  /** Web `buildSaleRow` type label (two-line labels use a line break). */
  private fun typeLabel(t: SaleTransactionEntity): String {
    val key = saleType(t)
    return when {
      t.transactionType == "OLD_DEBT" -> "OLD DEBT"
      key == "REP_RETURN" -> "REP RETURN"
      key == "CASH" -> "CASH"
      key == "CREDIT" -> "CREDIT"
      key == "PARTIAL_PAYMENT" -> "PARTIAL\nPAYMENT"
      key == "MONEY_OUT" -> "MONEY OUT"
      else -> key.replace('_', ' ')
    }
  }

  private fun fmtAmt(v: Double) = SarimFormat.formatSouthAsian(v, 2, true)

  /** Web `buildSaleRow` details column. */
  private fun saleDetails(t: SaleTransactionEntity, hide: Boolean): String {
    val key = saleType(t)
    fun at(price: Double) = if (price > 0.0) " @${amt(price, hide)}" else ""
    val qty = "${fmtAmt(t.quantityKg)} kg × ${amt(t.pricePerKg, hide)}"
    return when {
      t.transactionType == "OLD_DEBT" -> t.notes.ifBlank { "Previous balance" }.take(55)
      key == "CASH" -> qty + (if (t.storeName.isNotBlank()) "\n${t.storeName}" else "")
      key == "CREDIT" -> qty
      key == "REP_RETURN" -> {
        val e = t.expiredQtyKg
        val r = t.returnedQtyKg
        val base = if (e > 0.0) "Return ${fmtAmt(r)} kg | Expired credit ${fmtAmt(e)} kg${at(t.returnUnitPrice)}"
        else "Return ${fmtAmt(r)} kg${at(t.returnUnitPrice)}"
        base + if (t.returnValue > 0.0) " = ${amt(t.returnValue, hide)}" else ""
      }
      key == "COLLECTION" -> {
        val pay = t.amountReceived.takeIf { it > 0.0 } ?: t.collectedAmount.takeIf { it > 0.0 } ?: 0.0
        val expV = t.expiredValue.takeIf { it > 0.0 } ?: (t.expiredQtyKg * t.expiredUnitPrice)
        val hasExp = expV > 0.0 || t.expiredQtyKg > 0.0
        val hasPay = pay > 0.0 || t.expiredQtyKg <= 0.0
        listOfNotNull(
          if (hasPay) "Payment ${amt(pay.takeIf { it > 0.0 } ?: t.totalValue, hide)}" else null,
          if (hasExp) {
            "Expired credit " + (if (t.expiredQtyKg > 0.0) "${fmtAmt(t.expiredQtyKg)} kg" else amt(expV, hide)) +
              at(t.expiredUnitPrice) + (if (t.expiredQtyKg > 0.0) " = ${amt(expV, hide)}" else "")
          } else null,
        ).joinToString(" | ")
      }
      key == "PARTIAL_PAYMENT" -> "Partial payment received"
      key == "MONEY_OUT" -> "Cash paid out" + if (t.notes.isNotBlank()) "\n${t.notes}" else ""
      else -> ""
    }
  }

  /** Web balance cell: SETTLED / amount / "OVERPAID" over the amount. */
  private fun balDisplay(b: Double, hide: Boolean) = when {
    abs(b) < 0.01 -> "SETTLED"
    b > 0 -> amt(b, hide)
    else -> "OVERPAID\n${amt(-b, hide)}"
  }

  private fun dueWords(bal: Double, hide: Boolean, prefix: String = ""): String = when {
    abs(bal) < 0.01 -> "SETTLED"
    bal > 0 -> "Outstanding Due: $prefix${amt(bal, hide)}"
    else -> "Overpaid by: $prefix${amt(-bal, hide)}"
  }

  private val RED = rgbInt(220, 53, 69)
  private val GREEN = rgbInt(40, 167, 69)
  private val GRAY = rgbInt(100, 100, 100)
  private val BLUE = rgbInt(30, 80, 160)

  /** Customer / rep-customer statement for the From–To range. [allSales] must already be this customer's non-deleted sales. */
  fun salesStatement(
    kind: StatementKind,
    customer: CustomerEntity,
    allSales: List<SaleTransactionEntity>,
    from: Long,
    to: Long,
    hide: Boolean,
    settlements: List<CalculatorSettlementEntity> = emptyList(),
  ): StatementSpec {
    val sorted = allSales.filter { !it.isDeleted }.sortedWith(saleOrder())
    val honor = reconciledHonor(sorted, settlements)
    val live = liveBalances(sorted, settlements, honor)
    val reconciledReturns = SarimLinkEngine.reconciledRepReturnIds(settlements)
    val fromStart = if (from > 0L) SarimFormat.startOfDay(from) else Long.MIN_VALUE
    val inside = sorted.filter { inRange(it.dateEpoch, from, to) }
    val beforeRange = sorted.filter { it.dateEpoch < fromStart && !inRange(it.dateEpoch, from, to) }
    val hasPrior = beforeRange.isNotEmpty()
    val opening = SarimLinkEngine.round2(
      beforeRange.sumOf { SarimLinkEngine.ledgerDelta(it, reconciledReturns, honor) }
    )
    var run = opening
    var totDebit = 0.0
    var totCredit = 0.0
    val lines = buildList {
      if (hasPrior) {
        add(StatementLine("Prior", "OPENING", "Opening Balance", "", "", balDisplay(opening, hide).replace('\n', ' ')))
      }
      inside.forEach { t ->
        val split = SarimLinkEngine.ledgerSplit(t, t.totalValue, reconciledReturns, honor)
        val d = split.debit
        val c = split.credit
        totDebit += d
        totCredit += c
        run = SarimLinkEngine.round2(run + split.delta)
        add(
          StatementLine(
            date = if (isOldDebt(t)) "" else {
              val useSettledDate = (t.mode == "COLLECTION" || t.isCollection || (t.paymentType == "CREDIT" && t.creditReceived)) && !t.creditReceivedDate.isNullOrBlank()
              if (useSettledDate) SarimFormat.parseDateInput(t.creditReceivedDate!!)?.let { SarimFormat.formatDate(it) } ?: SarimFormat.formatDate(t.dateEpoch)
              else SarimFormat.formatDate(t.dateEpoch)
            },
            type = typeLabel(t),
            details = saleDetails(t, hide),
            debit = if (d > 0.0) amt(d, hide) else "-",
            credit = if (c > 0.0) amt(c, hide) else "-",
            balance = balDisplay(run, hide),
          )
        )
      }
    }
    val finalBal = run
    val showOpening = hasPrior && abs(opening) >= 0.01
    val pre = ""
    val closingColor = when {
      abs(finalBal) < 0.01 -> GRAY
      finalBal > 0 -> RED
      else -> GREEN
    }
    val totals = StatementTotals(
      fill = if (kind == StatementKind.REP) rgbInt(240, 235, 255) else rgbInt(245, 255, 245),
      top = if (showOpening) SummaryText("Opening Balance: $pre${amt(abs(opening), hide)}", BLUE) else null,
      left = SummaryText((if (showOpening) "Period Debit: " else "Total Debit (Sales): ") + pre + amt(totDebit, hide), RED),
      right = SummaryText((if (showOpening) "Period Credit: " else "Total Credit (Rcvd): ") + pre + amt(totCredit, hide), GREEN),
      closing = SummaryText(dueWords(finalBal, hide, pre), closingColor),
    )
    val isRep = kind == StatementKind.REP
    return StatementSpec(
      kind = kind,
      name = customer.name,
      phone = customer.phone,
      rangeLabel = rangeLabel(from, to),
      lines = lines,
      summary = emptyList(),
      closingLabel = dueWords(finalBal, hide),
      closingValue = "",
      closingForText = balDisplay(finalBal, hide).replace('\n', ' '),
      infoLeft = listOfNotNull(
        "Customer" to customer.name,
        customer.phone.takeIf { it.isNotBlank() }?.let { "Phone" to it },
        if (isRep) customer.repName.takeIf { it.isNotBlank() }?.let { "Sales Rep" to it }
        else customer.address.takeIf { it.isNotBlank() }?.let { "Address" to it.take(60) },
      ),
      hasPrior = hasPrior,
      totals = totals,
    )
  }

  private fun entityDelta(t: PaymentTransactionEntity): Double = when (t.type) {
    "PAYMENT_IN" -> t.amount
    "PAYMENT_OUT" -> -t.amount
    else -> 0.0
  }

  /** Entity rows in ledger order (day, then entry time): the single order every entity screen / PDF / SMS / image uses. */
  private fun entityLedgerOrder() =
    compareBy<PaymentTransactionEntity>({ SarimFormat.startOfDay(it.dateEpoch) }, { it.createdAt })

  /**
   * Live "balance after" of every entity transaction, walked oldest to newest and anchored on the entity's live
   * balance, so the last row always equals the live balance. Shared by the entity screen, statement PDF / SMS and
   * the day invoice image so they can never disagree.
   */
  fun entityLiveBalances(entity: PaymentEntityRecord, txs: List<PaymentTransactionEntity>): Map<String, Double> {
    val asc = txs.filter { !it.isDeleted }.sortedWith(entityLedgerOrder())
    var run = SarimLinkEngine.round2(entity.currentBalance - asc.sumOf { entityDelta(it) })
    val out = HashMap<String, Double>(asc.size * 2)
    asc.forEach { t ->
      run = SarimLinkEngine.round2(run + entityDelta(t))
      out[t.id] = run
    }
    return out
  }

  private fun entityBalances(entity: PaymentEntityRecord, txs: List<PaymentTransactionEntity>): List<Pair<PaymentTransactionEntity, Double>> {
    val live = entityLiveBalances(entity, txs)
    return txs.filter { !it.isDeleted && (it.type == "PAYMENT_IN" || it.type == "PAYMENT_OUT") }
      .sortedWith(entityLedgerOrder())
      .map { it to (live[it.id] ?: entity.currentBalance) }
  }

  private fun entityBalText(b: Double, hide: Boolean) = when {
    abs(b) < 0.01 -> "SETTLED"
    b < -0.005 -> "${amt(-b, hide)} REC"
    else -> amt(b, hide)
  }

  fun entityStatement(
    entity: PaymentEntityRecord,
    allTxs: List<PaymentTransactionEntity>,
    from: Long,
    to: Long,
    hide: Boolean,
  ): StatementSpec {
    val withBal = entityBalances(entity, allTxs)
    val fromStart = if (from > 0L) SarimFormat.startOfDay(from) else Long.MIN_VALUE
    val inside = withBal.filter { inRange(it.first.dateEpoch, from, to) }
    val prior = withBal.lastOrNull { SarimFormat.startOfDay(it.first.dateEpoch) < fromStart }
    val opening = prior?.second ?: 0.0
    var totOut = 0.0
    var totIn = 0.0
    val lines = buildList {
      if (prior != null) {
        add(StatementLine("Prior", "OPENING", "Opening Balance", "", "", entityBalText(opening, hide)))
      }
      inside.forEach { (t, b) ->
        val isIn = t.type == "PAYMENT_IN"
        if (isIn) totIn += t.amount else totOut += t.amount
        val txTypeLabel = when {
          t.isPayable && t.type == "PAYMENT_IN" -> "CREDIT PURCHASE"
          t.isPayable && t.type == "PAYMENT_OUT" -> "SUPPLIER PMT"
          else -> t.type
        }
        add(
          StatementLine(
            date = SarimFormat.formatDate(t.dateEpoch),
            type = txTypeLabel,
            details = t.description.ifBlank { "-" }.take(35),
            debit = if (!isIn) amt(t.amount, hide) else "-",
            credit = if (isIn) amt(t.amount, hide) else "-",
            balance = entityBalText(b, hide),
          )
        )
      }
    }
    val finalBal = inside.lastOrNull()?.second ?: opening
    val closing = entityBalText(finalBal, hide)
    val showOpening = prior != null && abs(opening) >= 0.01
    val isPayee = entity.type.equals("payee", true)
    val totals = StatementTotals(
      fill = rgbInt(245, 245, 245),
      top = if (showOpening) SummaryText("Opening Bal: ${amt(abs(opening), hide)}", BLUE) else null,
      left = SummaryText((if (showOpening) "Period OUT: " else "Total OUT: ") + amt(totOut, hide), RED),
      right = SummaryText((if (showOpening) "Period IN: " else "Cash IN: ") + amt(totIn, hide), GREEN),
      closing = SummaryText(
        "Net Balance: $closing",
        when {
          abs(finalBal) < 0.01 -> GRAY
          finalBal < 0 -> RED
          else -> GREEN
        },
      ),
    )
    return StatementSpec(
      kind = StatementKind.ENTITY,
      name = entity.name,
      phone = entity.phone,
      rangeLabel = rangeLabel(from, to),
      lines = lines,
      summary = emptyList(),
      closingLabel = "Net Balance: $closing",
      closingValue = "",
      closingForText = closing,
      infoLeft = listOfNotNull("Name" to entity.name, entity.phone.takeIf { it.isNotBlank() }?.let { "Phone" to it }),
      infoRight = if (entity.wallet.isNotBlank()) listOf("Wallet/Account" to entity.wallet) else emptyList(),
      hasPrior = prior != null,
      totals = totals,
      accent = if (isPayee) rgbInt(230, 100, 20) else rgbInt(0, 122, 200),
    )
  }

  // ---------- day invoices ----------

  private fun balText(b: Double, hide: Boolean) = when {
    abs(b) < 0.01 -> "SETTLED"
    b > 0 -> rs(b, hide)
    else -> "${rs(-b, hide)} CR"
  }

  /** Invoice of every entry of [dayKey] (yyyy-MM-dd) for a customer / rep customer, or null if the day is empty. */
  fun salesDayInvoice(
    kind: StatementKind,
    customer: CustomerEntity,
    allSales: List<SaleTransactionEntity>,
    dayKey: String,
    hide: Boolean,
    settlements: List<CalculatorSettlementEntity> = emptyList(),
  ): DayInvoiceData? {
    val sorted = allSales.filter { !it.isDeleted }.sortedWith(saleOrder())
    val live = liveBalances(sorted, settlements, reconciledHonor(sorted, settlements))
    val day = sorted.filter { SarimFormat.dateInput(it.dateEpoch) == dayKey }
    if (day.isEmpty()) return null
    val opening = sorted.lastOrNull { SarimFormat.dateInput(it.dateEpoch) < dayKey }?.let { live[it.id] } ?: 0.0
    val closing = live[day.last().id] ?: 0.0
    val lines = day.map { t ->
      val isReturn = t.isRepReturn || t.mode == "REP_RETURN" || t.paymentType == "REP_RETURN"
      val isPartial = t.paymentType == "PARTIAL_PAYMENT"
      val isCollection = t.mode == "COLLECTION" || isPartial
      val isOldDebt = t.transactionType == "OLD_DEBT"
      fun at(price: Double) = if (price > 0.0) " @${amt(price, hide)}" else ""
      when {
        isReturn -> {
          val e = t.expiredQtyKg; val r = t.returnedQtyKg
          InvoiceLine(
            if (e > 0) "Return | Expired credit" else "Return",
            if (e > 0) "${kgNum(r)} kg | ${kgNum(e)} kg${at(t.returnUnitPrice)}" else "${kgNum(r)} kg${at(t.returnUnitPrice)}",
            amt(t.returnValue.takeIf { it > 0.0 } ?: t.totalValue, hide), incoming = true,
          )
        }
        isCollection -> {
          val pay = t.amountReceived.takeIf { it > 0.0 } ?: t.totalValue
          val expV = t.expiredValue
          InvoiceLine(
            if (isPartial) "Partial payment" else if (expV > 0) "Payment | Expired credit" else "Collection",
            if (isPartial) "Payment received" else if (expV > 0) "${amt(pay, hide)} | ${kgNum(t.expiredQtyKg)} kg${at(t.expiredUnitPrice)}"
            else if (kind == StatementKind.REP) "Bulk payment" else "Amount received",
            amt(pay + expV, hide), incoming = true,
          )
        }
        t.mode == "MONEY_OUT" -> InvoiceLine("Money out", t.notes.ifBlank { "Paid out to customer" }, amt(t.totalValue.takeIf { it > 0.0 } ?: t.amountReceived, hide))
        isOldDebt -> InvoiceLine("Old debt", t.notes.ifBlank { "Previous balance" }, amt(t.totalValue, hide))
        else -> InvoiceLine(
          if (t.paymentType == "CASH") "Cash sale" else "Credit sale",
          "${kgNum(t.quantityKg)} kg @ ${amt(t.pricePerKg, hide)}",
          amt(t.totalValue, hide),
        )
      }
    }
    val sold = day.filter { it.mode == "SALE" && !(it.isRepReturn || it.paymentType == "REP_RETURN") }.sumOf { it.totalValue }
    val got = day.sumOf { t ->
      when {
        t.mode == "COLLECTION" -> t.amountReceived.takeIf { it > 0.0 } ?: t.totalValue
        t.mode == "SALE" && t.paymentType == "CASH" -> t.totalValue
        else -> 0.0
      }
    }
    val dueLabel = when {
      closing > 0.005 -> "Balance due"
      closing < -0.005 -> "Overpaid"
      else -> "Balance"
    }
    return DayInvoiceData(
      kind = kind,
      name = customer.name,
      phone = customer.phone,
      dayKey = dayKey,
      dateLabel = SarimFormat.formatDate(day.first().dateEpoch),
      previous = if (abs(opening) >= 0.01) ibalText(opening, hide) else null,
      lines = lines,
      totals = listOf(InvoiceLine("Received", "", amt(got, hide))),
      dueLabel = dueLabel,
      dueText = ibalText(closing, hide),
      dueNegative = closing < -0.005,
      opening = opening,
      sold = sold,
      got = got,
    )
  }

  fun entityDayInvoice(
    entity: PaymentEntityRecord,
    allTxs: List<PaymentTransactionEntity>,
    dayKey: String,
    hide: Boolean,
  ): DayInvoiceData? {
    val withBal = entityBalances(entity, allTxs)
    val day = withBal.filter { SarimFormat.dateInput(it.first.dateEpoch) == dayKey }
    if (day.isEmpty()) return null
    val closing = day.last().second
    val net = day.sumOf { (t, _) -> if (t.type == "PAYMENT_IN") t.amount else -t.amount }
    val opening = closing - net
    val totalIn = day.filter { it.first.type == "PAYMENT_IN" }.sumOf { it.first.amount }
    val totalOut = day.filter { it.first.type == "PAYMENT_OUT" }.sumOf { it.first.amount }
    val lines = day.map { (t, _) ->
      val isIn = t.type == "PAYMENT_IN"
      val lineTitle = when {
        t.isPayable && isIn -> "Credit purchase"
        t.isPayable && !isIn -> "Supplier payment"
        isIn -> "Payment in"
        else -> "Payment out"
      }
      InvoiceLine(lineTitle, t.description, amt(t.amount, hide), incoming = isIn)
    }
    val totals = buildList {
      if (totalIn > 0.005) add(InvoiceLine("Total in", "", amt(totalIn, hide)))
      if (totalOut > 0.005) add(InvoiceLine("Total out", "", amt(totalOut, hide)))
    }
    return DayInvoiceData(
      kind = StatementKind.ENTITY,
      name = entity.name,
      phone = entity.phone,
      dayKey = dayKey,
      dateLabel = SarimFormat.formatDate(day.first().first.dateEpoch),
      previous = if (abs(opening) >= 0.01) (if (opening < 0) "${amt(-opening, hide)} REC" else amt(opening, hide)) else null,
      lines = lines,
      totals = totals,
      dueLabel = if (closing < -0.005) "Receivable" else "Balance",
      dueText = if (closing < -0.005) "${amt(-closing, hide)} REC" else amt(maxOf(0.0, closing), hide),
      dueNegative = false,
    )
  }

}
