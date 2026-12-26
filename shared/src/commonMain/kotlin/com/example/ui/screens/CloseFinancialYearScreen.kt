package com.example.ui.screens

import com.example.ui.components.platform.LocalSarimFeedback
import com.example.util.feedback.FeedbackTone
import com.example.util.feedback.FeedbackKind
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.backup.CloseYearModule
import com.example.data.backup.CloseYearResult
import com.example.data.backup.CloseYearSummary
import com.example.viewmodel.CloseYearLiveRow
import com.example.data.local.AppAccountEntity
import com.example.data.local.codec.JsonCodecs
import com.example.data.model.RolesHelper
import com.example.data.model.UserRole
import com.example.data.repository.SarimLinkEngine
import com.example.data.repository.SarimSeedHelper
import com.example.ui.components.*
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.ui.theme.SarimLayout
import com.example.ui.theme.SarimShapes
import com.example.util.feedback.AppDialogRequest
import com.example.util.feedback.DialogTone
import com.example.util.format.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.example.ui.components.dialogs.*
import com.example.ui.components.platform.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign

/**
 * Year-end close as a guided flow: Review, Confirm, then the result. While the close runs the
 * screen shows a progress bar and each module as it finishes.
 */
@Composable
fun CloseFinancialYearScreen(state: SarimUiState, viewModel: SarimViewModel) {
  val palette = LocalSarimPalette.current
  val cy by viewModel.closeYear.collectAsState()
  var confirming by rememberSaveable { mutableStateOf(false) }
  var understood by rememberSaveable { mutableStateOf(false) }
  var password by remember { mutableStateOf("") }
  var showPassword by remember { mutableStateOf(false) }
  var summary by remember { mutableStateOf<CloseYearSummary?>(null) }
  var summaryFailed by remember { mutableStateOf(false) }
  val result = cy.result
  val step = if (result != null) 2 else if (confirming || cy.running) 1 else 0
  val divider = @Composable { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)) }
  fun leave() { viewModel.resetCloseYear(); viewModel.closeStandalone() }

  // Back returns to Review; while the close runs it does nothing.
  SarimPlatformUiHooks.platformBackHandler(cy.running || step == 1) { if (!cy.running) confirming = false }

  LaunchedEffect(result, cy.running) {
    if (result == null && !cy.running) {
      summaryFailed = false
      summary = runCatching { viewModel.previewCloseYear() }.onFailure { summaryFailed = true }.getOrNull()
    }
  }
  LaunchedEffect(cy.error) { if (cy.error != null) confirming = true }

  fun notice(title: String, body: String, tone: DialogTone) =
    viewModel.showDialog(AppDialogRequest(title, body, tone = tone, confirmLabel = "OK", cancelLabel = null))

  val saveCopy = SarimPlatformUiHooks.rememberBackupSaver(
    false,
    { where -> notice("Backup Saved", "A copy of the year-end backup was saved to $where.", DialogTone.SUCCESS) },
    { msg -> notice("Save Failed", msg, DialogTone.ERROR) },
  )

  fun startClose() {
    viewModel.showDialog(
      AppDialogRequest(
        title = "Close Financial Year?",
        body = "This will verify your password, save an encrypted backup, merge historical transactions into opening balances, and broadcast the year close to all devices.\nDeleted-records history is cleared. Only the backup can reverse this.",
        tone = DialogTone.PERMANENT,
        confirmLabel = "Close Year",
        onConfirm = {
          val pwd = password
          password = ""
          viewModel.startCloseFinancialYear(pwd) { name, bytes -> SarimPlatformUiHooks.persistYearCloseBackup(name, bytes) }
        },
      )
    )
  }

  Column(
    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    when {
      result != null -> {
        SarimCard {
          SarimSectionHeader(title = "Year closed", accent = palette.green, uppercase = true)
          Text("${cy.closedDate} · Year #${cy.closeCount}", color = palette.textMuted, fontSize = 13.sp)
          BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            if (maxWidth < 340.dp) {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  SarimStatTile("Collections", result.collectionsCompacted.toString(), Modifier.weight(1f), palette.cyan)
                  SarimStatTile("Merged", result.totalMergedRecords.toString(), Modifier.weight(1f), palette.green)
                }
                SarimStatTile("Backup", if (cy.backupBytes != null) "Saved" else "—", Modifier.fillMaxWidth(), palette.amber)
              }
            } else {
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SarimStatTile("Collections", result.collectionsCompacted.toString(), Modifier.weight(1f), palette.cyan)
                SarimStatTile("Merged", result.totalMergedRecords.toString(), Modifier.weight(1f), palette.green)
                SarimStatTile("Backup", if (cy.backupBytes != null) "Saved" else "—", Modifier.weight(1f), palette.amber)
              }
            }
          }
          divider()
          SarimSectionHeader(title = "What was merged", accent = palette.cyan, uppercase = true)
          Text(
            "${result.removedTotal} historical records became ${result.mergedByCollection.values.sum()} opening balances.",
            color = palette.textMuted,
            fontSize = 13.sp,
          )
          val mergedModules = summary?.modules
          if (!mergedModules.isNullOrEmpty()) {
            mergedModules.forEach { m -> ModuleLine(m, "${result.mergedByCollection[m.collection] ?: 0} merged", palette.green) }
          } else {
            result.mergedByCollection.entries.forEach { (collection, count) ->
              Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  collection.replace('_', ' ').replaceFirstChar { it.uppercase() },
                  color = palette.textPrimary,
                  fontSize = 14.sp,
                  fontWeight = FontWeight.SemiBold,
                  modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Text("$count merged", color = palette.green, fontSize = 13.sp)
              }
            }
          }
          val name = cy.backupName
          val bytes = cy.backupBytes
          if (name != null && bytes != null) {
            divider()
            SarimSectionHeader(title = "Backup", accent = palette.amber, uppercase = true)
            cy.autoSavedPath?.let { Text("Saved to $it", color = palette.textMuted, fontSize = 12.sp) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
              SarimSecondaryButton(text = "Save Copy", icon = SolarIcons.Download, modifier = Modifier.weight(1f), onClick = { saveCopy(name, bytes) })
              SarimSecondaryButton(
                text = "Share",
                icon = SolarIcons.Share,
                modifier = Modifier.weight(1f),
                onClick = {
                  SarimPlatformUiHooks.shareBackupBytes(name, bytes, "Share Year-End Backup").fold(
                    onSuccess = { if (it.isNotBlank()) notice("Backup Shared", it, DialogTone.SUCCESS) },
                    onFailure = { notice("Share Failed", it.message ?: "Unable to share backup.", DialogTone.ERROR) },
                  )
                },
              )
            }
          }
          if (cy.cloudSyncIncomplete) {
            Note("Cloud sync incomplete. Data on this device is merged and safe, and will re-sync when you are back online. You can also sync from Settings.", palette.amber)
          }
          if (result.warnings.isNotEmpty()) Note("Notes: ${result.warnings.joinToString("; ")}", palette.amber)
        }
        SarimPrimaryButton(text = "Continue to App", icon = SolarIcons.Check, onClick = { leave() })
      }

      cy.running -> {
        SarimCard {
          SarimSectionHeader(title = "Closing the year", accent = palette.amber, uppercase = true)
          val clampedProgress = cy.progress.coerceIn(0f, 1f)
          Text("${cy.stage} (${(clampedProgress * 100).toInt()}%)", color = palette.textPrimary, fontSize = 14.sp)
          LinearProgressIndicator(
            progress = { clampedProgress },
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(SarimShapes.Pill),
            color = palette.green,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
          )
          Text("Keep the app open until this finishes.", color = palette.textMuted, fontSize = 12.sp)
          summary?.modules?.let { modules ->
            divider()
            modules.forEach { m ->
              val done = cy.liveRows[m.collection]
              ModuleLine(
                m,
                if (done != null) "${done.merged} merged" else if (m.hasData) "waiting" else "skipped",
                if (done != null) palette.green else palette.textMuted,
              )
            }
          }
        }
      }

      step == 0 -> {
        SarimCard {
          SarimSectionHeader(title = "Review", accent = palette.green, uppercase = true)
          BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val debtText = SarimFormat.formatRs(state.customers.filter { !it.isDeleted }.sumOf { it.currentCredit })
            if (maxWidth < 340.dp) {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SarimStatTile("Ledger entries", state.dailyLedger.count { !it.isDeleted }.toString(), Modifier.fillMaxWidth(), palette.cyan)
                SarimStatTile("Debt carried forward", debtText, Modifier.fillMaxWidth(), palette.amber)
              }
            } else {
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SarimStatTile("Ledger entries", state.dailyLedger.count { !it.isDeleted }.toString(), Modifier.weight(1f), palette.cyan)
                SarimStatTile("Debt carried forward", debtText, Modifier.weight(1f), palette.amber)
              }
            }
          }
          divider()
          SarimSectionHeader(title = "What will be merged", accent = palette.cyan, uppercase = true)
          val modules = summary?.modules
          when {
            modules != null -> modules.forEach { m -> ModuleLine(m, if (m.hasData) "${m.recordCount} records" else "skipped", if (m.hasData) palette.textPrimary else palette.textMuted) }
            summaryFailed -> Text("Could not load the preview. You can still close the year.", color = palette.amber, fontSize = 13.sp)
            else -> Text("Reading records…", color = palette.textMuted, fontSize = 13.sp)
          }
        }
        SarimPrimaryButton(text = "Continue", icon = SolarIcons.Check, onClick = { confirming = true })
        SarimSecondaryButton(text = "Cancel", icon = SolarIcons.Close, modifier = Modifier.fillMaxWidth(), onClick = { leave() })
      }

      else -> {
        SarimCard {
          SarimSectionHeader(title = "What happens", accent = palette.red, uppercase = true)
          listOf(
            "An encrypted backup is saved first",
            "Old transactions become opening balances",
            "Deleted-records history is cleared",
            "All your devices receive the year close",
          ).forEach { Text("• $it", color = palette.textPrimary, fontSize = 14.sp) }
          divider()
          SarimSectionHeader(title = "Confirm", accent = palette.amber, uppercase = true)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .defaultMinSize(minHeight = 48.dp)
              .toggleable(value = understood, role = Role.Checkbox, onValueChange = { understood = it }),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Checkbox(checked = understood, onCheckedChange = null)
            Text("I understand the original records will be merged", color = palette.textPrimary, fontSize = 14.sp)
          }
          SarimTextField(
            value = password,
            onValueChange = { password = it; viewModel.clearCloseYearError() },
            label = "Account password",
            placeholder = "Account password",
            isPassword = true,
            passwordVisible = showPassword,
            trailingContent = {
              IconButton(onClick = { showPassword = !showPassword }) {
                Icon(if (showPassword) SolarIcons.VisibilityOff else SolarIcons.Visibility, contentDescription = "Toggle password", tint = palette.textMuted)
              }
            },
            testTag = "close_year_confirm_input",
          )
          cy.error?.let { Text(if (cy.wrongPassword) "Incorrect password. Please try again." else it, color = palette.red, fontSize = 13.sp) }
        }
        SarimDangerButton(
          text = "Close Financial Year",
          icon = SolarIcons.LockClock,
          enabled = understood && password.isNotBlank(),
          modifier = Modifier.fillMaxWidth(),
          onClick = { startClose() },
        )
        SarimSecondaryButton(text = "Back", icon = SolarIcons.Close, modifier = Modifier.fillMaxWidth(), onClick = { confirming = false })
      }
    }
  }
}

