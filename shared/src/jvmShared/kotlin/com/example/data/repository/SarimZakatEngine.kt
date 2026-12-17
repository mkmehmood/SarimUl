package com.example.data.repository

import com.example.data.local.CalculatorSettlementEntity
import com.example.data.local.DailyLedgerEntity
import com.example.data.local.JsonCodecs
import com.example.data.local.StoreEntity
import com.example.util.PdfColumn
import com.example.util.SarimFormat
import com.example.util.StatementPdfSpec
import com.example.util.StatementTotals
import com.example.util.rgbInt
import com.example.viewmodel.BusinessSnapshot
import java.util.Locale
import java.util.UUID
import kotlin.math.max

/**
 * Hanafi Sharia Nisab selection.
 * Under Hanafi fiqh (*Anfa' lil-Fuqara'*), Silver Nisab (52.5 tolas / 612.36 g) applies whenever
 * zakatable wealth combines cash, receivables, or trade inventory. Gold Nisab (7.5 tolas / 87.48 g)
 * applies only when an individual owns gold exclusively without silver, cash, or trade stock.
 */
enum class ZakatNisabStandard(
  val label: String,
  val shortLabel: String,
  val tolas: Double,
  val grams: Double,
) {
  SILVER("Silver Nisab (Hanafi)", "Silver 52.5 Tola", 52.5, 612.36),
  GOLD("Gold Nisab (Gold Only)", "Gold 7.5 Tola", 7.5, 87.48),
  CUSTOM("Custom Threshold", "Custom", 0.0, 0.0),
}

enum class ZakatPriceUnit(
  val label: String,
  val shortLabel: String,
  val gramsPerUnit: Double,
) {
  PER_TOLA("Per Tola (11.664 g)", "Per Tola", 11.664),
  PER_GRAM("Per Gram (1 g)", "Per Gram", 1.0),
}

enum class ZakatHawlCalendar(
  val label: String,
  val shortLabel: String,
  val ratePercent: Double,
) {
  LUNAR("Lunar / Hijri (2.5%)", "Lunar 2.5%", 2.5),
  SOLAR("Solar / Fiscal (2.577%)", "Solar 2.577%", 2.577),
}

enum class ZakatCustomCategory(
  val label: String,
  val isLiability: Boolean,
  val description: String,
) {
  CASH_SAVINGS("Personal Cash & Bank", false, "Personal cash on hand, bank savings, and prize bonds"),
  GOLD_BULLION("Gold (Jewelry, Bars, Coins)", false, "Resale value of all gold owned — zakatable in Hanafi fiqh even if worn"),
  SILVER_BULLION("Silver (Jewelry, Utensils, Bars)", false, "Resale value of all silver owned"),
  TRADE_AND_SHARES("Other Trade Stock / Investments", false, "External trade inventory, zakatable shares, or BC/committee receivable"),
  LOANS_RECEIVABLE("Personal Loans Given (Qard)", false, "Strong loans & refundable security deposits owed to you"),
  OTHER_ASSET("Other Zakatable Wealth", false, "Any other zakatable cash-equivalent assets"),
  DEBT_LIABILITY("Deductible Debt / Payable Due", true, "Immediate personal/business debts, bills, or payable commitments due"),
}

data class ZakatCustomItem(
  val id: String = "zk_${UUID.randomUUID().toString().take(12)}",
  val title: String,
  val category: ZakatCustomCategory = ZakatCustomCategory.CASH_SAVINGS,
  val amount: Double,
  val note: String = "",
  val enabled: Boolean = true,
)

data class ZakatConfig(
  val nisabStandard: ZakatNisabStandard = ZakatNisabStandard.SILVER,
  val priceUnit: ZakatPriceUnit = ZakatPriceUnit.PER_TOLA,
  val silverRate: Double = 0.0,
  val goldRate: Double = 0.0,
  val customNisabAmount: Double = 0.0,
  val hawlCalendar: ZakatHawlCalendar = ZakatHawlCalendar.LUNAR,
  val ownershipSharePercent: Double = 100.0,
  val includeCashAndBank: Boolean = true,
  val includeInventory: Boolean = true,
  val includeReceivables: Boolean = true,
  val includePayables: Boolean = true,
  val doubtfulDebtDeduction: Double = 0.0,
  val zakatAlreadyPaid: Double = 0.0,
  val customItems: List<ZakatCustomItem> = emptyList(),
  val updatedAt: Long = 0L,
)

data class ZakatAppBreakdown(
  val rawCashAndBankNet: Double,
  val usedOperationalCashFormula: Boolean,
  val productionTotalValue: Double,
  val soldViaSalesTabValue: Double,
  val productionReturnedValue: Double,
  val factoryProductionNet: Double,
  val salesAndRepCashNet: Double,
  val paymentsAndExpensesNet: Double,
  val cashChannelBalance: Double,
  val bankChannelBalance: Double,
  val otherChannelBalance: Double,
  val cashAndBankAsset: Double,
  val formulaUnitsTotal: Double,
  val rawMaterialsTotal: Double,
  val factoryInventoryTotal: Double,
  val directReceivablesTotal: Double,
  val repReceivablesTotal: Double,
  val entityReceivablesTotal: Double,
  val totalReceivables: Double,
  val supplierPayablesTotal: Double,
  val entityPayablesTotal: Double,
  val commissionPayablesTotal: Double,
  val totalPayables: Double,
  val includedAppAssetsFull: Double,
  val includedAppLiabilitiesFull: Double,
  val netBusinessWealthFull: Double,
  val ownershipShareFactor: Double,
  val shareAdjustedBusinessWealth: Double,
)

