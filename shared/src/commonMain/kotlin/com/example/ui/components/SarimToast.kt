package com.example.ui.components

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

private val CardColor = Color(0xFF262626)
private val Mint = Color(0xFF4ADE5A)
private val Muted = Color(0xFF9A9A9A)
private val OrbSize = 56.dp
private val CardWidth = 306.dp
private val HeaderHeight = 52.dp
private const val UNDO_PILL_MS = 6_000L

private data class SarimMessage(val id: Long, val text: String, val type: SarimToastType, val at: Long)

/**
 * A draggable bubble with a number badge for unread messages. Messages open one at a time in a
 * player-style card and stay until dismissed by hand. Card controls: undo, dismiss, next.
 * Tapping the bubble hides or shows the card. Touches elsewhere pass through to the app.
 */
@Composable
fun SarimToastHost(toasts: Flow<String>, modifier: Modifier = Modifier) {
  var inbox by remember { mutableStateOf(SarimInbox<SarimMessage>()) }
  var open by remember { mutableStateOf(false) }
  var nextId by remember { mutableStateOf(1L) }
  var orbPos by remember { mutableStateOf<Offset?>(null) }

  LaunchedEffect(toasts) {
    toasts.collect { text ->
      inbox = inbox.add(SarimMessage(nextId++, text, SarimToastLogic.classify(text), epochMillis()))
      open = true
    }
  }

  // With nothing unread, the Undo pill stays for a few seconds and then the bubble goes away.
  val onlyUndo = inbox.unread.isEmpty() && inbox.dismissed.isNotEmpty()
  LaunchedEffect(onlyUndo, inbox.dismissed.size) {
    if (onlyUndo) {
      delay(UNDO_PILL_MS)
      inbox = SarimInbox()
    }
  }
  if (inbox.unread.isEmpty() && inbox.dismissed.isEmpty()) return

  val palette = LocalSarimPalette.current
  val current = inbox.current
  val accent = toastAccent(current?.type ?: SarimToastType.Success, palette.amber, palette.red)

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
          if (current != null && open) {
            SarimMessageCard(
              message = current,
              count = inbox.unread.size,
              canUndo = inbox.dismissed.isNotEmpty(),
              accent = accent,
              width = width,
              onUndo = { inbox = inbox.undo() },
              onDismiss = { id -> if (inbox.current?.id == id) inbox = inbox.dismiss() },
              onNext = { inbox = inbox.skip() },
            )
          } else if (onlyUndo) {
            Text(
              text = "Dismissed · Undo",
              color = Color.Black,
              fontSize = 13.sp,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier
                .shadow(8.dp, CircleShape)
                .clip(CircleShape)
                .background(Mint)
                .clickable {
                  inbox = inbox.undo()
                  open = true
                }
                .padding(horizontal = 18.dp, vertical = 12.dp),
            )
          }
        }
        SarimToastOrb(
          accent = accent,
          count = inbox.unread.size,
          onDrag = { delta -> orbPos = currentPos() + delta },
          onTap = { open = !open },
        )
        val above = currentPos().y + orbPx / 2 > constraints.maxHeight / 2
        Canvas(Modifier.size(20.dp, 8.dp)) {
          if (current != null && open) {
            val base = if (above) 0f else size.height
            val tip = size.height - base
            drawPath(
              Path().apply {
                moveTo(0f, base)
                quadraticBezierTo(size.width * 0.35f, base, size.width / 2f, tip)
                quadraticBezierTo(size.width * 0.65f, base, size.width, base)
                close()
              },
              CardColor,
            )
          }
        }
      },
    ) { measurables, c ->
      val card = measurables[0].measure(Constraints(maxWidth = c.maxWidth, maxHeight = c.maxHeight))
      val side = orbPx.roundToInt()
      val orb = measurables[1].measure(Constraints.fixed(side, side))
      val tail = measurables[2].measure(Constraints())
      layout(c.maxWidth, c.maxHeight) {
        val p = currentPos()
        val ox = p.x.roundToInt()
        val oy = p.y.roundToInt()
        val gap = 8.dp.roundToPx()
        val above = oy + side / 2 > c.maxHeight / 2
        val x = (ox + side / 2 - card.width / 2).coerceIn(0, (c.maxWidth - card.width).coerceAtLeast(0))
        val y = if (above) oy - gap - card.height else oy + side + gap
        card.place(x, y.coerceIn(0, (c.maxHeight - card.height).coerceAtLeast(0)))
        tail.place(ox + side / 2 - tail.width / 2, if (above) oy - gap else oy + side)
        orb.place(ox, oy)
      }
    }
  }
}

