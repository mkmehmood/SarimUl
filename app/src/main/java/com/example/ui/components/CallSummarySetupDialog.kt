// ANDROID-ONLY: Caller summary permission & diagnostics dialog for Android telephony/overlay APIs.
package com.example.ui.components

import com.example.ui.theme.SarimShapes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.components.platform.windowHeightDp
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.contrastInkOn
import com.example.util.CallSummaryStatus

/**
 * Polished setup & live diagnostics dialog for Android Caller Summary.
 * Displays real-time state for every required and recommended OS permission,
 * lets the admin fix each item individually or in sequence, and previews a real saved contact card.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CallSummarySetupDialog(
  status: CallSummaryStatus,
  previewMessage: String?,
  isPreviewBusy: Boolean,
  onFixPhonePermissions: () -> Unit,
  onFixOverlay: () -> Unit,
  onFixScreeningRole: () -> Unit,
  onFixRedirectionRole: () -> Unit = {},
  onShareLog: () -> Unit = {},
  onFixNotifications: () -> Unit,
  onFixBattery: () -> Unit,
  onOpenAppSettings: () -> Unit,
  onSetUpAll: () -> Unit,
  onPreview: () -> Unit,
  onDismiss: (dontAskAgain: Boolean) -> Unit,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val statusAccent = when {
    status.allReady -> palette.green
    status.coreReady -> palette.amber
    else -> palette.red
  }

  Dialog(
    onDismissRequest = { onDismiss(false) },
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 18.dp, vertical = 24.dp)
        .widthIn(max = 460.dp)
        .testTag("call_setup_dialog"),
      shape = com.example.ui.theme.SarimShapes.Card,
      color = palette.surfaceElevated,
      tonalElevation = 8.dp,
      shadowElevation = 18.dp,
      border = BorderStroke(1.dp, palette.border),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = windowHeightDp() * 0.88f)
          .padding(18.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          SarimTonalIconBadge(
            icon = SolarIcons.ContactPhone,
            accent = statusAccent,
            size = 42.dp,
            iconSize = 22.dp,
            cornerRadius = 13.dp,
          )
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "Call Summary Setup",
              color = palette.textPrimary,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
            )
            Text(
              text = status.summaryText(),
              color = statusAccent,
              fontSize = 12.sp,
              fontWeight = FontWeight.Medium,
            )
          }
          IconButton(
            onClick = { onDismiss(false) },
            modifier = Modifier.testTag("call_setup_close"),
          ) {
            Icon(
              imageVector = SolarIcons.Close,
              contentDescription = "Close call summary setup",
              tint = palette.textMuted,
              modifier = Modifier.size(20.dp),
            )
          }
        }

        Spacer(Modifier.height(10.dp))
        Text(
          text = "Shows the customer or entity ledger card and live buyer insight when a saved number calls. Everything stays local on this device.",
          color = palette.textMuted,
          fontSize = 12.5.sp,
          lineHeight = 18.sp,
        )

        Spacer(Modifier.height(12.dp))
        Column(
          modifier = Modifier
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          PermissionCheckRow(
            title = "Phone & Call Log",
            detail = "Detects incoming/outgoing calls and matches numbers",
            badge = if (status.hasPhoneAndCallLog) "Ready" else "Required",
            granted = status.hasPhoneAndCallLog,
            icon = SolarIcons.ContactPhone,
            accent = palette.green,
            testTag = "call_setup_phone",
            onClick = onFixPhonePermissions,
          )
          PermissionCheckRow(
            title = "Display over other apps",
            detail = "Draws the draggable summary card above the call screen",
            badge = if (status.hasOverlay) "Ready" else "Required",
            granted = status.hasOverlay,
            icon = SolarIcons.OpenInNew,
            accent = palette.cyan,
            testTag = "call_setup_overlay",
            onClick = onFixOverlay,
          )
          if (status.screeningRoleAvailable) {
            PermissionCheckRow(
              title = "Caller ID & spam role",
              detail = "Reports calls instantly, even when Sarim is closed",
              badge = if (status.hasScreeningRole) "Ready" else "Recommended",
              granted = status.hasScreeningRole,
              icon = SolarIcons.Security,
              accent = palette.purple,
              testTag = "call_setup_screening",
              onClick = onFixScreeningRole,
            )
          }
          if (status.redirectionRoleAvailable) {
            PermissionCheckRow(
              title = "Outgoing call role",
              detail = "Reports outgoing calls directly, even when the phone blocks background broadcasts",
              badge = if (status.hasRedirectionRole) "Ready" else "Recommended",
              granted = status.hasRedirectionRole,
              icon = SolarIcons.Security,
              accent = palette.purple,
              testTag = "call_setup_redirection",
              onClick = onFixRedirectionRole,
            )
          }
          PermissionCheckRow(
            title = "Saved contacts",
            detail = "Lets Android tell Sarim about calls from numbers saved in your phone. Sarim never reads your contacts",
            badge = if (status.hasContacts) "Ready" else "Recommended",
            granted = status.hasContacts,
            icon = SolarIcons.ContactPhone,
            accent = palette.cyan,
            testTag = "call_setup_contacts",
            onClick = onFixPhonePermissions,
          )
          PermissionCheckRow(
            title = "Outgoing calls",
            detail = "Needed to show the card while you are dialling a saved number",
            badge = if (status.hasOutgoingCalls) "Ready" else "Recommended",
            granted = status.hasOutgoingCalls,
            icon = SolarIcons.ContactPhone,
            accent = palette.cyan,
            testTag = "call_setup_outgoing",
            onClick = onFixPhonePermissions,
          )
          PermissionCheckRow(
            title = "Notifications",
            detail = "Fallback heads-up card & active call indicator",
            badge = if (status.hasNotifications) "Ready" else "Recommended",
            granted = status.hasNotifications,
            icon = SolarIcons.Vibration,
            accent = palette.amber,
            testTag = "call_setup_notifications",
            onClick = onFixNotifications,
          )
          PermissionCheckRow(
            title = "Unrestricted battery",
            detail = "Keeps call popup alive on Xiaomi, Oppo, Vivo & Samsung",
            badge = if (status.hasUnrestrictedBattery) "Ready" else "Recommended",
            granted = status.hasUnrestrictedBattery,
            icon = SolarIcons.FlashOn,
            accent = palette.green,
            testTag = "call_setup_battery",
            onClick = onFixBattery,
          )

          if (!previewMessage.isNullOrBlank()) {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .clip(com.example.ui.theme.SarimShapes.Small)
                .background(scheme.surfaceVariant.copy(alpha = 0.65f))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
              Text(
                text = previewMessage,
                color = palette.textPrimary,
                fontSize = 12.sp,
                lineHeight = 16.sp,
              )
            }
          }
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.45f))
        Spacer(Modifier.height(10.dp))

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedButton(
            onClick = onPreview,
            enabled = !isPreviewBusy,
            modifier = Modifier
              .weight(1f)
              .defaultMinSize(minHeight = 48.dp)
              .testTag("call_setup_preview"),
            shape = com.example.ui.theme.SarimShapes.Medium,
          ) {
            Text(if (isPreviewBusy) "Loading..." else "Test popup", maxLines = 1)
          }
          if (!status.allReady) {
            Button(
              onClick = onSetUpAll,
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("call_setup_set_up_all"),
              shape = com.example.ui.theme.SarimShapes.Medium,
              colors = ButtonDefaults.buttonColors(
                containerColor = palette.green,
                contentColor = contrastInkOn(palette.green),
              ),
            ) {
              Text(if (!status.coreReady) "Fix required" else "Finish setup", maxLines = 1)
            }
          } else {
            Button(
              onClick = { onDismiss(false) },
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp)
                .testTag("call_setup_done"),
              shape = SarimShapes.Medium,
              colors = ButtonDefaults.buttonColors(
                containerColor = palette.green,
                contentColor = contrastInkOn(palette.green),
              ),
            ) {
              Text("Done", maxLines = 1)
            }
          }
        }

        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalArrangement = Arrangement.Center,
        ) {
          TextButton(
            onClick = onOpenAppSettings,
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("call_setup_app_settings"),
          ) {
            Text("App settings", fontSize = 12.5.sp, maxLines = 1)
          }
          TextButton(
            onClick = onShareLog,
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("call_setup_share_log"),
          ) {
            Text("Share call log", fontSize = 12.5.sp, maxLines = 1)
          }
          TextButton(
            onClick = { onDismiss(!status.allReady) },
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .testTag("call_setup_later"),
          ) {
            Text(
              text = if (status.allReady) "Close" else "Don't ask on start",
              color = palette.textMuted,
              fontSize = 12.5.sp,
              maxLines = 1,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun PermissionCheckRow(
  title: String,
  detail: String,
  badge: String,
  granted: Boolean,
  icon: ImageVector,
  accent: Color,
  testTag: String,
  onClick: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val badgeColor = when {
    granted -> palette.green
    badge == "Required" -> palette.red
    else -> palette.amber
  }
  Surface(
    modifier = Modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 56.dp)
      .clip(com.example.ui.theme.SarimShapes.Medium)
      .clickable(enabled = !granted, onClick = onClick)
      .testTag(testTag),
    shape = com.example.ui.theme.SarimShapes.Medium,
    color = if (granted) palette.green.copy(alpha = 0.08f) else scheme.surfaceContainer,
    border = BorderStroke(1.dp, if (granted) palette.green.copy(alpha = 0.3f) else palette.border),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      SarimTonalIconBadge(
        icon = if (granted) SolarIcons.CheckCircle else icon,
        accent = if (granted) palette.green else accent,
        size = 34.dp,
        iconSize = 18.dp,
        cornerRadius = 10.dp,
      )
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = title,
          color = palette.textPrimary,
          fontSize = 13.sp,
          fontWeight = FontWeight.SemiBold,
        )
        Text(
          text = detail,
          color = palette.textMuted,
          fontSize = 11.5.sp,
          lineHeight = 15.sp,
        )
      }
      Text(
        text = badge,
        color = badgeColor,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
          .clip(com.example.ui.theme.SarimShapes.XSmall)
          .background(badgeColor.copy(alpha = 0.14f))
          .padding(horizontal = 8.dp, vertical = 4.dp),
      )
    }
  }
}
