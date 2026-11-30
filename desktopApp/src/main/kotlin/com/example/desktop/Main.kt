package com.example.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Factory
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.example.data.local.DesktopDatabase
import com.example.data.model.MainTab
import com.example.ui.tabs.CalculatorTab
import com.example.ui.tabs.FactoryTab
import com.example.ui.tabs.OverviewTab
import com.example.ui.tabs.PaymentsTab
import com.example.ui.tabs.SalesTab
import com.example.ui.tabs.ProductionTab
import com.example.ui.theme.SarimTheme
import com.example.viewmodel.SarimDependencies
import com.example.viewmodel.SarimViewModel

/** Desktop entry point: the real shared [SarimViewModel] on the local Room database (local-only, offline session). */
fun main() = application {
  val viewModel = remember {
    SarimViewModel(
      SarimDependencies(
        dao = DesktopDatabase.getInstance().dao(),
        prefs = DesktopPrefs(),
        cloud = LocalOnlyCloud(),
        platform = DesktopPlatform(),
      ),
    )
  }
  val state by viewModel.uiState.collectAsState()
  val snackbar = remember { SnackbarHostState() }

  LaunchedEffect(viewModel) { viewModel.dismissSplash() }
  LaunchedEffect(state.showSplash, state.isAuthenticated) {
    if (!state.showSplash && !state.isAuthenticated) viewModel.enterOfflineSession("")
  }
  LaunchedEffect(state.statusMessage) {
    val msg = state.statusMessage
    if (!msg.isNullOrBlank()) {
      snackbar.showSnackbar(msg)
      viewModel.clearStatusMessage()
    }
  }

  Window(
    onCloseRequest = ::exitApplication,
    title = "Sarim — Gull & Zubair",
    state = rememberWindowState(width = 1200.dp, height = 800.dp),
  ) {
    SarimTheme(themeMode = state.prefs.themeMode) {
      Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Row(Modifier.fillMaxSize()) {
          NavigationRail {
            state.visibleTabs().filter { it in DESKTOP_TABS }.forEach { tab ->
              NavigationRailItem(
                selected = state.activeTab == tab,
                onClick = { viewModel.selectTab(tab) },
                icon = { Icon(tab.icon(), contentDescription = tab.title) },
                label = { Text(tab.title) },
              )
            }
          }
          Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
            when (state.activeTab) {
              MainTab.OVERVIEW -> OverviewTab(state, viewModel)
              MainTab.CALCULATOR -> CalculatorTab(state, viewModel)
              MainTab.FACTORY -> FactoryTab(state, viewModel)
              MainTab.PRODUCTION -> ProductionTab(state, viewModel)
              MainTab.SALES -> SalesTab(state, viewModel)
              MainTab.PAYMENTS -> PaymentsTab(state, viewModel)
              else -> Text("${state.activeTab.title} is not on desktop yet.", Modifier.padding(24.dp))
            }
          }
        }
      }
    }
  }
}

private val DESKTOP_TABS = setOf(MainTab.OVERVIEW, MainTab.SALES, MainTab.PAYMENTS, MainTab.PRODUCTION, MainTab.FACTORY, MainTab.CALCULATOR)

private fun MainTab.icon() = when (this) {
  MainTab.FACTORY -> Icons.Rounded.Factory
  MainTab.CALCULATOR -> Icons.Rounded.Calculate
  else -> Icons.Rounded.Dashboard
}
