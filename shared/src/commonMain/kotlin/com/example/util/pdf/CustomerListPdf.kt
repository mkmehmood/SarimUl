package com.example.util.pdf

import com.example.data.local.CustomerEntity
import com.example.data.local.SaleTransactionEntity
import kotlin.math.abs
import com.example.util.format.PhoneNumbers
import com.example.util.format.SarimFormat
import com.example.util.format.rgbInt

/** One printed row of the customer list. */
data class CustomerListRow(
  val name: String,
  val phone: String,
  val address: String,
  val debit: Double,
  val credit: Double,
  val qty: Double,
  val lastSaleEpoch: Long?,
) {
  val net: Double get() = debit - credit
}

/**
 * "All Customers — Complete List" / "My Customers": rows and totals for the customer list,
 * shared through the same statement-style PDF / image / text / SMS sender as account statements.
 */
object CustomerListPdf {
  /** Builds rows from the customer records and their sales (debit − credit = running balance). */
  fun rowsFor(customers: List<CustomerEntity>, sales: List<SaleTransactionEntity>): List<CustomerListRow> {
    val byCustomer = sales.filter { !it.isDeleted }.groupBy { com.example.data.repository.SarimLinkEngine.liveKey(it.customerName, it.isRepSale) }
    val live = com.example.data.repository.SarimLinkEngine.liveBalances(sales)
    return customers.filter { !it.isDeleted }.map { c ->
      val key = com.example.data.repository.SarimLinkEngine.liveKey(c.name, c.isRepCustomer)
      val rows = byCustomer[key].orEmpty()
      // Same logic as the customer screen: live debt, received from the actual rows (never a stale stored total).
      val debt = if (rows.isNotEmpty()) (live[key] ?: 0.0).coerceAtLeast(0.0) else c.currentCredit.coerceAtLeast(0.0)
      val received = if (rows.isNotEmpty()) com.example.data.repository.SarimLinkEngine.periodTotals(rows).second else c.totalReceived.coerceAtLeast(0.0)
      CustomerListRow(
        name = c.name,
        phone = PhoneNumbers.primary(c.phone),
        address = c.address,
        debit = debt + received,
        credit = received,
        qty = if (rows.isNotEmpty()) rows.filter { it.mode == "SALE" }.sumOf { it.quantityKg } else c.totalQuantityKg,
        lastSaleEpoch = rows.maxOfOrNull { it.dateEpoch },
      )
    }.sortedByDescending { it.net }
  }

  private fun amt(v: Double) = SarimFormat.formatSouthAsian(v, 2, true)
  private fun rs(v: Double) = amt(v)

  /** Customer list as a [ReportSpec] (statement look, all five share formats). */
  fun spec(
    fileBase: String,
    title: String,
    name: String,
    rows: List<CustomerListRow>,
    privacyHidden: Boolean = false,
  ): ReportSpec {
    val mask = "••••"
    fun money(v: Double) = if (privacyHidden) mask else rs(v)
    var totDebt = 0.0; var totPaid = 0.0; var totQty = 0.0; var totNet = 0.0
    var debtors = 0; var settled = 0
    val body = rows.map { c ->
      val net = c.net
      totDebt += c.debit; totPaid += c.credit; totQty += c.qty; totNet += net
      if (net > 0.01) debtors++ else settled++
      listOf(
        c.name,
        PhoneNumbers.primary(c.phone),
        c.address.take(35),
        if (c.debit > 0) money(c.debit) else "-",
        if (c.credit > 0) money(c.credit) else "-",
        when {
          privacyHidden -> mask
          abs(net) < 0.01 -> "SETTLED"
          net > 0 -> rs(net)
          else -> rs(abs(net)) + " CR"
        },
        amt(c.qty),
        c.lastSaleEpoch?.let { SarimFormat.formatDate(it) } ?: "-",
      )
    }
    val columns = listOf(
      PdfColumn("Customer Name", 98f),
      PdfColumn("Phone", 62f),
      PdfColumn("Address", 78f),
      PdfColumn("Total Debit", 64f, right = true),
      PdfColumn("Total Credit", 64f, right = true),
      PdfColumn("Net Balance", 66f, right = true),
      PdfColumn("Qty (kg)", 45f, right = true),
      PdfColumn("Last Sale", 46f),
    )
    val netText = when {
      privacyHidden -> mask
      abs(totNet) < 0.01 -> "SETTLED"
      totNet > 0 -> rs(totNet)
      else -> rs(abs(totNet)) + " CR"
    }
    return ReportSpec(
      fileBase = fileBase,
      title = title,
      name = name,
      rangeLabel = "All Time",
      columns = columns,
      rows = body,
      summary = listOf(
        "Total Debit" to money(totDebt),
        "Total Credit" to money(totPaid),
        "Total Quantity (kg)" to amt(totQty),
        "With balance / Settled" to "$debtors / $settled",
      ),
      closingLabel = "Net Outstanding (${rows.size} customers)",
      closingValue = netText,
      accent = rgbInt(40, 167, 69),
    )
  }
}