enum class ZakatEligibilityStatus {
  ZAKAT_DUE,
  BELOW_NISAB,
  RATE_REQUIRED,
}

data class ZakatSummary(
  val config: ZakatConfig,
  val app: ZakatAppBreakdown,
  val customAssetsTotal: Double,
  val customLiabilitiesTotal: Double,
  val doubtfulDebtDeducted: Double,
  val grossAssetsAfterShare: Double,
  val totalDeductionsAfterShare: Double,
  val rawNetZakatableWealth: Double,
  val netZakatableWealth: Double,
  val nisabThreshold: Double,
  val nisabConfigured: Boolean,
  val status: ZakatEligibilityStatus,
  val meetsNisab: Boolean,
  val ratePercent: Double,
  val estimatedZakatAtRate: Double,
  val grossZakatDue: Double,
  val advanceZakatPaid: Double,
  val remainingZakatPayable: Double,
)

object SarimZakatCodec {
  const val KV_USER_KEY = "zakat_settings_config"
  const val KV_COLLECTION = "zakat"

  fun encodeConfig(c: ZakatConfig): String {
    val map = linkedMapOf<String, Any?>(
      "nisabStandard" to c.nisabStandard.name,
      "priceUnit" to c.priceUnit.name,
      "silverRate" to c.silverRate,
      "goldRate" to c.goldRate,
      "customNisabAmount" to c.customNisabAmount,
      "hawlCalendar" to c.hawlCalendar.name,
      "ownershipSharePercent" to c.ownershipSharePercent,
      "includeCashAndBank" to c.includeCashAndBank,
      "includeInventory" to c.includeInventory,
      "includeReceivables" to c.includeReceivables,
      "includePayables" to c.includePayables,
      "doubtfulDebtDeduction" to c.doubtfulDebtDeduction,
      "zakatAlreadyPaid" to c.zakatAlreadyPaid,
      "updatedAt" to c.updatedAt,
      "customItems" to c.customItems.map { item ->
        linkedMapOf<String, Any?>(
          "id" to item.id,
          "title" to item.title,
          "category" to item.category.name,
          "amount" to item.amount,
          "note" to item.note,
          "enabled" to item.enabled,
        )
      },
    )
    return JsonCodecs.encodeMap(map)
  }

