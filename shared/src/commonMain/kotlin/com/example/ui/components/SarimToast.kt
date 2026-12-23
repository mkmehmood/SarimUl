package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp as lerpFloat
import com.example.ui.theme.LocalSarimPalette
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The four kinds of in-app notification bubble. */
enum class SarimToastType { Success, Warning, Error, Info }

/** Decisions kept apart from the UI so they can be tested. */
object SarimToastLogic {
  private val errorWords = listOf("failed", "error", "invalid", "wrong", "denied", "unable", "could not", "couldn't")
  private val warningWords = listOf(
    "deleted", "removed", "suspended", "discarded", "offline", "warning", "blocked", "locked", "cannot", "can't", "already", "recycle bin",
  )
  private val infoWords = listOf(
    "repaired", "synced", "updated", "restored", "transferred", "reinstated", "refreshed", "reset", "exported", "shared", "copied",
  )

  /** The app posts plain text, so the type is read from the wording. */
  fun classify(message: String): SarimToastType {
    val lower = message.lowercase()
    return when {
      errorWords.any { it in lower } -> SarimToastType.Error
      warningWords.any { it in lower } -> SarimToastType.Warning
      infoWords.any { it in lower } -> SarimToastType.Info
      else -> SarimToastType.Success
    }
  }

  /** Messages over 48 characters wrap (text capped at 260 dp) instead of being cut to one line. */
  fun isLong(message: String): Boolean = message.length > 48

  /** Bubbles show for 3 s. Errors stay a little longer and long text gets time to be read, up to 7 s. */
  fun durationMs(message: String, type: SarimToastType): Long {
    val base = if (type == SarimToastType.Error) 4_500L else 3_000L
    val extra = (message.length - 48).coerceAtLeast(0) * 40L
    return (base + extra).coerceAtMost(7_000L)
  }
}

/** One frame of the notification keyframes: opacity, vertical offset (dp) and scale. */
data class SarimToastFrame(val alpha: Float, val translateDp: Float, val scale: Float)

/** Shared keyframe math retained for motion contract tests. */
object SarimToastMotion {
  const val ENTER_MS = 150
  const val EXIT_MS = 75
  /** Shortly after dismissing, the slot clears and the next queued bubble promotes. */
  const val REMOVE_MS = 120L
  val enterEasing = LinearOutSlowInEasing
  val exitEasing = FastOutLinearInEasing

  /** opacity 0 -> 1, scale .8 -> 1. */
  fun enter(t: Float): SarimToastFrame {
    val x = t.coerceIn(0f, 1f)
    return SarimToastFrame(x, 0f, lerpFloat(0.8f, 1f, x))
  }

  /** opacity 1 -> 0, no movement. */
  fun exit(t: Float): SarimToastFrame {
    val x = t.coerceIn(0f, 1f)
    return SarimToastFrame(1f - x, 0f, 1f)
  }
}

private const val MAX_VISIBLE_BUBBLES = 3

/** One notification card: identity, animation clocks and the dismissal trigger. */
private class SarimBubbleRun(
  val id: Long,
  val message: String,
  val type: SarimToastType,
  val durationMs: Long,
) {
  val enter = Animatable(0f)
  val exit = Animatable(0f)
  val progress = Animatable(1f)
  val dragX = Animatable(0f)
  val dragY = Animatable(0f)
  val dismissed = CompletableDeferred<Unit>()
  var leaving by mutableStateOf(false)
}

/**
 * Top notification cards:
 * - a solid card with a tinted icon tile, the message, and a thin timer bar along the bottom edge,
 * - up to 3 cards at once (newest on top); more wait in a FIFO queue behind a small "N more" chip,
 * - cards slide down and settle on arrival, and lift away on exit,
 * - tap, swipe sideways or swipe up to dismiss.
 */
@Composable
fun SarimToastHost(toasts: Flow<String>, modifier: Modifier = Modifier) {
  val visible = remember { mutableStateListOf<SarimBubbleRun>() }
  val waiting = remember { mutableStateListOf<String>() }
  val hostScope = rememberCoroutineScope()
  var nextId by remember { mutableStateOf(1L) }

  fun launchBubble(message: String) {
    val type = SarimToastLogic.classify(message)
    val run = SarimBubbleRun(
      id = nextId++,
      message = message,
      type = type,
      durationMs = SarimToastLogic.durationMs(message, type),
    )
    visible.add(0, run)
    hostScope.launch {
      coroutineScope {
        val enterJob = launch {
          run.enter.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium))
        }
        val progressJob = launch {
          run.progress.animateTo(0f, tween(run.durationMs.toInt(), easing = LinearEasing))
        }
        withTimeoutOrNull(run.durationMs) { run.dismissed.await() }
        enterJob.cancel()
        progressJob.cancel()
        run.leaving = true
        run.exit.animateTo(1f, tween(durationMillis = 180, easing = FastOutSlowInEasing))
        delay(20L)
      }
      visible.remove(run)
      while (visible.size < MAX_VISIBLE_BUBBLES && waiting.isNotEmpty()) {
        launchBubble(waiting.removeAt(0))
      }
    }
  }

  LaunchedEffect(toasts) {
    toasts.collect { message ->
      if (visible.size < MAX_VISIBLE_BUBBLES) launchBubble(message) else waiting.add(message)
    }
  }

  if (visible.isEmpty() && waiting.isEmpty()) return

  Box(
    modifier = modifier
      .fillMaxWidth()
      .statusBarsPadding()
      .padding(top = 8.dp, start = 14.dp, end = 14.dp),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      visible.forEachIndexed { index, run ->
        key(run.id) { SarimToastCard(run = run, isPrimary = index == 0) }
      }
      AnimatedVisibility(
        visible = waiting.isNotEmpty(),
        enter = fadeIn(tween(150)) + slideInVertically(tween(180)) { -it / 2 },
        exit = fadeOut(tween(120)) + slideOutVertically(tween(120)) { -it / 2 },
      ) {
        SarimQueuedChip(
          count = waiting.size,
          onClearAll = {
            waiting.clear()
            visible.toList().forEach { it.dismissed.complete(Unit) }
          },
        )
      }
    }
  }
}

