package com.example.util.pdf

import com.example.platform.epochMillis
import com.example.util.format.PhoneNumbers
import com.example.util.format.SarimFormat
import com.example.util.format.rgbInt

/** Report specs for the unified entity / expense exports and expense category history (no Android types). */
object ReportSpecs {
  /** File-name period key: today / week / month / all. */
  fun unifiedPeriodKey(periodLabel: String): String = when (periodLabel) {
    "Today" -> "today"
    "This Week" -> "week"
    "This Month" -> "month"
    else -> "all"
  }

  fun unifiedEntitiesSpec(
    periodLabel: String,
    entities: List<com.example.data.local.PaymentEntityRecord>,
    materials: List<com.example.data.local.RawMaterialEntity>,
    transactions: List<com.example.data.local.PaymentTransactionEntity>,
    privacyHidden: Boolean = false,
    purchases: List<com.example.data.local.RawMaterialPurchaseEntity> = emptyList(),
  ): ReportSpec {
    val supplierIds = com.example.data.repository.SarimLinkEngine.supplierIdSet(
      entities = entities,
      materials = materials,
      lots = purchases,
      payments = transactions,
    )
    val mergedEntityIds = transactions
      .filter { !it.isDeleted && !it.entityId.isNullOrBlank() && com.example.data.backup.YearCloseMerge.isMergedId(it.id) }
      .mapNotNull { it.entityId }.toSet()

    val sorted = entities.filter { !it.isDeleted && !it.isExpenseEntity }
      .map { ent ->
        val isSup = ent.isSupplier || ent.id in supplierIds
        // Same figure the Unified Records list shows (opening balance + supplier credits included).
        val bal = ent.currentBalance
        Triple(ent, isSup, bal)
      }
      .sortedByDescending { kotlin.math.abs(it.third) }

    var totPayable = 0.0
    var totReceivable = 0.0
    val rows = sorted.map { (ent, isSup, bal) ->
      if (bal > 0.01) totPayable += bal else if (bal < -0.01) totReceivable += kotlin.math.abs(bal)
      val status = when {
        kotlin.math.abs(bal) < 0.01 -> "SETTLED"
        bal > 0.01 -> "PAYABLE"
        else -> "RECEIVABLE"
      }
      val balDisp = if (status == "SETTLED") "SETTLED" else SarimFormat.formatRs(kotlin.math.abs(bal), false, privacyHidden)
      val role = when {
        isSup -> "SUPPLIER"
        ent.type.equals("payee", true) -> "PAYEE"
        else -> "PAYOR"
      }
      val source = (if (ent.id in mergedEntityIds) "Year-End / " else "") + if (isSup) "Inventory" else "Transactions"
      listOf(
        ent.name + if (ent.id in mergedEntityIds) " (Merged)" else "",
        role,
        PhoneNumbers.primary(ent.phone),
        source,
        balDisp,
        status,
      )
    }
    val columns = listOf(
      PdfColumn("Name", 136f),
      PdfColumn("Type", 64f),
      PdfColumn("Phone", 78f),
      PdfColumn("Source", 76f),
      PdfColumn("Balance", 94f, right = true),
      PdfColumn("Status", 75f, right = true),
    )
    val netPos = kotlin.math.abs(totReceivable - totPayable)
    val netTag = if (totReceivable > totPayable) "IN OUR FAVOR" else "NET PAYABLE"
    return ReportSpec(
      fileBase = "Unified_Statement_entities_${unifiedPeriodKey(periodLabel)}_${SarimFormat.dateInput(epochMillis())}",
      title = "Payment Entities — Balances & Ledger",
      name = "All Active Entities (${rows.size})",
      rangeLabel = periodLabel,
      columns = columns,
      rows = rows,
      summary = listOf(
        "Total Payables" to SarimFormat.formatRs(totPayable, false, privacyHidden),
        "Total Receivables" to SarimFormat.formatRs(totReceivable, false, privacyHidden),
      ),
      closingLabel = "Net Position ($netTag)",
      closingValue = SarimFormat.formatRs(netPos, false, privacyHidden),
      accent = rgbInt(0, 150, 136),
    )
  }

