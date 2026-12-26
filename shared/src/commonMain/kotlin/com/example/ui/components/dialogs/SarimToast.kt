package com.example.ui.components.dialogs

import com.example.ui.theme.contrastInkOn
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.PI
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.SarimShapes
import com.example.ui.theme.sarimShadowColor
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp as lerpFloat
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextAlign
import com.example.platform.epochMillis
import com.example.util.format.SarimFormat
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.example.ui.components.SolarIcons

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

/** Unread messages in arrival order, plus what was dismissed so it can be brought back. */
data class SarimInbox<T>(val unread: List<T> = emptyList(), val dismissed: List<T> = emptyList()) {
  val current: T? get() = unread.firstOrNull()

  fun add(item: T) = copy(unread = (unread + item).takeLast(LIMIT))

  fun dismiss(): SarimInbox<T> {
    val item = current ?: return this
    return SarimInbox(unread.drop(1), (dismissed + item).takeLast(LIMIT))
  }

  /** The last dismissed message returns to the front, so it is the one on screen. */
  fun undo(): SarimInbox<T> {
    val item = dismissed.lastOrNull() ?: return this
    return SarimInbox(listOf(item) + unread, dismissed.dropLast(1))
  }

  /** Moves the open message to the back of the line without dismissing it. */
  fun skip() = if (unread.size < 2) this else copy(unread = unread.drop(1) + unread.first())

  companion object {
    const val LIMIT = 100

    fun badge(count: Int): String = if (count > 99) "99+" else count.toString()
  }
}

/** Most notifications waiting behind the one on screen; the oldest are dropped first. */
private const val MAX_QUEUE = 20

private data class SarimPill(val id: Long, val text: String, val type: SarimToastType, val undoSave: (suspend () -> Unit)?)

private fun toastTitle(type: SarimToastType): String = when (type) {
  SarimToastType.Success -> "Done"
  SarimToastType.Warning -> "Notice"
  SarimToastType.Error -> "Error"
  SarimToastType.Info -> "Updated"
}

/**
 * Notifications as a compact black pill at the top of the screen, one at a time:
 * the tone icon and the message on the left, and on the right either a round Undo button (when the message is a new
 * record that can be taken back) or the tone word in its colour. The pill springs open from a small capsule, closes by
 * itself after a few seconds, and can be dismissed by tapping it or swiping it up. Messages that arrive meanwhile wait
 * in line and move faster when the line is long.
 */
@Composable
fun SarimToastHost(
  toasts: Flow<String>,
  modifier: Modifier = Modifier,
  topOffset: androidx.compose.ui.unit.Dp = 8.dp,
  takeUndo: (String) -> (suspend () -> Unit)? = { null },
  onUndoSave: (suspend () -> Unit) -> Unit = {},
) {
  val queue = remember { mutableStateListOf<SarimPill>() }
  var current by remember { mutableStateOf<SarimPill?>(null) }
  var gate by remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
  var seq by remember { mutableStateOf(0L) }
  val open = remember { Animatable(0f) }

  LaunchedEffect(toasts) {
    toasts.collect { text ->
      seq += 1
      queue.add(SarimPill(seq, text, SarimToastLogic.classify(text), takeUndo(text)))
      while (queue.size > MAX_QUEUE) queue.removeAt(0)
    }
  }

  // The player: takes the next message, opens the pill, waits for its time or a dismissal, closes it.
  LaunchedEffect(Unit) {
    while (true) {
      val next = snapshotFlow { queue.firstOrNull() }.filterNotNull().first()
      queue.removeAt(0)
      val done = CompletableDeferred<Unit>()
      gate = done
      current = next
      open.snapTo(0f)
      open.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow))
      var hold = SarimToastLogic.durationMs(next.text, next.type) + if (next.undoSave != null) 1_500L else 0L
      hold = hold.coerceAtMost(8_000L)
      if (queue.size >= 2) hold = hold.coerceAtMost(1_800L)
      withTimeoutOrNull(hold) { done.await() }
      open.animateTo(0f, tween(220, easing = FastOutLinearInEasing))
      current = null
      gate = null
      delay(80L)
    }
  }

  val pill = current ?: return
  val palette = LocalSarimPalette.current
  val accent = when (pill.type) {
    SarimToastType.Success -> palette.green
    SarimToastType.Warning -> palette.amber
    SarimToastType.Error -> palette.red
    SarimToastType.Info -> palette.cyan
  }
  val dismiss = { gate?.complete(Unit); Unit }

  Box(modifier.fillMaxSize()) {
    SarimPillCard(
      pill = pill,
      accent = accent,
      onDismiss = dismiss,
      onUndo = {
        val action = pill.undoSave
        if (action != null) {
          gate?.complete(Unit)
          onUndoSave(action)
        }
      },
      modifier = Modifier
        .align(Alignment.TopCenter)
        .statusBarsPadding()
        .padding(top = topOffset, start = 12.dp, end = 12.dp)
        .graphicsLayer {
          val p = open.value
          alpha = p.coerceIn(0f, 1f)
          // Opens like a capsule growing out of the top edge.
          scaleX = lerpFloat(0.55f, 1f, p)
          scaleY = lerpFloat(0.6f, 1f, p)
          translationY = -(1f - p.coerceIn(0f, 1f)) * 14.dp.toPx()
          transformOrigin = TransformOrigin(0.5f, 0f)
        },
    )
  }
}

