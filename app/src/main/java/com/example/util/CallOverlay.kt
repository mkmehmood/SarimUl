package com.example.util

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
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
import com.example.data.model.AppThemeMode
import com.example.data.remote.SarimPush
import com.example.ui.components.CallerSummaryCardView
import com.example.ui.components.CoilPhotoRenderer
import com.example.ui.components.SarimMenuGroup
import com.example.ui.components.SarimMenuItem
import com.example.ui.components.SolarIcons
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.SarimTheme

/**
 * Caller summary popup drawn as a system overlay (TYPE_APPLICATION_OVERLAY) at the top of the screen, so it sits above
 * the dialer / in-call screen and every other app, for incoming and outgoing calls. It stays until the call ends
 * (see [IncomingCallReceiver]) or the user picks Dismiss / Open account from the card's three-dot menu. Touches outside the card go through to the app underneath.
 * Needs "Display over other apps". Android never draws overlays above the lock screen.
 */
object CallOverlay {
  private const val MAX_VISIBLE_MS = 15 * 60_000L
  private val main = Handler(Looper.getMainLooper())
  private var view: ComposeView? = null
  private var owner: OverlayOwner? = null
  private val autoDismiss = Runnable { dismiss() }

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

  /** [onShown] runs on the main thread once the window is on screen (or failed), so the caller can keep its broadcast alive until then. */
  fun show(context: Context, summaries: List<CallerSummary>, onShown: (Boolean) -> Unit = {}) {
    val app = context.applicationContext
    present(app, onShown) { maxHeightDp -> CallSummaryCards(app, summaries, maxHeightDp) }
  }

  /** Warning for an unsaved caller that looks like spam. Overlay only (not shown on the lock screen). */
  fun showSpam(context: Context, number: String, verdict: SpamCheck.Verdict, onShown: (Boolean) -> Unit = {}) {
    val app = context.applicationContext
    present(app, onShown) {
      SpamWarningCard(
        number = number,
        verdict = verdict,
        onBlock = {
          SpamCheck.block(app, number)
          dismiss()
          val roleHeld = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q &&
            app.getSystemService(android.app.role.RoleManager::class.java)?.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_SCREENING) == true
          android.widget.Toast.makeText(
            app,
            if (roleHeld) "Number blocked. Future calls from it are rejected."
            else "Number saved as blocked. Set Sarim as your Caller ID & spam app in Android settings so its calls are rejected.",
            android.widget.Toast.LENGTH_LONG,
          ).show()
        },
        onDismiss = { dismiss() },
      )
    }
  }

  private fun present(app: Context, onShown: (Boolean) -> Unit, content: @androidx.compose.runtime.Composable (maxHeightDp: Int) -> Unit) {
    appContext = app
    main.post {
      var ok = false
      runCatching {
        removeNow(app)
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val maxHeightDp = (app.resources.displayMetrics.run { heightPixels / density } * 0.62f).toInt()
        val o = OverlayOwner().also { it.start() }
        val cv = ComposeView(app).apply {
          setViewTreeLifecycleOwner(o)
          setViewTreeSavedStateRegistryOwner(o)
          setViewTreeViewModelStoreOwner(o)
          setContent {
            SarimTheme(themeMode = AppThemeMode.AUTO, photoRenderer = CoilPhotoRenderer) {
              content(maxHeightDp)
            }
          }
        }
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
          // Sit directly under the status bar / notification icons rather than over or far below them.
          y = statusBarHeightPx(app) + (4 * app.resources.displayMetrics.density).toInt()
        }
        wm.addView(cv, lp)
        view = cv
        owner = o
        main.removeCallbacks(autoDismiss)
        main.postDelayed(autoDismiss, MAX_VISIBLE_MS)
        // Keep the process alive for the whole call (app in background or closed).
        runCatching { androidx.core.content.ContextCompat.startForegroundService(app, Intent(app, CallOverlayService::class.java)) }
        ok = true
      }
      onShown(ok)
    }
  }

  private fun statusBarHeightPx(context: Context): Int {
    val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
    return if (id > 0) context.resources.getDimensionPixelSize(id) else (24 * context.resources.displayMetrics.density).toInt()
  }

  /** Summaries handed to [CallSummaryActivity] while the phone is locked. */
  @Volatile internal var lockedSummaries: List<CallerSummary> = emptyList()
  @Volatile internal var lockedActivity: android.app.Activity? = null

  /** True while a card (overlay or lock-screen host) is on screen or about to be. */
  fun isShowing(): Boolean = view != null || lockedActivity != null || lockedSummaries.isNotEmpty()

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
        removeNow(app)
        lockedSummaries = summaries
        app.startActivity(
          Intent(app, CallSummaryActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
        )
        main.removeCallbacks(autoDismiss)
        main.postDelayed(autoDismiss, MAX_VISIBLE_MS)
        runCatching { androidx.core.content.ContextCompat.startForegroundService(app, Intent(app, CallOverlayService::class.java)) }
        ok = true
      }
      onShown(ok)
      // If the lock-screen activity could not start (background start blocked), fall back to the heads-up notification.
      if (ok) main.postDelayed({
        if (lockedActivity == null && lockedSummaries.isNotEmpty()) IncomingCallReceiver.showNotification(app, summaries)
      }, 2_000)
    }
  }

  fun dismiss(context: Context? = null) {
    main.post { removeNow(context) }
  }

  private var appContext: Context? = null

  private fun removeNow(context: Context?) {
    if (context != null) appContext = context.applicationContext
    val hadLocked = lockedActivity != null
    lockedActivity?.let { runCatching { it.finish() } }
    lockedActivity = null
    lockedSummaries = emptyList()
    val v = view
    if (v == null && !hadLocked) return
    if (v != null) {
      runCatching {
        val ctx = appContext ?: v.context
        (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeViewImmediate(v)
      }
    }
    owner?.stop()
    appContext?.let { runCatching { it.stopService(Intent(it, CallOverlayService::class.java)) } }
    view = null
    owner = null
    main.removeCallbacks(autoDismiss)
  }
}

/** The summary cards (with the three-dot Open account / Dismiss menu), shared by the overlay window and the lock-screen activity. */
@androidx.compose.runtime.Composable
internal fun CallSummaryCards(app: Context, summaries: List<CallerSummary>, maxHeightDp: Int) {
      Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 0.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Column(
          modifier = Modifier.heightIn(max = maxHeightDp.dp).verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          summaries.forEach { summary ->
            CallerSummaryCardView(
              summary,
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
