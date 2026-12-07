package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.InstallMobile
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalSarimPalette
import com.example.util.AppDialogRequest
import com.example.util.AppUpdateLogic
import com.example.util.AppUpdater
import com.example.util.UpdateState
import com.example.viewmodel.SarimViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun shortSha(sha: String) = if (sha.length >= 7) sha.take(7) else sha

/** Settings card: current version, update status, and the button that downloads and installs it. */
@Composable
fun AppUpdateCard() {
  val palette = LocalSarimPalette.current
  val state by AppUpdater.state.collectAsState()
  val scope = rememberCoroutineScope()
  LaunchedEffect(Unit) {
    if (AppUpdater.isConfigured && AppUpdater.state.value is UpdateState.Idle) AppUpdater.check()
  }
  SarimCard(tonalAccent = palette.cyan) {
    SarimSectionHeader(
      title = "App updates",
      icon = Icons.Outlined.SystemUpdate,
      accent = palette.cyan,
      badge = shortSha(AppUpdater.currentSha),
    )
    if (!AppUpdater.isConfigured) {
      Text("Updates are not available on this device.", color = palette.textMuted, fontSize = 12.5.sp)
      return@SarimCard
    }
    val check = { scope.launch { AppUpdater.check() }; Unit }
    when (val s = state) {
      UpdateState.Idle -> {
        Text("Not checked yet.", color = palette.textMuted, fontSize = 12.5.sp)
        SarimSecondaryButton(text = "Check for updates", onClick = { check() }, icon = Icons.Outlined.Refresh, modifier = Modifier.fillMaxWidth(), testTag = "update_check")
      }
      UpdateState.Checking -> {
        Text("Checking for a new version…", color = palette.textMuted, fontSize = 12.5.sp)
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = palette.cyan)
      }
      UpdateState.UpToDate -> {
        Text("You have the latest version.", color = palette.green, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        SarimSecondaryButton(text = "Check again", onClick = { check() }, icon = Icons.Outlined.Refresh, modifier = Modifier.fillMaxWidth(), testTag = "update_check")
      }
      UpdateState.Publishing -> {
        Text("A new version is still being published. Try again in a few minutes.", color = palette.amber, fontSize = 12.5.sp)
        SarimSecondaryButton(text = "Check again", onClick = { check() }, icon = Icons.Outlined.Refresh, modifier = Modifier.fillMaxWidth(), testTag = "update_check")
      }
      is UpdateState.Available -> {
        Text(
          "New version ${shortSha(s.info.latestSha)}" + if (s.info.size > 0) "  ·  ${AppUpdateLogic.formatMb(s.info.size)}" else "",
          color = palette.green, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        )
        SarimPrimaryButton(text = "Download and install", onClick = { AppUpdater.downloadAndInstall() }, icon = Icons.Outlined.Download, modifier = Modifier.fillMaxWidth(), testTag = "update_install")
      }
      is UpdateState.Downloading -> {
        val frac = if (s.total > 0) (s.done.toFloat() / s.total).coerceIn(0f, 1f) else 0f
        Text(
          "Downloading…  ${AppUpdateLogic.formatMb(s.done)}" + if (s.total > 0) " of ${AppUpdateLogic.formatMb(s.total)}" else "",
          color = palette.textPrimary, fontSize = 12.5.sp,
        )
        if (s.total > 0) LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth(), color = palette.cyan)
        else LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = palette.cyan)
        if (s.waiting.isNotBlank()) {
          Text(s.waiting, color = palette.amber, fontSize = 12.sp)
        } else {
          Text("Safe on a weak signal: if the connection drops, the download carries on from where it stopped.", color = palette.textMuted, fontSize = 11.5.sp)
        }
      }
      is UpdateState.Ready -> {
        Text(
          s.note.ifBlank { "Downloaded. The installer should open now." },
          color = palette.textPrimary, fontSize = 12.5.sp,
        )
        SarimPrimaryButton(text = "Install", onClick = { AppUpdater.install() }, icon = Icons.Outlined.InstallMobile, modifier = Modifier.fillMaxWidth(), testTag = "update_install")
      }
      is UpdateState.Failed -> {
        Text(s.message, color = MaterialTheme.colorScheme.error, fontSize = 12.5.sp)
        s.resumeInfo?.let { info ->
          SarimPrimaryButton(text = "Resume download", onClick = { AppUpdater.resumeDownload(info) }, icon = Icons.Outlined.PlayCircleOutline, modifier = Modifier.fillMaxWidth(), testTag = "update_resume")
        }
        SarimSecondaryButton(text = "Try again", onClick = { AppUpdater.reset(); check() }, icon = Icons.Outlined.Refresh, modifier = Modifier.fillMaxWidth(), testTag = "update_check")
      }
    }
  }
}

/** Once the user is signed in, quietly looks for a new version and offers it in a dialog. */
@Composable
fun AppUpdateAutoCheck(authenticated: Boolean, viewModel: SarimViewModel) {
  LaunchedEffect(authenticated) {
    if (!authenticated || !AppUpdater.canAutoCheck) return@LaunchedEffect
    delay(4_000)
    val found = AppUpdater.check() as? UpdateState.Available ?: return@LaunchedEffect
    val size = if (found.info.size > 0) " (${AppUpdateLogic.formatMb(found.info.size)})" else ""
    viewModel.showDialog(
      AppDialogRequest(
        title = "Update available",
        body = "A new version of Sarim is ready$size. Download and install it now?\n\nYour data is not affected.",
        confirmLabel = "Update now",
        cancelLabel = "Later",
        onConfirm = {
          AppUpdater.downloadAndInstall()
          viewModel.postStatus("Downloading the update. Progress is in Settings.")
        },
      ),
    )
  }
}