/** One module: name and status, with its merge details opening on tap. */
@Composable
private fun ModuleLine(m: CloseYearModule, status: String, statusColor: Color) {
  val palette = LocalSarimPalette.current
  var open by remember(m.collection) { mutableStateOf(false) }
  Column(
    Modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 48.dp)
      .clickable(enabled = m.hasData, onClickLabel = "Details") { open = !open }
      .padding(vertical = 8.dp),
    verticalArrangement = Arrangement.Center,
  ) {
    Row(
      Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        m.label + if (m.hasData) (if (open) "  ▴" else "  ▾") else "",
        color = if (m.hasData) palette.textPrimary else palette.textMuted,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.weight(1f).padding(end = 8.dp),
      )
      Text(status, color = statusColor, fontSize = 13.sp, maxLines = 1)
    }
    if (open) {
      Spacer(Modifier.height(3.dp))
      Text(m.mergeNote, color = palette.textMuted, fontSize = 12.sp)
      m.details.forEach { (label, value) -> Text("$label: $value", color = palette.textMuted, fontSize = 12.sp) }
    }
  }
}

@Composable
private fun Note(text: String, color: Color) {
  Text(
    text,
    color = LocalSarimPalette.current.textPrimary,
    fontSize = 13.sp,
    modifier = Modifier.fillMaxWidth().clip(SarimShapes.Tile).background(color.copy(alpha = 0.14f)).padding(14.dp),
  )
}