@Composable
private fun SarimPillCard(pill: SarimPill, accent: Color, onDismiss: () -> Unit, onUndo: () -> Unit, modifier: Modifier) {
  val palette = LocalSarimPalette.current
  val shape = SarimShapes.Toast
  val icon = when (pill.type) {
    SarimToastType.Success -> SolarIcons.CheckCircle
    SarimToastType.Warning -> SolarIcons.Warning
    SarimToastType.Error, SarimToastType.Info -> SolarIcons.Info
  }
  val dismissThresholdPx = with(LocalDensity.current) { 24.dp.toPx() }
  var swipe by remember(pill.id) { mutableStateOf(0f) }
  Row(
    modifier = modifier
      .widthIn(min = 230.dp, max = 380.dp)
      .defaultMinSize(minHeight = 54.dp)
      .shadow(10.dp, shape, ambientColor = sarimShadowColor(0.5f), spotColor = sarimShadowColor(0.5f))
      .clip(shape)
      .background(palette.toastSurface)
      .border(1.dp, palette.toastBorder, shape)
      .testTag("sarim_snackbar")
      .semantics { liveRegion = LiveRegionMode.Polite }
      .pointerInput(pill.id) { detectTapGestures { onDismiss() } }
      .pointerInput(pill.id, dismissThresholdPx) {
        detectVerticalDragGestures(
          onDragEnd = { swipe = 0f },
          onDragCancel = { swipe = 0f },
        ) { change, dy ->
          change.consume()
          swipe += dy
          // A short swipe up sends it away.
          if (swipe < -dismissThresholdPx) onDismiss()
        }
      }
      .padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(26.dp))
    Text(
      text = pill.text,
      color = palette.toastContent,
      fontSize = 15.sp,
      lineHeight = 20.sp,
      fontWeight = FontWeight.SemiBold,
      maxLines = if (SarimToastLogic.isLong(pill.text)) 4 else 2,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f),
    )
    if (pill.undoSave != null) {
      Box(
        modifier = Modifier
          .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
          .clip(CircleShape)
          .clickable(onClickLabel = "Undo save", onClick = onUndo)
          .testTag("toast_undo_btn"),
        contentAlignment = Alignment.Center,
      ) {
        Box(
          modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(palette.toastUndoAccent),
          contentAlignment = Alignment.Center,
        ) {
          Icon(SolarIcons.Restore, contentDescription = "Undo save", tint = contrastInkOn(palette.toastUndoAccent), modifier = Modifier.size(20.dp))
        }
      }
    } else {
      Text(
        text = toastTitle(pill.type),
        color = accent,
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(end = 6.dp),
      )
    }
  }
}
