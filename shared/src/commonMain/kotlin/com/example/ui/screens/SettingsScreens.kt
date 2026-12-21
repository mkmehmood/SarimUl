package com.example.ui.screens

import com.example.platform.epochMillis

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.backup.BackupCryptoException
import com.example.data.backup.BackupPreview
import com.example.data.backup.RestoreSummary
import com.example.data.backup.SarimBackupCrypto
import com.example.data.backup.SarimBackupService
import com.example.data.model.HapticIntensity
import com.example.data.model.RecycleBinScope
import com.example.data.model.SoundIntensity
import com.example.data.model.StandaloneScreen
import com.example.data.remote.DbQuotaStats
import com.example.ui.components.*
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.util.AppDialogRequest
import com.example.util.DialogChoice
import com.example.util.DialogTone
import com.example.util.SarimFormat
import com.example.viewmodel.SarimUiState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val verifyBiometric = SarimPlatformUiHooks.rememberBiometricSetupVerifier()
  val palette = LocalSarimPalette.current
  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    SarimFieldLabel("Data & Sync")
    SarimCard(contentPadding = 4.dp) {
      SettingsRow("SYNC DATA", SolarIcons.Sync, palette.green, testTag = "settings_sync_data") {
        viewModel.showDialog(
          AppDialogRequest(
            title = "Sync from Cloud",
            body = "Sync this device with the latest cloud data?\n\n• Local records are compared with cloud records\n• The newer version of each record wins\n• This device only — other devices are not changed",
            confirmLabel = "Update from Cloud",
            onConfirm = { viewModel.syncDataNow() },
          )
        )
      }
      if (state.isAdmin) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        SettingsRow("BACKUP & RESTORE", SolarIcons.Backup, palette.cyan, testTag = "settings_backup_restore") {
          viewModel.openStandalone(StandaloneScreen.BackupRestore)
        }
      }
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
      SettingsRow("RECYCLE BIN", SolarIcons.DeleteOutline, palette.red, testTag = "settings_recycle_bin") {
        viewModel.openStandalone(StandaloneScreen.RecycleBin)
      }
      if (state.isAdmin) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        SettingsRow("DATABASE STRUCTURE", SolarIcons.Storage, palette.purple, testTag = "settings_database_structure") {
          viewModel.openStandalone(StandaloneScreen.DatabaseStructure)
        }
      }
    }

    SarimFieldLabel("Appearance & Device")
    SarimCard(contentPadding = 4.dp) {
      SettingsRow(state.prefs.themeMode.label, SolarIcons.Palette, palette.amber) { viewModel.cycleTheme() }
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
      SettingsRow("SOUND & HAPTICS", SolarIcons.Vibration, palette.cyan) { viewModel.openStandalone(StandaloneScreen.SoundHaptics) }
      val callSetup = com.example.ui.components.SarimPlatformUiHooks.callPopupSetup
      if (callSetup != null && state.isAdmin) {
        val status = com.example.ui.components.SarimPlatformUiHooks.callPopupStatus?.invoke()
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        SettingsRow("CALL POPUP SETUP", SolarIcons.ContactPhone, palette.green, subtitle = status, testTag = "settings_call_popup_setup") { callSetup() }
      }
    }

    SarimFieldLabel("App Update")
    AppUpdateCard()

    SarimFieldLabel("Security")
    SarimCard(contentPadding = 4.dp) {
      SettingsRow(
        label = if (state.prefs.fingerprintLockEnabled) "DISABLE FINGERPRINT LOCK" else "ENABLE FINGERPRINT LOCK",
        icon = SolarIcons.Fingerprint,
        iconColor = palette.green,
      ) {
        verifyBiometric { ok, message ->
          if (ok) {
            viewModel.toggleFingerprintLock()
          } else if (message != null) {
            viewModel.postStatus(
              if (state.prefs.fingerprintLockEnabled) "Verification required to disable lock: $message"
              else "Setup failed: $message"
            )
          }
        }
      }
      if (state.isAdmin) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        SettingsRow("APP ACCOUNTS", SolarIcons.ManageAccounts, palette.purple, testTag = "settings_app_accounts") {
          viewModel.openStandalone(StandaloneScreen.AppAccounts)
        }
      }
    }

    if (state.isAdmin) {
      SarimFieldLabel("Business")
      SarimCard(contentPadding = 4.dp) {
        SettingsRow("STORE MANAGER", SolarIcons.Storefront, palette.green, testTag = "settings_store_manager") {
          viewModel.openStandalone(StandaloneScreen.StoreManager)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        SettingsRow(
          label = "ZAKAT CALCULATOR (HANAFI)",
          icon = SolarIcons.Calculate,
          iconColor = palette.emerald,
          testTag = "settings_zakat_calculator",
        ) { viewModel.openStandalone(StandaloneScreen.ZakatCalculator) }
      }

      SarimFieldLabel("Danger Zone")
      SarimCard(contentPadding = 4.dp, tonalAccent = palette.red) {
        SettingsRow(
          "CLOSE FINANCIAL YEAR",
          SolarIcons.EventRepeat,
          palette.red,
          textColor = palette.red,
          testTag = "settings_close_financial_year",
        ) {
          viewModel.openStandalone(StandaloneScreen.CloseFinancialYear)
        }
      }
    }
    Spacer(Modifier.height(24.dp))
  }
}

@Composable
private fun SettingsRow(
  label: String,
  icon: ImageVector,
  iconColor: Color,
  textColor: Color? = null,
  subtitle: String? = null,
  testTag: String? = null,
  onClick: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 52.dp)
      .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
      .clickable(onClick = onClick)
      .padding(horizontal = 14.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    SarimTonalIconBadge(
      icon = icon,
      accent = iconColor,
      size = 36.dp,
      iconSize = 19.dp,
      cornerRadius = 11.dp,
    )
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = label,
        color = textColor ?: palette.textPrimary,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.5.sp,
      )
      if (!subtitle.isNullOrBlank()) {
        Text(
          text = subtitle,
          color = palette.textMuted,
          fontSize = 11.5.sp,
          maxLines = 1,
        )
      }
    }
    Icon(SolarIcons.KeyboardArrowRight, contentDescription = null, tint = palette.textMuted)
  }
}