  fun decodeConfig(raw: String?): ZakatConfig {
    if (raw.isNullOrBlank()) return ZakatConfig()
    val obj = JsonCodecs.decodeObjectPreservingNulls(raw)
    if (obj.isEmpty()) return ZakatConfig()

    fun bool(key: String, default: Boolean): Boolean =
      (obj[key] as? Boolean) ?: obj[key]?.toString()?.toBooleanStrictOrNull() ?: default

    fun dbl(key: String, default: Double): Double =
      ((obj[key] as? Number)?.toDouble() ?: obj[key]?.toString()?.toDoubleOrNull() ?: default)
        .let { if (it.isFinite()) it else default }

    fun lng(key: String, default: Long): Long =
      (obj[key] as? Number)?.toLong() ?: obj[key]?.toString()?.toLongOrNull() ?: default

    fun <E : Enum<E>> enumVal(key: String, values: Array<E>, default: E): E {
      val name = obj[key]?.toString()?.trim().orEmpty()
      return values.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: default
    }

    val rawItems = obj["customItems"] as? List<*>
    val items = rawItems.orEmpty().mapNotNull { elem ->
      val m = elem as? Map<*, *> ?: return@mapNotNull null
      val title = m["title"]?.toString()?.trim().orEmpty()
      val amount = ((m["amount"] as? Number)?.toDouble() ?: m["amount"]?.toString()?.toDoubleOrNull() ?: 0.0)
        .let { if (it.isFinite() && it >= 0.0) it else 0.0 }
      if (title.isBlank()) return@mapNotNull null
      val catName = m["category"]?.toString()?.trim().orEmpty()
      val cat = ZakatCustomCategory.entries.firstOrNull { it.name.equals(catName, ignoreCase = true) }
        ?: ZakatCustomCategory.CASH_SAVINGS
      ZakatCustomItem(
        id = m["id"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
          ?: "zk_${UUID.randomUUID().toString().take(12)}",
        title = title,
        category = cat,
        amount = amount,
        note = m["note"]?.toString()?.trim().orEmpty(),
        enabled = (m["enabled"] as? Boolean) ?: m["enabled"]?.toString()?.toBooleanStrictOrNull() ?: true,
      )
    }

    val legacyInventory = if (obj.containsKey("includeRawMaterials") || obj.containsKey("includeFormulaUnits")) {
      bool("includeRawMaterials", true) || bool("includeFormulaUnits", true)
    } else {
      true
    }
    val legacyReceivables = if (
      obj.containsKey("includeDirectReceivables") ||
      obj.containsKey("includeRepReceivables") ||
      obj.containsKey("includeEntityReceivables")
    ) {
      bool("includeDirectReceivables", true) ||
        bool("includeRepReceivables", true) ||
        bool("includeEntityReceivables", true)
    } else {
      true
    }
    val legacyPayables = if (
      obj.containsKey("includeSupplierPayables") ||
      obj.containsKey("includeEntityPayables") ||
      obj.containsKey("includeCommissionPayables")
    ) {
      bool("includeSupplierPayables", true) ||
        bool("includeEntityPayables", true) ||
        bool("includeCommissionPayables", true)
    } else {
      true
    }

    return ZakatConfig(
      nisabStandard = enumVal("nisabStandard", ZakatNisabStandard.entries.toTypedArray(), ZakatNisabStandard.SILVER),
      priceUnit = enumVal("priceUnit", ZakatPriceUnit.entries.toTypedArray(), ZakatPriceUnit.PER_TOLA),
      silverRate = dbl("silverRate", 0.0).coerceAtLeast(0.0),
      goldRate = dbl("goldRate", 0.0).coerceAtLeast(0.0),
      customNisabAmount = dbl("customNisabAmount", 0.0).coerceAtLeast(0.0),
      hawlCalendar = enumVal("hawlCalendar", ZakatHawlCalendar.entries.toTypedArray(), ZakatHawlCalendar.LUNAR),
      ownershipSharePercent = dbl("ownershipSharePercent", 100.0).coerceIn(0.0, 100.0),
      includeCashAndBank = bool("includeCashAndBank", true),
      includeInventory = bool("includeInventory", legacyInventory),
      includeReceivables = bool("includeReceivables", legacyReceivables),
      includePayables = bool("includePayables", legacyPayables),
      doubtfulDebtDeduction = dbl("doubtfulDebtDeduction", 0.0).coerceAtLeast(0.0),
      zakatAlreadyPaid = dbl("zakatAlreadyPaid", 0.0).coerceAtLeast(0.0),
      customItems = items,
      updatedAt = lng("updatedAt", 0L),
    )
  }
}

object SarimZakatEngine {
  /**
   * Computes a complete Hanafi Sharia Zakat assessment combining live business data with
   * user-configured Nisab/Hawl parameters and custom personal/external additions or debts.
   *
   * Some production from the Production tab is sold via the Sales tab (direct, rep-linked, or
   * sales representatives), while remaining unsold production is assumed sold at factory level
   * (`productionStockNet = productionValue - soldStockValue + returnedStockValue`) directly into
   * Business Cash in Hand—matching Overview net profit and PaymentsTab Economic Health Dashboard,
   * without double-counting store stock.
   */
  fun compute(
    snapshot: BusinessSnapshot?,
    stores: List<StoreEntity> = emptyList(),
    dailyLedger: List<DailyLedgerEntity> = emptyList(),
    settlements: List<CalculatorSettlementEntity> = emptyList(),
    config: ZakatConfig = ZakatConfig(),
    sales: List<com.example.data.local.SaleTransactionEntity> = emptyList(),
    payments: List<com.example.data.local.PaymentTransactionEntity> = emptyList(),
    factoryBatches: List<com.example.data.local.FactoryBatchEntity> = emptyList(),
    productionEntries: List<com.example.data.local.ProductionEntryEntity> = emptyList(),
    expenses: List<com.example.data.local.ExpenseRecordEntity> = emptyList(),
  ): ZakatSummary {
    val activeLedger = dailyLedger.filter { !it.isDeleted }.sortedBy { it.dateEpoch }
    val channelBalances = linkedMapOf<String, Double>()
    activeLedger.forEach { entry ->
      when (entry.type) {
        "IN" -> channelBalances[entry.mode] = (channelBalances[entry.mode] ?: 0.0) + entry.amount
        "OUT" -> channelBalances[entry.mode] = (channelBalances[entry.mode] ?: 0.0) - entry.amount
        "TRANSFER" -> {
          channelBalances[entry.mode] = (channelBalances[entry.mode] ?: 0.0) - entry.amount
          if (entry.toMode.isNotBlank()) {
            channelBalances[entry.toMode] = (channelBalances[entry.toMode] ?: 0.0) + entry.amount
          }
        }
      }
    }
    var cashBal = 0.0
    var bankBal = 0.0
    var otherBal = 0.0
    channelBalances.forEach { (modeKey, bal) ->
      val isBank = modeKey.contains("bank", ignoreCase = true) ||
        modeKey.contains("hbl", ignoreCase = true) ||
        modeKey.contains("meezan", ignoreCase = true)
      val isCash = !isBank &&
        modeKey.contains("cash", ignoreCase = true) &&
        !modeKey.contains("jazz", ignoreCase = true)
      when {
        isBank -> bankBal += bal
        isCash -> cashBal += bal
        else -> otherBal += bal
      }
    }

    val hasOperationalLedgers =
      sales.isNotEmpty() ||
        productionEntries.isNotEmpty() ||
        payments.isNotEmpty() ||
        factoryBatches.isNotEmpty() ||
        expenses.isNotEmpty()

    val rawCashNet: Double
    val productionTotalValue: Double
    val soldViaSalesTabValue: Double
    val productionReturnedValue: Double
    val factoryProductionNet: Double
    val salesAndRepCashNet: Double
    val paymentsAndExpensesNet: Double
    if (hasOperationalLedgers) {
      val cashBreakdown = SarimLinkEngine.computeCashInHandBreakdown(
        sales = sales,
        settlements = settlements,
        payments = payments,
        factoryBatches = factoryBatches,
        cutoffEpoch = 0L,
        endEpoch = Long.MAX_VALUE,
        productions = productionEntries,
        expenses = expenses,
      )
      rawCashNet = cashBreakdown.netCash
      productionTotalValue = cashBreakdown.productionValue
      soldViaSalesTabValue = cashBreakdown.soldStockValue
      productionReturnedValue = cashBreakdown.returnedStockValue
      factoryProductionNet = cashBreakdown.productionStockNet
      salesAndRepCashNet =
        cashBreakdown.salesCash + cashBreakdown.collectionsCash - cashBreakdown.moneyOutCash + cashBreakdown.calcCash
      paymentsAndExpensesNet =
        cashBreakdown.paymentInCash - cashBreakdown.paymentOutCash - cashBreakdown.expensesCash - cashBreakdown.factoryAdditionalCost
    } else {
      rawCashNet = snapshot?.cashInHandBalance ?: (cashBal + bankBal + otherBal)
      productionTotalValue = 0.0
      soldViaSalesTabValue = 0.0
      productionReturnedValue = 0.0
      factoryProductionNet = 0.0
      salesAndRepCashNet = 0.0
      paymentsAndExpensesNet = 0.0
    }
    val cashAndBankAsset = max(0.0, rawCashNet)

    val formulaUnitsTotal = (snapshot?.formulaUnitsInventoryValue ?: 0.0).coerceAtLeast(0.0)
    val rawMaterialsTotal = (snapshot?.rawInventoryValue ?: 0.0).coerceAtLeast(0.0)
    val factoryInventoryTotal = formulaUnitsTotal + rawMaterialsTotal

    val directReceivablesTotal = if (sales.isNotEmpty()) {
      SarimLinkEngine.computeOutstandingCredits(sales = sales, settlements = emptyList()).salesTabCredits
    } else {
      snapshot?.directReceivables ?: 0.0
    }.coerceAtLeast(0.0)

    val repReceivablesTotal = if (hasOperationalLedgers && settlements.isNotEmpty()) {
      SarimLinkEngine.computeOutstandingCredits(sales = emptyList(), settlements = settlements).calculatorCredits
    } else {
      snapshot?.repReceivables ?: 0.0
    }.coerceAtLeast(0.0)

    val entityReceivablesTotal = (snapshot?.entityReceivables ?: 0.0).coerceAtLeast(0.0)
    val totalReceivables = directReceivablesTotal + repReceivablesTotal + entityReceivablesTotal

    val supplierPayablesTotal = (snapshot?.supplierPayables ?: 0.0).coerceAtLeast(0.0)
    val entityPayablesTotal = (snapshot?.entityPayables ?: 0.0).coerceAtLeast(0.0)
    val commissionPayablesTotal = settlements
      .filter { !it.isDeleted }
      .sumOf { it.commissionPayable.coerceAtLeast(0.0) }
    val totalPayables = supplierPayablesTotal + entityPayablesTotal + commissionPayablesTotal

    val includedAppAssetsFull =
      (if (config.includeCashAndBank) cashAndBankAsset else 0.0) +
        (if (config.includeInventory) factoryInventoryTotal else 0.0) +
        (if (config.includeReceivables) totalReceivables else 0.0)

    val includedAppLiabilitiesFull =
      if (config.includePayables) totalPayables else 0.0

    val netBusinessWealthFull = includedAppAssetsFull - includedAppLiabilitiesFull
    val shareFactor = (config.ownershipSharePercent.coerceIn(0.0, 100.0)) / 100.0
    val shareAdjustedBusinessWealth = netBusinessWealthFull * shareFactor

    val appBreakdown = ZakatAppBreakdown(
      rawCashAndBankNet = rawCashNet,
      usedOperationalCashFormula = hasOperationalLedgers,
      productionTotalValue = productionTotalValue,
      soldViaSalesTabValue = soldViaSalesTabValue,
      productionReturnedValue = productionReturnedValue,
      factoryProductionNet = factoryProductionNet,
      salesAndRepCashNet = salesAndRepCashNet,
      paymentsAndExpensesNet = paymentsAndExpensesNet,
      cashChannelBalance = cashBal,
      bankChannelBalance = bankBal,
      otherChannelBalance = otherBal,
      cashAndBankAsset = cashAndBankAsset,
      formulaUnitsTotal = formulaUnitsTotal,
      rawMaterialsTotal = rawMaterialsTotal,
      factoryInventoryTotal = factoryInventoryTotal,
      directReceivablesTotal = directReceivablesTotal,
      repReceivablesTotal = repReceivablesTotal,
      entityReceivablesTotal = entityReceivablesTotal,
      totalReceivables = totalReceivables,
      supplierPayablesTotal = supplierPayablesTotal,
      entityPayablesTotal = entityPayablesTotal,
      commissionPayablesTotal = commissionPayablesTotal,
      totalPayables = totalPayables,
      includedAppAssetsFull = includedAppAssetsFull,
      includedAppLiabilitiesFull = includedAppLiabilitiesFull,
      netBusinessWealthFull = netBusinessWealthFull,
      ownershipShareFactor = shareFactor,
      shareAdjustedBusinessWealth = shareAdjustedBusinessWealth,
    )

    val enabledCustom = config.customItems.filter { it.enabled && it.amount > 0.0 }
    val customAssetsTotal = enabledCustom.filter { !it.category.isLiability }.sumOf { it.amount }
    val customLiabilitiesTotal = enabledCustom.filter { it.category.isLiability }.sumOf { it.amount }
    val doubtfulDeducted = config.doubtfulDebtDeduction.coerceAtLeast(0.0)

    val grossAssetsAfterShare = (includedAppAssetsFull * shareFactor) + customAssetsTotal
    val totalDeductionsAfterShare =
      (includedAppLiabilitiesFull * shareFactor) + customLiabilitiesTotal + doubtfulDeducted
    val rawNetZakatableWealth = grossAssetsAfterShare - totalDeductionsAfterShare
    val netZakatableWealth = rawNetZakatableWealth.coerceAtLeast(0.0)

    val nisabThreshold = computeNisabThreshold(config)
    val nisabConfigured = nisabThreshold > 0.001
    val meetsNisab = nisabConfigured && netZakatableWealth + 1e-6 >= nisabThreshold

    val status = when {
      !nisabConfigured -> ZakatEligibilityStatus.RATE_REQUIRED
      meetsNisab -> ZakatEligibilityStatus.ZAKAT_DUE
      else -> ZakatEligibilityStatus.BELOW_NISAB
    }

    val ratePercent = config.hawlCalendar.ratePercent
    val estimatedAtRate = netZakatableWealth * (ratePercent / 100.0)
    val grossZakatDue = if (status == ZakatEligibilityStatus.ZAKAT_DUE) estimatedAtRate else 0.0
    val advancePaid = config.zakatAlreadyPaid.coerceAtLeast(0.0)
    val remainingPayable = if (status == ZakatEligibilityStatus.ZAKAT_DUE) {
      (grossZakatDue - advancePaid).coerceAtLeast(0.0)
    } else {
      0.0
    }

    return ZakatSummary(
      config = config,
      app = appBreakdown,
      customAssetsTotal = customAssetsTotal,
      customLiabilitiesTotal = customLiabilitiesTotal,
      doubtfulDebtDeducted = doubtfulDeducted,
      grossAssetsAfterShare = grossAssetsAfterShare,
      totalDeductionsAfterShare = totalDeductionsAfterShare,
      rawNetZakatableWealth = rawNetZakatableWealth,
      netZakatableWealth = netZakatableWealth,
      nisabThreshold = nisabThreshold,
      nisabConfigured = nisabConfigured,
      status = status,
      meetsNisab = meetsNisab,
      ratePercent = ratePercent,
      estimatedZakatAtRate = estimatedAtRate,
      grossZakatDue = grossZakatDue,
      advanceZakatPaid = advancePaid,
      remainingZakatPayable = remainingPayable,
    )
  }

