package com.example.ui.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.example.data.model.MainTab
import com.example.data.model.StandaloneScreen
import com.example.ui.screens.*
import com.example.ui.tabs.*
import com.example.viewmodel.BaseLedgerViewModel
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel

/**
 * Central NavHost managing transitions between Dashboard, Ledger,
 * and all operational tabs and detail screens.
 */
@Composable
fun SarimNavHost(
  navController: NavHostController,
  startDestination: String,
  state: SarimUiState,
  viewModel: SarimViewModel,
  ledgerViewModel: BaseLedgerViewModel,
  modifier: Modifier = Modifier,
) {
  NavHost(
    navController = navController,
    startDestination = startDestination,
    modifier = modifier,
    enterTransition = {
      val destRoute = targetState.destination.route
      if (SarimRoute.isTopBarPrimaryRoute(destRoute)) {
        fadeIn(animationSpec = tween(180))
      } else {
        slideInHorizontally(animationSpec = tween(220)) { it / 5 } + fadeIn(animationSpec = tween(180))
      }
    },
    exitTransition = {
      fadeOut(animationSpec = tween(140))
    },
    popEnterTransition = {
      fadeIn(animationSpec = tween(180))
    },
    popExitTransition = {
      val srcRoute = initialState.destination.route
      if (SarimRoute.isTopBarPrimaryRoute(srcRoute)) {
        fadeOut(animationSpec = tween(140))
      } else {
        slideOutHorizontally(animationSpec = tween(200)) { it / 5 } + fadeOut(animationSpec = tween(140))
      }
    },
  ) {
    composable(SarimRoute.Dashboard.route) {
      if (state.isAdmin) {
        OverviewTab(state, viewModel)
      } else {
        androidx.compose.foundation.layout.Box(
          modifier = Modifier.fillMaxSize(),
          contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
          androidx.compose.material3.Text(
            "No access assigned yet. Ask an admin to assign a role.",
            color = com.example.ui.theme.LocalSarimPalette.current.textMuted,
          )
        }
      }
    }
    composable(SarimRoute.Ledger.route) {
      DailyLedgerScreen(
        state = state,
        viewModel = viewModel,
        ledgerViewModel = ledgerViewModel,
      )
    }
    composable(SarimRoute.Production.route) { ProductionTab(state, viewModel) }
    composable(SarimRoute.Sales.route) { SalesTab(state, viewModel) }
    composable(SarimRoute.Calculator.route) { CalculatorTab(state, viewModel) }
    composable(SarimRoute.Factory.route) { FactoryTab(state, viewModel) }
    composable(SarimRoute.Payments.route) { PaymentsTab(state, viewModel) }
    composable(SarimRoute.RepSales.route) { RepSalesTab(state, viewModel) }

    composable(SarimRoute.Settings.route) { SettingsScreen(state, viewModel) }
    composable(SarimRoute.Approvals.route) { ApprovalsScreen(state, viewModel) }
    composable(SarimRoute.StockTransfer.route) { StockTransferScreen(state, viewModel) }
    composable(SarimRoute.PaymentTransfer.route) { PaymentTransferScreen(state, viewModel) }
    composable(
      route = SarimRoute.AddEntity.ROUTE,
      arguments = listOf(navArgument(SarimRoute.AddEntity.ARG) { type = NavType.StringType; nullable = true; defaultValue = null }),
    ) { entry ->
      AddEntityScreen(entry.arguments?.getString(SarimRoute.AddEntity.ARG), state, viewModel)
    }
    composable(
      route = SarimRoute.AddRawMaterial.ROUTE,
      arguments = listOf(navArgument(SarimRoute.AddRawMaterial.ARG) { type = NavType.StringType; nullable = true; defaultValue = null }),
    ) { entry ->
      AddRawMaterialScreen(entry.arguments?.getString(SarimRoute.AddRawMaterial.ARG), state, viewModel)
    }
    composable(SarimRoute.FormulaStore.route) { FormulaStoreScreen(state, viewModel) }
    composable(
      route = SarimRoute.FormulaEdit.ROUTE,
      arguments = listOf(navArgument(SarimRoute.FormulaEdit.ARG) { type = NavType.StringType; nullable = true; defaultValue = null }),
    ) { entry ->
      FormulaEditScreen(entry.arguments?.getString(SarimRoute.FormulaEdit.ARG), state, viewModel)
    }
    composable(
      route = SarimRoute.Batching.ROUTE,
      arguments = listOf(navArgument(SarimRoute.Batching.ARG) { type = NavType.StringType; nullable = true; defaultValue = null }),
    ) { entry ->
      BatchingScreen(entry.arguments?.getString(SarimRoute.Batching.ARG), state, viewModel)
    }
    composable(
      route = SarimRoute.BatchCorrection.ROUTE,
      arguments = listOf(navArgument(SarimRoute.BatchCorrection.ARG) { type = NavType.StringType; nullable = true; defaultValue = null }),
    ) { entry ->
      BatchCorrectionScreen(entry.arguments?.getString(SarimRoute.BatchCorrection.ARG), state, viewModel)
    }
    composable(SarimRoute.BackupRestore.route) { BackupRestoreScreen(viewModel) }
    composable(SarimRoute.RecycleBin.route) { RecycleBinScreen(state, viewModel) }
    composable(SarimRoute.DatabaseStructure.route) { DatabaseStructureScreen(state, viewModel) }
    composable(SarimRoute.SoundHaptics.route) { SoundHapticsScreen(state, viewModel) }
    composable(SarimRoute.AppAccounts.route) { AppAccountsScreen(state, viewModel) }
    composable(SarimRoute.StoreManager.route) { StoreManagerScreen(state, viewModel) }
    composable(SarimRoute.CloseFinancialYear.route) { CloseFinancialYearScreen(state, viewModel) }

    composable(
      route = SarimRoute.CustomerDetails.ROUTE,
      arguments = listOf(navArgument(SarimRoute.CustomerDetails.ARG) { type = NavType.StringType }),
    ) { entry ->
      val id = entry.arguments?.getString(SarimRoute.CustomerDetails.ARG).orEmpty()
      CustomerDetailsScreen(id, isRep = false, state = state, viewModel = viewModel)
    }
    composable(
      route = SarimRoute.CustomerEdit.ROUTE,
      arguments = listOf(navArgument(SarimRoute.CustomerEdit.ARG) { type = NavType.StringType; nullable = true; defaultValue = null }),
    ) { entry ->
      CustomerEditScreen(entry.arguments?.getString(SarimRoute.CustomerEdit.ARG), isRep = false, state = state, viewModel = viewModel)
    }
    composable(
      route = SarimRoute.RepCustomerDetails.ROUTE,
      arguments = listOf(navArgument(SarimRoute.RepCustomerDetails.ARG) { type = NavType.StringType }),
    ) { entry ->
      val id = entry.arguments?.getString(SarimRoute.RepCustomerDetails.ARG).orEmpty()
      CustomerDetailsScreen(id, isRep = true, state = state, viewModel = viewModel)
    }
    composable(
      route = SarimRoute.RepCustomerEdit.ROUTE,
      arguments = listOf(navArgument(SarimRoute.RepCustomerEdit.ARG) { type = NavType.StringType; nullable = true; defaultValue = null }),
    ) { entry ->
      CustomerEditScreen(entry.arguments?.getString(SarimRoute.RepCustomerEdit.ARG), isRep = true, state = state, viewModel = viewModel)
    }
    composable(
      route = SarimRoute.EntityDetails.ROUTE,
      arguments = listOf(navArgument(SarimRoute.EntityDetails.ARG) { type = NavType.StringType }),
    ) { entry ->
      val id = entry.arguments?.getString(SarimRoute.EntityDetails.ARG).orEmpty()
      EntityDetailsScreen(id, state, viewModel)
    }
    composable(
      route = SarimRoute.ExpenseDetails.ROUTE,
      arguments = listOf(navArgument(SarimRoute.ExpenseDetails.ARG) { type = NavType.StringType }),
    ) { entry ->
      val name = entry.arguments?.getString(SarimRoute.ExpenseDetails.ARG).orEmpty()
      ExpenseDetailsScreen(name, state, viewModel)
    }
  }
}
