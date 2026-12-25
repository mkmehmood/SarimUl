// ANDROID-ONLY: Telephony BroadcastReceiver for incoming calls has no iOS or Desktop OS equivalent.
package com.example.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.PowerManager
import android.provider.CallLog
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.ai.BuyerInsightEngine
import com.example.data.ai.BuyerInsightsRunner
import com.example.data.ai.BuyerModelState
import com.example.data.local.CustomerEntity
import com.example.data.local.PreferencesManager
import com.example.data.local.SarimDatabaseProvider
import com.example.data.model.RolesHelper
import com.example.data.model.UserRole
import com.example.data.remote.SarimPush
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.example.util.format.PhoneNumbers
import com.example.calls.CallDiagnostics
import com.example.calls.CallOverlay

/** Live status snapshot for every permission and OS toggle used by Call Summary. */
data class CallSummaryStatus(
  val hasPhoneAndCallLog: Boolean,
  val hasOverlay: Boolean,
  val hasScreeningRole: Boolean,
  val screeningRoleAvailable: Boolean,
  val hasNotifications: Boolean,
  val hasUnrestrictedBattery: Boolean,
  /** PROCESS_OUTGOING_CALLS: the only way to learn the dialled number while the call is still ringing. */
  val hasOutgoingCalls: Boolean = true,
  /**
   * READ_CONTACTS: Android does not hand calls from saved contacts to a screening app without it. The app never reads
   * contacts; this only lets Telecom tell it about those calls.
   */
  val hasContacts: Boolean = true,
  /** Call redirection role: lets Telecom hand over the dialled number directly, without a broadcast. */
  val redirectionRoleAvailable: Boolean = false,
  val hasRedirectionRole: Boolean = false,
) {
  /** Minimum permissions needed for the popup to appear over calls. */
  val coreReady: Boolean get() = hasPhoneAndCallLog && hasOverlay

  /** True when every applicable permission, role, and battery toggle is configured. */
  val allReady: Boolean
    get() = coreReady &&
      (!screeningRoleAvailable || hasScreeningRole) &&
      hasNotifications &&
      hasUnrestrictedBattery &&
      hasOutgoingCalls &&
      hasContacts &&
      (!redirectionRoleAvailable || hasRedirectionRole)

  val missingCoreCount: Int
    get() = (if (!hasPhoneAndCallLog) 1 else 0) + (if (!hasOverlay) 1 else 0)

  val missingOptionalCount: Int
    get() = (if (screeningRoleAvailable && !hasScreeningRole) 1 else 0) +
      (if (!hasNotifications) 1 else 0) +
      (if (!hasUnrestrictedBattery) 1 else 0) +
      (if (!hasOutgoingCalls) 1 else 0) +
      (if (!hasContacts) 1 else 0) +
      (if (redirectionRoleAvailable && !hasRedirectionRole) 1 else 0)

  fun summaryText(): String = when {
    allReady -> "Ready · All checks enabled"
    coreReady && missingOptionalCount == 1 -> "Working · 1 recommended item left"
    coreReady -> "Working · $missingOptionalCount recommended items left"
    missingCoreCount == 1 -> "1 required permission needed"
    else -> "$missingCoreCount required permissions needed"
  }
}

/**
 * Caller summary: when a call comes in or goes out and the other number is saved on a customer, rep customer or
 * entity (any of their numbers), the full ledger summary card pops up at the top of the screen, above the dialer and
 * every other app ([CallOverlay]), and goes away when the call ends. Without "Display over other apps" it falls back to a
 * heads-up notification card. Everything is read from the local database; no network.
 *
 * Includes live on-device buyer insights ([BuyerInsightEngine]) for matching customers.
 * Admin accounts only, like the other balance alerts, because the card shows money figures.
 */
class IncomingCallReceiver : BroadcastReceiver() {

