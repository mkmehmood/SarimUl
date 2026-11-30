package com.example.viewmodel

import com.example.data.local.AppPrefs
import com.example.data.local.SarimDao
import com.example.data.model.HapticIntensity
import com.example.data.model.SoundIntensity
import com.example.data.remote.CloudBackend
import com.example.data.remote.RemoteActivityAlert

/** Everything platform-specific the ViewModel needs. Android and Desktop each provide one. */
interface SarimPlatform {
  fun isNetworkConnected(): Boolean
  /** Calls [callback] whenever connectivity returns. Close the result to stop. */
  fun startNetworkMonitor(callback: () -> Unit): AutoCloseable
  fun setBackgroundSyncEnabled(enabled: Boolean)
  fun showRemoteActivityNotifications(alerts: List<RemoteActivityAlert>)
  fun notifyStatus(message: String)
  fun notifyFailure(title: String, detail: String)
  suspend fun currentLocationOrNull(): Pair<Double, Double>?
  fun tapFeedback()
  fun updateFeedbackSettings(haptic: HapticIntensity, sound: SoundIntensity)
  fun release()
  fun getFlag(key: String, default: Boolean): Boolean
  fun setFlag(key: String, value: Boolean)
  /** Saves [content] as a file and opens the platform share UI. Returns false on failure. */
  fun shareTextFile(fileName: String, mimeType: String, title: String, content: String): Boolean
}

class SarimDependencies(
  val dao: SarimDao,
  val prefs: AppPrefs,
  val cloud: CloudBackend,
  val platform: SarimPlatform,
)
