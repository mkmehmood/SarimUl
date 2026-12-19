package com.example.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.local.PreferencesManager
import com.example.data.local.SarimDatabaseProvider
import com.example.data.model.RolesHelper
import com.example.data.model.UserRole
import com.example.data.remote.SarimPush
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Caller summary: when the phone rings and the caller's number is saved on a customer, rep customer or entity
 * (any of their numbers), the full summary card pops up over the call screen automatically ([CallSummaryActivity]; falls back to a heads-up notification card until "Display over other apps" is allowed). It shows who it is, their ledger page and balance. Tapping it opens that
 * account's detail screen (the ledger summary card). Everything is read from the local database; no network.
 *
 * Needs READ_PHONE_STATE (to hear the ring) and READ_CALL_LOG (Android 9+ hides the caller number without it).
 * Admin accounts only, like the other balance alerts, because the card shows money figures.
 */
class IncomingCallReceiver : BroadcastReceiver() {

  @Suppress("DEPRECATION")
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
    if (intent.getStringExtra(TelephonyManager.EXTRA_STATE) != TelephonyManager.EXTRA_STATE_RINGING) return
    val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)?.takeIf { it.isNotBlank() } ?: return
    val app = context.applicationContext
    if (!SarimPush.canPostNotifications(app)) return
    // Some devices broadcast RINGING twice for one call.
    val now = System.currentTimeMillis()
    synchronized(lock) {
      if (number == lastNumber && now - lastAt < 8_000) return
      lastNumber = number
      lastAt = now
    }

    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
      try {
        val matches = lookup(app, number)
        if (matches.isEmpty()) return@launch
        if (Settings.canDrawOverlays(app)) {
          // Popup straight over the call screen; no notification needed.
          app.startActivity(
            Intent(app, CallSummaryActivity::class.java)
              .putExtra(CallSummaryActivity.EXTRA_NUMBER, number)
              .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION),
          )
        } else {
          show(app, matches) // fallback until "Display over other apps" is allowed
        }
      } catch (_: Exception) {
        // Never let a lookup problem affect the call itself.
      } finally {
        pending.finish()
      }
    }
  }

  companion object {
    /** Matches [number] against every saved customer, rep customer and entity. Empty for non-admin accounts. */
    suspend fun lookup(app: Context, number: String): List<CallerSummary> {
      if (number.isBlank()) return emptyList()
      val session = PreferencesManager(app).readCachedAccountSession()
      val roles = session?.let { RolesHelper.toUserRoleSet(it.roles, it.legacy) } ?: setOf(UserRole.ADMIN)
      if (UserRole.ADMIN !in roles) return emptyList()
      val dao = SarimDatabaseProvider.getInstance(app).dao()
      return CallerLookup.findAll(
        incoming = number,
        customers = dao.getAllCustomers(),
        entities = dao.getAllPaymentEntities(),
        sales = dao.getAllSales(),
        settlements = dao.getAllSettlements(),
        payments = dao.getAllPaymentTransactions(),
      )
    }

    const val CHANNEL_ID = "caller_summary"
    private const val NOTIFICATION_ID = 7300
    private const val AUTO_DISMISS_MS = 3 * 60_000L
    private val lock = Any()
    private var lastNumber: String? = null
    private var lastAt = 0L

    /** Runtime permissions the feature needs. */
    val PERMISSIONS = arrayOf(
      android.Manifest.permission.READ_PHONE_STATE,
      android.Manifest.permission.READ_CALL_LOG,
    )

    fun hasPermissions(context: Context): Boolean = PERMISSIONS.all {
      ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureChannel(context: Context) {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
      val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      mgr.createNotificationChannel(
        NotificationChannel(CHANNEL_ID, "Caller summary", NotificationManager.IMPORTANCE_HIGH).apply {
          description = "Shows the customer, rep customer or entity summary when a saved number calls"
          lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
          setSound(null, null)
        },
      )
    }

    private fun show(app: Context, matches: List<CallerSummary>) {
      ensureChannel(app)
      val first = matches.first()
      val more = matches.size - 1
      val title = if (more > 0) "${first.title} (+$more more)" else first.title
      val body = first.detail
      val pi = PendingIntent.getActivity(
        app,
        NOTIFICATION_ID,
        SarimPush.activityTapIntent(app, first.target),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
      val big = buildString {
        matches.take(4).forEachIndexed { i, m ->
          if (i > 0) append('\n')
          append(m.title).append(" — ").append(m.detail)
        }
      }
      val publicVersion = NotificationCompat.Builder(app, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_launcher_monochrome)
        .setContentTitle("Incoming call from a saved contact")
        .build()
      val n = NotificationCompat.Builder(app, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_launcher_monochrome)
        .setContentTitle(title)
        .setContentText(body)
        .setSubText("Incoming call")
        .setStyle(NotificationCompat.BigTextStyle().setBigContentTitle(title).bigText(big))
        .setCategory(NotificationCompat.CATEGORY_CALL)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(publicVersion)
        .setColor(0xFF2E7D5B.toInt())
        .setAutoCancel(true)
        .setTimeoutAfter(AUTO_DISMISS_MS)
        .setContentIntent(pi)
        .build()
      runCatching { NotificationManagerCompat.from(app).notify(CHANNEL_ID, NOTIFICATION_ID, n) }
    }
  }
}
