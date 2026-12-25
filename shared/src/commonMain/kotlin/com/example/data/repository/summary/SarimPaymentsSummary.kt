package com.example.data.repository.summary

import com.example.data.model.TimePeriod
import com.example.platform.PlatformTime
import com.example.util.format.SarimFormat
import kotlin.math.abs
import com.example.data.repository.SarimLinkEngine

data class EconomicHealthSummary(
  val directSalesCash: Double,
  val productionValue: Double,
  val soldStockValue: Double,
  val returnedStockValue: Double,
  val productionStockNet: Double,
  val representativeCollections: Double,
  val externalPaymentsReceived: Double,
  val externalPaymentsMade: Double,
  val operatingExpenses: Double,
  val operatingCashFlow: Double,
  val cashInHand: Double,
  val rawInventoryValue: Double,
  val formulaUnitsInventoryValue: Double,
  val directCustomerCredits: Double,
  val representativeCredits: Double,
  val totalReceivables: Double,
  val totalCurrentAssets: Double,
  val supplierPayables: Double,
  val entityPayables: Double,
  val totalAccountsPayable: Double,
  val totalCurrentLiabilities: Double,
  val netWorkingCapital: Double,
  val enterpriseValue: Double,
  val currentRatio: Double?,
  val quickRatio: Double?,
  val cashRatio: Double?,
  val trackerSalesCredits: Double,
  val trackerCalculatorCredits: Double,
  val trackerTotalCredits: Double,
)

/**
 * Economic Health Dashboard & Cash In Hand Tracker calculations (net cash and cash tracker).
 */
object SarimPaymentsSummary {

  fun cashTrackerWindow(period: TimePeriod, anchor: Long): Pair<Long, Long> {
    val dayStart = SarimFormat.startOfDay(anchor)
    val dayEnd = SarimFormat.endOfDay(anchor)
    val parts = PlatformTime.calendarParts(dayStart)
    return when (period) {
      TimePeriod.DAILY -> dayStart to dayEnd
      TimePeriod.WEEKLY -> PlatformTime.addDays(dayStart, -6, startOfDayResult = true) to dayEnd
      TimePeriod.MONTHLY -> {
        val start = PlatformTime.epochFromParts(parts.year, parts.month, 1)
        val end = PlatformTime.addMonths(start, 1) - 1L
        start to end
      }
      TimePeriod.YEARLY -> {
        val start = PlatformTime.epochFromParts(parts.year, 1, 1)
        val end = PlatformTime.epochFromParts(parts.year + 1, 1, 1) - 1L
        start to end
      }
      TimePeriod.ALL_TIME -> 0L to Long.MAX_VALUE
    }
  }

  fun periodRangeLabel(period: TimePeriod, anchorEpoch: Long): String = when (period) {
    TimePeriod.DAILY -> SarimFormat.formatDate(anchorEpoch)
    TimePeriod.WEEKLY -> "7 days ending ${SarimFormat.formatDate(anchorEpoch)}"
    TimePeriod.MONTHLY -> PlatformTime.formatPattern(anchorEpoch, "MMM yyyy")
    TimePeriod.YEARLY -> PlatformTime.calendarParts(anchorEpoch).year.toString()
    TimePeriod.ALL_TIME -> "All times"
  }

  fun computeHealthSummary(
    cashBreakdown: SarimLinkEngine.CashInHandBreakdown,
    credits: SarimLinkEngine.OutstandingCredits,
    rawInventoryValue: Double,
    formulaUnitsInventoryValue: Double,
    supplierPayables: Double,
    entityPayables: Double,
  ): EconomicHealthSummary {
    val directSalesCash = cashBreakdown.salesCash + cashBreakdown.collectionsCash - cashBreakdown.moneyOutCash
    val operatingExpenses = cashBreakdown.expensesCash + cashBreakdown.factoryAdditionalCost
    val operatingCashFlow = cashBreakdown.productionStockNet + directSalesCash + cashBreakdown.calcCash
    val cashInHand = cashBreakdown.netCash
    val directReceivables = credits.salesTabCredits
    val repReceivables = credits.calculatorCredits
    val totalReceivables = credits.total
    val currentAssets = cashInHand + rawInventoryValue + formulaUnitsInventoryValue + totalReceivables
    val totalAccountsPayable = supplierPayables + entityPayables
    val currentLiabilities = totalAccountsPayable
    val netWorkingCapital = currentAssets - currentLiabilities
    val currentRatio = if (currentLiabilities > 0.01) currentAssets / currentLiabilities else null
    val quickRatio = if (currentLiabilities > 0.01) (cashInHand + totalReceivables) / currentLiabilities else null
    val cashRatio = if (currentLiabilities > 0.01) cashInHand / currentLiabilities else null
    return EconomicHealthSummary(
      directSalesCash = directSalesCash,
      productionValue = cashBreakdown.productionValue,
      soldStockValue = cashBreakdown.soldStockValue,
      returnedStockValue = cashBreakdown.returnedStockValue,
      productionStockNet = cashBreakdown.productionStockNet,
      representativeCollections = cashBreakdown.calcCash,
      externalPaymentsReceived = cashBreakdown.paymentInCash,
      externalPaymentsMade = cashBreakdown.paymentOutCash,
      operatingExpenses = operatingExpenses,
      operatingCashFlow = operatingCashFlow,
      cashInHand = cashInHand,
      rawInventoryValue = rawInventoryValue,
      formulaUnitsInventoryValue = formulaUnitsInventoryValue,
      directCustomerCredits = directReceivables,
      representativeCredits = repReceivables,
      totalReceivables = totalReceivables,
      totalCurrentAssets = currentAssets,
      supplierPayables = supplierPayables,
      entityPayables = entityPayables,
      totalAccountsPayable = totalAccountsPayable,
      totalCurrentLiabilities = currentLiabilities,
      netWorkingCapital = netWorkingCapital,
      enterpriseValue = netWorkingCapital,
      currentRatio = currentRatio,
      quickRatio = quickRatio,
      cashRatio = cashRatio,
      trackerSalesCredits = credits.salesTabCredits,
      trackerCalculatorCredits = credits.rawCalculatorCredits,
      trackerTotalCredits = credits.rawTotal,
    )
  }

  /**
   * Formats signed financial totals (`Cash in Hand`, `Operating Cash Flow`, `Outstanding Credits`,
   * `Net Working Capital`) as plain magnitudes; deficit vs surplus is conveyed by colour and labels, never a sign.
   */
  fun formatHealthAmount(value: Double, hideMoney: Boolean = false): String {
    if (hideMoney) return "••••"
    if (value.isNaN() || value.isInfinite()) return "0"
    if (abs(value) < 0.005) return SarimFormat.formatRs(0.0)
    return SarimFormat.formatRs(abs(value))
  }

  fun formatRatio(value: Double?): String =
    value?.let { com.example.platform.SarimNumberFormat.fixed(it, 2) } ?: "N/A"
}
