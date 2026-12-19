// ANDROID-ONLY: Post-call summary overlay Activity has no iOS or Desktop OS equivalent.
package com.example.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.content.ContextCompat
import com.example.data.model.AppThemeMode
import com.example.ui.components.CoilPhotoRenderer
import com.example.ui.theme.SarimTheme

/**
 * Lock-screen host for the caller summary card. Overlay windows can't draw above the keyguard, so while the phone is
 * locked the card is shown in this small, top-aligned, non-focusable activity (shown over the lock screen, turns the
 * screen on). Touches outside the card go through to the call screen. When the phone is unlocked it hands over to the
 * normal [CallOverlay]; it also closes when the call ends or the card is dismissed.
 */
class CallSummaryActivity : ComponentActivity() {
  private val unlocked = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      val summaries = CallOverlay.lockedSummaries
      if (summaries.isNotEmpty()) CallOverlay.show(applicationContext, summaries) else finish()
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val summaries = CallOverlay.lockedSummaries
    if (summaries.isEmpty()) {
      finish()
      return
    }
    CallOverlay.lockedActivity = this
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      setShowWhenLocked(true)
      setTurnScreenOn(true)
    } else {
      @Suppress("DEPRECATION")
      window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
    }
    window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
    window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
    val density = resources.displayMetrics.density
    val statusId = resources.getIdentifier("status_bar_height", "dimen", "android")
    val statusPx = if (statusId > 0) resources.getDimensionPixelSize(statusId) else (24 * density).toInt()
    window.attributes = window.attributes.apply {
      gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
      y = statusPx + (4 * density).toInt()
    }
    ContextCompat.registerReceiver(this, unlocked, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED)
    val maxHeightDp = (resources.displayMetrics.run { heightPixels / density } * 0.62f).toInt()
    setContent {
      SarimTheme(themeMode = AppThemeMode.AUTO, photoRenderer = CoilPhotoRenderer) {
        CallSummaryCards(applicationContext, summaries, maxHeightDp)
      }
    }
  }

  override fun onDestroy() {
    runCatching { unregisterReceiver(unlocked) }
    if (CallOverlay.lockedActivity === this) CallOverlay.lockedActivity = null
    super.onDestroy()
  }
}