@Composable
fun BackupRestoreScreen(
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val uiState by viewModel.uiState.collectAsState()
  val scope = rememberCoroutineScope()

  fun fail(title: String, message: String) =
    viewModel.showDialog(AppDialogRequest(title, message, tone = DialogTone.ERROR, confirmLabel = "OK", cancelLabel = null))

  fun summaryText(s: RestoreSummary): String =
    if (s.isYearClose) "The financial year close was reversed. ${s.added} record(s) were restored from the pre-close backup."
    else "Added ${s.added} new record(s), updated ${s.updated}, and kept ${s.skipped} that were already up to date."

  fun runMergeRestore(preview: BackupPreview) {
    viewModel.launchSafely(errorTitle = "Restore Failed") {
      val summary = viewModel.restoreMergeSecure(preview)
      viewModel.showDialog(AppDialogRequest("Restore Complete", summaryText(summary), tone = DialogTone.SUCCESS, confirmLabel = "OK", cancelLabel = null))
    }
  }

  fun runYearCloseRestore(preview: BackupPreview, honourDeletions: Boolean) {
    viewModel.launchSafely(errorTitle = "Restore Failed") {
      val summary = viewModel.restoreYearCloseSecure(preview, honourDeletions)
      viewModel.showDialog(AppDialogRequest("Year Close Reversed", summaryText(summary), tone = DialogTone.SUCCESS, confirmLabel = "OK", cancelLabel = null))
    }
  }

  fun confirmRestore(preview: BackupPreview) {
    if (!preview.isYearClose) {
      viewModel.showDialog(
        AppDialogRequest(
          title = "Restore From Encrypted Backup",
          body = "Restore data from this backup file?\n\n• Records are merged, not overwritten — your current data stays\n• Duplicates are automatically removed\n• Only new or newer records are applied\n• Records you deleted stay deleted",
          tone = DialogTone.WARNING,
          confirmLabel = "Restore & Merge",
          onConfirm = { runMergeRestore(preview) },
        )
      )
      return
    }
    val madeOn = if (preview.createdAt > 0L) SarimFormat.formatDate(preview.createdAt) else "an earlier date"
    viewModel.showDialog(
      AppDialogRequest(
        title = "Reverse Financial Year Close",
        body = "This backup was created by Close Financial Year on $madeOn.\n\nRestoring it will:\n• REPLACE all current data with the pre-close snapshot\n• Remove all merged opening-balance records\n• Reverse the financial year close counter\n• Keep records created after the backup was taken",
        tone = DialogTone.PERMANENT,
        confirmLabel = "Reverse Year Close",
        onConfirm = {
          if (preview.postCloseDeletions > 0) {
            val n = preview.postCloseDeletions
            viewModel.showDialog(
              AppDialogRequest(
                title = "Post-Close Deletions Detected",
                body = "$n record${if (n != 1) "s" else ""} in this backup ${if (n != 1) "were" else "was"} deleted after the year-close backup was taken. Which behaviour do you want?",
                tone = DialogTone.WARNING,
                choices = listOf(
                  DialogChoice("keep", "Keep deletions", "Those records stay deleted (recommended if the deletions were intentional)"),
                  DialogChoice("restore", "Restore everything", "All $n deleted record${if (n != 1) "s" else ""} are brought back"),
                ),
                onChoiceSelected = { choice -> runYearCloseRestore(preview, honourDeletions = choice == "keep") },
              )
            )
          } else {
            runYearCloseRestore(preview, honourDeletions = true)
          }
        },
      )
    )
  }

  fun askPasswordAndOpen(bytes: ByteArray) {
    viewModel.showDialog(
      AppDialogRequest(
        title = "Enter Password to Decrypt",
        body = "This backup is encrypted with your account credentials.",
        tone = DialogTone.CONFIRM,
        requirePassword = true,
        confirmLabel = "Decrypt & Restore",
        onConfirm = { password ->
          scope.launch {
            try {
              val (email, uid) = viewModel.backupIdentity()
              confirmRestore(viewModel.backupService.openBackup(bytes, email, password, uid))
            } catch (e: BackupCryptoException) {
              fail("Restore Failed", SarimBackupCrypto.userMessage(e))
            } catch (e: Exception) {
              fail("Restore Failed", e.message ?: "Unable to read this backup.")
            }
          }
        },
      )
    )
  }

  val pickBackupFile = SarimPlatformUiHooks.rememberBackupFilePicker(
    { displayName, bytes ->
      if (SarimBackupService.isAllowedEncryptedUpload(displayName, bytes)) {
        askPasswordAndOpen(bytes)
      } else {
        fail("Unsupported file", "Only encrypted .gznd backup files can be restored.")
      }
    },
    { msg -> fail("Restore Failed", msg) },
  )

  val saveBackupFile = SarimPlatformUiHooks.rememberBackupSaver(
    true,
    { where ->
      viewModel.showDialog(
        AppDialogRequest(
          title = "Backup Saved",
          body = "Saved to $where.\n\nOpen the file to restore it; it needs your account password.",
          tone = DialogTone.SUCCESS,
          confirmLabel = "OK",
          cancelLabel = null,
        )
      )
    },
    { msg -> fail("Backup Failed", msg) },
  )

  val incomingBackup by viewModel.incomingBackup.collectAsState()
  LaunchedEffect(incomingBackup) {
    val file = viewModel.consumeIncomingBackup() ?: return@LaunchedEffect
    if (file.error != null) {
      fail("Couldn't Open File", file.error!!)
    } else if (SarimBackupService.isAllowedEncryptedUpload(file.name, file.bytes)) {
      askPasswordAndOpen(file.bytes)
    } else {
      fail("Unsupported file", "Only encrypted .gznd backup files can be restored.")
    }
  }

  fun askPasswordAndBackup(share: Boolean) {
    viewModel.showDialog(
      AppDialogRequest(
        title = "Confirm Password",
        body = "Enter your account password to encrypt this backup file.",
        tone = DialogTone.CONFIRM,
        requirePassword = true,
        confirmLabel = if (share) "Encrypt & Share" else "Encrypt & Save",
        onConfirm = { password ->
          scope.launch {
            val check = viewModel.verifyPasswordForSensitiveAction(password)
            if (check.isFailure) {
              fail("Incorrect Password", check.exceptionOrNull()?.message ?: "Incorrect password. Please try again.")
              return@launch
            }
            try {
              val (email, uid) = viewModel.backupIdentity()
              val bytes = viewModel.backupService.createEncryptedBackup(email, password, uid)
              val name = "NaswarDealers_SecureBackup_${SarimFormat.dateInput(epochMillis())}.gznd"
              if (share) {
                SarimPlatformUiHooks.shareBackupBytes(name, bytes, "Share Backup").fold(
                  onSuccess = { msg ->
                    if (msg.isNotBlank()) {
                      viewModel.showDialog(AppDialogRequest("Backup Exported", msg, tone = DialogTone.SUCCESS, confirmLabel = "OK", cancelLabel = null))
                    }
                  },
                  onFailure = { err ->
                    fail("Share Failed", err.message ?: "Unable to share backup file.")
                  },
                )
              } else {
                saveBackupFile(name, bytes)
              }
            } catch (e: Exception) {
              fail("Backup Failed", e.message ?: "Encryption failed.")
            }
          }
        },
      )
    )
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    SarimCard {
      SarimSectionHeader(
        title = "Backup",
        icon = SolarIcons.Backup,
        accent = palette.cyan,
        uppercase = true,
      )
      SarimPrimaryButton(
        text = "Backup to Device",
        icon = SolarIcons.Backup,
        testTag = "backup_save_btn",
        onClick = {
          if (uiState.isOnline && !uiState.isOfflineSession) {
            viewModel.showDialog(
              AppDialogRequest(
                title = "Save Backup",
                body = "Choose how to back up your workspace data.\n\n• Cloud Backup saves to Firebase for all your devices.\n• Encrypted .gznd File saves an offline AES-256-GCM encrypted file protected with your account credentials.",
                tone = DialogTone.CONFIRM,
                choices = listOf(
                  DialogChoice("cloud", "Cloud Backup", "Upload latest changes to your cloud workspace"),
                  DialogChoice("file", "Download Encrypted File (.gznd)", "Save a password-encrypted backup file"),
                ),
                cancelLabel = "Cancel",
                onChoiceSelected = { choice ->
                  when (choice) {
                    "cloud" -> viewModel.syncDataNow()
                    "file" -> runCatching { askPasswordAndBackup(share = false) }.onFailure { err ->
                      fail("Backup Unavailable", err.message ?: "No file picker available.")
                    }
                  }
                },
              )
            )
          } else {
            runCatching { askPasswordAndBackup(share = false) }.onFailure { err ->
              fail("Backup Unavailable", err.message ?: "No file picker available.")
            }
          }
        },
      )
      SarimSecondaryButton(
        text = "Quick Share Backup File",
        icon = SolarIcons.Share,
        modifier = Modifier.fillMaxWidth(),
        testTag = "backup_share_btn",
        onClick = { askPasswordAndBackup(share = true) },
      )
    }

    SarimCard {
      SarimSectionHeader(
        title = "Restore",
        icon = SolarIcons.Restore,
        accent = palette.green,
        uppercase = true,
      )
      SarimSecondaryButton(
        text = "Restore from File",
        icon = SolarIcons.FolderOpen,
        modifier = Modifier.fillMaxWidth(),
        testTag = "backup_restore_btn",
        onClick = pickBackupFile,
      )
    }
  }
}