  @Suppress("DEPRECATION")
  override fun onReceive(context: Context, intent: Intent) {
    val app = context.applicationContext
    CallDiagnostics.attach(app)
    callLog("onReceive action=${intent.action} state=${intent.getStringExtra(TelephonyManager.EXTRA_STATE)} hasNumber=${!intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).isNullOrBlank()}")
    when (intent.action) {
      Intent.ACTION_NEW_OUTGOING_CALL -> {
        callActive = true
        val number = intent.getStringExtra(Intent.EXTRA_PHONE_NUMBER)?.takeIf { it.isNotBlank() } ?: return
        process(app, number, CallDirection.OUTGOING)
      }
      TelephonyManager.ACTION_PHONE_STATE_CHANGED -> when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
        TelephonyManager.EXTRA_STATE_RINGING -> {
          callActive = true
          val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)?.takeIf { it.isNotBlank() }
          if (number != null) {
            process(app, number, CallDirection.INCOMING)
          } else if (ContextCompat.checkSelfPermission(app, android.Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED) {
            // Android 9+ often fires an initial RINGING broadcast without EXTRA_INCOMING_NUMBER.
            val release = holdBroadcast(BROADCAST_HOLD_MS)
            CoroutineScope(Dispatchers.IO).launch {
              try {
                repeat(4) {
                  if (!callActive || CallOverlay.isShowing()) return@launch
                  val recent = lastCallLogNumber(app, CallLog.Calls.INCOMING_TYPE, 15_000L)
                  if (recent != null) {
                    handleCall(app, recent, CallDirection.INCOMING)
                    return@launch
                  }
                  delay(500L)
                }
              } finally {
                release()
              }
            }
          }
        }
        // Call connected / dialling. For outgoing calls on devices that skip NEW_OUTGOING_CALL, read the dialled number
        // from the call log (many ROMs only write that entry when the call ends, so this is a best-effort fallback).
        TelephonyManager.EXTRA_STATE_OFFHOOK -> {
          callActive = true
          answeredSinceIdle = true
          // An incoming call was answered while the phone is locked: now it is safe to put the card on the lock screen.
          val waiting = CallOverlay.pendingLocked
          if (waiting.isNotEmpty()) {
            CallOverlay.pendingLocked = emptyList()
            NotificationManagerCompat.from(app).cancel(CHANNEL_ID, NOTIFICATION_ID)
            callLog("answered while locked: showing the waiting card")
            if (CallOverlay.isLocked(app)) CallOverlay.showLocked(app, waiting) else CallOverlay.show(app, waiting)
            return
          }
          // Skip the lookup when a card is already up (e.g. an incoming call that was just answered), or when this call
          // already went through handleCall (even with no match): the call-log fallback would only repeat the lookup
          // and hold the broadcast for the full time cap.
          if (CallOverlay.isShowing() || (lastHandledAt != 0L && System.currentTimeMillis() - lastHandledAt < 30_000L)) return
          val release = holdBroadcast(BROADCAST_HOLD_MS)
          CoroutineScope(Dispatchers.IO).launch {
            try {
              // Retry for a few seconds: the dialled number may not be readable the instant the line goes off hook.
              repeat(8) {
                if (!callActive || CallOverlay.isShowing()) return@launch
                val number = lastCallLogNumber(app, CallLog.Calls.OUTGOING_TYPE, 20_000L)
                if (number != null) {
                  handleCall(app, number, CallDirection.OUTGOING)
                  return@launch
                }
                delay(1_000)
              }
            } finally {
              release()
            }
          }
        }
        TelephonyManager.EXTRA_STATE_IDLE -> {
          callActive = false
          answeredSinceIdle = false
          CallOverlay.pendingLocked = emptyList()
          lastIdleAt = System.currentTimeMillis()
          lastHandledAt = 0L
          CallOverlay.dismiss(app)
          NotificationManagerCompat.from(app).cancel(CHANNEL_ID, NOTIFICATION_ID)
          val toRun = synchronized(lock) {
            lastNumber = null
            inFlight = null
            val pendingWaiters = waiters.toList()
            waiters.clear()
            pendingWaiters
          }
          toRun.forEach { it() }
        }
      }
    }
  }

  private fun process(app: Context, number: String, direction: CallDirection, finishAsync: Boolean = true) {
    val release: () -> Unit = if (finishAsync) holdBroadcast(BROADCAST_HOLD_MS) else ({})
    handleCall(app, number, direction) { release() }
  }

  /**
   * Keeps this broadcast open for the work that follows, but never longer than [maxMs]. Manifest receivers of one app
   * are delivered one at a time, so a broadcast held open for many seconds queues every later call event (ringing,
   * connected, and the call-ended one that removes the card) behind it. Safe to call the returned function repeatedly.
   */
  private fun holdBroadcast(maxMs: Long): () -> Unit {
    val pending = goAsync() ?: return {}
    val done = AtomicBoolean(false)
    val finish: () -> Unit = {
      if (done.compareAndSet(false, true)) { runCatching { pending.finish() } }
    }
    CoroutineScope(Dispatchers.IO).launch {
      delay(maxMs)
      if (!done.get()) callLog("broadcast released by time cap after ${maxMs}ms")
      finish()
    }
    return finish
  }

  /**
   * Newest call-log row. The system CallLogProvider rejects a "LIMIT" inside the sort order (IllegalArgumentException
   * "Invalid token LIMIT" on Android 11+), which made every lookup silently return nothing. The limit therefore goes
   * in as a query argument.
   */
  private fun queryNewestCallLogRow(app: Context): android.database.Cursor? {
    val projection = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE)
    val args = Bundle().apply {
      putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(CallLog.Calls.DATE))
      putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
      putInt(ContentResolver.QUERY_ARG_LIMIT, 1)
    }
    return app.contentResolver.query(CallLog.Calls.CONTENT_URI, projection, args, null)
  }

  private fun lastCallLogNumber(app: Context, targetType: Int, maxAgeMs: Long): String? {
    if (ContextCompat.checkSelfPermission(app, android.Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return null
    return runCatching {
      queryNewestCallLogRow(app)?.use { c ->
        if (!c.moveToFirst()) return@use null
        val type = c.getInt(1)
        val ageMs = System.currentTimeMillis() - c.getLong(2)
        if (type == targetType && ageMs in 0..maxAgeMs) c.getString(0)?.takeIf { it.isNotBlank() } else null
      }
    }.onFailure { callLog("call log query failed: $it") }.getOrNull()
  }

  companion object {
    /**
     * Shared entry point for every call source (phone-state broadcast, outgoing-call broadcast, call screening service):
     * de-duplicates, looks the number up and shows the overlay (or the notification fallback).
     */
    fun handleCall(
      app: Context,
      number: String,
      direction: CallDirection = CallDirection.UNKNOWN,
      onDone: () -> Unit = {},
    ) {
      CallDiagnostics.attach(app)
      val now = System.currentTimeMillis()
      val key = PhoneNumbers.canonical(number).ifEmpty { number }
      callLog("handleCall direction=$direction digits=${key.length}")
      lastHandledAt = now
      // 0 = first sight of this call, 1 = duplicate of a finished one, 2 = duplicate of one still being handled.
      var state = 0
      synchronized(lock) {
        if (key == lastNumber && now - lastAt < 8_000) {
          if (inFlight == key) { waiters += onDone; state = 2 } else state = 1
        } else {
          lastNumber = key; lastAt = now; inFlight = key; waiters.clear()
        }
      }
      if (state == 1) { callLog("handleCall: duplicate of a finished call, ignored"); onDone(); return }
      // A duplicate keeps its broadcast open until the first one has put the card on screen, so the process is not
      // reclaimed in between (the call-screening service and the phone-state broadcast both report the same call).
      if (state == 2) { callLog("handleCall: duplicate of a call still being handled"); return }
      fun forgetKey() = synchronized(lock) { if (lastNumber == key) lastNumber = null }
      fun finish() {
        val toRun = synchronized(lock) {
          val l = waiters.toList(); waiters.clear(); if (inFlight == key) inFlight = null; l
        }
        onDone()
        toRun.forEach { it() }
      }
      CoroutineScope(Dispatchers.IO).launch {
        // The broadcast must stay alive until the window is really on screen: finishing it earlier lets the system
        // freeze or kill a background / stopped app before the card is added, which made the popup show only sometimes.
        var handedOff = false
        try {
          val matches = lookup(app, number, direction)
          callLog("lookup finished matches=${matches.size}")
          if (matches.isEmpty()) { forgetKey(); return@launch }
          // The call already ended while we were looking it up: don't leave a card behind.
          if (lastIdleAt >= now) { callLog("call already ended, card dropped"); forgetKey(); return@launch }
          if (Settings.canDrawOverlays(app)) {
            handedOff = true
            val done: (Boolean) -> Unit = { ok -> callLog("overlay/lock-screen card shown ok=$ok"); if (!ok) forgetKey(); finish() }
            val locked = CallOverlay.isLocked(app)
            if (shouldDeferLockScreenCard(locked, direction, answeredSinceIdle)) {
              // Locked and still ringing: keep the dialer's answer screen untouched. Notify now, show the card once answered.
              callLog("locked and ringing: notification only, card waits for the answer")
              CallOverlay.pendingLocked = matches
              show(app, matches)
              finish()
            } else if (locked) {
              // Locked: overlays can't draw above the lock screen, so use the lock-screen host.
              CallOverlay.showLocked(app, matches, done)
            } else {
              CallOverlay.show(app, matches, onShown = done)
            }
          } else if (SarimPush.canPostNotifications(app)) {
            callLog("no overlay permission, posting notification")
            show(app, matches) // fallback until overlay is allowed
          } else {
            callLog("no overlay permission and no notification permission: nothing shown")
          }
        } catch (e: Exception) {
          callLog("handleCall failed: $e")
          forgetKey() // Never let a lookup problem affect the call itself; allow the next broadcast to retry.
        } finally {
          if (!handedOff) finish()
        }
      }
    }

    /** Admin sees every card; Rep accounts see only their own rep customers (see [scopeCustomers]). */
    internal fun canSeeCallerCard(roles: Set<UserRole>): Boolean =
      UserRole.ADMIN in roles || UserRole.REP in roles

    /**
     * Which customers this account may get a call card for.
     * - Admin: all of them.
     * - Rep: only rep customers assigned to this rep (the customer's rep name equals the logged-in account name).
     * - Anyone else (including the Sales role): none.
     */
    internal fun scopeCustomers(
      roles: Set<UserRole>,
      accountName: String,
      customers: List<CustomerEntity>,
    ): List<CustomerEntity> {
      if (UserRole.ADMIN in roles) return customers
      val me = RolesHelper.repKey(accountName)
      if (UserRole.REP !in roles || me.isEmpty()) return emptyList()
      return customers.filter { c -> c.isRepCustomer && RolesHelper.repKey(c.repName) == me }
    }

    /** Matches [number] against every saved customer, rep customer and entity, including live on-device buyer insights. Empty when the account's role may not see call cards. */
    suspend fun lookup(
      app: Context,
      number: String,
      direction: CallDirection = CallDirection.UNKNOWN,
      nowMillis: Long = System.currentTimeMillis(),
    ): List<CallerSummary> {
      if (number.isBlank()) return emptyList()
      val session = PreferencesManager(app).readCachedAccountSession()
      // No cached session counts as Admin, as it did before the 20 Dec refactor.
      if (session == null) callLog("lookup: no cached account session, treating as Admin")
      val roles = session?.let { RolesHelper.toUserRoleSet(it.roles, it.legacy) } ?: setOf(UserRole.ADMIN)
      if (!canSeeCallerCard(roles)) { callLog("lookup: roles ${roles.map { it.name }} may not see caller cards"); return emptyList() }
      val dao = SarimDatabaseProvider.getInstance(app).dao()
      val customers = scopeCustomers(roles, session?.name.orEmpty(), dao.getAllCustomers())
      // Payment entities are Admin-only.
      val entities = if (UserRole.ADMIN in roles) dao.getAllPaymentEntities() else emptyList()
      val sales = dao.getAllSales()
      callLog("lookup: roles=${roles.map { it.name }} customersInScope=${customers.size} entities=${entities.size}")
      val matchedCustomers = customers.filter { !it.isDeleted && PhoneNumbers.matches(it.phone, number) }
      val (insights, forecasts) = if (matchedCustomers.isNotEmpty()) {
        runCatching {
          val modelState = BuyerModelState.decode(dao.getKvByUserKey(BuyerInsightsRunner.KEY)?.value)
          val ids = matchedCustomers.mapTo(HashSet()) { it.id }
          val names = matchedCustomers.mapTo(HashSet()) { it.name.lowercase() }
          val scopedSales = sales.filter {
            !it.isDeleted && (it.customerId in ids || it.customerName.lowercase() in names)
          }
          val analysis = BuyerInsightEngine.analyze(
            customers = matchedCustomers,
            sales = scopedSales,
            nowMillis = nowMillis,
            state = modelState,
          )
          analysis.insights to analysis.forecasts
        }.getOrDefault(emptyList<com.example.data.ai.BuyerInsight>() to emptyList())
      } else {
        emptyList<com.example.data.ai.BuyerInsight>() to emptyList()
      }
      return CallerLookup.findAll(
        incoming = number,
        customers = customers,
        entities = entities,
        sales = sales,
        settlements = dao.getAllSettlements(),
        payments = dao.getAllPaymentTransactions(),
        buyerInsights = insights,
        buyerForecasts = forecasts,
        direction = direction,
      )
    }

    /** Picks one real saved contact with a phone number for the Call Popup Setup live preview (Admin or Rep; scoped like the real card). */
    suspend fun loadPreviewSummaries(app: Context): List<CallerSummary> {
      val session = PreferencesManager(app).readCachedAccountSession()
      val roles = session?.let { RolesHelper.toUserRoleSet(it.roles, it.legacy) } ?: setOf(UserRole.ADMIN)
      if (!canSeeCallerCard(roles)) return emptyList()
      val dao = SarimDatabaseProvider.getInstance(app).dao()
      val customers = scopeCustomers(roles, session?.name.orEmpty(), dao.getAllCustomers())
        .filter { !it.isDeleted && PhoneNumbers.canonical(it.phone).length >= 7 }
      val entities = if (UserRole.ADMIN in roles) {
        dao.getAllPaymentEntities().filter { !it.isDeleted && PhoneNumbers.canonical(it.phone).length >= 7 }
      } else emptyList()
      val sales = dao.getAllSales()
      if (customers.isNotEmpty()) {
        val modelState = runCatching { BuyerModelState.decode(dao.getKvByUserKey(BuyerInsightsRunner.KEY)?.value) }.getOrNull() ?: BuyerModelState()
        val analysis = runCatching {
          BuyerInsightEngine.analyze(customers = customers, sales = sales, nowMillis = System.currentTimeMillis(), state = modelState)
        }.getOrNull()
        val preferred = analysis?.insights?.firstOrNull()?.let { ins -> customers.firstOrNull { it.id == ins.customerId } }
          ?: customers.first()
        val primary = PhoneNumbers.primary(preferred.phone).ifEmpty { preferred.phone }
        val result = CallerLookup.findAll(
          incoming = primary,
          customers = customers,
          entities = entities,
          sales = sales,
          settlements = dao.getAllSettlements(),
          payments = dao.getAllPaymentTransactions(),
          buyerInsights = analysis?.insights.orEmpty(),
          buyerForecasts = analysis?.forecasts.orEmpty(),
          direction = CallDirection.INCOMING,
        )
        if (result.isNotEmpty()) return result.take(1)
      }
      val entity = entities.firstOrNull() ?: return emptyList()
      val primary = PhoneNumbers.primary(entity.phone).ifEmpty { entity.phone }
      return CallerLookup.findAll(
        incoming = primary,
        customers = emptyList(),
        entities = entities,
        sales = emptyList(),
        settlements = emptyList(),
        payments = dao.getAllPaymentTransactions(),
        direction = CallDirection.INCOMING,
      ).take(1)
    }

    const val CHANNEL_ID = "caller_summary"
    private const val BROADCAST_HOLD_MS = 2_500L
    private const val LOG_TAG = "SarimCall"

    /** Release builds strip Log.i/d/w (see proguard-rules.pro), so call diagnostics use Log.e, which is kept. */
    internal fun callLog(message: String) {
      runCatching { android.util.Log.e(LOG_TAG, message) }
      CallDiagnostics.append(message)
    }
    private const val NOTIFICATION_ID = 7300
    private const val AUTO_DISMISS_MS = 3 * 60_000L
    private val lock = Any()
    private var lastNumber: String? = null
    private var lastAt = 0L
    private var inFlight: String? = null
    private val waiters = mutableListOf<() -> Unit>()
    @Volatile private var callActive = false
    /** True from the moment any call goes off hook (answered / dialling) until the line is idle again. */
    @Volatile private var answeredSinceIdle = false

    /**
     * While the phone is locked and an incoming call is still ringing, the lock-screen activity must NOT be started:
     * it becomes the top activity above the dialer's answer screen, and picking up stopped working. The caller info goes
     * out as a normal notification instead and the card is shown on the lock screen as soon as the call is answered.
     */
    internal fun shouldDeferLockScreenCard(locked: Boolean, direction: CallDirection, answered: Boolean): Boolean =
      locked && direction == CallDirection.INCOMING && !answered
    @Volatile private var lastIdleAt = 0L
    @Volatile private var lastHandledAt = 0L

    /** Runtime permissions required to detect calls and read numbers (PROCESS_OUTGOING_CALLS is requested separately, see [PERMISSIONS_TO_REQUEST]). */
    val PERMISSIONS: Array<String> = arrayOf(
      android.Manifest.permission.READ_PHONE_STATE,
      android.Manifest.permission.READ_CALL_LOG,
    )

    /**
     * What the setup flow asks for. PROCESS_OUTGOING_CALLS is deprecated but still the only way to get the dialled number
     * while an outgoing call is ringing: Telecom writes the call-log entry only when the call ends, and does not send
     * outgoing calls to the screening service. Without it Android drops the NEW_OUTGOING_CALL broadcast for this app.
     */
    val PERMISSIONS_TO_REQUEST: Array<String> =
      (PERMISSIONS.toList() + android.Manifest.permission.PROCESS_OUTGOING_CALLS + android.Manifest.permission.READ_CONTACTS)
        .distinct().toTypedArray()

    fun hasContactsPermission(context: Context): Boolean =
      ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun hasOutgoingCallPermission(context: Context): Boolean =
      ContextCompat.checkSelfPermission(context, android.Manifest.permission.PROCESS_OUTGOING_CALLS) == PackageManager.PERMISSION_GRANTED

    fun hasPermissions(context: Context): Boolean = PERMISSIONS.all {
      ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    fun isScreeningRoleAvailable(context: Context): Boolean =
        runCatching {
          context.getSystemService(RoleManager::class.java)?.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) == true
        }.getOrDefault(false)

    fun hasScreeningRole(context: Context): Boolean =
        runCatching {
          val rm = context.getSystemService(RoleManager::class.java)
          rm != null && rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) && rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        }.getOrDefault(false)

    fun isRedirectionRoleAvailable(context: Context): Boolean =
        runCatching {
          context.getSystemService(RoleManager::class.java)?.isRoleAvailable(RoleManager.ROLE_CALL_REDIRECTION) == true
        }.getOrDefault(false)

    fun hasRedirectionRole(context: Context): Boolean =
        runCatching {
          val rm = context.getSystemService(RoleManager::class.java)
          rm != null && rm.isRoleAvailable(RoleManager.ROLE_CALL_REDIRECTION) && rm.isRoleHeld(RoleManager.ROLE_CALL_REDIRECTION)
        }.getOrDefault(false)

    fun hasUnrestrictedBattery(context: Context): Boolean {
      val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
      return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(false)
    }

    fun checkStatus(context: Context): CallSummaryStatus = CallSummaryStatus(
      hasPhoneAndCallLog = hasPermissions(context),
      hasOverlay = Settings.canDrawOverlays(context),
      hasScreeningRole = hasScreeningRole(context),
      screeningRoleAvailable = isScreeningRoleAvailable(context),
      hasNotifications = SarimPush.canPostNotifications(context),
      hasUnrestrictedBattery = hasUnrestrictedBattery(context),
      hasOutgoingCalls = hasOutgoingCallPermission(context),
      hasContacts = hasContactsPermission(context),
      redirectionRoleAvailable = isRedirectionRoleAvailable(context),
      hasRedirectionRole = hasRedirectionRole(context),
    )

    private fun ensureChannel(context: Context) {
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      mgr.createNotificationChannel(
        NotificationChannel(CHANNEL_ID, "Caller summary", NotificationManager.IMPORTANCE_HIGH).apply {
          description = "Shows the customer, rep customer or entity summary when a saved number calls"
          lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
          setSound(null, null)
        },
      )
    }

    internal fun showNotification(app: Context, matches: List<CallerSummary>, fullScreen: Boolean = false) = show(app, matches, fullScreen)

    private fun show(app: Context, matches: List<CallerSummary>, fullScreen: Boolean = false) {
      ensureChannel(app)
      val first = matches.first()
      val more = matches.size - 1
      val title = if (more > 0) "${first.title} (+$more more)" else first.title
      val body = first.detail
      val subText = first.direction.label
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
        .setContentTitle("${first.direction.label} · saved contact")
        .build()
      val n = NotificationCompat.Builder(app, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_launcher_monochrome)
        .setContentTitle(title)
        .setContentText(body)
        .setSubText(subText)
        .setStyle(NotificationCompat.BigTextStyle().setBigContentTitle(title).bigText(big))
        .setCategory(NotificationCompat.CATEGORY_CALL)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(publicVersion)
        .setColor(com.example.ui.theme.SarimNotificationColors.CALL_ACCENT_ARGB)
        .setAutoCancel(true)
        .setTimeoutAfter(AUTO_DISMISS_MS)
        .setContentIntent(pi)
        .apply {
          // Android 15+ blocks a plain background startActivity over the lock screen. A full-screen intent on a call-category
          // notification is the allowed way to put the card on the locked screen.
          if (fullScreen) {
            val host = PendingIntent.getActivity(
              app,
              NOTIFICATION_ID + 1,
              Intent(app, CallSummaryActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
              PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            setFullScreenIntent(host, true)
          }
        }
        .build()
      runCatching { NotificationManagerCompat.from(app).notify(CHANNEL_ID, NOTIFICATION_ID, n) }
    }
  }
}
