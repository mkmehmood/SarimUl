package com.example

import com.example.data.local.SaleTransactionEntity
import com.example.data.local.StockTransferEntity
import com.example.data.repository.recycle.RecycleBinDetails
import com.example.data.repository.summary.SarimPaymentsSummary
import com.example.util.format.SarimFormat
import com.example.data.model.RecycleBinScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RecycleBinDetailsTest {
  private fun sale() = SaleTransactionEntity(
    dateEpoch = 1_700_000_000_000L,
    mode = "SALE",
    customerId = "c1",
    customerName = "Ali Traders",
    quantityKg = 1250.5,
    pricePerKg = 100.0,
    totalValue = 125_050.0,
    paymentType = "PARTIAL",
    amountReceived = 25_000.0,
    dateStr = "14 Nov 2023",
    timeStr = "10:15 AM",
    notes = "Deliver Monday",
  )

  @Test
  fun saleShowsOriginalDateAmountsAndFields() {
    val info = RecycleBinDetails.sale(sale())
    assertEquals(SarimFormat.formatDate(1_700_000_000_000L), info.occurredOn)
    assertEquals("1,25,050", info.amountText)
    assertEquals("1,250.5 kg · PARTIAL", info.subtitle)
    val byLabel = info.details.associateBy { it.label }
    assertEquals("Ali Traders", byLabel["Customer"]?.value)
    assertEquals("1,250.5 kg", byLabel["Quantity"]?.value)
    assertEquals("1,25,050", byLabel["Total value"]?.value)
    assertEquals("25,000", byLabel["Amount received"]?.value)
    assertEquals("Deliver Monday", byLabel["Notes"]?.value)
    assertTrue(byLabel["Total value"]!!.isMoney)
    assertTrue(byLabel["Quantity"]!!.isMoney.not())
  }

  @Test
  fun largeAmountsAreNeverShownAsRawDoubles() {
    val info = RecycleBinDetails.sale(sale().copy(totalValue = 12_500_000.0))
    assertEquals("1,25,00,000", info.amountText)
    assertTrue("E" !in info.amountText && ".0" !in info.amountText)
  }

  @Test
  fun quantityAmountsStayVisibleWhenMoneyIsHidden() {
    val t = StockTransferEntity(
      dateEpoch = 1_700_000_000_000L,
      fromStoreKey = "a", fromStoreName = "Store A",
      toStoreKey = "b", toStoreName = "Store B",
      quantityKg = 300.0, dateStr = "14 Nov 2023",
    )
    val info = RecycleBinDetails.stockTransfer(t)
    assertEquals("300 kg", RecycleBinScope.redactRecycleAmount(info.amountText, hideMoneyFigures = true))
    assertEquals("••••", RecycleBinScope.redactRecycleAmount(RecycleBinDetails.sale(sale()).amountText, hideMoneyFigures = true))
  }

  @Test
  fun repReturnShowsReturnedQuantityGoodsCreditAndExpiry() {
    val rr = sale().copy(
      mode = "REP_RETURN", paymentType = "REP_RETURN", isRepReturn = true, isRepSale = false,
      customerName = "NOMAN SHAH", repName = "NOMAN SHAH",
      quantityKg = 0.0, totalValue = 0.0,
      returnedQtyKg = 4.0, returnUnitPrice = 250.0, returnValue = 1_000.0,
      expiredQtyKg = 2.0, expiredUnitPrice = 250.0, expiredValue = 500.0, balanceAfter = 79_000.0,
    )
    val info = RecycleBinDetails.sale(rr)
    assertEquals("Rep Return: NOMAN SHAH", info.title)
    assertEquals("1,000", info.amountText)
    assertEquals("Returned 4 kg · Expired 2 kg", info.subtitle)
    val byLabel = info.details.associateBy { it.label }
    assertEquals("4 kg", byLabel["Returned quantity"]?.value)
    assertEquals("1,000", byLabel["Goods credit"]?.value)
    assertEquals("2 kg", byLabel["Expired quantity"]?.value)
    assertEquals("79,000", byLabel["Balance after"]?.value)
    assertTrue(byLabel["Quantity"] == null && byLabel["Total value"] == null)
  }

  @Test
  fun numbersNeverCarryCurrencyWordsOrSigns() {
    assertEquals("5,000", SarimFormat.formatRs(-5_000.0))
    assertEquals("5,000", SarimFormat.formatSignedRs(-5_000.0, isPlus = false))
    assertEquals("2.5 kg", SarimFormat.formatKg(-2.5))
    assertEquals("5,000", SarimPaymentsSummary.formatHealthAmount(-5_000.0))
    val shown = RecycleBinDetails.sale(sale().copy(balanceAfter = -79_000.0)).details.first { it.label == "Balance after" }.value
    assertTrue(shown.none { it == '-' || it == '+' || it == '−' } && !shown.contains("Rs", ignoreCase = true), shown)
  }
}
