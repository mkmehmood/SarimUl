package com.example.util

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.ui.theme.IbmPlexMonoFontFamily
import com.example.ui.theme.LocalSarimPalette
import kotlinx.coroutines.delay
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
import com.example.ui.theme.SarimTheme

/**
 * Caller summary popup drawn as a system overlay (TYPE_APPLICATION_OVERLAY) at the top of the screen, so it sits above
 * the dialer / in-call screen and every other app, for incoming and outgoing calls. It stays until the call ends
 * (see [IncomingCallReceiver]) or the user taps the arrow to open the account. Touches outside the card go through to the app underneath.
 * Needs "Display over other apps". Android never draws overlays above the lock screen.
 */
object CallOverlay {
  enum class Phase { RINGING, CALLING, PICKED }

  /** Live state of the current call, kept here (not in the view) so it is right even if the card appears after the call is picked. */
  data class CallStatus(val phase: Phase, val incoming: Boolean, val startedAt: Long, val pickedAt: Long = 0L)

  var status by mutableStateOf<CallStatus?>(null)
    private set

  /** Incoming call started ringing. */
  fun onRinging() {
    if (status?.incoming == true) return
    status = CallStatus(Phase.RINGING, incoming = true, startedAt = System.currentTimeMillis())
  }

  /** Outgoing call being placed. */
  fun onOutgoing() {
    if (status?.incoming == false) return
    status = CallStatus(Phase.CALLING, incoming = false, startedAt = System.currentTimeMillis())
  }

  /** Phone went off hook: an incoming call was picked up, or an outgoing call started dialling. */
  fun onOffHook() {
    val cur = status
    val now = System.currentTimeMillis()
    status = when {
      cur == null -> CallStatus(Phase.CALLING, incoming = false, startedAt = now)
      cur.phase == Phase.RINGING -> cur.copy(phase = Phase.PICKED, pickedAt = now)
      else -> cur
    }
  }

  fun onIdle() { status = null }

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
          setViewTreeLifecycleOwner(o)
          setViewTreeSavedStateRegistryOwner(o)
          setViewTreeViewModelStoreOwner(o)
          setContent {
            SarimTheme(themeMode = AppThemeMode.AUTO, photoRenderer = CoilPhotoRenderer) {
              Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                CallStatusStrip()
                Column(
                  modifier = Modifier.heightIn(max = maxHeightDp.dp).verticalScroll(rememberScrollState()),
                  verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  summaries.forEach { summary ->
                    CallerSummaryCardView(
                      summary,
                      onOpen = {
                        dismiss()
                        runCatching { app.startActivity(SarimPush.activityTapIntent(app, summary.target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                      },
                    )
                  }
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

/** Call info line pinned above the summary cards: direction, Ringing / Calling / Picked, and a live duration. */
@androidx.compose.runtime.Composable
private fun CallStatusStrip() {
  val st = CallOverlay.status ?: return
  val palette = LocalSarimPalette.current
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(st.phase) {
    while (true) {
      now = System.currentTimeMillis()
      delay(1_000)
    }
  }
  val (label, color) = when (st.phase) {
    CallOverlay.Phase.RINGING -> "Ringing" to palette.amber
    CallOverlay.Phase.CALLING -> "Calling" to palette.cyan
    CallOverlay.Phase.PICKED -> "Picked" to palette.green
  }
  val from = if (st.phase == CallOverlay.Phase.PICKED) st.pickedAt else st.startedAt
  val showTimer = st.phase != CallOverlay.Phase.RINGING
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(14.dp))
      .background(palette.surfaceElevated)
      .border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
      .padding(horizontal = 14.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Box(Modifier.size(10.dp).clip(CircleShape).background(color))
    Text(if (st.incoming) "Incoming" else "Outgoing", color = palette.textMuted, fontSize = 13.sp)
    Text(label, color = color, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    Spacer(Modifier.weight(1f))
    if (showTimer) {
      Text(
        formatDuration((now - from).coerceAtLeast(0L)),
        color = palette.textPrimary,
        fontFamily = IbmPlexMonoFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
      )
    }
  }
}

private fun formatDuration(ms: Long): String {
  val total = ms / 1000
  val h = total / 3600
  val m = (total % 3600) / 60
  val sec = total % 60
  return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}
