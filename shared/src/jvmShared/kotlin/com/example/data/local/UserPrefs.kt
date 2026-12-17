package com.example.data.local

import com.example.data.model.AppThemeMode
import com.example.data.model.HapticIntensity
import com.example.data.model.OverviewPanel
import com.example.data.model.SoundIntensity

data class UserPrefs(
  val themeMode: AppThemeMode = AppThemeMode.LIGHT,
  val hapticIntensity: HapticIntensity = HapticIntensity.MEDIUM,
  val soundIntensity: SoundIntensity = SoundIntensity.STANDARD,
  val fingerprintLockEnabled: Boolean = false,
  val savedEmail: String = "",
  val activeOverviewPanel: OverviewPanel = OverviewPanel.ANALYTICS,
  val lastSyncMillis: Long = 0L,
  val offlineModeActive: Boolean = false,
  val snippets: List<String> = emptyList(),
  val cachedSessionJson: String = "",
  val sessionStartMillis: Long = 0L,
  val lastHandledYearCloseSignal: Long = 0L,
)
