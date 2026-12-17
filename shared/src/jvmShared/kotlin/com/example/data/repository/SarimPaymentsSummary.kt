package com.example.data.repository

import com.example.data.model.TimePeriod
import com.example.util.SarimFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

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
 * Pure Kotlin port of the web app's `#tab-payments` Economic Health Dashboard & Cash In Hand Tracker
 * calculations (`modules/utilities-sales.js::calculateNetCash` and `calculateCashTracker`).
 */
object SarimPaymentsSummary {

  fun cashTrackerWindow(period: TimePeriod, anchor: Long): Pair<Long, Long> {
    val dayStart = SarimFormat.startOfDay(anchor)
    val dayEnd = SarimFormat.endOfDay(anchor)
    val cal = Calendar.getInstance().apply { timeInMillis = dayStart }
    return when (period) {
      TimePeriod.DAILY -> dayStart to dayEnd
      TimePeriod.WEEKLY -> {
        cal.add(Calendar.DAY_OF_YEAR, -6)
        cal.timeInMillis to dayEnd
      }
      TimePeriod.MONTHLY -> {
        cal.set(Calendar.DAY_OF_MONTH, 1)
        val start = cal.timeInMillis
        cal.add(Calendar.MONTH, 1)
        cal.add(Calendar.MILLISECOND, -1)
        start to cal.timeInMillis
      }
      TimePeriod.YEARLY -> {
        cal.set(Calendar.DAY_OF_YEAR, 1)
        val start = cal.timeInMillis
        cal.add(Calendar.YEAR, 1)
        cal.add(Calendar.MILLISECOND, -1)
        start to cal.timeInMillis
      }
      TimePeriod.ALL_TIME -> 0L to Long.MAX_VALUE
    }
  }

  fun periodRangeLabel(period: TimePeriod, anchorEpoch: Long): String = when (period) {
    TimePeriod.DAILY -> SarimFormat.formatDate(anchorEpoch)
    TimePeriod.WEEKLY -> "7 days ending ${SarimFormat.formatDate(anchorEpoch)}"
    TimePeriod.MONTHLY -> SimpleDateFormat("MMM yyyy", Locale.US).format(Date(anchorEpoch))
    TimePeriod.YEARLY -> Calendar.getInstance().apply { timeInMillis = anchorEpoch }.get(Calendar.YEAR).toString()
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
   * `Net Working Capital`) with a leading "-" when negative so deficits are never mistaken for gains.
   */
  fun formatHealthAmount(value: Double, hideMoney: Boolean = false): String {
    if (hideMoney) return "••••"
    if (value.isNaN() || value.isInfinite()) return "0"
    if (abs(value) < 0.005) return SarimFormat.formatRs(0.0)
    return if (value < 0.0) "-${SarimFormat.formatRs(abs(value))}" else SarimFormat.formatRs(value)
  }

  fun formatRatio(value: Double?): String =
    value?.let { String.format(Locale.US, "%.2f", it) } ?: "N/A"
}
