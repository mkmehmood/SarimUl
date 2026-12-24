package com.example.ui.components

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import com.example.ui.theme.LocalSarimPalette
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextAlign
import com.example.platform.epochMillis
import com.example.util.SarimFormat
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

private val OrbSize = 56.dp
private val CardWidth = 306.dp
private const val BUBBLE_HOLD_MS = 450L

private data class SarimMessage(val id: Long, val text: String, val type: SarimToastType, val at: Long, val undoSave: (suspend () -> Unit)?)

/**
 * A draggable bubble with a number badge. A new message shows the bubble, which then bursts into a
 * card with the details. Messages open one at a time and stay until dismissed. A card for a new
 * record also offers to undo that save. Tapping the card header turns it back into the bubble.
 */
@Composable
fun SarimToastHost(
  toasts: Flow<String>,
  modifier: Modifier = Modifier,
  takeUndo: (String) -> (suspend () -> Unit)? = { null },
  onUndoSave: (suspend () -> Unit) -> Unit = {},
) {
  var inbox by remember { mutableStateOf(SarimInbox<SarimMessage>()) }
  var open by remember { mutableStateOf(false) }
  var arrivals by remember { mutableStateOf(0L) }
  var orbPos by remember { mutableStateOf<Offset?>(null) }
  val burst = remember { Animatable(0f) }

  LaunchedEffect(toasts) {
    toasts.collect { text ->
      arrivals += 1
      inbox = inbox.add(SarimMessage(arrivals, text, SarimToastLogic.classify(text), epochMillis(), takeUndo(text)))
    }
  }
  LaunchedEffect(arrivals) {
    if (arrivals > 0 && !open) {
      delay(BUBBLE_HOLD_MS)
      open = true
    }
  }
  val current = inbox.current ?: return
  LaunchedEffect(open) {
    if (open) {
      burst.snapTo(0f)
      burst.animateTo(1f, tween(420))
    }
  }

  val scheme = MaterialTheme.colorScheme
  val palette = LocalSarimPalette.current
  val accent = when (current.type) {
    SarimToastType.Warning -> palette.amber
    SarimToastType.Error -> palette.red
    SarimToastType.Success, SarimToastType.Info -> scheme.primary
  }

  BoxWithConstraints(modifier = modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp)) {
    val density = LocalDensity.current
    val orbPx = with(density) { OrbSize.toPx() }
    val maxX = (constraints.maxWidth - orbPx).coerceAtLeast(0f)
    val maxY = (constraints.maxHeight - orbPx).coerceAtLeast(0f)
    val defaultSpot = Offset(maxX, (maxY - with(density) { 84.dp.toPx() }).coerceAtLeast(0f))
    fun currentPos(): Offset {
      val p = orbPos ?: defaultSpot
      return Offset(p.x.coerceIn(0f, maxX), p.y.coerceIn(0f, maxY))
    }
    val width = minOf(CardWidth, maxWidth)

    Layout(
      modifier = Modifier.fillMaxSize(),
      content = {
        Box {
          if (open) {
            val above = currentPos().y + orbPx / 2 > maxY / 2
            Box(
              Modifier.graphicsLayer {
                val t = burst.value
                scaleX = 0.3f + 0.7f * t
                scaleY = 0.3f + 0.7f * t
                alpha = t
                transformOrigin = TransformOrigin(1f, if (above) 1f else 0f)
              },
            ) {
              SarimMessageCard(
                message = current,
                count = inbox.unread.size,
                accent = accent,
                width = width,
                onMinimize = { open = false },
                onDismiss = { if (inbox.current?.id == current.id) inbox = inbox.dismiss() },
                onUndoSave = {
                  val action = current.undoSave
                  if (action != null && inbox.current?.id == current.id) {
                    inbox = inbox.dismiss()
                    onUndoSave(action)
                  }
                },
              )
            }
          }
        }
        Box {
          if (!open) {
            SarimToastOrb(accent, inbox.unread.size, onDrag = { orbPos = currentPos() + it }, onTap = { open = true })
          } else if (burst.value < 1f) {
            // The burst: a ring and droplets flying out from where the bubble was.
            Canvas(Modifier.fillMaxSize()) {
              val t = burst.value
              val fade = 1f - t
              drawCircle(accent.copy(alpha = fade), radius = size.width * (0.45f + t * 0.7f), style = Stroke(3.dp.toPx() * fade))
              repeat(10) { i ->
                val angle = i * (2 * PI / 10)
                val reach = size.width * (0.4f + t)
                drawCircle(
                  accent.copy(alpha = fade),
                  radius = 4.dp.toPx() * fade,
                  center = center + Offset((cos(angle) * reach).toFloat(), (sin(angle) * reach).toFloat()),
                )
              }
            }
          }
        }
      },
    ) { measurables, c ->
      val card = measurables[0].measure(Constraints(maxWidth = c.maxWidth, maxHeight = c.maxHeight))
      val side = orbPx.roundToInt()
      val orb = measurables[1].measure(Constraints.fixed(side, side))
      layout(c.maxWidth, c.maxHeight) {
        val p = currentPos()
        val ox = p.x.roundToInt()
        val oy = p.y.roundToInt()
        val above = oy + side / 2 > c.maxHeight / 2
        val x = (ox + side - card.width).coerceIn(0, (c.maxWidth - card.width).coerceAtLeast(0))
        val y = if (above) oy + side - card.height else oy
        card.place(x, y.coerceIn(0, (c.maxHeight - card.height).coerceAtLeast(0)))
        orb.place(ox, oy)
      }
    }
  }
}

