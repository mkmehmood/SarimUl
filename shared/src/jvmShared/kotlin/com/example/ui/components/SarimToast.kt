package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.util.lerp as lerpFloat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalSarimPalette

/** The four kinds of in-app toast, same as the web app's showToast(message, type). */
enum class SarimToastType { Success, Warning, Error, Info }

/** Decisions kept apart from the UI so they can be tested. Mirrors the web app (customers.js showToast). */
object SarimToastLogic {
  private val errorWords = listOf("failed", "error", "invalid", "wrong", "denied", "unable", "could not", "couldn't")
  private val warningWords = listOf(
    "deleted", "removed", "suspended", "discarded", "offline", "warning", "blocked", "locked", "cannot", "can't", "already", "recycle bin",
  )
  private val infoWords = listOf(
    "repaired", "synced", "updated", "restored", "transferred", "reinstated", "refreshed", "reset", "exported", "shared", "copied",
  )

  /** The app posts plain text, so the type is read from the wording (same rules the old snackbar used). */
  fun classify(message: String): SarimToastType {
    val lower = message.lowercase()
    return when {
      errorWords.any { it in lower } -> SarimToastType.Error
      warningWords.any { it in lower } -> SarimToastType.Warning
      infoWords.any { it in lower } -> SarimToastType.Info
      else -> SarimToastType.Success
    }
  }

  /** Web: messages over 48 characters wrap (text capped at 260) instead of being cut to one line. */
  fun isLong(message: String): Boolean = message.length > 48

  /** Web shows toasts for 3 s. Errors stay a little longer and long text gets time to be read, up to 7 s. */
  fun durationMs(message: String, type: SarimToastType): Long {
    val base = if (type == SarimToastType.Error) 4_500L else 3_000L
    val extra = (message.length - 48).coerceAtLeast(0) * 40L
    return (base + extra).coerceAtMost(7_000L)
  }
}

/** One frame of the web toast keyframes: opacity, vertical offset (dp) and scale. */
data class SarimToastFrame(val alpha: Float, val translateDp: Float, val scale: Float)

/** Web `toastSlideDown` (0.38 s) / `toastSlideUp` (0.24 s) keyframes, as pure functions so they can be tested. */
object SarimToastMotion {
  const val ENTER_MS = 380
  const val EXIT_MS = 240
  /** The web removes the toast 350 ms after dismissing it; the next queued toast starts after that. */
  const val REMOVE_MS = 350L
  val enterEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
  val exitEasing = CubicBezierEasing(0.4f, 0f, 1f, 1f)

  /** 0% opacity 0, y -22, scale .88 -> 55% opacity 1, y +4, scale 1.02 -> 100% y 0, scale 1. */
  fun enter(t: Float): SarimToastFrame {
    val x = t.coerceIn(0f, 1f)
    return if (x < 0.55f) {
      val k = x / 0.55f
      SarimToastFrame(k, lerpFloat(-22f, 4f, k), lerpFloat(0.88f, 1.02f, k))
    } else {
      val k = (x - 0.55f) / 0.45f
      SarimToastFrame(1f, lerpFloat(4f, 0f, k), lerpFloat(1.02f, 1f, k))
    }
  }

  /** opacity 1 -> 0, y 0 -> -14, scale 1 -> .90. */
  fun exit(t: Float): SarimToastFrame {
    val x = t.coerceIn(0f, 1f)
    return SarimToastFrame(1f - x, lerpFloat(0f, -14f, x), lerpFloat(1f, 0.90f, x))
  }
}

/** One toast on screen: its animation clocks and tap-to-dismiss signal. */
private class SarimToastRun(val message: String, val type: SarimToastType, val durationMs: Long) {
  val enter = Animatable(0f)
  val exit = Animatable(0f)
  val progress = Animatable(1f)
  val dismissed = CompletableDeferred<Unit>()
}

/**
 * Top-centre toast, same behaviour as the web app (customers.js `_playNextToast`):
 * - one toast at a time; messages that arrive meanwhile wait their turn in order (a queue),
 * - slides down with a small overshoot, then fades up and out,
 * - a thin line under the text shrinks across the display time,
 * - tapping the toast dismisses it.
 * [toasts] is a buffered flow, so collecting it one message at a time is the queue.
 */
