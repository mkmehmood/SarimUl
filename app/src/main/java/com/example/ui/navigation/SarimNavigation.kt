package com.example.ui.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.example.ui.shell.SarimRouteContent
import com.example.viewmodel.BaseLedgerViewModel
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel

/**
 * Central Android NavHost managing transitions between Dashboard, Ledger,
 * and all operational tabs and detail screens while delegating rendering to [SarimRouteContent].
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
    val staticRoutes = listOf(
      SarimRoute.Dashboard.route,
      SarimRoute.Ledger.route,
      SarimRoute.Production.route,
      SarimRoute.Sales.route,
      SarimRoute.Calculator.route,
      SarimRoute.Factory.route,
      SarimRoute.Payments.route,
      SarimRoute.RepSales.route,
      SarimRoute.Settings.route,
      SarimRoute.Approvals.route,
      SarimRoute.StockTransfer.route,
      SarimRoute.PaymentTransfer.route,
      SarimRoute.FormulaStore.route,
      SarimRoute.BackupRestore.route,
      SarimRoute.RecycleBin.route,
      SarimRoute.DatabaseStructure.route,
      SarimRoute.SoundHaptics.route,
      SarimRoute.AppAccounts.route,
      SarimRoute.StoreManager.route,
      SarimRoute.CloseFinancialYear.route,
    )
    staticRoutes.forEach { r ->
      composable(r) { SarimRouteContent(r, state, viewModel, ledgerViewModel) }
    }

    val optionalArgRoutes = listOf(
      SarimRoute.AddEntity.ROUTE to SarimRoute.AddEntity.ARG,
      SarimRoute.AddRawMaterial.ROUTE to SarimRoute.AddRawMaterial.ARG,
      SarimRoute.FormulaEdit.ROUTE to SarimRoute.FormulaEdit.ARG,
      SarimRoute.Batching.ROUTE to SarimRoute.Batching.ARG,
      SarimRoute.BatchCorrection.ROUTE to SarimRoute.BatchCorrection.ARG,
      SarimRoute.CustomerEdit.ROUTE to SarimRoute.CustomerEdit.ARG,
      SarimRoute.RepCustomerEdit.ROUTE to SarimRoute.RepCustomerEdit.ARG,
    )
    optionalArgRoutes.forEach { (pattern, argName) ->
      composable(
        route = pattern,
        arguments = listOf(navArgument(argName) { type = NavType.StringType; nullable = true; defaultValue = null }),
      ) { entry ->
        SarimRouteContent(pattern, state, viewModel, ledgerViewModel, argOverride = entry.arguments?.getString(argName))
      }
    }

    val requiredArgRoutes = listOf(
      SarimRoute.CustomerDetails.ROUTE to SarimRoute.CustomerDetails.ARG,
      SarimRoute.RepCustomerDetails.ROUTE to SarimRoute.RepCustomerDetails.ARG,
      SarimRoute.EntityDetails.ROUTE to SarimRoute.EntityDetails.ARG,
      SarimRoute.ExpenseDetails.ROUTE to SarimRoute.ExpenseDetails.ARG,
    )
    requiredArgRoutes.forEach { (pattern, argName) ->
      composable(
        route = pattern,
        arguments = listOf(navArgument(argName) { type = NavType.StringType }),
      ) { entry ->
        SarimRouteContent(pattern, state, viewModel, ledgerViewModel, argOverride = entry.arguments?.getString(argName).orEmpty())
      }
    }
  }
}