private fun toastTitle(type: SarimToastType): String = when (type) {
  SarimToastType.Success -> "Done"
  SarimToastType.Warning -> "Notice"
  SarimToastType.Error -> "Error"
  SarimToastType.Info -> "Updated"
}

/** Message details with Dismiss and, for a new record, Undo save. Colours follow the app theme. */
@Composable
private fun SarimMessageCard(
  message: SarimMessage,
  count: Int,
  accent: Color,
  width: androidx.compose.ui.unit.Dp,
  onMinimize: () -> Unit,
  onDismiss: () -> Unit,
  onUndoSave: () -> Unit,
) {
  val scheme = MaterialTheme.colorScheme
  val shape = RoundedCornerShape(22.dp)
  Column(
    modifier = Modifier
      .width(width)
      .shadow(16.dp, shape)
      .clip(shape)
      .background(scheme.surfaceContainerHigh)
      .border(1.dp, scheme.outlineVariant, shape)
      .testTag("sarim_snackbar")
      .semantics { liveRegion = LiveRegionMode.Polite },
  ) {
    Box(Modifier.fillMaxWidth(1f / count.coerceAtLeast(1)).height(3.dp).background(accent))
    Row(
      Modifier.fillMaxWidth().clickable(onClickLabel = "Minimize", onClick = onMinimize).padding(horizontal = 18.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(toastTitle(message.type), color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
      Text(
        if (count > 1) "1 of $count · ${SarimFormat.formatTime(message.at)}" else SarimFormat.formatTime(message.at),
        color = scheme.onSurfaceVariant,
        fontSize = 12.sp,
      )
    }
    Text(
      message.text,
      color = scheme.onSurface,
      fontSize = 16.sp,
      lineHeight = 22.sp,
      maxLines = 6,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.padding(horizontal = 18.dp),
    )
    Row(
      Modifier.fillMaxWidth().padding(14.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
    ) {
      if (message.undoSave != null) ToastButton("Undo save", scheme.surfaceContainerHighest, scheme.onSurface, onUndoSave)
      ToastButton("Dismiss", scheme.primary, scheme.onPrimary, onDismiss)
    }
  }
}

@Composable
private fun ToastButton(label: String, fill: Color, ink: Color, onClick: () -> Unit) {
  Text(
    label,
    color = ink,
    fontSize = 14.sp,
    fontWeight = FontWeight.SemiBold,
    modifier = Modifier
      .clip(RoundedCornerShape(12.dp))
      .background(fill)
      .clickable(onClick = onClick)
      .padding(horizontal = 18.dp, vertical = 13.dp),
  )
}

/** The draggable glossy bubble with its unread number badge. */
@Composable
private fun SarimToastOrb(accent: Color, count: Int, onDrag: (Offset) -> Unit, onTap: () -> Unit) {
  val drag by rememberUpdatedState(onDrag)
  val tap by rememberUpdatedState(onTap)
  Box(
    modifier = Modifier
      .pointerInput(Unit) { detectTapGestures(onTap = { tap() }) }
      .pointerInput(Unit) {
        detectDragGestures { change, amount ->
          change.consume()
          drag(amount)
        }
      }
      .semantics { contentDescription = "$count unread messages" },
  ) {
    Canvas(Modifier.fillMaxSize().padding(4.dp).shadow(10.dp, CircleShape, spotColor = accent)) {
      drawCircle(
        brush = Brush.radialGradient(
          colors = listOf(lerpColor(accent, Color.White, 0.38f), accent, lerpColor(accent, Color.Black, 0.55f)),
          center = Offset(size.width * 0.38f, size.width * 0.30f),
          radius = size.width * 0.9f,
        ),
      )
    }
    if (count > 0) {
      Box(
        modifier = Modifier
          .align(Alignment.TopEnd)
          .widthIn(min = 22.dp)
          .height(22.dp)
          .background(MaterialTheme.colorScheme.error, CircleShape)
          .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape)
          .padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(SarimInbox.badge(count), color = MaterialTheme.colorScheme.onError, fontSize = 11.sp, fontWeight = FontWeight.Bold)
      }
    }
  }
}
