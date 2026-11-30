package com.example.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import com.example.data.local.AppAccountEntity
import com.example.data.local.SaleTransactionEntity
import com.example.viewmodel.SarimViewModel

/**
 * Platform UI hooks installed at startup by Android and Desktop so shared screens in `jvmShared`
 * can launch OS pickers, runtime permissions, image byte decoding, backups, and credentials without
 * depending on Android framework APIs.
 */
object SarimPlatformUiHooks {
  /** Decodes PNG/JPEG bytes into a Compose [ImageBitmap] (BitmapFactory on Android, Skia on Desktop). */
  var decodeImageBytes: (ByteArray) -> ImageBitmap? = { null }

  /** Wraps an action that benefits from location permission on mobile; runs directly elsewhere. */
  var rememberLocationSaveRunner: @Composable () -> ((after: () -> Unit) -> Unit) = {
    { after -> after() }
  }

  /** Requests/resolves the user's current address for the customer editor screen. */
  var rememberAddressLocator: @Composable (onResult: (address: String?, status: String) -> Unit) -> (() -> Unit) = { onResult ->
    { onResult(null, "GPS address lookup is available on mobile devices.") }
  }

  /** Renders the interactive rep route map (shared OSM slippy-tile street map across Android & Desktop). */
  var repMapCard: @Composable (
    mappedPins: List<SaleTransactionEntity>,
    dayPinsCount: Int,
    selectedDateEpoch: Long,
    selectedPinId: String?,
    hideMoney: Boolean,
    onSelectPin: (String?) -> Unit,
  ) -> Unit = { mappedPins, dayPinsCount, selectedDateEpoch, selectedPinId, hideMoney, onSelectPin ->
    SarimOsmMapCard(
      mappedPins = mappedPins,
      dayPinsCount = dayPinsCount,
      selectedDateEpoch = selectedDateEpoch,
      selectedPinId = selectedPinId,
      hideMoney = hideMoney,
      onSelectPin = onSelectPin,
    )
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
