package com.example.viewmodel

import com.example.data.backup.CloseYearResult

/** One collection that has been finished during a close (web `liveUpdate`). */
data class CloseYearLiveRow(val merged: Int, val removed: Int)

/**
 * Progress of Close Financial Year. It lives in the ViewModel (not the screen) so the close keeps running,
 * and the screen can pick the progress back up, if the person navigates away mid-close.
 */
data class CloseYearUiState(
  val running: Boolean = false,
  val stage: String = "",
  val progress: Float = 0f,
  /** Wrong password or a failed close; shown inline on the screen. */
  val error: String? = null,
  val wrongPassword: Boolean = false,
  val result: CloseYearResult? = null,
  val backupName: String? = null,
  val backupBytes: ByteArray? = null,
  val autoSavedPath: String? = null,
  /** Web "Year #N" and the closing date, read back after a successful close. */
  val closeCount: Int = 0,
  val closedDate: String = "",
  /** Web "Cloud Sync Incomplete": the close is merged on this device, but not everything reached the cloud yet. */
  val cloudSyncIncomplete: Boolean = false,
  /** Collections finished so far, by collection name, while the close is running. */
  val liveRows: Map<String, CloseYearLiveRow> = emptyMap(),
) {
  override fun equals(other: Any?): Boolean =
    other is CloseYearUiState && running == other.running && stage == other.stage && progress == other.progress &&
      error == other.error && wrongPassword == other.wrongPassword && result === other.result &&
      backupName == other.backupName && backupBytes === other.backupBytes && autoSavedPath == other.autoSavedPath &&
      closeCount == other.closeCount && closedDate == other.closedDate && cloudSyncIncomplete == other.cloudSyncIncomplete &&
      liveRows == other.liveRows

  override fun hashCode(): Int = listOf(running, stage, progress, error, wrongPassword, result, backupName, autoSavedPath, closeCount, closedDate, cloudSyncIncomplete, liveRows).hashCode()
}