  fun unifiedExpensesSpec(
    periodLabel: String,
    expenses: List<com.example.data.local.PaymentTransactionEntity>,
    privacyHidden: Boolean = false,
  ): ReportSpec {
    val operating = expenses.filter { !it.isDeleted && it.type == "EXPENSE" }
      .sortedWith(compareBy<com.example.data.local.PaymentTransactionEntity> { if (com.example.data.backup.YearCloseMerge.isMergedId(it.id)) 0 else 1 }.thenBy { it.dateEpoch })
    val byName = linkedMapOf<String, Double>()
    operating.forEach { exp ->
      val key = exp.entityOrExpenseName.ifBlank { "Unnamed" }
      byName[key] = (byName[key] ?: 0.0) + exp.amount
    }
    val rows = operating.map { exp ->
      val isMerged = com.example.data.backup.YearCloseMerge.isMergedId(exp.id)
      listOf(
        SarimFormat.dateInput(exp.dateEpoch),
        exp.entityOrExpenseName.ifBlank { "-" } + if (isMerged) " (Merged)" else "",
        exp.category?.ifBlank { "operating" } ?: "operating",
        exp.description.ifBlank { "-" },
        SarimFormat.formatRs(exp.amount, false, privacyHidden),
      )
    }
    val columns = listOf(
      PdfColumn("Date", 68f),
      PdfColumn("Name / Vendor", 118f),
      PdfColumn("Category", 76f),
      PdfColumn("Description", 165f),
      PdfColumn("Amount", 96f, right = true),
    )
    val totalAmt = operating.sumOf { it.amount }
    val summary = if (byName.size > 1) {
      byName.entries.sortedByDescending { it.value }.map { (k, v) -> k to SarimFormat.formatRs(v, false, privacyHidden) }
    } else {
      emptyList()
    }
    return ReportSpec(
      fileBase = "Unified_Statement_expenses_${unifiedPeriodKey(periodLabel)}_${SarimFormat.dateInput(epochMillis())}",
      title = "Expenses — Transaction Records",
      name = "Operating Expenses (${rows.size})",
      rangeLabel = periodLabel,
      columns = columns,
      rows = rows,
      summary = summary,
      closingLabel = "Total Operating Expenses",
      closingValue = SarimFormat.formatRs(totalAmt, false, privacyHidden),
      accent = rgbInt(217, 119, 6),
    )
  }

  fun expenseCategorySpec(
    expenseName: String,
    rangeLabel: String,
    generatedLabel: String,
    expenses: List<com.example.data.local.PaymentTransactionEntity>,
    privacyHidden: Boolean = false,
  ): ReportSpec {
    val chronological = expenses
      .filter { !it.isDeleted && it.type == "EXPENSE" }
      .sortedWith(compareBy<com.example.data.local.PaymentTransactionEntity> { it.dateEpoch }.thenBy { it.createdAt })
    val merged = chronological.filter { com.example.data.backup.YearCloseMerge.isMergedId(it.id) }
    val normal = chronological.filterNot { com.example.data.backup.YearCloseMerge.isMergedId(it.id) }
    var running = 0.0
    val rows = (merged + normal).map { tx ->
      running += tx.amount
      val isMerged = com.example.data.backup.YearCloseMerge.isMergedId(tx.id)
      val desc = buildString {
        if (isMerged) append("[Year-End Summary] ")
        append(tx.description.ifBlank { "Operating expense" })
      }
      listOf(
        SarimFormat.dateInput(tx.dateEpoch),
        desc,
        if (tx.addToLedger) "Ledger" else "Payments",
        SarimFormat.formatRs(tx.amount, false, privacyHidden),
        SarimFormat.formatRs(running, false, privacyHidden),
      )
    }
    val columns = listOf(
      PdfColumn("Date", 74f),
      PdfColumn("Description", 205f),
      PdfColumn("Source", 66f),
      PdfColumn("Amount", 88f, right = true),
      PdfColumn("Running Total", 90f, right = true),
    )
    val totalAmt = chronological.sumOf { it.amount }
    val mergedAmt = merged.sumOf { it.amount }
    val summary = buildList {
      add("Period" to rangeLabel)
      add("Matching Records" to "${chronological.size}")
      if (merged.isNotEmpty()) {
        add("Year-End Opening Merged (${merged.size})" to SarimFormat.formatRs(mergedAmt, false, privacyHidden))
      }
    }
    val safeName = expenseName.replace(Regex("[^A-Za-z0-9]"), "_").ifBlank { "Expense" }
    return ReportSpec(
      fileBase = "Expense_${safeName}_${rangeLabel.replace(" ", "_")}_${SarimFormat.dateInput(epochMillis())}",
      title = "Expense History: $expenseName",
      name = expenseName,
      rangeLabel = rangeLabel,
      columns = columns,
      rows = rows,
      summary = summary,
      closingLabel = "Total ($expenseName)",
      closingValue = SarimFormat.formatRs(totalAmt, false, privacyHidden),
      accent = rgbInt(255, 149, 0),
      generatedLabel = generatedLabel,
    )
  }

}