@Composable
private fun SarimQueuedChip(count: Int, onClearAll: () -> Unit) {
  val palette = LocalSarimPalette.current
  Surface(
    shape = RoundedCornerShape(percent = 50),
    color = palette.surfaceElevated,
    border = BorderStroke(1.dp, palette.border),
    shadowElevation = 4.dp,
    modifier = Modifier.clip(RoundedCornerShape(percent = 50)).clickable(onClick = onClearAll),
  ) {
    Text(
      text = if (count == 1) "1 more · tap to clear" else "$count more · tap to clear",
      color = palette.textMuted,
      fontSize = 12.sp,
      fontWeight = FontWeight.Medium,
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
    )
  }
}

@Composable
private fun SarimToastCard(run: SarimBubbleRun, isPrimary: Boolean) {
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()
  val accent = when (run.type) {
    SarimToastType.Success -> palette.green
    SarimToastType.Warning -> palette.amber
    SarimToastType.Error -> palette.red
    SarimToastType.Info -> palette.cyan
  }
  val icon = when (run.type) {
    SarimToastType.Success -> SolarIcons.CheckCircle
    SarimToastType.Warning -> SolarIcons.WarningAmber
    SarimToastType.Error -> SolarIcons.ErrorOutline
    SarimToastType.Info -> SolarIcons.Info
  }
  val label = when (run.type) {
    SarimToastType.Success -> "Done"
    SarimToastType.Warning -> "Notice"
    SarimToastType.Error -> "Error"
    SarimToastType.Info -> "Updated"
  }

  fun springBack() {
    scope.launch { run.dragX.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium)) }
    scope.launch { run.dragY.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium)) }
  }

  Surface(
    modifier = Modifier
      .fillMaxWidth()
      .widthIn(max = 420.dp)
      .offset { IntOffset(run.dragX.value.roundToInt(), run.dragY.value.roundToInt()) }
      .graphicsLayer {
        val e = run.enter.value.coerceIn(0f, 1f)
        val x = run.exit.value
        val swipe = 1f - (abs(run.dragX.value) / 320f + abs(run.dragY.value) / 160f).coerceIn(0f, 0.8f)
        alpha = e * (1f - x) * swipe
        translationY = (lerpFloat(-28f, 0f, e) + lerpFloat(0f, -16f, x)) * density
        val s = lerpFloat(0.96f, 1f, e) * lerpFloat(1f, 0.97f, x)
        scaleX = s
        scaleY = s
      }
      .semantics { liveRegion = LiveRegionMode.Polite }
      .let { base -> if (isPrimary) base.testTag("sarim_snackbar") else base }
      .pointerInput(run.id) {
        detectDragGestures(
          onDrag = { change, amount ->
            change.consume()
            scope.launch {
              run.dragX.snapTo(run.dragX.value + amount.x)
              run.dragY.snapTo((run.dragY.value + amount.y).coerceAtMost(0f))
            }
          },
          onDragEnd = {
            if (abs(run.dragX.value) > 110f || run.dragY.value < -56f) {
              scope.launch { run.dragX.animateTo(if (run.dragX.value >= 0f) 420f else -420f, tween(160, easing = FastOutLinearInEasing)) }
              run.dismissed.complete(Unit)
            } else {
              springBack()
            }
          },
          onDragCancel = { springBack() },
        )
      }
      .clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClickLabel = "Dismiss notification",
      ) { if (!run.leaving) run.dismissed.complete(Unit) },
    shape = RoundedCornerShape(18.dp),
    color = palette.surfaceElevated,
    border = BorderStroke(1.dp, palette.border),
    shadowElevation = 10.dp,
  ) {
    Column {
      Row(
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Box(
          modifier = Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(accent.copy(alpha = 0.16f)),
          contentAlignment = Alignment.Center,
        ) {
          Icon(imageVector = icon, contentDescription = label, tint = accent, modifier = Modifier.size(20.dp))
        }
        Text(
          text = run.message,
          color = palette.textPrimary,
          fontSize = 14.sp,
          lineHeight = 19.sp,
          fontWeight = FontWeight.Medium,
          maxLines = 3,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
      }
      // Thin timer bar: drains left to right over the display time.
      Box(
        modifier = Modifier.fillMaxWidth().height(3.dp).drawBehind {
          drawRect(accent.copy(alpha = 0.14f))
          drawRect(accent, size = Size(size.width * run.progress.value.coerceIn(0f, 1f), size.height))
        },
      )
    }
  }
}