  fun computeNisabThreshold(config: ZakatConfig): Double = when (config.nisabStandard) {
    ZakatNisabStandard.SILVER -> {
      val qty = if (config.priceUnit == ZakatPriceUnit.PER_TOLA) config.nisabStandard.tolas else config.nisabStandard.grams
      config.silverRate.coerceAtLeast(0.0) * qty
    }
    ZakatNisabStandard.GOLD -> {
      val qty = if (config.priceUnit == ZakatPriceUnit.PER_TOLA) config.nisabStandard.tolas else config.nisabStandard.grams
      config.goldRate.coerceAtLeast(0.0) * qty
    }
    ZakatNisabStandard.CUSTOM -> config.customNisabAmount.coerceAtLeast(0.0)
  }

  /** Converts stored Silver and Gold prices cleanly when switching between Tola (11.664 g) and Gram. */
  fun convertConfigUnit(config: ZakatConfig, targetUnit: ZakatPriceUnit): ZakatConfig {
    if (config.priceUnit == targetUnit) return config
    val factor = ZakatPriceUnit.PER_TOLA.gramsPerUnit // 11.664 g per tola
    fun round2(v: Double): Double = kotlin.math.round(v * 100.0) / 100.0
    val convSilver = when (targetUnit) {
      ZakatPriceUnit.PER_GRAM -> if (config.silverRate > 0.0) round2(config.silverRate / factor) else 0.0
      ZakatPriceUnit.PER_TOLA -> if (config.silverRate > 0.0) round2(config.silverRate * factor) else 0.0
    }
    val convGold = when (targetUnit) {
      ZakatPriceUnit.PER_GRAM -> if (config.goldRate > 0.0) round2(config.goldRate / factor) else 0.0
      ZakatPriceUnit.PER_TOLA -> if (config.goldRate > 0.0) round2(config.goldRate * factor) else 0.0
    }
    return config.copy(priceUnit = targetUnit, silverRate = convSilver, goldRate = convGold)
  }

