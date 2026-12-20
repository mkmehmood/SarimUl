// ANDROID-ONLY: Foreground service rendering call overlay has no iOS or Desktop OS equivalent.
package com.example.util

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.R

/**
 * Keeps the app process alive for the length of a call while the caller summary overlay is on screen, so the card
 * survives the app being in the background or closed. Started by [CallOverlay] right after the overlay is added
 * (a visible overlay exempts the app from the background foreground-service start limits) and stopped when the call ends.
 */
class CallOverlayService : Service() {
  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      mgr.createNotificationChannel(
        NotificationChannel(CHANNEL_ID, "Caller summary (active)", NotificationManager.IMPORTANCE_MIN).apply {
          description = "Shown only while a caller summary is on screen during a call"
        },
      )
    }
    val n: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_launcher_monochrome)
      .setContentTitle("Caller summary")
      .setContentText("Showing account details for this call")
      .setPriority(NotificationCompat.PRIORITY_MIN)
      .setOngoing(true)
      .build()
    val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
    runCatching { ServiceCompat.startForeground(this, 7301, n, type) }.onFailure { stopSelf() }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
    super.onDestroy()
  }

  companion object {
    private const val CHANNEL_ID = "caller_summary_active"
  }
}
