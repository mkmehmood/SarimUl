package com.example.viewmodel

/** What to tell the person after a sync they asked for. */
data class SyncReport(val title: String, val body: String, val complete: Boolean) {
  companion object {
    /** [left] is null when the waiting uploads could not be counted. */
    fun of(synced: Int, left: Int?, failed: Int, gated: Boolean): SyncReport {
      val sent = when {
        synced <= 0 -> ""
        gated -> "Submitted $synced request(s) for admin approval. "
        else -> "Synced $synced record(s) to cloud. "
      }
      return when {
        left == null -> SyncReport("Sync Unchecked", sent + "Could not check whether anything is still waiting.", false)
        left > 0 -> SyncReport("Sync Incomplete", sent + "$left change(s) still waiting to upload. They stay saved on this device and will be retried.", false)
        failed > 0 -> SyncReport("Sync Incomplete", sent + "$failed upload(s) failed and need attention.", false)
        else -> SyncReport("Sync Complete", sent.ifEmpty { "All records are up to date." }.trim(), true)
      }
    }
  }
}
