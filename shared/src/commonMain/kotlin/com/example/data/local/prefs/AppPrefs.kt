package com.example.data.local.prefs

import com.example.data.model.AccountSessionInfo
import com.example.data.model.AppThemeMode
import com.example.data.model.HapticIntensity
import com.example.data.model.OverviewPanel
import com.example.data.model.SoundIntensity
import kotlinx.coroutines.flow.Flow

/** User preferences used by the ViewModel. Android backs it with DataStore. */
interface AppPrefs : LastSyncStore {
  val prefsFlow: Flow<UserPrefs>
  suspend fun cycleTheme(current: AppThemeMode)
  suspend fun setHaptic(intensity: HapticIntensity)
  suspend fun setSound(intensity: SoundIntensity)
  suspend fun setFingerprintLock(enabled: Boolean)
  suspend fun setSavedEmail(email: String)
  suspend fun setOverviewPanel(panel: OverviewPanel)
  suspend fun setOfflineMode(active: Boolean)
  suspend fun saveSnippets(list: List<String>)
  suspend fun saveAccountSession(info: AccountSessionInfo)
  suspend fun readCachedAccountSession(): AccountSessionInfo?
  suspend fun clearAccountSession()
  suspend fun setSessionStartMillis(millis: Long)
  suspend fun getSessionStartMillis(): Long
  suspend fun setLastHandledYearCloseSignal(ts: Long)
  suspend fun getLastHandledYearCloseSignal(): Long
}
