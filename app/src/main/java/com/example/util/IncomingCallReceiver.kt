package com.example.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.CallLog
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Caller summary: when a call comes in or goes out and the other number is saved on a customer, rep customer or
 * entity (any of their numbers), the full ledger summary card pops up at the top of the screen, above the dialer and
 * every other app ([CallOverlay]), and goes away when the call ends. Without "Display over other apps" it falls back to a
 * heads-up notification card. Everything is read from the local database; no network.
 *
 * Needs READ_PHONE_STATE (ring / call state), READ_CALL_LOG (Android 9+ hides the caller number without it, and it
 * tells us the dialled number) and PROCESS_OUTGOING_CALLS (the dialled number as the call starts).
 * Admin accounts only, like the other balance alerts, because the card shows money figures.
 */
class IncomingCallReceiver : BroadcastReceiver() {

  @Suppress("DEPRECATION")
  override fun onReceive(context: Context, intent: Intent) {
    val app = context.applicationContext
    when (intent.action) {
      Intent.ACTION_NEW_OUTGOING_CALL -> {
        callActive = true
        val number = intent.getStringExtra(Intent.EXTRA_PHONE_NUMBER)?.takeIf { it.isNotBlank() } ?: return
        process(app, number, incoming = false)
      }
      TelephonyManager.ACTION_PHONE_STATE_CHANGED -> when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
        TelephonyManager.EXTRA_STATE_RINGING -> {
          callActive = true
          val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)?.takeIf { it.isNotBlank() } ?: return
          process(app, number, incoming = true)
        }
        // Call connected / dialling. For outgoing calls on devices that skip NEW_OUTGOING_CALL, read the dialled number
        // from the call log a moment later (the entry is written as the call starts).
        TelephonyManager.EXTRA_STATE_OFFHOOK -> {
          callActive = true
          // Skip the lookup when a card is already up (e.g. an incoming call that was just answered).
          if (CallOverlay.isShowing()) return
          val pending = goAsync()
          CoroutineScope(Dispatchers.IO).launch {
            try {
              // Retry for a few seconds: the dialled number may not be readable the instant the line goes off hook.
              repeat(8) {
                if (!callActive || CallOverlay.isShowing()) return@launch
                val number = lastOutgoingNumber(app)
                if (number != null) {
                  handleCall(app, number, incoming = false)
                  return@launch
                }
                delay(1_000)
              }
            } finally {
              pending.finish()
            }
          }
        }
        TelephonyManager.EXTRA_STATE_IDLE -> {
          callActive = false
          lastIdleAt = System.currentTimeMillis()
          CallOverlay.dismiss(app)
          NotificationManagerCompat.from(app).cancel(CHANNEL_ID, NOTIFICATION_ID)
          synchronized(lock) { lastNumber = null }
        }
      }
    }
  }

  private fun process(app: Context, number: String, incoming: Boolean, finishAsync: Boolean = true) {
    val pending = if (finishAsync) goAsync() else null
    handleCall(app, number, incoming) { pending?.finish() }
  }

  private fun lastOutgoingNumber(app: Context): String? {
    if (ContextCompat.checkSelfPermission(app, android.Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return null
    return runCatching {
      app.contentResolver.query(
        CallLog.Calls.CONTENT_URI,
        arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE),
        null, null, "${CallLog.Calls.DATE} DESC LIMIT 1",
      )?.use { c ->
        if (!c.moveToFirst()) return@use null
        val type = c.getInt(1)
        val ageMs = System.currentTimeMillis() - c.getLong(2)
        if (type == CallLog.Calls.OUTGOING_TYPE && ageMs in 0..20_000) c.getString(0)?.takeIf { it.isNotBlank() } else null
      }
    }.getOrNull()
  }

  companion object {
    /**
     * Shared entry point for every call source (phone-state broadcast, outgoing-call broadcast, call screening service):
     * de-duplicates, looks the number up and shows the overlay (or the notification fallback).
     */
    fun handleCall(app: Context, number: String, incoming: Boolean? = null, onDone: () -> Unit = {}) {
      val now = System.currentTimeMillis()
      val key = PhoneNumbers.canonical(number).ifEmpty { number }
      val duplicate = synchronized(lock) {
        val dup = key == lastNumber && now - lastAt < 8_000
        if (!dup) { lastNumber = key; lastAt = now }
        dup
      }
      if (duplicate) { onDone(); return }
      fun forgetKey() = synchronized(lock) { if (lastNumber == key) lastNumber = null }
      CoroutineScope(Dispatchers.IO).launch {
        // The broadcast must stay alive until the window is really on screen: finishing it earlier lets the system
        // freeze or kill a background / stopped app before the card is added, which made the popup show only sometimes.
        var handedOff = false
        try {
          val matches = lookup(app, number)
          if (matches.isEmpty()) {
            // Not a saved account: warn if an incoming call from this number looks like spam.
            val verdict = if (incoming == true && lastIdleAt < now && Settings.canDrawOverlays(app) && !CallOverlay.isLocked(app)) SpamCheck.assess(app, number) else null
            if (verdict != null) {
              handedOff = true
              CallOverlay.showSpam(app, number, verdict) { ok -> if (!ok) forgetKey(); onDone() }
            } else {
              forgetKey()
            }
            return@launch
          }
          // The call already ended while we were looking it up: don't leave a card behind.
          if (lastIdleAt >= now) { forgetKey(); return@launch }
          if (Settings.canDrawOverlays(app)) {
            handedOff = true
            val done: (Boolean) -> Unit = { ok -> if (!ok) forgetKey(); onDone() }
            // Locked: overlays can't draw above the lock screen, so use the lock-screen host; unlocked: the overlay.
            if (CallOverlay.isLocked(app)) CallOverlay.showLocked(app, matches, done) else CallOverlay.show(app, matches, done)
          } else if (SarimPush.canPostNotifications(app)) {
            show(app, matches) // fallback until overlay is allowed
          }
        } catch (_: Exception) {
          forgetKey() // Never let a lookup problem affect the call itself; allow the next broadcast to retry.
        } finally {
          if (!handedOff) onDone()
        }
      }
    }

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
    @Volatile private var callActive = false
    @Volatile private var lastIdleAt = 0L

    /** Runtime permissions the feature needs. */
    val PERMISSIONS = arrayOf(
      android.Manifest.permission.READ_PHONE_STATE,
      android.Manifest.permission.READ_CALL_LOG,
      android.Manifest.permission.PROCESS_OUTGOING_CALLS,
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

    internal fun showNotification(app: Context, matches: List<CallerSummary>) = show(app, matches)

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
