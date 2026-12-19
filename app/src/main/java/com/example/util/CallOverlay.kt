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
import androidx.compose.foundation.layout.Row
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
import androidx.lifecycle.ViewTreeLifecycleOwner
import androidx.lifecycle.ViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.ViewTreeSavedStateRegistryOwner
import com.example.data.model.AppThemeMode
import com.example.data.remote.SarimPush
import com.example.ui.components.CallerSummaryCardView
import com.example.ui.components.CoilPhotoRenderer
import com.example.ui.components.SarimPrimaryButton
import com.example.ui.components.SarimSecondaryButton
import com.example.ui.theme.SarimTheme

/**
 * Caller summary popup drawn as a system overlay (TYPE_APPLICATION_OVERLAY) at the top of the screen, so it sits above
 * the dialer / in-call screen and every other app, for incoming and outgoing calls. It stays until the call ends
 * (see [IncomingCallReceiver]) or the user taps Dismiss. Touches outside the card go through to the app underneath.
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

  fun show(context: Context, summaries: List<CallerSummary>) {
    val app = context.applicationContext
    appContext = app
    main.post {
      runCatching {
        removeNow(app)
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val maxHeightDp = (app.resources.displayMetrics.run { heightPixels / density } * 0.62f).toInt()
        val o = OverlayOwner().also { it.start() }
        val cv = ComposeView(app).apply {
          ViewTreeLifecycleOwner.set(this, o)
          ViewTreeSavedStateRegistryOwner.set(this, o)
          ViewTreeViewModelStoreOwner.set(this, o)
          setContent {
            SarimTheme(themeMode = AppThemeMode.AUTO, photoRenderer = CoilPhotoRenderer) {
              Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Column(
                  modifier = Modifier.heightIn(max = maxHeightDp.dp).verticalScroll(rememberScrollState()),
                  verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  summaries.forEach { CallerSummaryCardView(it) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  SarimPrimaryButton(
                    text = "Open account",
                    onClick = {
                      dismiss()
                      runCatching { app.startActivity(SarimPush.activityTapIntent(app, summaries.first().target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    },
                    modifier = Modifier.weight(1f),
                  )
                  SarimSecondaryButton(text = "Dismiss", onClick = { dismiss() }, modifier = Modifier.weight(1f))
                }
              }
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
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        wm.addView(cv, lp)
        view = cv
        owner = o
        main.removeCallbacks(autoDismiss)
        main.postDelayed(autoDismiss, MAX_VISIBLE_MS)
        // Keep the process alive for the whole call (app in background or closed).
        runCatching { androidx.core.content.ContextCompat.startForegroundService(app, Intent(app, CallOverlayService::class.java)) }
      }
    }
  }

  fun dismiss(context: Context? = null) {
    main.post { removeNow(context) }
  }

  private var appContext: Context? = null

  private fun removeNow(context: Context?) {
    if (context != null) appContext = context.applicationContext
    val v = view ?: return
    runCatching {
      val ctx = appContext ?: v.context
      (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeViewImmediate(v)
    }
    owner?.stop()
    appContext?.let { runCatching { it.stopService(Intent(it, CallOverlayService::class.java)) } }
    view = null
    owner = null
    main.removeCallbacks(autoDismiss)
  }
}
