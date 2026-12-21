package com.example

import com.example.data.local.SaleTransactionEntity
import com.example.data.local.StockTransferEntity
import com.example.data.repository.RecycleBinDetails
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
    assertEquals("14 Nov 2023", info.occurredOn)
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
}
