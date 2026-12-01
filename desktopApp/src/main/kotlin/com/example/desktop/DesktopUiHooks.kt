package com.example.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.SarimPhotoAttachments
import com.example.ui.components.SarimPlatformUiHooks
import com.example.ui.theme.LocalSarimPalette
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Installs desktop file dialogs, OSM route map, photo picker, and backup persistence. */
fun installDesktopPlatformUiHooks(home: File = File(System.getProperty("user.home"), ".sarim")) {
  SarimPhotoAttachments.bar = { photoUris, onAddUris, onClearAll, onViewPhotos, modifier, onError ->
    DesktopPhotoAttachmentBar(photoUris, onAddUris, onClearAll, onViewPhotos, modifier, onError)
  }

  SarimPlatformUiHooks.repMapCard = { mappedPins, dayPinsCount, selectedDateEpoch, selectedPinId, hideMoney, onSelectPin ->
    DesktopOsmMapCard(
      mappedPins = mappedPins,
      dayPinsCount = dayPinsCount,
      selectedDateEpoch = selectedDateEpoch,
      selectedPinId = selectedPinId,
      hideMoney = hideMoney,
      onSelectPin = onSelectPin,
    )
  }

  SarimPlatformUiHooks.rememberLocationSaveRunner = { { after -> after() } }
  SarimPlatformUiHooks.rememberAddressLocator = { onResult ->
    { onResult(null, "GPS address lookup is available on mobile devices; enter address manually.") }
  }

  SarimPlatformUiHooks.rememberBackupFilePicker = { onPicked, onError ->
    val scope = rememberCoroutineScope()
    remember {
      {
        scope.launch {
          val picked = withContext(Dispatchers.IO) {
            runCatching {
              val dialog = FileDialog(null as Frame?, "Select Encrypted Backup (.gznd)", FileDialog.LOAD).apply {
                file = "*.gznd;*.gnzd"
                isVisible = true
              }
              val dir = dialog.directory
              val name = dialog.file
              if (dir != null && name != null) File(dir, name) else null
            }
          }
          picked.fold(
            onSuccess = { f ->
              if (f != null && f.exists()) {
                val bytes = withContext(Dispatchers.IO) { f.readBytes() }
                onPicked(f.name, bytes)
              }
            },
            onFailure = { err ->
              onError(err.message ?: "Unable to open desktop file dialog.")
            },
          )
        }
      }
    }
  }

  SarimPlatformUiHooks.rememberBackupSaver = { preferDownloads, onSaved, onError ->
    val scope = rememberCoroutineScope()
    remember(preferDownloads) {
      { name, bytes ->
        scope.launch {
          val result = withContext(Dispatchers.IO) {
            runCatching {
              val targetFile = if (preferDownloads) {
                File(home, "backups").apply { mkdirs() }.let { File(it, name) }
              } else {
                val dialog = FileDialog(null as Frame?, "Save Backup File", FileDialog.SAVE).apply {
                  file = name
                  isVisible = true
                }
                val dir = dialog.directory
                val pickedName = dialog.file
                if (dir != null && pickedName != null) {
                  File(dir, pickedName)
                } else {
                  return@runCatching null
                }
              }
              targetFile.writeBytes(bytes)
              targetFile.absolutePath
            }
          }
          result.fold(
            onSuccess = { path -> if (path != null) onSaved(path) },
            onFailure = { err -> onError(err.message ?: "Unable to save backup file.") },
          )
        }
      }
    }
  }

  SarimPlatformUiHooks.shareBackupBytes = { fileName, bytes, _ ->
    runCatching {
      val dir = File(home, "exports").apply { mkdirs() }
      val file = File(dir, fileName).apply { writeBytes(bytes) }
      runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
          Desktop.getDesktop().open(dir)
        }
      }
      "Exported to ${file.absolutePath}"
    }
  }

  SarimPlatformUiHooks.persistYearCloseBackup = { fileName, bytes ->
    withContext(Dispatchers.IO) {
      runCatching {
        val dir = File(home, "year_close_backups").apply { mkdirs() }
        val file = File(dir, fileName).apply { writeBytes(bytes) }
        file.absolutePath
      }
    }
  }

  SarimPlatformUiHooks.updateAccountPassword = { viewModel, acct, currentPassword, newPassword, onDismissDialog, onInlineError ->
    viewModel.updateRegisteredAccountPassword(
      context = Unit,
      credentialManager = Unit,
      acct = acct,
      currentPassword = currentPassword,
      newPassword = newPassword,
      onDismissDialog = onDismissDialog,
      onInlineError = onInlineError,
    )
  }
}

@Composable
private fun DesktopPhotoAttachmentBar(
  photoUris: List<String>,
  onAddUris: (List<String>) -> Unit,
  onClearAll: () -> Unit,
  onViewPhotos: (Int) -> Unit,
  modifier: Modifier = Modifier,
  onError: ((String) -> Unit)? = null,
) {
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()
  val scheme = MaterialTheme.colorScheme
  Row(
    modifier = modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Surface(
      shape = RoundedCornerShape(20.dp),
      color = if (photoUris.isNotEmpty()) lerp(scheme.surfaceContainerHigh, palette.green, 0.16f) else scheme.surfaceContainerHigh,
      modifier = Modifier
        .defaultMinSize(minHeight = 48.dp)
        .clip(RoundedCornerShape(20.dp))
        .testTag("photo_camera_btn")
        .clickable {
          scope.launch {
            val encoded = withContext(Dispatchers.IO) {
              runCatching {
                val dialog = FileDialog(null as Frame?, "Choose Photo", FileDialog.LOAD).apply {
                  file = "*.jpg;*.jpeg;*.png;*.webp"
                  isVisible = true
                }
                val dir = dialog.directory ?: return@runCatching null
                val name = dialog.file ?: return@runCatching null
                val f = File(dir, name)
                val ext = f.extension.lowercase().let { if (it == "png" || it == "webp") it else "jpeg" }
                val b64 = Base64.getEncoder().encodeToString(f.readBytes())
                "data:image/$ext;base64,$b64"
              }
            }
            encoded.fold(
              onSuccess = { url -> if (!url.isNullOrBlank()) onAddUris(listOf(url)) },
              onFailure = { err -> onError?.invoke(err.message ?: "Unable to open file chooser") },
            )
          }
        },
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Choose photo", tint = palette.textPrimary, modifier = Modifier.size(20.dp))
        Text(
          if (photoUris.isEmpty()) "Choose Photo" else "${photoUris.size} Photo(s)",
          color = palette.textPrimary,
          fontSize = 12.5.sp,
          fontWeight = FontWeight.Medium,
        )
      }
    }
    if (photoUris.isNotEmpty()) {
      TextButton(
        onClick = { onViewPhotos(0) },
        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("photo_view_btn"),
      ) {
        Text("View", color = palette.green, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
      }
      IconButton(onClick = onClearAll, modifier = Modifier.size(48.dp).testTag("photo_clear_btn")) {
        Icon(Icons.Rounded.Close, contentDescription = "Remove attached photos", tint = palette.red, modifier = Modifier.size(18.dp))
      }
    }
  }
}
