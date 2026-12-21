// ANDROID-ONLY: System overlay window (SYSTEM_ALERT_WINDOW) has no iOS or Desktop OS equivalent.
package com.example.util

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.data.local.PreferencesManager
import com.example.data.model.AppThemeMode
import com.example.data.remote.SarimPush
import com.example.ui.components.CallerSummaryCardView
import com.example.ui.components.CoilPhotoRenderer
import com.example.ui.components.SarimMenuGroup
import com.example.ui.components.SarimMenuItem
import com.example.ui.components.SolarIcons
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.SarimTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.math.roundToInt

/**
 * Caller summary popup drawn as a system overlay (TYPE_APPLICATION_OVERLAY) at the top of the screen, so it sits above
 * the dialer / in-call screen and every other app, for incoming and outgoing calls. It stays until the call ends
 * (see [IncomingCallReceiver]) or the user picks Dismiss / Open account from the card's three-dot menu. Touches outside
 * the card go through to the app underneath, and dragging the card vertically slides it clear of dialer buttons.
 * Needs "Display over other apps". Android never draws overlays above the lock screen.
 */
object CallOverlay {
  private const val MAX_VISIBLE_MS = 15 * 60_000L
  private const val PREVIEW_VISIBLE_MS = 20_000L
  private const val THEME_CACHE_PREFS = "sarim_share"
  private const val THEME_CACHE_KEY = "callOverlayThemeMode"
  private val main = Handler(Looper.getMainLooper())
  private var view: ComposeView? = null
  private var overlayLayoutParams: WindowManager.LayoutParams? = null
  private var owner: OverlayOwner? = null
  private var pendingStop: Runnable? = null
  private val autoDismiss = Runnable { dismiss() }
  @Volatile private var cachedTheme: AppThemeMode? = null