  fun formatSummaryReport(
    summary: ZakatSummary,
    businessName: String,
    hideMoney: Boolean = false,
  ): String = buildString {
    fun rs(v: Double) = "Rs ${SarimFormat.formatRs(v, false, hideMoney)}"
    val cfg = summary.config
    val app = summary.app
    appendLine("HANAFI SHARIA ZAKAT STATEMENT")
    if (businessName.isNotBlank()) appendLine("Business: $businessName")
    appendLine("Date: ${SarimFormat.formatDate(System.currentTimeMillis())}")
    appendLine("Nisab Standard: ${cfg.nisabStandard.label}")
    appendLine("Hawl Calendar: ${cfg.hawlCalendar.label}")
    appendLine("Business Share: ${SarimFormat.formatQty(cfg.ownershipSharePercent, 1)}%")
    appendLine()
    appendLine("APP BUSINESS WEALTH:")
    if (cfg.includeCashAndBank) {
      appendLine("  + Cash in Hand (incl. Unsold Factory Production): ${rs(app.cashAndBankAsset)}")
      if (app.usedOperationalCashFormula) {
        appendLine("      • Unsold Production Assumed Sold: ${rs(app.factoryProductionNet)} (Prod ${rs(app.productionTotalValue)} - Sales Tab ${rs(app.soldViaSalesTabValue)} + Returns ${rs(app.productionReturnedValue)})")
        appendLine("      • Direct & Rep Cash In: ${rs(app.salesAndRepCashNet)} | Payments & Exp Net: ${rs(app.paymentsAndExpensesNet)}")
      }
    }
    if (cfg.includeInventory) {
      appendLine("  + Factory Inventory: ${rs(app.factoryInventoryTotal)} (Raw: ${rs(app.rawMaterialsTotal)}, Formula Units: ${rs(app.formulaUnitsTotal)})")
    }
    if (cfg.includeReceivables) {
      appendLine("  + Receivables: ${rs(app.totalReceivables)} (Customers: ${rs(app.directReceivablesTotal)}, Reps: ${rs(app.repReceivablesTotal)}, Entities: ${rs(app.entityReceivablesTotal)})")
    }
    if (cfg.includePayables) {
      appendLine("  - Deductible Payables: ${rs(app.totalPayables)} (Suppliers: ${rs(app.supplierPayablesTotal)}, Entities: ${rs(app.entityPayablesTotal)}, Rep Comm: ${rs(app.commissionPayablesTotal)})")
    }
    appendLine("  = Share-Adjusted Business Net: ${rs(app.shareAdjustedBusinessWealth)}")
    val enabledCustom = cfg.customItems.filter { it.enabled && it.amount > 0.0 }
    if (enabledCustom.isNotEmpty()) {
      appendLine()
      appendLine("CUSTOM ADDITIONS & DEDUCTIONS:")
      enabledCustom.forEach { item ->
        val sign = if (item.category.isLiability) "-" else "+"
        appendLine("  $sign ${item.title} (${item.category.label}): ${rs(item.amount)}")
      }
    }
    if (summary.doubtfulDebtDeducted > 0.0) {
      appendLine("  - Doubtful/Bad Debt Excluded: ${rs(summary.doubtfulDebtDeducted)}")
    }
    appendLine()
    appendLine("Gross Zakatable Assets: ${rs(summary.grossAssetsAfterShare)}")
    appendLine("Total Deductible Liabilities: ${rs(summary.totalDeductionsAfterShare)}")
    appendLine("Net Zakatable Wealth: ${rs(summary.netZakatableWealth)}")
    if (summary.nisabConfigured) {
      appendLine("Nisab Threshold: ${rs(summary.nisabThreshold)}")
    } else {
      appendLine("Nisab Threshold: Not set (enter market Silver/Gold rate)")
    }
    when (summary.status) {
      ZakatEligibilityStatus.ZAKAT_DUE -> {
        appendLine("Gross Zakat (${String.format(Locale.US, "%.3f", summary.ratePercent).trimEnd('0').trimEnd('.')}%): ${rs(summary.grossZakatDue)}")
        if (summary.advanceZakatPaid > 0.0) {
          appendLine("Advance Zakat Paid: -${rs(summary.advanceZakatPaid)}")
        }
        appendLine("REMAINING ZAKAT PAYABLE: ${rs(summary.remainingZakatPayable)}")
      }
      ZakatEligibilityStatus.BELOW_NISAB -> {
        appendLine("Status: Below Nisab — Zakat Due: Rs 0")
      }
      ZakatEligibilityStatus.RATE_REQUIRED -> {
        appendLine("Status: Nisab rate required (Estimated @ ${String.format(Locale.US, "%.3f", summary.ratePercent).trimEnd('0').trimEnd('.')}% = ${rs(summary.estimatedZakatAtRate)})")
      }
    }
  }.trimEnd()