@Composable
private fun RecycleDetailLines(details: List<com.example.data.repository.RecycleDetail>, hideMoney: Boolean) {
  val palette = LocalSarimPalette.current
  details.forEach { line ->
    val shown = if (line.isMoney && hideMoney) "••••" else line.value
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
      Text(line.label, color = palette.textMuted, fontSize = 12.sp, modifier = Modifier.weight(0.42f))
      Text(
        shown,
        color = palette.textPrimary,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Medium,
        textAlign = androidx.compose.ui.text.style.TextAlign.End,
        modifier = Modifier.weight(0.58f),
      )
    }
  }
}

@Composable
fun RecycleBinScreen(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val filterOptions = remember(state.activeRoles) {
    RecycleBinScope.allowedFilterOptions(state.activeRoles)
  }
  var selectedFilter by remember { mutableStateOf("All Tabs") }
  LaunchedEffect(filterOptions) {
    if (selectedFilter !in filterOptions) selectedFilter = "All Tabs"
  }

  LaunchedEffect(Unit) { viewModel.refreshDiagnostics() }

  val scope = rememberCoroutineScope()
  val roleAllowedItems = remember(state.recycleBinItems, state.activeRoles) {
    state.recycleBinItems.filter { RecycleBinScope.isRecordAllowed(it.tabCategory, it.entityType, state.activeRoles) }
  }
  val items = remember(roleAllowedItems, selectedFilter) {
    if (selectedFilter == "All Tabs") roleAllowedItems
    else roleAllowedItems.filter { it.tabCategory == selectedFilter }
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    SarimCard {
      Text(
        "${roleAllowedItems.size} deleted records (kept for 90 days)",
        color = palette.textMuted,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
      )

      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
        Box(modifier = Modifier.weight(1.3f)) {
          SarimPopoverSelector(
            label = "Filter",
            selectedText = selectedFilter,
            options = filterOptions,
            onSelect = { _, picked -> selectedFilter = picked },
            testTag = "recycleBinFilterBtn",
          )
        }
        SarimDangerButton(
          text = "Empty Bin",
          icon = SolarIcons.DeleteForever,
          enabled = items.isNotEmpty(),
          modifier = Modifier.weight(1f),
          onClick = {
            val targetLabel = if (selectedFilter == "All Tabs") "all ${items.size} deleted record(s)" else "${items.size} deleted record(s) in $selectedFilter"
            viewModel.showDialog(
              AppDialogRequest(
                title = "Empty Recycle Bin",
                body = "Permanently erase $targetLabel? Linked records deleted together will also be removed. This cannot be undone.",
                tone = DialogTone.PERMANENT,
                confirmLabel = "Erase ${items.size}",
                onConfirm = {
                  viewModel.launchSafely(
                    errorTitle = "Empty Recycle Bin Failed",
                    successMessage = "Recycle Bin emptied",
                  ) {
                    viewModel.syncRepo.emptyRecycleBinFiltered(items)
                    viewModel.refreshDiagnostics()
                  }
                },
              )
            )
          },
        )
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

      if (items.isEmpty()) {
        SarimEmptyState(
          title = "Recycle Bin is empty.",
          subtitle = "Deleted transactions will appear here and can be restored within 90 days.",
          icon = SolarIcons.RestoreFromTrash,
          accent = palette.green,
        )
      } else {
        items.forEachIndexed { idx, rec ->
          if (idx > 0) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
          }
          key(rec.id) {
            val linkedVisible = rec.linked.filter { RecycleBinScope.isRecordAllowed(it.tabCategory, it.entityType, state.activeRoles) }
            Column(
              modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f)) {
                  SarimChip(rec.tabCategory, palette.cyan)
                  Spacer(Modifier.height(4.dp))
                  Text(rec.title, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                  val createdTime = SarimFormat.formatDisplayTime(rec.createdTimeStr, rec.createdAt)
                  val deletedStamp = "${SarimFormat.formatDate(rec.deletedAt)} ${SarimFormat.formatTime(rec.deletedAt)}"
                  val recMeta = buildList {
                    if (rec.subtitle.isNotBlank()) add(rec.subtitle)
                    if (rec.occurredOn.isNotBlank()) add("Dated ${rec.occurredOn}")
                    if (createdTime.isNotBlank()) add("Created $createdTime")
                    add("Deleted $deletedStamp")
                  }.joinToString(" · ")
                  Text(recMeta, color = palette.textMuted, fontSize = 11.5.sp)
                  if (linkedVisible.isNotEmpty()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                      "Deleted together with ${linkedVisible.size} linked record${if (linkedVisible.size == 1) "" else "s"}",
                      color = palette.amber,
                      fontSize = 11.5.sp,
                      fontWeight = FontWeight.SemiBold,
                    )
                  }
                }
                val displayAmount = RecycleBinScope.redactRecycleAmount(rec.amountText, state.hideMoneyFigures)
                Text(displayAmount, color = palette.red, style = TabularNumberStyle.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Bold))
              }
              if (rec.details.isNotEmpty() || linkedVisible.isNotEmpty()) {
                var expanded by remember(rec.id) { mutableStateOf(false) }
                Row(
                  modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 2.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                  Text(
                    if (expanded) "Hide original record" else "Show original record",
                    color = palette.cyan,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                  )
                  Icon(
                    imageVector = if (expanded) SolarIcons.ExpandLess else SolarIcons.ExpandMore,
                    contentDescription = null,
                    tint = palette.cyan,
                    modifier = Modifier.size(18.dp),
                  )
                }
                if (expanded) {
                  Surface(shape = RoundedCornerShape(12.dp), color = palette.surfaceElevated, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                      RecycleDetailLines(rec.details, state.hideMoneyFigures)
                      linkedVisible.forEach { l ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                          Column(modifier = Modifier.weight(1f)) {
                            Text("Deleted together", color = palette.amber, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(l.title, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                          }
                          val linkedAmount = RecycleBinScope.redactRecycleAmount(l.amountText, state.hideMoneyFigures)
                          if (linkedAmount.isNotBlank()) {
                            Text(linkedAmount, color = palette.red, style = TabularNumberStyle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Bold))
                          }
                        }
                        RecycleDetailLines(l.details, state.hideMoneyFigures)
                      }
                    }
                  }
                }
              }
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SarimSecondaryButton(
                  text = "Restore",
                  icon = SolarIcons.RestoreFromTrash,
                  modifier = Modifier.weight(1f),
                  onClick = {
                    val displayAmount = RecycleBinScope.redactRecycleAmount(rec.amountText, state.hideMoneyFigures)
                    scope.launch {
                      val preview = viewModel.syncRepo.previewRecycleRestore(rec)
                      val blocked = preview.blockedReason
                      if (blocked != null) {
                        viewModel.showDialog(
                          AppDialogRequest(
                            title = "Warning",
                            body = blocked,
                            tone = DialogTone.WARNING,
                            confirmLabel = "OK",
                            cancelLabel = null,
                          )
                        )
                      } else {
                        val body = buildString {
                          append("Restore ${rec.title}?")
                          if (displayAmount.isNotBlank()) append("\nAmount: $displayAmount")
                          if (preview.notes.isNotEmpty()) {
                            append("\n\n")
                            append(preview.notes.joinToString("\n") { "• $it" })
                          } else if (linkedVisible.isNotEmpty()) {
                            append("\n\n• Also restores ${linkedVisible.size} linked record${if (linkedVisible.size == 1) "" else "s"} deleted together.")
                          }
                        }
                        viewModel.showDialog(
                          AppDialogRequest(
                            title = "Restore Record",
                            body = body,
                            tone = if (preview.groupSize > 1) DialogTone.WARNING else DialogTone.CONFIRM,
                            confirmLabel = "Restore",
                            onConfirm = {
                              viewModel.launchSafely(
                                errorTitle = "Restore Failed",
                                successMessage = "Restored record",
                              ) {
                                viewModel.syncRepo.restoreRecycleItem(rec)
                                viewModel.refreshDiagnostics()
                              }
                            },
                          )
                        )
                      }
                    }
                  },
                )
                SarimDangerButton(
                  text = "Delete Forever",
                  icon = SolarIcons.DeleteForever,
                  modifier = Modifier.weight(1f),
                  onClick = {
                    viewModel.showDialog(
                      AppDialogRequest(
                        title = "Delete Forever",
                        body = "Erase ${rec.title} permanently?" + if (linkedVisible.isNotEmpty()) "\n\nThis also erases the ${linkedVisible.size} linked record${if (linkedVisible.size == 1) "" else "s"} deleted with it." else "",
                        tone = DialogTone.PERMANENT,
                        confirmLabel = "Erase",
                        onConfirm = {
                          viewModel.launchSafely(errorTitle = "Permanent Delete Failed") {
                            viewModel.syncRepo.deleteForeverRecycleItem(rec)
                            viewModel.refreshDiagnostics()
                          }
                        },
                      )
                    )
                  },
                )
              }
            }
          }
        }
      }
    }
    Spacer(Modifier.height(24.dp))
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DatabaseStructureScreen(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  val sections = listOf("Collections & Summary", "Config & Schema")
  var selectedSection by remember { mutableStateOf("Collections & Summary") }
  LaunchedEffect(Unit) { viewModel.refreshDiagnostics(includeCloudDiagnostics = true) }

  val snap = state.dbStructureSnapshot
  val collections = snap?.collections ?: state.dbStructure
  val quota = snap?.dbStats ?: DbQuotaStats()

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Database Structure", color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Text("${collections.size} synced collections", color = palette.textMuted, fontSize = 12.sp)
          if (snap != null) {
            SarimChip("Shard: ${snap.myDeviceShard}", palette.purple)
            Surface(shape = RoundedCornerShape(50), color = palette.cyan.copy(alpha = 0.16f)) {
              Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(SolarIcons.ArrowUpward, contentDescription = "Uploaded", tint = palette.cyan, modifier = Modifier.size(11.dp))
                Text("${snap.totalUploaded} /", color = palette.cyan, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                Icon(SolarIcons.ArrowDownward, contentDescription = "Downloaded", tint = palette.cyan, modifier = Modifier.size(11.dp))
                Text("${snap.totalDownloaded}", color = palette.cyan, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
              }
            }
          }
        }
      }
      SarimTonalIconButton(
        icon = SolarIcons.Refresh,
        contentDescription = "Refresh structure and cloud diagnostics",
        accent = palette.cyan,
        onClick = { viewModel.refreshDiagnostics(includeCloudDiagnostics = true) },
        testTag = "db_struct_refresh_btn",
      )
    }

    SarimToggleGroup(
      options = sections,
      selected = selectedSection,
      labelOf = { it },
      onSelect = { selectedSection = it },
      testTagPrefix = "db_struct_tab",
    )

    if (selectedSection == "Collections & Summary") {
      // Card 1: 24h Firestore Quota + Database Summary + Financial Year Status
      SarimCard {
        val readRatio = (quota.reads.toFloat() / 50_000f).coerceIn(0f, 1f)
        val writeRatio = (quota.writes.toFloat() / 20_000f).coerceIn(0f, 1f)
        val readTone = when {
          quota.reads >= 48_000 -> palette.red
          quota.reads >= 40_000 -> palette.amber
          else -> palette.green
        }
        val writeTone = when {
          quota.writes >= 19_000 -> palette.red
          quota.writes >= 16_000 -> palette.amber
          else -> palette.cyan
        }

        Column(
          modifier = Modifier.fillMaxWidth().testTag("db_quota_card"),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            SarimSectionHeader(
              title = "24h Firestore Quota",
              icon = SolarIcons.Speed,
              accent = palette.cyan,
              modifier = Modifier.weight(1f),
            )
            Text(
              text = if (quota.lastReset > 0L) "Since ${SarimFormat.formatTime(quota.lastReset)}" else "Today",
              color = palette.textMuted,
              fontSize = 11.5.sp,
              fontFamily = JetBrainsMonoFontFamily,
            )
          }
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text("Reads", color = palette.textMuted, fontSize = 12.sp)
              Text(
                "${quota.reads} / 50,000",
                color = readTone,
                style = TabularNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
              )
            }
            LinearProgressIndicator(
              progress = { readRatio },
              modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)),
              color = readTone,
              trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
          }
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              Text("Writes", color = palette.textMuted, fontSize = 12.sp)
              Text(
                "${quota.writes} / 20,000",
                color = writeTone,
                style = TabularNumberStyle.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
              )
            }
            LinearProgressIndicator(
              progress = { writeRatio },
              modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)),
              color = writeTone,
              trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
          }
          if (snap != null && snap.deviceId.isNotBlank()) {
            Text(
              text = "Device ID: ${snap.deviceId} · Shard: ${snap.myDeviceShard}",
              color = palette.textMuted,
              fontSize = 11.sp,
              fontFamily = JetBrainsMonoFontFamily,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

        val activeSum = collections.sumOf { it.activeCount }
        val deletedSum = collections.sumOf { it.deletedCount }
        val pendingSum = collections.sumOf { it.pendingSyncCount }
        val totalUp = snap?.totalUploaded ?: collections.sumOf { it.uploadedCount }
        val totalDown = snap?.totalDownloaded ?: collections.sumOf { it.downloadedCount }

        SarimSectionHeader(
          title = "Database Summary",
          icon = SolarIcons.Storage,
          accent = palette.green,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimStatTile("Collections", collections.size.toString(), Modifier.weight(1f), palette.cyan)
          SarimStatTile("Active Docs", activeSum.toString(), Modifier.weight(1f), palette.green)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimStatTile("Deleted", deletedSum.toString(), Modifier.weight(1f), palette.red)
          SarimStatTile("Pending Sync", pendingSum.toString(), Modifier.weight(1f), palette.amber)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimStatTile("Total Uploaded", totalUp.toString(), Modifier.weight(1f), palette.purple)
          SarimStatTile("Total Downloaded", totalDown.toString(), Modifier.weight(1f), palette.cyan)
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

        SarimSectionHeader(
          title = "Financial Year Status",
          icon = SolarIcons.CalendarMonth,
          accent = palette.purple,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          SarimStatTile("FY Close Count", (snap?.fyCloseCount ?: 0).toString(), Modifier.weight(1f), palette.purple)
          SarimStatTile("Last Closed", snap?.lastYearClosedDate ?: "Never", Modifier.weight(1.4f), palette.amber)
        }
        Text(
          text = "Year-Close Broadcast Signal: settings/yearCloseSignal",
          color = palette.cyan,
          fontSize = 11.5.sp,
          fontFamily = JetBrainsMonoFontFamily,
        )
      }

      // Card 2: Admin Verification & Maintenance Actions
      if (state.isAdmin) {
        SarimCard {
          SarimSectionHeader(
            title = "Database Integrity Checks",
            icon = SolarIcons.VerifiedUser,
            accent = palette.cyan,
          )
          SarimPrimaryButton(
            text = "Verify Timestamps",
            icon = SolarIcons.Verified,
            modifier = Modifier.fillMaxWidth(),
            onClick = { viewModel.runTimestampCheck() },
          )
          SarimPrimaryButton(
            text = "Verify Balances",
            icon = SolarIcons.Verified,
            modifier = Modifier.fillMaxWidth(),
            onClick = { viewModel.runBalanceCheck() },
          )
          SarimDangerButton(
            text = "Deduplicate All Data",
            icon = SolarIcons.DeleteSweep,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
              viewModel.showDialog(
                AppDialogRequest(
                  title = "Deduplicate All Data",
                  body = "Run a full deduplication scan?\n• Scan all records across every collection\n• Remove exact duplicate entries (keeping the newest version)\n• Sync cleaned data to the cloud\nThis cannot be undone.",
                  tone = DialogTone.PERMANENT,
                  confirmLabel = "Run Cleanup",
                  onConfirm = { viewModel.runDeduplicationCleanup() },
                )
              )
            },
          )
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
          val migrationDone = snap?.legacyMigrationDone == true
          val migrationAt = snap?.legacyMigrationAt ?: 0L
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "Single-Record Cloud Migration",
              color = palette.textPrimary,
              fontSize = 13.sp,
              fontWeight = FontWeight.SemiBold,
            )
            SarimChip(
              text = if (migrationDone) "COMPLETED" else "ONE-TIME",
              color = if (migrationDone) palette.green else palette.amber,
            )
          }
          if (migrationDone && migrationAt > 0L) {
            Text(
              text = "Completed ${SarimFormat.formatDate(migrationAt)} ${SarimFormat.formatTime(migrationAt)}",
              color = palette.textMuted,
              fontSize = 11.5.sp,
            )
          } else {
            Text(
              text = "Converts legacy split transfers, derived invoices, mirror expenses, duplicate returns, and tab-owned ledger rows into the single-record setup.",
              color = palette.textMuted,
              fontSize = 11.5.sp,
            )
          }
          SarimPrimaryButton(
            text = if (migrationDone) "View Migration Status" else "Migrate Legacy Cloud Data",
            icon = if (migrationDone) SolarIcons.Verified else SolarIcons.Sync,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("legacy_cloud_migration_button"),
            onClick = { viewModel.runLegacyCloudMigration() },
          )
        }
      }

      // Card 3: Synced Collections
      SarimCard {
        SarimSectionHeader(
          title = "Synced Collections",
          icon = SolarIcons.Schema,
          accent = palette.cyan,
        )
        if (collections.isEmpty()) {
          SarimEmptyState(
            title = "Loading database structure…",
            subtitle = "Inspecting Room tables and Firestore sync state.",
            icon = SolarIcons.Schema,
            accent = palette.cyan,
          )
        } else {
          collections.forEachIndexed { idx, col ->
            if (idx > 0) {
              HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            }
            val hasMismatch = col.fsCount != null && col.fsCount != col.activeCount
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
                .testTag("db_col_${col.name}"),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Row(
                  modifier = Modifier.weight(1f),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(col.name, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                  SarimChip(
                    text = if (col.hasLiveListener) "LIVE" else "SNAPSHOT",
                    color = if (col.hasLiveListener) palette.cyan else palette.textMuted,
                  )
                  if (col.lockOnClose) {
                    SarimChip("LOCKED ON CLOSE", palette.amber)
                  }
                }
                SarimChip(
                  text = "${col.pendingSyncCount} pending",
                  color = if (col.pendingSyncCount > 0) palette.amber else palette.green,
                )
              }

              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Text(
                  "Active: ${col.activeCount} · Deleted: ${col.deletedCount}",
                  color = palette.textMuted,
                  fontSize = 12.sp,
                )
                if (col.fsCount != null) {
                  SarimChip(
                    text = if (hasMismatch) "FS: ${col.fsCount} vs Local: ${col.activeCount} (MISMATCH)" else "FS: ${col.fsCount} = Local",
                    color = if (hasMismatch) palette.amber else palette.green,
                  )
                }
              }

              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.Center,
                itemVerticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(SolarIcons.ArrowUpward, contentDescription = "Uploaded", tint = palette.textMuted, modifier = Modifier.size(13.dp))
                Text(
                  text = "${col.uploadedCount} /",
                  color = palette.textMuted,
                  style = TabularNumberStyle.copy(fontSize = 11.5.sp),
                )
                Icon(SolarIcons.ArrowDownward, contentDescription = "Downloaded", tint = palette.textMuted, modifier = Modifier.size(13.dp))
                Text(
                  text = "${col.downloadedCount} · Dirty: ${col.dirtyUuidCount} · Syncs: ${col.syncCount} · Last: ${if (col.lastSyncMs > 0L) SarimFormat.formatTime(col.lastSyncMs) else "Never"}",
                  color = palette.textMuted,
                  style = TabularNumberStyle.copy(fontSize = 11.5.sp),
                )
              }

              Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(col.sqliteKey, color = palette.cyan, fontSize = 11.sp, fontFamily = JetBrainsMonoFontFamily)
                Icon(SolarIcons.ArrowForward, contentDescription = "maps to", tint = palette.cyan, modifier = Modifier.size(12.dp))
                Text(col.jsVar, color = palette.cyan, fontSize = 11.sp, fontFamily = JetBrainsMonoFontFamily)
              }
              if (col.description.isNotBlank()) {
                Text(col.description, color = palette.textMuted, fontSize = 11.5.sp)
              }
            }
          }
        }
      }
    } else {
      // Card 1: Config Docs
      SarimCard {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          SarimSectionHeader(
            title = "Config Docs",
            icon = SolarIcons.Settings,
            accent = palette.cyan,
            modifier = Modifier.weight(1f),
          )
          SarimChip(
            text = if (snap?.isCloudLive == true) "Live Cloud Data" else "Local Schema Only",
            color = if (snap?.isCloudLive == true) palette.green else palette.amber,
          )
        }
        Text(
          text = snap?.lastCloudCheckAt?.let { "Checked ${SarimFormat.formatTime(it)}" } ?: "Tap refresh to probe cloud",
          color = palette.textMuted,
          fontSize = 11.5.sp,
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

        val configDocs = snap?.configDocs.orEmpty()
        if (configDocs.isEmpty()) {
          SarimEmptyState(
            title = "Loading config docs…",
            subtitle = "Inspecting singleton configuration documents.",
            icon = SolarIcons.Settings,
            accent = palette.cyan,
          )
        } else {
          configDocs.forEachIndexed { idx, doc ->
            if (idx > 0) {
              HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            }
            val statusLabel = when (doc.existsInCloud) {
              true -> "EXISTS"
              false -> "MISSING"
              null -> "LOCAL ONLY"
            }
            val statusColor = when (doc.existsInCloud) {
              true -> palette.green
              false -> palette.red
              null -> palette.textMuted
            }
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
                .testTag("db_cfg_${doc.path.replace('/', '_')}"),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = doc.path,
                  color = palette.cyan,
                  fontWeight = FontWeight.Bold,
                  fontSize = 13.5.sp,
                  fontFamily = JetBrainsMonoFontFamily,
                )
                SarimChip(statusLabel, statusColor)
              }
              Text(doc.description, color = palette.textPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
              if (doc.listenerName.isNotBlank()) {
                Text(
                  text = "Listener: ${doc.listenerName}",
                  color = palette.textMuted,
                  fontSize = 11.sp,
                  fontFamily = JetBrainsMonoFontFamily,
                )
              }
              if (doc.mappings.isNotEmpty()) {
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  doc.mappings.forEach { (sqliteK, fsK) ->
                    Surface(shape = RoundedCornerShape(50), color = palette.purple.copy(alpha = 0.16f)) {
                      Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                      ) {
                        Text(sqliteK, color = palette.purple, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                        Icon(SolarIcons.ArrowForward, contentDescription = "maps to", tint = palette.purple, modifier = Modifier.size(11.dp))
                        Text(fsK, color = palette.purple, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                      }
                    }
                  }
                }
              }
              if (doc.expectedFields.isNotEmpty()) {
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  doc.expectedFields.forEach { field ->
                    val present = field in doc.presentFields
                    val preview = doc.fieldPreviews[field]?.takeIf { it.isNotBlank() }
                    val chipText = if (preview != null) "$field ($preview)" else field
                    val chipColor = when {
                      doc.existsInCloud == null -> palette.textMuted
                      present -> palette.green
                      else -> palette.amber
                    }
                    SarimChip(chipText, chipColor)
                  }
                }
              }
            }
          }
        }
      }

      // Card 2: Active Realtime Listeners
      SarimCard {
        val totalPending = collections.sumOf { it.pendingSyncCount }
        val listeners = snap?.listeners.orEmpty()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            SarimSectionHeader(
              title = "${listeners.size} Active Realtime Listeners",
              icon = SolarIcons.Sensors,
              accent = palette.green,
              modifier = Modifier.weight(1f),
            )
            SarimChip(
              text = if (state.isOfflineSession) "Offline Cache" else "Live Sync",
              color = if (state.isOfflineSession) palette.amber else palette.green,
            )
          }
          Text(
            text = "Last Updated: ${SarimFormat.formatTime(state.lastUpdatedMillis)} · Pending Queue: $totalPending",
            color = palette.textMuted,
            fontSize = 12.sp,
          )
        }

        listeners.forEachIndexed { idx, listener ->
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(vertical = 2.dp)
              .testTag("db_listener_$idx"),
            verticalArrangement = Arrangement.spacedBy(5.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                SarimChip(
                  text = listener.kind,
                  color = if (listener.kind == "DOC") palette.cyan else palette.purple,
                )
                Text(
                  text = listener.name,
                  color = palette.textPrimary,
                  fontWeight = FontWeight.Bold,
                  fontSize = 13.5.sp,
                  fontFamily = JetBrainsMonoFontFamily,
                )
              }
              SarimChip(
                text = if (listener.isLive && !state.isOfflineSession) "ACTIVE" else "PAUSED",
                color = if (listener.isLive && !state.isOfflineSession) palette.green else palette.amber,
              )
            }
            Text(listener.purpose, color = palette.textPrimary, fontSize = 12.5.sp)
            Text(
              text = "Handler: ${listener.handler}",
              color = palette.cyan,
              fontSize = 11.sp,
              fontFamily = JetBrainsMonoFontFamily,
            )
            Text("Fires when: ${listener.triggerRule}", color = palette.textMuted, fontSize = 11.5.sp)
          }
        }
      }

      // Card 3: Collection Mapping Table & Firestore Schema Tree
      SarimCard {
        SarimSectionHeader(
          title = "Collection Mapping Table",
          icon = SolarIcons.Storage,
          accent = palette.cyan,
        )
        Row(modifier = Modifier.fillMaxWidth()) {
          Text("Firestore", color = palette.textMuted, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.1f))
          Text("SQLite", color = palette.textMuted, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.1f))
          Text("JS Var", color = palette.textMuted, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.9f))
          Text("FS / Loc", color = palette.textMuted, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(0.8f))
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        collections.forEach { col ->
          Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(col.name, color = palette.cyan, fontSize = 10.5.sp, fontFamily = JetBrainsMonoFontFamily, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1.1f))
            Text(col.sqliteKey, color = palette.textPrimary, fontSize = 10.5.sp, fontFamily = JetBrainsMonoFontFamily, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1.1f))
            Text(col.jsVar, color = palette.textMuted, fontSize = 10.5.sp, fontFamily = JetBrainsMonoFontFamily, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(0.9f))
            Text(
              text = "${col.fsCount?.toString() ?: "—"} / ${col.activeCount}",
              color = if (col.fsCount != null && col.fsCount != col.activeCount) palette.amber else palette.green,
              style = TabularNumberStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
              modifier = Modifier.weight(0.8f),
            )
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

        SarimSectionHeader(
          title = "Firestore Schema Tree",
          icon = SolarIcons.AccountTree,
          accent = palette.cyan,
        )
        val schemaNodes = remember {
          listOf(
            0 to "users/{uid} (root workspace doc: roles, approved, ownerUid, lastWrite)",
            1 to "settings/",
            2 to "config (settings, fyCloseCount, reps init)",
            2 to "team (reps directory)",
            2 to "yearCloseSignal (close / restore broadcast)",
            1 to "stores/list (stores, formulas & pricing)",
            1 to "formulas/config (formulas & savedMixCalcs)",
            1 to "categories/list (operating/field/commission categories)",
            1 to "daily_ledger/entries (cashbook singleton)",
            1 to "account/info (profile metadata)",
            1 to "subcollections: production, sales, rep, customers, clients, transactions, entities, expenses, inventory, factory, returns, calculator, pending, deletions, photos",
            0 to "app_accounts/ (top-level role & workspace ownership registry)",
          )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          schemaNodes.forEach { (depth, label) ->
            Row(
              modifier = Modifier.fillMaxWidth().padding(start = (depth * 14).dp),
              horizontalArrangement = Arrangement.spacedBy(4.dp),
              verticalAlignment = Alignment.Top,
            ) {
              if (depth > 0) {
                Icon(
                  imageVector = SolarIcons.SubdirectoryArrowRight,
                  contentDescription = null,
                  tint = palette.textMuted,
                  modifier = Modifier.padding(top = 2.dp).size(13.dp),
                )
              }
              Text(
                text = label,
                color = palette.cyan,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                fontFamily = JetBrainsMonoFontFamily,
                modifier = Modifier.weight(1f),
              )
            }
          }
        }
      }
    }
    Spacer(Modifier.height(24.dp))
  }
}

