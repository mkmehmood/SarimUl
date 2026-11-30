package com.example.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.AppAccountEntity
import com.example.data.local.SaleTransactionEntity
import com.example.ui.theme.LocalSarimPalette
import com.example.viewmodel.SarimViewModel

/**
 * Platform UI hooks installed at startup by each platform environment (`app`, `desktopApp`, etc.)
 * so platform-specific integrations (maps, pickers, OS dialogs, permissions, credentials) execute
 * natively in each platform's own module rather than inside `shared`.
 */
object SarimPlatformUiHooks {
  /** Wraps an action that benefits from location permission on mobile; runs directly elsewhere. */
  var rememberLocationSaveRunner: @Composable () -> ((after: () -> Unit) -> Unit) = {
    { after -> after() }
  }

  /** Requests/resolves the user's current address for the customer editor screen. */
  var rememberAddressLocator: @Composable (onResult: (address: String?, status: String) -> Unit) -> (() -> Unit) = { onResult ->
    { onResult(null, "GPS address lookup is available on mobile devices.") }
  }

  /** Renders the interactive rep route map provided by each platform's own environment. */
  var repMapCard: @Composable (
    mappedPins: List<SaleTransactionEntity>,
    dayPinsCount: Int,
    selectedDateEpoch: Long,
    selectedPinId: String?,
    hideMoney: Boolean,
    onSelectPin: (String?) -> Unit,
  ) -> Unit = { mappedPins, _, _, _, _, _ ->
    val palette = LocalSarimPalette.current
    Surface(
      shape = RoundedCornerShape(20.dp),
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
      modifier = Modifier.fillMaxWidth().height(160.dp),
    ) {
      Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(16.dp)) {
        Text(
          text = if (mappedPins.isEmpty()) "No GPS route pins recorded" else "${mappedPins.size} GPS route pin(s) recorded",
          color = palette.textMuted,
          fontSize = 12.5.sp,
        )
      }
    }
  }

  /** Opens a file picker to read an encrypted `.gznd` backup file. */
  var rememberBackupFilePicker: @Composable (
    onPicked: (name: String, bytes: ByteArray) -> Unit,
    onError: (String) -> Unit,
  ) -> (() -> Unit) = { _, onError ->
    { onError("File picker is not installed on this platform.") }
  }

  /** Saves backup bytes to Downloads/default backup folder or prompts the user with a Save dialog. */
  var rememberBackupSaver: @Composable (
    preferDownloads: Boolean,
    onSaved: (location: String) -> Unit,
    onError: (String) -> Unit,
  ) -> ((name: String, bytes: ByteArray) -> Unit) = { _, _, onError ->
    { _, _ -> onError("File saver is not installed on this platform.") }
  }

  /** Shares/exports a backup file. Return non-blank string on success if the UI should show a confirmation dialog. */
  var shareBackupBytes: (fileName: String, bytes: ByteArray, chooserTitle: String) -> Result<String> = { _, _, _ ->
    Result.failure(UnsupportedOperationException("Sharing backups is unavailable on this platform."))
  }

  /** Persists a pre-year-close encrypted backup snapshot to durable app/user storage before mutating records. */
  var persistYearCloseBackup: suspend (fileName: String, bytes: ByteArray) -> Result<String> = { _, _ ->
    Result.failure(UnsupportedOperationException("Year-close backup storage is unavailable."))
  }

  /** Updates a registered account's password using platform auth/credential providers. */
  var updateAccountPassword: (
    viewModel: SarimViewModel,
    acct: AppAccountEntity,
    currentPassword: String,
    newPassword: String,
    onDismissDialog: () -> Unit,
    onInlineError: (String) -> Unit,
  ) -> Unit = { _, _, _, _, _, onInlineError ->
    onInlineError("Account password updates require Firebase on Android.")
  }
}