  private fun urduCategoryLabel(cat: ZakatCustomCategory): String = when (cat) {
    ZakatCustomCategory.CASH_SAVINGS -> "ذاتی نقد اور بینک"
    ZakatCustomCategory.GOLD_BULLION -> "سونا"
    ZakatCustomCategory.SILVER_BULLION -> "چاندی"
    ZakatCustomCategory.TRADE_AND_SHARES -> "دیگر تجارتی مال / حصص"
    ZakatCustomCategory.LOANS_RECEIVABLE -> "قرضِ حسنہ / وصولی"
    ZakatCustomCategory.OTHER_ASSET -> "دیگر قابلِ زکوٰۃ مال"
    ZakatCustomCategory.DEBT_LIABILITY -> "واجب الادا قرض"
  }

  /**
   * Builds an authentic right-to-left Urdu A4 PDF specification for sharing or saving.
   */
  fun buildUrduPdfSpec(
    summary: ZakatSummary,
    businessName: String,
    hideMoney: Boolean = false,
    periodLabel: String = "",
    itemised: ZakatDetail? = null,
  ): StatementPdfSpec {
    fun rps(v: Double): String = "${SarimFormat.formatRs(v, false, hideMoney)} روپے"
    val now = System.currentTimeMillis()
    val generated = SarimFormat.formatDate(now)
    val cfg = summary.config
    val app = summary.app

    val nisabUrdu = when (cfg.nisabStandard) {
      ZakatNisabStandard.SILVER -> "نصابِ چاندی (52.5 تولہ)"
      ZakatNisabStandard.GOLD -> "نصابِ سونا (7.5 تولہ)"
      ZakatNisabStandard.CUSTOM -> "مخصوص نصاب"
    }
    val rateStr = String.format(Locale.US, "%.3f", summary.ratePercent).trimEnd('0').trimEnd('.')
    val hawlUrdu = when (cfg.hawlCalendar) {
      ZakatHawlCalendar.LUNAR -> "قمری سال ($rateStr%)"
      ZakatHawlCalendar.SOLAR -> "شمسی سال ($rateStr%)"
    }
    val unitUrdu = if (cfg.priceUnit == ZakatPriceUnit.PER_TOLA) "تولہ" else "گرام"
    val rateInfo = when (cfg.nisabStandard) {
      ZakatNisabStandard.SILVER -> if (cfg.silverRate > 0.0) "${rps(cfg.silverRate)} / $unitUrdu" else "درج نہیں"
      ZakatNisabStandard.GOLD -> if (cfg.goldRate > 0.0) "${rps(cfg.goldRate)} / $unitUrdu" else "درج نہیں"
      ZakatNisabStandard.CUSTOM -> if (cfg.customNisabAmount > 0.0) rps(cfg.customNisabAmount) else "درج نہیں"
    }

    // RTL column order: Left = Amount, Center = Details, Right = Item Title
    val columns = listOf(
      PdfColumn("رقم (روپے)", 125f, bold = true),
      PdfColumn("کیفیت و تفصیل", 205f, right = true),
      PdfColumn("مد / تفصیلِ اثاثہ", 185f, right = true, bold = true),
    )

    val rows = mutableListOf<List<String>>()
    /** Item rows under a group row: amount | note | indented title. */
    fun addItems(lines: List<ZakatDetailLine>?) {
      lines?.forEach { l -> rows += listOf(rps(l.amount), l.note, "    – ${l.title}") }
    }
    if (cfg.includeCashAndBank) {
      val detail = if (app.usedOperationalCashFormula) {
        "پیداوار ${rps(app.productionTotalValue)} − سیلز ٹیب ${rps(app.soldViaSalesTabValue)} + واپسی ${rps(app.productionReturnedValue)} = فیکٹری فروخت ${rps(app.factoryProductionNet)} · سیلز/ریپ نقد ${rps(app.salesAndRepCashNet)}"
      } else {
        "کیش: ${rps(app.cashChannelBalance)} · بینک: ${rps(app.bankChannelBalance)}"
      }
      rows += listOf("+ ${rps(app.cashAndBankAsset)}", detail, "نقد رقم اور کیش ان ہینڈ (بشمول غیر فروخت شدہ پیداوار)")
      addItems(itemised?.cash)
    }
    if (cfg.includeInventory) {
      rows += listOf(
        "+ ${rps(app.factoryInventoryTotal)}",
        "خام مال: ${rps(app.rawMaterialsTotal)} · فارمولا یونٹس: ${rps(app.formulaUnitsTotal)}",
        "فیکٹری اسٹاک (خام مال اور فارمولا یونٹس)",
      )
      if (itemised != null) {
        rows += listOf("+ ${rps(app.rawMaterialsTotal)}", "ہر خام مال، مقدار، لاگت اور سپلائر", "خام مال کی تفصیل")
        addItems(itemised.rawMaterials)
        rows += listOf("+ ${rps(app.formulaUnitsTotal)}", "ہر فارمولا کے تیار یونٹس × لاگت فی یونٹ", "فارمولا یونٹس کی تفصیل")
        addItems(itemised.formulaUnits)
      }
    }
    if (cfg.includeReceivables) {
      rows += listOf(
        "+ ${rps(app.totalReceivables)}",
        "کسٹمرز: ${rps(app.directReceivablesTotal)} · ریپس: ${rps(app.repReceivablesTotal)} · اینٹٹیز: ${rps(app.entityReceivablesTotal)}",
        "وصول طلب رقوم (دَین)",
      )
      if (itemised != null) {
        rows += listOf("+ ${rps(app.directReceivablesTotal)}", "ہر کسٹمر کا بقایا کریڈٹ", "کسٹمرز کا ادھار (تفصیل)")
        addItems(itemised.customerCredits)
        rows += listOf("+ ${rps(app.repReceivablesTotal)}", "ہر ریپ کا جاری کریڈٹ منہا وصولی", "ریپس کا ادھار (تفصیل)")
        addItems(itemised.repCredits)
        if (itemised.repCustomerMemo.isNotEmpty()) {
          rows += listOf(
            rps(itemised.repCustomerMemo.sumOf { it.amount }),
            "صرف معلومات کے لیے: یہ رقم ریپ کے ادھار میں پہلے ہی شامل ہے، دوبارہ نہیں جوڑی گئی",
            "ریپ کسٹمرز کے بقایا جات (یادداشت)",
          )
          addItems(itemised.repCustomerMemo)
        }
        rows += listOf("+ ${rps(app.entityReceivablesTotal)}", "ہر ادارے/فریق کا وصول طلب بقایا", "اینٹٹیز سے وصولی (تفصیل)")
        addItems(itemised.entityReceivables)
      }
    }
    if (cfg.includePayables) {
      rows += listOf(
        "− ${rps(app.totalPayables)}",
        "سپلائرز: ${rps(app.supplierPayablesTotal)} · اینٹٹیز: ${rps(app.entityPayablesTotal)} · کمیشن: ${rps(app.commissionPayablesTotal)}",
        "واجب الادا قرض اور بقایاجات (منہا)",
      )
      if (itemised != null) {
        rows += listOf("− ${rps(app.supplierPayablesTotal)}", "ہر سپلائر کا واجب الادا خام مال کا بل", "سپلائرز کے بقایا جات (تفصیل)")
        addItems(itemised.supplierPayables)
        rows += listOf("− ${rps(app.entityPayablesTotal)}", "ہر ادارے/فریق کا واجب الادا بقایا", "اینٹٹیز کے بقایا جات (تفصیل)")
        addItems(itemised.entityPayables)
        rows += listOf("− ${rps(app.commissionPayablesTotal)}", "ہر ریپ کا واجب الادا کمیشن", "ریپ کمیشن (تفصیل)")
        addItems(itemised.commissionPayables)
      }
    }
    if (cfg.ownershipSharePercent < 99.95) {
      rows += listOf(
        rps(app.shareAdjustedBusinessWealth),
        "کل خالص کاروباری مالیت: ${rps(app.netBusinessWealthFull)}",
        "آپ کا کاروباری حصہ (${SarimFormat.formatQty(cfg.ownershipSharePercent, 1)}%)",
      )
    }
    cfg.customItems.filter { it.enabled && it.amount > 0.0 }.forEach { item ->
      val sign = if (item.category.isLiability) "−" else "+"
      val note = item.note.ifBlank { urduCategoryLabel(item.category) }
      rows += listOf("$sign ${rps(item.amount)}", note, "${item.title} (${urduCategoryLabel(item.category)})")
    }
    if (summary.doubtfulDebtDeducted > 0.0) {
      rows += listOf("− ${rps(summary.doubtfulDebtDeducted)}", "دَینِ ضعیف / ناقابلِ وصول قرض کی کٹوتی", "مشکوک قرض (منہا)")
    }

    val summaryKv = buildList {
      add("کل قابلِ زکوٰۃ اثاثے" to rps(summary.grossAssetsAfterShare))
      add("کل واجب الادا کٹوتیاں" to "− ${rps(summary.totalDeductionsAfterShare)}")
      add("خالص قابلِ زکوٰۃ مالیت" to rps(summary.netZakatableWealth))
      add("نصاب کی حد" to if (summary.nisabConfigured) rps(summary.nisabThreshold) else "ریٹ مقرر نہیں")
      if (summary.status == ZakatEligibilityStatus.ZAKAT_DUE && summary.advanceZakatPaid > 0.0) {
        add("کل واجب زکوٰۃ ($rateStr%)" to rps(summary.grossZakatDue))
        add("ادا شدہ زکوٰۃ" to "− ${rps(summary.advanceZakatPaid)}")
      }
    }

    val closingKv = when (summary.status) {
      ZakatEligibilityStatus.ZAKAT_DUE -> "واجب الادا باقی زکوٰۃ ($rateStr%)" to rps(summary.remainingZakatPayable)
      ZakatEligibilityStatus.BELOW_NISAB -> "زکوٰۃ کی حیثیت (نصاب سے کم)" to "0 روپے (زکوٰۃ واجب نہیں)"
      ZakatEligibilityStatus.RATE_REQUIRED -> "تخمینی زکوٰۃ ($rateStr%)" to "${rps(summary.estimatedZakatAtRate)} (ریٹ درج کریں)"
    }

    val accent = when (summary.status) {
      ZakatEligibilityStatus.ZAKAT_DUE -> rgbInt(16, 130, 66)
      ZakatEligibilityStatus.BELOW_NISAB -> rgbInt(0, 100, 120)
      ZakatEligibilityStatus.RATE_REQUIRED -> rgbInt(168, 92, 0)
    }

    return StatementPdfSpec(
      fileBaseName = "Zakat_Urdu_${SarimFormat.dateInput(now)}",
      title = "حسابِ زکوٰۃ اسٹیٹمنٹ (حنفی فقہ)",
      rangeLabel = listOf(periodLabel, hawlUrdu, nisabUrdu).filter { it.isNotBlank() }.joinToString(" · "),
      accent = accent,
      infoLeft = listOfNotNull(
        "کاروبار" to businessName.ifBlank { "ذاتی و کاروباری حساب" },
        "کاروباری حصہ" to "${SarimFormat.formatQty(cfg.ownershipSharePercent, 1)}%",
      ),
      infoRight = listOf(
        "نصاب ریٹ" to rateInfo,
      ),
      generated = generated,
      footerStamp = "$generated ${SarimFormat.formatClock(now)}",
      sectionLabel = "کاروباری و ذاتی اثاثوں اور کٹوتیوں کی تفصیل",
      columns = columns,
      rows = rows,
      totals = StatementTotals(
        fill = rgbInt(244, 249, 245),
        kv = summaryKv,
        closingKv = closingKv,
      ),
      emptyText = "زکوٰۃ کے لیے کوئی مد منتخب نہیں کی گئی۔",
      isUrduRtl = true,
    )
  }
}