@Composable
fun SoundHapticsScreen(
  state: SarimUiState,
  viewModel: SarimViewModel,
) {
  val palette = LocalSarimPalette.current
  var hapticMenu by remember { mutableStateOf(false) }
  var soundMenu by remember { mutableStateOf(false) }
  var hapticStatus by remember { mutableStateOf("") }
  var soundStatus by remember { mutableStateOf("") }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    SarimCard {
      SoundHapticsDropdownSection(
        title = "Haptic Feedback Intensity",
        subtitle = "Tactile vibration for taps and toggles.",
        icon = SolarIcons.Vibration,
        buttonText = "Test",
        onButtonClick = { hapticStatus = viewModel.platform.triggerHapticTest(state.prefs.hapticIntensity) },
        selectedLabel = state.prefs.hapticIntensity.label,
        selectedDescription = state.prefs.hapticIntensity.description,
        accentColor = palette.green,
        expanded = hapticMenu,
        onExpandedChange = { hapticMenu = it },
        options = HapticIntensity.entries.map { it.label to it.description },
        onSelect = { idx ->
          val level = HapticIntensity.entries[idx]
          viewModel.setHapticIntensity(level)
          hapticStatus = viewModel.platform.triggerHapticTest(level)
        },
        statusText = hapticStatus,
        statusColor = palette.cyan,
        testTag = "haptic_intensity_dropdown",
      )

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

      SoundHapticsDropdownSection(
        title = "Sound Feedback Intensity",
        subtitle = "Crisp confirmation tone on UI interactions.",
        icon = SolarIcons.VolumeUp,
        buttonText = "Play",
        onButtonClick = { soundStatus = viewModel.platform.triggerSoundTest(state.prefs.soundIntensity) },
        selectedLabel = state.prefs.soundIntensity.label,
        selectedDescription = state.prefs.soundIntensity.description,
        accentColor = palette.cyan,
        expanded = soundMenu,
        onExpandedChange = { soundMenu = it },
        options = SoundIntensity.entries.map { it.label to it.description },
        onSelect = { idx ->
          val level = SoundIntensity.entries[idx]
          viewModel.setSoundIntensity(level)
          soundStatus = viewModel.platform.triggerSoundTest(level)
        },
        statusText = soundStatus,
        statusColor = palette.green,
        testTag = "sound_intensity_dropdown",
      )

      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

      Text(
        "These settings apply to this device only and cover dialogs, switches and toggle buttons.",
        color = palette.textMuted,
        fontSize = 12.sp,
      )
    }
  }
}