  private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store
    fun start() {
      saved.performRestore(null)
      registry.currentState = Lifecycle.State.RESUMED
    }
    fun stop() {
      registry.currentState = Lifecycle.State.DESTROYED
      store.clear()
    }
  }

  /** Caches the active user theme so background call overlays match the app without blocking on DataStore. */
  fun cacheThemeMode(context: Context, mode: AppThemeMode) {
    cachedTheme = mode
    runCatching {
      context.applicationContext
        .getSharedPreferences(THEME_CACHE_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(THEME_CACHE_KEY, mode.name)
        .apply()
    }
  }

  internal fun resolveThemeMode(context: Context): AppThemeMode {
    cachedTheme?.let { return it }
    val raw = runCatching {
      context.applicationContext
        .getSharedPreferences(THEME_CACHE_PREFS, Context.MODE_PRIVATE)
        .getString(THEME_CACHE_KEY, null)
    }.getOrNull()
    val fromPrefs = raw?.let { name -> AppThemeMode.entries.firstOrNull { it.name == name } }
      ?: runCatching {
        runBlocking { PreferencesManager(context.applicationContext).prefsFlow.first().themeMode }
      }.getOrNull()
      ?: AppThemeMode.AUTO
    cachedTheme = fromPrefs
    return fromPrefs
  }

  /** Computes a safe top offset below the status bar and any display cutout. */
  internal fun topSafeOffsetPx(context: Context): Int {
    val density = context.resources.displayMetrics.density
    val pad = (6 * density).roundToInt()
    val statusId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
    val fallbackStatus = if (statusId > 0) context.resources.getDimensionPixelSize(statusId) else (24 * density).roundToInt()
    val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    val insets = runCatching { wm?.currentWindowMetrics?.windowInsets }.getOrNull()
    val top = insets?.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())?.top ?: 0
    if (top > 0) return top + pad
    return fallbackStatus + pad
  }

  /** [onShown] runs on the main thread once the window is on screen (or failed), so the caller can keep its broadcast alive until then. */
  fun show(
    context: Context,
    summaries: List<CallerSummary>,
    isPreview: Boolean = false,
    onShown: (Boolean) -> Unit = {},
  ) {
    val app = context.applicationContext
    appContext = app
    main.post {
      var ok = false
      runCatching {
        removeNow(app, stopService = false)
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val density = app.resources.displayMetrics.density
        val screenHeightPx = app.resources.displayMetrics.heightPixels
        val maxHeightDp = ((screenHeightPx / density) * 0.62f).toInt()
        val themeMode = resolveThemeMode(app)
        val minY = topSafeOffsetPx(app)
        val maxY = (screenHeightPx * 0.65f).roundToInt().coerceAtLeast(minY)
        val lp = WindowManager.LayoutParams(
          WindowManager.LayoutParams.MATCH_PARENT,
          WindowManager.LayoutParams.WRAP_CONTENT,
          WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
          WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
          PixelFormat.TRANSLUCENT,
        ).apply {
          gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
          y = minY
          layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val o = OverlayOwner().also { it.start() }
        val cv = ComposeView(app).apply {
          setViewTreeLifecycleOwner(o)
          setViewTreeSavedStateRegistryOwner(o)
          setViewTreeViewModelStoreOwner(o)
          setContent {
            SarimTheme(themeMode = themeMode, photoRenderer = CoilPhotoRenderer) {
              CallSummaryCards(
                app = app,
                summaries = summaries,
                maxHeightDp = maxHeightDp,
                onVerticalDrag = { deltaY ->
                  val curLp = overlayLayoutParams ?: return@CallSummaryCards
                  val curView = view ?: return@CallSummaryCards
                  val nextY = (curLp.y + deltaY.roundToInt()).coerceIn(minY, maxY)
                  if (nextY != curLp.y) {
                    curLp.y = nextY
                    runCatching { wm.updateViewLayout(curView, curLp) }
                  }
                },
              )
            }
          }
        }
        wm.addView(cv, lp)
        view = cv
        overlayLayoutParams = lp
        owner = o
        main.removeCallbacks(autoDismiss)
        main.postDelayed(autoDismiss, if (isPreview) PREVIEW_VISIBLE_MS else maxVisibleMs(app))
        // Keep the process alive for the whole call (app in background or closed).
        if (!isPreview) startService(app)
        ok = true
      }.onFailure { IncomingCallReceiver.callLog("overlay show failed: $it") }
      if (!ok) {
        if (isPreview) stopServiceSafely()
        else if (SarimPush.canPostNotifications(app)) IncomingCallReceiver.showNotification(app, summaries)
      }
      onShown(ok)
    }
  }

  /** Summaries handed to [CallSummaryActivity] while the phone is locked. */
  @Volatile internal var lockedSummaries: List<CallerSummary> = emptyList()
  @Volatile internal var lockedActivity: android.app.Activity? = null

  /** Summaries of a call that rang while the phone was locked; shown on the lock screen once the call is answered. */
  @Volatile internal var pendingLocked: List<CallerSummary> = emptyList()

  /** True while a card (overlay or lock-screen host) is on screen or about to be. */
  fun isShowing(): Boolean =
    view != null ||
      lockedActivity?.let { !it.isFinishing && !it.isDestroyed } == true ||
      lockedSummaries.isNotEmpty()

  fun isLocked(context: Context): Boolean =
    (context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager)?.isKeyguardLocked == true

  /**
   * Lock-screen version: Android never draws overlay windows above the keyguard, so the same card is hosted in a small
   * top-aligned activity that is allowed to show over the lock screen. Switches to the normal overlay once the phone is unlocked.
   */
  fun showLocked(context: Context, summaries: List<CallerSummary>, onShown: (Boolean) -> Unit = {}) {
    val app = context.applicationContext
    appContext = app
    main.post {
      var ok = false
      runCatching {
        removeNow(app, stopService = false)
        lockedSummaries = summaries
        app.startActivity(
          Intent(app, CallSummaryActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
        )
        main.removeCallbacks(autoDismiss)
        main.postDelayed(autoDismiss, maxVisibleMs(app))
        startService(app)
        ok = true
      }
      onShown(ok)
      // If the lock-screen activity could not start (background start blocked), fall back to a full-screen-intent call
      // notification that opens the same lock-screen card (or shows as a heads-up card if that is not allowed either).
      if (ok) main.postDelayed({
        if (lockedActivity == null && lockedSummaries.isNotEmpty()) {
          IncomingCallReceiver.callLog("lock-screen activity did not start, using full-screen notification")
          IncomingCallReceiver.showNotification(app, summaries, fullScreen = true)
        }
      }, 1_200)
    }
  }

  fun dismiss(context: Context? = null) {
    main.post { removeNow(context, stopService = true) }
  }

  private var appContext: Context? = null
  private var serviceStartedAt = 0L

  private fun cancelPendingStop() {
    pendingStop?.let { main.removeCallbacks(it) }
    pendingStop = null
  }

  private fun startService(app: Context) {
    cancelPendingStop()
    serviceStartedAt = SystemClock.elapsedRealtime()
    runCatching { androidx.core.content.ContextCompat.startForegroundService(app, Intent(app, CallOverlayService::class.java)) }
  }

  /**
   * Stopping a service that was started with startForegroundService() before it called startForeground() crashes the app
   * ("did not then call startForeground"), which happens when a call is rejected a moment after the card appears.
   */
  private fun stopServiceSafely() {
    val ctx = appContext ?: return
    cancelPendingStop()
    val wait = 2_000L - (SystemClock.elapsedRealtime() - serviceStartedAt)
    val stop = Runnable {
      pendingStop = null
      runCatching { ctx.stopService(Intent(ctx, CallOverlayService::class.java)) }
    }
    if (wait > 0) {
      pendingStop = stop
      main.postDelayed(stop, wait)
    } else {
      stop.run()
    }
  }

  /** Without phone-state permission nothing tells us the call ended, so keep the safety timeout short. */
  private fun maxVisibleMs(app: Context): Long =
    if (androidx.core.content.ContextCompat.checkSelfPermission(app, android.Manifest.permission.READ_PHONE_STATE) ==
      android.content.pm.PackageManager.PERMISSION_GRANTED
    ) MAX_VISIBLE_MS else 3 * 60_000L

  private fun removeNow(context: Context?, stopService: Boolean) {
    if (context != null) appContext = context.applicationContext
    val hadLocked = lockedActivity != null || lockedSummaries.isNotEmpty()
    pendingLocked = emptyList()
    val oldLocked = lockedActivity
    lockedActivity = null
    lockedSummaries = emptyList()
    oldLocked?.let { runCatching { it.finish() } }
    val v = view
    if (v != null) {
      runCatching {
        val ctx = appContext ?: v.context
        (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeViewImmediate(v)
      }
    }
    owner?.stop()
    view = null
    overlayLayoutParams = null
    owner = null
    main.removeCallbacks(autoDismiss)
    if (stopService && (v != null || hadLocked)) {
      stopServiceSafely()
    } else if (!stopService) {
      cancelPendingStop()
    }
  }
}

/** Reference card height taken from the device screenshot (643 px at 2.625 density). */
internal const val CALL_CARD_MIN_HEIGHT_DP = 245

/** The summary cards (with the three-dot Open account / Dismiss menu), shared by the overlay window and the lock-screen activity. */
@androidx.compose.runtime.Composable
internal fun CallSummaryCards(
  app: Context,
  summaries: List<CallerSummary>,
  maxHeightDp: Int,
  onVerticalDrag: ((Float) -> Unit)? = null,
) {
  val dragMod = if (onVerticalDrag != null) {
    Modifier.pointerInput(Unit) {
      detectVerticalDragGestures { change, dragAmount ->
        change.consume()
        onVerticalDrag(dragAmount)
      }
    }
  } else {
    Modifier
  }
  Column(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 0.dp).then(dragMod),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Column(
      modifier = Modifier.heightIn(max = maxHeightDp.dp).verticalScroll(rememberScrollState()),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      summaries.forEach { summary ->
        CallerSummaryCardView(
          summary,
          // Same size on the overlay and the lock-screen host: full width minus the 10 dp side margins (set on the
          // parent Column) and at least the reference height measured from the device screenshot (~245 dp at 420 dpi).
          // Longer cards (address, badge, photo) still grow instead of clipping.
          modifier = Modifier.heightIn(min = CALL_CARD_MIN_HEIGHT_DP.dp),
          menuItems = { close ->
            val palette = LocalSarimPalette.current
            SarimMenuGroup {
              SarimMenuItem(
                title = "Open account",
                index = 0,
                count = 2,
                leadingIcon = SolarIcons.OpenInNew,
                iconTint = palette.cyan,
                onClick = {
                  close()
                  CallOverlay.dismiss()
                  runCatching { app.startActivity(SarimPush.activityTapIntent(app, summary.target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                },
              )
              SarimMenuItem(
                title = "Dismiss",
                index = 1,
                count = 2,
                leadingIcon = SolarIcons.Close,
                iconTint = palette.red,
                onClick = {
                  close()
                  CallOverlay.dismiss()
                },
              )
            }
          },
        )
      }
    }
  }
}
