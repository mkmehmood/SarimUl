package com.example

import com.example.data.local.SaleTransactionEntity
import com.example.data.repository.SarimLinkEngine
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression tests from the full purchase -> produce -> sell -> pay audit. Each case pins a place where Android's
 * arithmetic disagreed with the web app (checked with a headless run of the real repository code).
 */
class SarimCycleMathParityTest {
  private val day = 1_700_000_000_000L

  @Test fun round2RoundsTiesUpLikeTheWeb() {
    // JS: Math.round(479832.5) = 479833; kotlin.math.round gave 479832 (ties to even).
    assertEquals(4798.33, SarimLinkEngine.round2(4798.325), 1e-9)
    assertEquals(0.13, SarimLinkEngine.round2(0.125), 1e-9)
    assertEquals(0.14, SarimLinkEngine.round2(0.135), 1e-9)
    // The web adds +/-EPSILON before rounding, so negative ties also move away from zero.
    assertEquals(-0.13, SarimLinkEngine.round2(-0.125), 1e-9)
    assertEquals(0.0, SarimLinkEngine.round2(Double.NaN), 0.0)
  }

  private fun sale(
    id: String, name: String, pt: String, v: Double, rep: Boolean = false, mode: String = "SALE",
    creditReceived: Boolean = false, expiredValue: Double = 0.0, transactionType: String = "SALE",
  ) = SaleTransactionEntity(
    id = id, dateEpoch = day, mode = mode, customerId = "c-$name", customerName = name, totalValue = v, paymentType = pt,
    isRepSale = rep, repName = if (rep) "REP1" else "Direct", creditReceived = creditReceived,
    isCollection = mode == "COLLECTION", expiredValue = expiredValue, transactionType = transactionType,
  )

  @Test fun repCustomerRowsDoNotChangeTheBusinessCredits() {
    val direct = listOf(sale("a", "ALI", "CREDIT", 1000.0), sale("b", "ALI", "COLLECTION", 400.0, mode = "COLLECTION", creditReceived = true))
    val withRep = direct + listOf(
      sale("r1", "RC", "CREDIT", 9000.0, rep = true),
      sale("r2", "RC", "CASH", 500.0, rep = true),
      sale("r3", "RC", "COLLECTION", 2000.0, rep = true, mode = "COLLECTION", creditReceived = true),
    )
    val base = SarimLinkEngine.computeOutstandingCredits(direct, emptyList()).salesTabCredits
    assertEquals(600.0, base, 0.001)
    assertEquals(base, SarimLinkEngine.computeOutstandingCredits(withRep, emptyList()).salesTabCredits, 0.001)
  }

  @Test fun repCustomerRowsDoNotInflateSoldStockValueOrCash() {
    val direct = listOf(sale("a", "ALI", "CASH", 1000.0))
    val withRep = direct + listOf(
      sale("r1", "RC", "CREDIT", 9000.0, rep = true),
      sale("r3", "RC", "COLLECTION", 2000.0, rep = true, mode = "COLLECTION", creditReceived = true),
    )
    val a = SarimLinkEngine.computeCashInHandBreakdown(direct, emptyList(), emptyList(), emptyList())
    val b = SarimLinkEngine.computeCashInHandBreakdown(withRep, emptyList(), emptyList(), emptyList())
    assertEquals(a.soldStockValue, b.soldStockValue, 0.001)
    assertEquals(a.salesCash, b.salesCash, 0.001)
    assertEquals(a.netCash, b.netCash, 0.001)
  }

  @Test fun dashboardCredits_matchCustomerBalances_whenGoodsWereReturnedExpired() {
    val rows = listOf(
      sale("a", "ALI", "CREDIT", 1000.0),
      sale("c", "ALI", "COLLECTION", 400.0, mode = "COLLECTION", creditReceived = true, expiredValue = 200.0),
    )
    // Customer owes 1,000 - 400 cash - 200 expired goods = 400; the dashboard used to stop at 600.
    assertEquals(400.0, SarimLinkEngine.computeOutstandingCredits(rows, emptyList()).salesTabCredits, 0.001)
  }

  @Test fun openingDebt_isNotTreatedAsStockThatWasSold() {
    val plain = listOf(sale("a", "ALI", "CASH", 1000.0))
    val withOpening = plain + sale("o", "ALI", "CREDIT", 5000.0, mode = "OLD_DEBT", transactionType = "OLD_DEBT")
    val a = SarimLinkEngine.computeCashInHandBreakdown(plain, emptyList(), emptyList(), emptyList())
    val b = SarimLinkEngine.computeCashInHandBreakdown(withOpening, emptyList(), emptyList(), emptyList())
    assertEquals(a.soldStockValue, b.soldStockValue, 0.001)
    assertEquals(a.netCash, b.netCash, 0.001)
  }
}