@Composable
private fun SoundHapticsDropdownSection(
  title: String,
  subtitle: String,
  icon: ImageVector,
  buttonText: String,
  onButtonClick: () -> Unit,
  selectedLabel: String,
  selectedDescription: String,
  accentColor: Color,
  expanded: Boolean,
  onExpandedChange: (Boolean) -> Unit,
  options: List<Pair<String, String>>,
  onSelect: (Int) -> Unit,
  statusText: String,
  statusColor: Color,
  testTag: String,
) {
  val palette = LocalSarimPalette.current
  Column(verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      SarimTonalIconBadge(
        icon = icon,
        accent = accentColor,
        size = 34.dp,
        iconSize = 18.dp,
      )
      Column(modifier = Modifier.weight(1f)) {
        Text(title, color = palette.textPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Text(subtitle, color = palette.textMuted, fontSize = 12.sp)
      }
      SarimSecondaryButton(
        text = buttonText,
        icon = SolarIcons.PlayArrow,
        onClick = onButtonClick,
        testTag = "${testTag}_test",
      )
    }
    val density = LocalDensity.current
    var anchorWidthPx by remember { mutableIntStateOf(0) }
    Box(modifier = Modifier.fillMaxWidth()) {
      Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (expanded) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
          .fillMaxWidth()
          .onSizeChanged { anchorWidthPx = it.width }
          .defaultMinSize(minHeight = SarimFieldDefaults.MinHeight)
          .clip(RoundedCornerShape(12.dp))
          .testTag(testTag)
          .clickable { onExpandedChange(!expanded) },
      ) {
        Row(modifier = Modifier.padding(horizontal = SarimFieldDefaults.HorizontalPadding, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
          Column(modifier = Modifier.weight(1f)) {
            Text(selectedLabel, color = accentColor, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(selectedDescription, color = palette.textMuted, fontSize = 12.sp)
          }
        }
      }
      DropdownMenu(
        expanded = expanded,
        onDismissRequest = { onExpandedChange(false) },
        shape = SarimMenuDefaults.ContainerShape,
        containerColor = palette.surfaceElevated,
        shadowElevation = 12.dp,
        border = BorderStroke(1.dp, palette.textPrimary.copy(alpha = 0.12f)),
        modifier = Modifier.width(with(density) { anchorWidthPx.toDp() }),
      ) {
        SarimMenuGroup {
          options.forEachIndexed { idx, (optLabel, optDesc) ->
            SarimMenuItem(
              title = optLabel,
              supporting = optDesc,
              index = idx,
              count = options.size,
              selected = optLabel == selectedLabel,
              accent = accentColor,
              testTag = "${testTag}_item_$idx",
              onClick = {
                onSelect(idx)
                onExpandedChange(false)
              },
            )
          }
        }
      }
    }
    if (statusText.isNotBlank()) Text(statusText, color = statusColor, fontSize = 12.sp)
  }
}
