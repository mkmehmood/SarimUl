package com.example.ui.shell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.SarimChip
import com.example.ui.navigation.SarimRoute
import com.example.ui.screens.*
import com.example.ui.tabs.*
import com.example.ui.theme.LocalSarimPalette
import com.example.viewmodel.BaseLedgerViewModel
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel

/**
 * Shared route content dispatcher used by Android (`NavHost`) and Compose Desktop.
 */
@Composable
fun SarimRouteContent(
  route: String?,
  state: SarimUiState,
  viewModel: SarimViewModel,
  ledgerViewModel: BaseLedgerViewModel,
  argOverride: String? = null,
) {
  val parsed = SarimRoute.fromRoute(route)
  when (parsed) {
    SarimRoute.Dashboard, null -> {
      if (state.isAdmin) {
        OverviewTab(state, viewModel)
      } else {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          Text(
            "No access assigned yet. Ask an admin to assign a role.",
            color = LocalSarimPalette.current.textMuted,
          )
        }
      }
    }
    SarimRoute.Ledger -> DailyLedgerScreen(state = state, viewModel = viewModel, ledgerViewModel = ledgerViewModel)
    SarimRoute.Production -> ProductionTab(state, viewModel)
    SarimRoute.Sales -> SalesTab(state, viewModel)
    SarimRoute.Calculator -> CalculatorTab(state, viewModel)
    SarimRoute.Factory -> FactoryTab(state, viewModel)
    SarimRoute.Payments -> PaymentsTab(state, viewModel)
    SarimRoute.RepSales -> RepSalesTab(state, viewModel)
    SarimRoute.Settings -> SettingsScreen(state, viewModel)
    SarimRoute.Approvals -> ApprovalsScreen(state, viewModel)
    SarimRoute.StockTransfer -> StockTransferScreen(state, viewModel)
    SarimRoute.PaymentTransfer -> PaymentTransferScreen(state, viewModel)
    SarimRoute.FormulaStore -> FormulaStoreScreen(state, viewModel)
    SarimRoute.BackupRestore -> BackupRestoreScreen(viewModel)
    SarimRoute.RecycleBin -> RecycleBinScreen(state, viewModel)
    SarimRoute.DatabaseStructure -> DatabaseStructureScreen(state, viewModel)
    SarimRoute.SoundHaptics -> SoundHapticsScreen(state, viewModel)
    SarimRoute.AppAccounts -> AppAccountsScreen(state, viewModel)
    SarimRoute.StoreManager -> StoreManagerScreen(state, viewModel)
    SarimRoute.CloseFinancialYear -> CloseFinancialYearScreen(state, viewModel)
    is SarimRoute.AddEntity -> AddEntityScreen(argOverride ?: SarimRoute.extractArg(route, SarimRoute.AddEntity.ARG), state, viewModel)
    is SarimRoute.AddRawMaterial -> AddRawMaterialScreen(argOverride ?: SarimRoute.extractArg(route, SarimRoute.AddRawMaterial.ARG), state, viewModel)
    is SarimRoute.FormulaEdit -> FormulaEditScreen(argOverride ?: SarimRoute.extractArg(route, SarimRoute.FormulaEdit.ARG), state, viewModel)
    is SarimRoute.Batching -> BatchingScreen(argOverride ?: SarimRoute.extractArg(route, SarimRoute.Batching.ARG), state, viewModel)
    is SarimRoute.BatchCorrection -> BatchCorrectionScreen(argOverride ?: SarimRoute.extractArg(route, SarimRoute.BatchCorrection.ARG), state, viewModel)
    is SarimRoute.CustomerDetails -> CustomerDetailsScreen(
      customerId = (argOverride ?: SarimRoute.extractArg(route)).orEmpty(),
      isRep = false,
      state = state,
      viewModel = viewModel,
    )
    is SarimRoute.CustomerEdit -> CustomerEditScreen(
      customerId = argOverride ?: SarimRoute.extractArg(route, SarimRoute.CustomerEdit.ARG),
      isRep = false,
      state = state,
      viewModel = viewModel,
    )
    is SarimRoute.RepCustomerDetails -> CustomerDetailsScreen(
      customerId = (argOverride ?: SarimRoute.extractArg(route)).orEmpty(),
      isRep = true,
      state = state,
      viewModel = viewModel,
    )
    is SarimRoute.RepCustomerEdit -> CustomerEditScreen(
      customerId = argOverride ?: SarimRoute.extractArg(route, SarimRoute.RepCustomerEdit.ARG),
      isRep = true,
      state = state,
      viewModel = viewModel,
    )
    is SarimRoute.EntityDetails -> EntityDetailsScreen((argOverride ?: SarimRoute.extractArg(route)).orEmpty(), state, viewModel)
    is SarimRoute.ExpenseDetails -> ExpenseDetailsScreen((argOverride ?: SarimRoute.extractArg(route)).orEmpty(), state, viewModel)
  }
}

@Composable
fun SarimSyncStatusStrip(
  state: SarimUiState,
  onSyncClick: () -> Unit,
  onFailedOpsClick: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .background(scheme.surfaceContainer)
      .clickable { if (!state.isOfflineSession) onSyncClick() }
      .padding(horizontal = 16.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Box(
        Modifier
          .size(8.dp)
          .clip(CircleShape)
          .background(if (!state.isOnline || state.isOfflineSession) palette.amber else palette.green),
      )
      Text(
        text = when {
          !state.isOnline || state.isOfflineSession -> "Offline — changes saved locally"
          state.pendingSyncCount == 0 && state.failedOps.isNotEmpty() -> "All caught up — some uploads need attention"
          else -> "Cloud connected — tap to sync"
        },
        color = palette.textMuted,
        fontSize = 11.5.sp,
      )
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      if (state.failedOps.isNotEmpty()) {
        SarimChip(
          text = "${state.failedOps.size} failed op${if (state.failedOps.size != 1) "s" else ""}",
          color = palette.red,
          modifier = Modifier.clickable { onFailedOpsClick() }.testTag("failed_ops_badge"),
        )
      }
      SarimChip(
        text = "${state.pendingSyncCount} pending",
        color = if (state.pendingSyncCount > 0) palette.amber else palette.green,
      )
    }
  }
  HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.4f))
}
