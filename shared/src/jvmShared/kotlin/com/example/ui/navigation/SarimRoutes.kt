package com.example.ui.navigation

import com.example.data.model.MainTab
import com.example.data.model.StandaloneScreen
import java.net.URLDecoder
import java.net.URLEncoder

/** Percent-encoding equivalent to android.net.Uri.encode (spaces as %20, unreserved marks kept). */
internal object SarimUri {
  fun encode(s: String): String =
    URLEncoder.encode(s, "UTF-8")
      .replace("+", "%20").replace("%7E", "~").replace("%21", "!")
      .replace("%27", "'").replace("%28", "(").replace("%29", ")")
}

/**
 * Sealed class hierarchy defining all navigable screens in Sarim and their typed route helpers.
 */
sealed class SarimRoute(
  val route: String,
  val title: String,
  val isPrimaryDestination: Boolean = false,
) {
  // Primary Hub Views
  data object Dashboard : SarimRoute("dashboard", "Dashboard", isPrimaryDestination = true)
  data object Ledger : SarimRoute("ledger", "Daily Ledger", isPrimaryDestination = true)

  // Operational Tabs
  data object Production : SarimRoute("production", "Production")
  data object Sales : SarimRoute("sales", "Sales")
  data object Calculator : SarimRoute("calculator", "Calculator")
  data object Factory : SarimRoute("factory", "Factory")
  data object Payments : SarimRoute("payments", "Payments")
  data object RepSales : SarimRoute("rep_sales", "Rep Sales")

  // Admin & Detail Sub-Screens
  data object Settings : SarimRoute("settings", "SETTINGS")
  data object Approvals : SarimRoute("approvals", "APPROVALS")
  data object StockTransfer : SarimRoute("stock_transfer", "STOCK TRANSFER")
  data object PaymentTransfer : SarimRoute("payment_transfer", "PAYMENT TRANSFER")
  data object FormulaStore : SarimRoute("formula_store", "FORMULA STORE")
  data object BackupRestore : SarimRoute("backup_restore", "BACKUP & RESTORE")
  data object RecycleBin : SarimRoute("recycle_bin", "RECYCLE BIN")
  data object DatabaseStructure : SarimRoute("database_structure", "DATABASE STRUCTURE")
  data object SoundHaptics : SarimRoute("sound_haptics", "SOUND & HAPTICS")
  data object AppAccounts : SarimRoute("app_accounts", "APP ACCOUNTS")
  data object StoreManager : SarimRoute("store_manager", "STORE MANAGER")
  data object ZakatCalculator : SarimRoute("zakat_calculator", "ZAKAT CALCULATOR")
  data object CloseFinancialYear : SarimRoute("close_financial_year", "CLOSE FINANCIAL YEAR")

  data class AddEntity(val entityId: String? = null) :
    SarimRoute(ROUTE, if (entityId == null) "ADD ENTITY" else "EDIT ENTITY") {
    companion object {
      const val ARG = "entityId"
      const val ROUTE = "add_entity?$ARG={$ARG}"
      fun createRoute(entityId: String? = null): String =
        if (entityId.isNullOrBlank()) "add_entity" else "add_entity?$ARG=${SarimUri.encode(entityId)}"
    }
  }

  data class AddRawMaterial(val materialId: String? = null) :
    SarimRoute(ROUTE, "PURCHASE ENTRY") {
    companion object {
      const val ARG = "materialId"
      const val ROUTE = "add_raw_material?$ARG={$ARG}"
      fun createRoute(materialId: String? = null): String =
        if (materialId.isNullOrBlank()) "add_raw_material" else "add_raw_material?$ARG=${SarimUri.encode(materialId)}"
    }
  }

  /** Raw material distribution (sale out of stock + receivable) - its own screen, separate from purchases. */
  data class DistributeRawMaterial(val materialId: String? = null) :
    SarimRoute(ROUTE, "DISTRIBUTION ENTRY") {
    companion object {
      const val ARG = "materialId"
      const val ROUTE = "distribute_raw_material?$ARG={$ARG}"
      fun createRoute(materialId: String? = null): String =
        if (materialId.isNullOrBlank()) "distribute_raw_material" else "distribute_raw_material?$ARG=${SarimUri.encode(materialId)}"
    }
  }

  data class FormulaEdit(val formulaId: String? = null) :
    SarimRoute(ROUTE, if (formulaId == null) "NEW FORMULA" else "EDIT FORMULA") {
    companion object {
      const val ARG = "formulaId"
      const val ROUTE = "formula_edit?$ARG={$ARG}"
      fun createRoute(formulaId: String? = null): String =
        if (formulaId.isNullOrBlank()) "formula_edit" else "formula_edit?$ARG=${SarimUri.encode(formulaId)}"
    }
  }

  data class Batching(val savedId: String? = null) :
    SarimRoute(ROUTE, "BATCHING") {
    companion object {
      const val ARG = "savedId"
      const val ROUTE = "batching?$ARG={$ARG}"
      fun createRoute(savedId: String? = null): String =
        if (savedId.isNullOrBlank()) "batching" else "batching?$ARG=${SarimUri.encode(savedId)}"
    }
  }

  data class BatchCorrection(val savedId: String? = null) :
    SarimRoute(ROUTE, "BATCH CORRECTION") {
    companion object {
      const val ARG = "savedId"
      const val ROUTE = "batch_correction?$ARG={$ARG}"
      fun createRoute(savedId: String? = null): String =
        if (savedId.isNullOrBlank()) "batch_correction" else "batch_correction?$ARG=${SarimUri.encode(savedId)}"
    }
  }

  data class CustomerDetails(val customerId: String) : SarimRoute(ROUTE, "") {
    companion object {
      const val ARG = "customerId"
      const val ROUTE = "customer_details/{$ARG}"
      fun createRoute(customerId: String): String = "customer_details/${SarimUri.encode(customerId.ifBlank { "_" })}"
    }
  }

  data class CustomerEdit(val customerId: String? = null) :
    SarimRoute(ROUTE, if (customerId == null) "ADD CUSTOMER" else "EDIT CUSTOMER") {
    companion object {
      const val ARG = "customerId"
      const val ROUTE = "customer_edit?$ARG={$ARG}"
      fun createRoute(customerId: String? = null): String =
        if (customerId.isNullOrBlank()) "customer_edit" else "customer_edit?$ARG=${SarimUri.encode(customerId)}"
    }
  }

  data class RepCustomerDetails(val customerId: String) : SarimRoute(ROUTE, "") {
    companion object {
      const val ARG = "customerId"
      const val ROUTE = "rep_customer_details/{$ARG}"
      fun createRoute(customerId: String): String = "rep_customer_details/${SarimUri.encode(customerId.ifBlank { "_" })}"
    }
  }

  data class RepCustomerEdit(val customerId: String? = null) :
    SarimRoute(ROUTE, if (customerId == null) "ADD REP CUSTOMER" else "EDIT REP CUSTOMER") {
    companion object {
      const val ARG = "customerId"
      const val ROUTE = "rep_customer_edit?$ARG={$ARG}"
      fun createRoute(customerId: String? = null): String =
        if (customerId.isNullOrBlank()) "rep_customer_edit" else "rep_customer_edit?$ARG=${SarimUri.encode(customerId)}"
    }
  }

  data class EntityDetails(val entityId: String) : SarimRoute(ROUTE, "") {
    companion object {
      const val ARG = "entityId"
      const val ROUTE = "entity_details/{$ARG}"
      fun createRoute(entityId: String): String = "entity_details/${SarimUri.encode(entityId.ifBlank { "_" })}"
    }
  }

  data class ExpenseDetails(val expenseName: String) : SarimRoute(ROUTE, "EXPENSE DETAILS") {
    companion object {
      const val ARG = "expenseName"
      const val ROUTE = "expense_details/{$ARG}"
      fun createRoute(expenseName: String): String = "expense_details/${SarimUri.encode(expenseName.ifBlank { "_" })}"
    }
  }

  companion object {
    fun routeForTab(tab: MainTab): String = when (tab) {
      MainTab.OVERVIEW -> Dashboard.route
      MainTab.PRODUCTION -> Production.route
      MainTab.SALES -> Sales.route
      MainTab.CALCULATOR -> Calculator.route
      MainTab.FACTORY -> Factory.route
      MainTab.PAYMENTS -> Payments.route
      MainTab.REP_SALES -> RepSales.route
    }

    fun tabForRoute(route: String?): MainTab? = when (route) {
      Dashboard.route -> MainTab.OVERVIEW
      Production.route -> MainTab.PRODUCTION
      Sales.route -> MainTab.SALES
      Calculator.route -> MainTab.CALCULATOR
      Factory.route -> MainTab.FACTORY
      Payments.route -> MainTab.PAYMENTS
      RepSales.route -> MainTab.REP_SALES
      else -> null
    }

    fun routeForStandalone(screen: StandaloneScreen): String = when (screen) {
      StandaloneScreen.Settings -> Settings.route
      StandaloneScreen.Approvals -> Approvals.route
      StandaloneScreen.DailyLedger -> Ledger.route
      StandaloneScreen.StockTransfer -> StockTransfer.route
      StandaloneScreen.PaymentTransfer -> PaymentTransfer.route
      is StandaloneScreen.AddEntity -> AddEntity.createRoute(screen.entityId)
      is StandaloneScreen.AddRawMaterial -> AddRawMaterial.createRoute(screen.materialId)
      is StandaloneScreen.DistributeRawMaterial -> DistributeRawMaterial.createRoute(screen.materialId)
      StandaloneScreen.FormulaStore -> FormulaStore.route
      is StandaloneScreen.FormulaEdit -> FormulaEdit.createRoute(screen.formulaId)
      is StandaloneScreen.Batching -> Batching.createRoute(screen.savedId)
      is StandaloneScreen.BatchCorrection -> BatchCorrection.createRoute(screen.savedId)
      StandaloneScreen.BackupRestore -> BackupRestore.route
      StandaloneScreen.RecycleBin -> RecycleBin.route
      StandaloneScreen.DatabaseStructure -> DatabaseStructure.route
      StandaloneScreen.SoundHaptics -> SoundHaptics.route
      StandaloneScreen.AppAccounts -> AppAccounts.route
      StandaloneScreen.StoreManager -> StoreManager.route
      StandaloneScreen.ZakatCalculator -> ZakatCalculator.route
      StandaloneScreen.CloseFinancialYear -> CloseFinancialYear.route
      is StandaloneScreen.CustomerDetails -> CustomerDetails.createRoute(screen.customerId)
      is StandaloneScreen.CustomerEdit -> CustomerEdit.createRoute(screen.customerId)
      is StandaloneScreen.RepCustomerDetails -> RepCustomerDetails.createRoute(screen.customerId)
      is StandaloneScreen.RepCustomerEdit -> RepCustomerEdit.createRoute(screen.customerId)
      is StandaloneScreen.EntityDetails -> EntityDetails.createRoute(screen.entityId)
      is StandaloneScreen.ExpenseDetails -> ExpenseDetails.createRoute(screen.expenseName)
    }

    fun isTopBarPrimaryRoute(route: String?): Boolean {
      return route == Dashboard.route ||
        route == Ledger.route ||
        tabForRoute(route) != null
    }

    /**
     * Detail/record screens that render their own content header and therefore
     * show no title text in the shell top bar (Customer, Entity and Rep Customer screens).
     */
    fun hidesHeaderTitle(route: String?): Boolean =
      route?.startsWith("customer_details") == true ||
        route?.startsWith("add_entity") == true ||
        route?.startsWith("rep_customer_details") == true ||
        route?.startsWith("rep_customer_edit") == true

    fun titleForRoute(route: String?, isCloseFinYear: Boolean = false): String? = when {
      route == Dashboard.route || tabForRoute(route) != null -> null
      route == Ledger.route -> "DAILY LEDGER"
      route == Settings.route -> "SETTINGS"
      route == Approvals.route -> "APPROVALS"
      route == StockTransfer.route -> "STOCK TRANSFER"
      route == PaymentTransfer.route -> "PAYMENT TRANSFER"
      route?.startsWith("add_raw_material") == true -> "PURCHASE ENTRY"
      route?.startsWith("distribute_raw_material") == true -> "DISTRIBUTION ENTRY"
      route == FormulaStore.route -> "FORMULA STORE"
      route?.startsWith("formula_edit") == true -> "FORMULA EDITOR"
      route?.startsWith("batching") == true -> "BATCHING"
      route?.startsWith("batch_correction") == true -> "BATCH CORRECTION"
      route == BackupRestore.route -> "BACKUP & RESTORE"
      route == RecycleBin.route -> "RECYCLE BIN"
      route == DatabaseStructure.route -> "DATABASE STRUCTURE"
      route == SoundHaptics.route -> "SOUND & HAPTICS"
      route == AppAccounts.route -> "APP ACCOUNTS"
      route == StoreManager.route -> "STORE MANAGER"
      route == ZakatCalculator.route -> "ZAKAT CALCULATOR"
      route == CloseFinancialYear.route || isCloseFinYear -> "CLOSE FINANCIAL YEAR"
      route?.startsWith("customer_edit") == true -> "CUSTOMER DETAILS"
      route?.startsWith("expense_details") == true -> "EXPENSE DETAILS"
      else -> null
    }

    fun fromRoute(route: String?): SarimRoute? = when {
      route == Dashboard.route -> Dashboard
      route == Ledger.route -> Ledger
      route == Production.route -> Production
      route == Sales.route -> Sales
      route == Calculator.route -> Calculator
      route == Factory.route -> Factory
      route == Payments.route -> Payments
      route == RepSales.route -> RepSales
      route == Settings.route -> Settings
      route == Approvals.route -> Approvals
      route == StockTransfer.route -> StockTransfer
      route == PaymentTransfer.route -> PaymentTransfer
      route == FormulaStore.route -> FormulaStore
      route == BackupRestore.route -> BackupRestore
      route == RecycleBin.route -> RecycleBin
      route == DatabaseStructure.route -> DatabaseStructure
      route == SoundHaptics.route -> SoundHaptics
      route == AppAccounts.route -> AppAccounts
      route == StoreManager.route -> StoreManager
      route == ZakatCalculator.route -> ZakatCalculator
      route == CloseFinancialYear.route -> CloseFinancialYear
      route?.startsWith("add_entity") == true -> AddEntity()
      route?.startsWith("add_raw_material") == true -> AddRawMaterial()
      route?.startsWith("distribute_raw_material") == true -> DistributeRawMaterial()
      route?.startsWith("formula_edit") == true -> FormulaEdit()
      route?.startsWith("batching") == true -> Batching()
      route?.startsWith("batch_correction") == true -> BatchCorrection()
      route?.startsWith("customer_details") == true -> CustomerDetails("")
      route?.startsWith("customer_edit") == true -> CustomerEdit()
      route?.startsWith("rep_customer_details") == true -> RepCustomerDetails("")
      route?.startsWith("rep_customer_edit") == true -> RepCustomerEdit()
      route?.startsWith("entity_details") == true -> EntityDetails("")
      route?.startsWith("expense_details") == true -> ExpenseDetails("")
      else -> null
    }

    /** Extracts a decoded query (`?arg=...`) or trailing path (`prefix/{arg}`) argument from [route]. */
    fun extractArg(route: String?, queryKey: String? = null): String? {
      if (route.isNullOrBlank()) return null
      val qIdx = route.indexOf('?')
      if (qIdx >= 0) {
        val query = route.substring(qIdx + 1)
        val pairs = query.split('&')
        val matched = pairs.firstOrNull { pair ->
          val key = pair.substringBefore('=')
          queryKey == null || key == queryKey
        } ?: return null
        val rawVal = matched.substringAfter('=', "").trim()
        if (rawVal.isEmpty() || rawVal.startsWith("{")) return null
        return runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal)
      }
      val slashIdx = route.indexOf('/')
      if (slashIdx >= 0 && slashIdx < route.lastIndex) {
        val rawVal = route.substring(slashIdx + 1).trim()
        if (rawVal.isEmpty() || rawVal.startsWith("{")) return null
        return runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal)
      }
      return null
    }
  }
}

sealed interface SarimNavAction {
  data class Navigate(
    val route: String,
    val popUpToStart: Boolean = false,
    val clearSubScreens: Boolean = false,
  ) : SarimNavAction
  data object PopBack : SarimNavAction
}