private fun toastAccent(type: SarimToastType, amber: Color, red: Color): Color = when (type) {
  SarimToastType.Warning -> amber
  SarimToastType.Error -> red
  SarimToastType.Success, SarimToastType.Info -> Mint
}

private fun toastTitle(type: SarimToastType): String = when (type) {
  SarimToastType.Success -> "Done"
  SarimToastType.Warning -> "Notice"
  SarimToastType.Error -> "Error"
  SarimToastType.Info -> "Updated"
}

/** Dark assistant-style card: queue line on top, app mark with close, the message, then action chips. */
@Composable
private fun SarimMessageCard(
  message: SarimMessage,
  count: Int,
  canUndo: Boolean,
  accent: Color,
  width: androidx.compose.ui.unit.Dp,
  onUndo: () -> Unit,
  onDismiss: (Long) -> Unit,
  onNext: () -> Unit,
) {
  val shape = RoundedCornerShape(22.dp)
  Column(
    modifier = Modifier
      .width(width)
      .shadow(16.dp, shape)
      .clip(shape)
      .background(CardColor)
      .testTag("sarim_snackbar")
      .semantics { liveRegion = LiveRegionMode.Polite },
  ) {
    Box(Modifier.fillMaxWidth(1f / count.coerceAtLeast(1)).height(3.dp).background(accent))
    Column(Modifier.padding(start = 18.dp, end = 8.dp, bottom = 16.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
          "✦ Sarimul · ${SarimFormat.formatTime(message.at)}",
          color = accent,
          fontSize = 12.sp,
          fontWeight = FontWeight.SemiBold,
          modifier = Modifier.weight(1f),
        )
        Box(
          modifier = Modifier.size(44.dp).clip(CircleShape).clickable { onDismiss(message.id) },
          contentAlignment = Alignment.Center,
        ) {
          Icon(SolarIcons.Close, contentDescription = "Dismiss message", tint = Muted, modifier = Modifier.size(16.dp))
        }
      }
      Text(message.text, color = Color.White, fontSize = 16.sp, lineHeight = 21.sp, maxLines = 5, overflow = TextOverflow.Ellipsis)
      Text(
        if (count == 1) toastTitle(message.type) else "${toastTitle(message.type)} · ${count - 1} more unread",
        color = Muted,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 2.dp),
      )
      if (count > 1 || canUndo) {
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          if (count > 1) ToastChip("Next message", onNext)
          if (canUndo) ToastChip("Undo dismiss", onUndo)
        }
      }
    }
  }
}

@Composable
private fun ToastChip(label: String, onClick: () -> Unit) {
  Text(
    label,
    color = Color.White,
    fontSize = 13.sp,
    fontWeight = FontWeight.Medium,
    modifier = Modifier
      .clip(RoundedCornerShape(10.dp))
      .background(Color(0xFF3A3A3A))
      .clickable(onClick = onClick)
      .padding(horizontal = 12.dp, vertical = 10.dp),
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
          .background(Color(0xFFE5383B), CircleShape)
          .border(1.5.dp, Color.White, CircleShape)
          .padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(SarimInbox.badge(count), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
      }
    }
  }
}