@Composable
fun SarimToastHost(toasts: Flow<String>, modifier: Modifier = Modifier) {
  var shown by remember { mutableStateOf<SarimToastRun?>(null) }
  LaunchedEffect(toasts) {
    toasts.collect { message ->
      val type = SarimToastLogic.classify(message)
      val run = SarimToastRun(message, type, SarimToastLogic.durationMs(message, type))
      shown = run
      coroutineScope {
        val enterJob = launch { run.enter.animateTo(1f, tween(SarimToastMotion.ENTER_MS, easing = SarimToastMotion.enterEasing)) }
        val progressJob = launch { run.progress.animateTo(0f, tween(run.durationMs.toInt(), easing = LinearEasing)) }
        withTimeoutOrNull(run.durationMs) { run.dismissed.await() }
        enterJob.cancel()
        progressJob.cancel()
        run.exit.animateTo(1f, tween(SarimToastMotion.EXIT_MS, easing = SarimToastMotion.exitEasing))
        delay(SarimToastMotion.REMOVE_MS - SarimToastMotion.EXIT_MS)
      }
      shown = null
    }
  }
  val run = shown ?: return
  Box(
    modifier = modifier
      .fillMaxWidth()
      .statusBarsPadding()
      .padding(top = 4.dp, start = 14.dp, end = 14.dp),
    contentAlignment = Alignment.TopCenter,
  ) { SarimToast(run) }
}

@Composable
private fun SarimToast(run: SarimToastRun) {
  val palette = LocalSarimPalette.current
  val message = run.message
  val type = run.type
  val long = remember(message) { SarimToastLogic.isLong(message) }
  val accent: Color = when (type) {
    SarimToastType.Success -> palette.green
    SarimToastType.Warning -> palette.amber
    SarimToastType.Error -> palette.red
    SarimToastType.Info -> palette.cyan
  }
  val icon = when (type) {
    SarimToastType.Success -> SolarIcons.CheckCircle
    SarimToastType.Warning -> SolarIcons.WarningAmber
    SarimToastType.Error -> SolarIcons.ErrorOutline
    SarimToastType.Info -> SolarIcons.Info
  }
  val label = when (type) {
    SarimToastType.Success -> "Done"
    SarimToastType.Warning -> "Notice"
    SarimToastType.Error -> "Error"
    SarimToastType.Info -> "Updated"
  }

  val glass = if (palette.isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
  val top = palette.surfaceElevated
  val bottom = lerp(palette.surface, palette.cyan, 0.04f)
  val glow = palette.cyan.copy(alpha = if (palette.isDark) 0.12f else 0.08f)
  val pill = RoundedCornerShape(percent = 50)

  Surface(
    modifier = Modifier
      .graphicsLayer {
        val e = SarimToastMotion.enter(run.enter.value)
        val x = SarimToastMotion.exit(run.exit.value)
        alpha = e.alpha * x.alpha
        translationY = (e.translateDp + x.translateDp) * density
        scaleX = e.scale * x.scale
        scaleY = e.scale * x.scale
      }
      .defaultMinSize(minWidth = 150.dp)
      .widthIn(max = 340.dp)
      .semantics { liveRegion = LiveRegionMode.Polite }
      .testTag("sarim_snackbar")
      .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { run.dismissed.complete(Unit) },
    shape = pill,
    color = Color.Transparent,
    border = BorderStroke(1.dp, lerp(glass, accent, 0.22f)),
    shadowElevation = 8.dp,
  ) {
    Box(
      modifier = Modifier
        .background(Brush.verticalGradient(listOf(top, bottom)))
        .drawBehind {
          drawRect(Brush.radialGradient(listOf(glow, Color.Transparent), center = Offset.Zero, radius = size.width * 0.8f))
        },
    ) {
      Row(
        modifier = Modifier.padding(start = 6.dp, top = 6.dp, bottom = 6.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Box(
          modifier = Modifier.size(24.dp).clip(CircleShape).background(accent.copy(alpha = 0.16f)),
          contentAlignment = Alignment.Center,
        ) {
          Icon(icon, contentDescription = label, tint = accent, modifier = Modifier.size(15.dp))
        }
        Text(
          text = message,
          color = palette.textPrimary,
          fontSize = 12.sp,
          lineHeight = 16.sp,
          fontWeight = FontWeight.Medium,
          letterSpacing = 0.15.sp,
          maxLines = if (long) 3 else 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f, fill = false).let { if (long) it.widthIn(max = 260.dp) else it },
        )
      }
      // Web `.toast-progress-bar`: 2 px line along the bottom, accent colour at 50 %, shrinking left to right.
      Box(
        modifier = Modifier
          .align(Alignment.BottomStart)
          .fillMaxWidth()
          .height(2.dp)
          .graphicsLayer {
            transformOrigin = TransformOrigin(0f, 0.5f)
            scaleX = run.progress.value
            alpha = 0.5f
          }
          .background(accent),
      )
    }
  }
}
