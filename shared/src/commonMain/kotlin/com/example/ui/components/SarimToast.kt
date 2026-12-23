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

private val CardColor = Color(0xFF171717)
private val Mint = Color(0xFF00FF75)
private val Muted = Color(0xFF9A9A9A)
private val Dim = Color(0xFF6E6E6E)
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
      },
    ) { measurables, c ->
      val card = measurables[0].measure(Constraints(maxWidth = c.maxWidth, maxHeight = c.maxHeight))
      val side = orbPx.roundToInt()
      val orb = measurables[1].measure(Constraints.fixed(side, side))
      layout(c.maxWidth, c.maxHeight) {
        val p = currentPos()
        val ox = p.x.roundToInt()
        val oy = p.y.roundToInt()
        val gap = 8.dp.roundToPx()
        val above = oy + side / 2 > c.maxHeight / 2
        val x = (ox + side / 2 - card.width / 2).coerceIn(0, (c.maxWidth - card.width).coerceAtLeast(0))
        val y = if (above) oy - gap - card.height else oy + side + gap
        card.place(x, y.coerceIn(0, (c.maxHeight - card.height).coerceAtLeast(0)))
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

/** Player-style card: folder tab with time pill, inset message panel, queue line and three controls. */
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
  Column(
    modifier = Modifier
      .width(width)
      .testTag("sarim_snackbar")
      .semantics { liveRegion = LiveRegionMode.Polite },
  ) {
    Box(
      modifier = Modifier.fillMaxWidth().height(HeaderHeight).drawBehind {
        val w = size.width / 306f
        val h = size.height
        val r = 36.dp.toPx()
        val pill = Path().apply {
          moveTo(150f * w, h)
          lineTo(150f * w, 20.dp.toPx())
          lineTo(260f * w, 20.dp.toPx())
          quadraticBezierTo(286f * w, 20.dp.toPx(), 286f * w, h)
          close()
        }
        drawPath(pill, accent)
        val tab = Path().apply {
          moveTo(0f, h)
          lineTo(0f, r)
          quadraticBezierTo(0f, 0f, r, 0f)
          lineTo(150f * w, 0f)
          cubicTo(176f * w, 0f, 176f * w, h, 208f * w, h)
          close()
        }
        drawPath(tab, CardColor)
      },
    ) {
      Row(
        modifier = Modifier.align(Alignment.CenterStart).padding(start = 46.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Canvas(Modifier.size(28.dp)) {
          drawCircle(accent)
          // Three message lines, shortest at the bottom.
          listOf(0.34f to 0.56f, 0.52f to 0.46f, 0.69f to 0.34f).forEach { (y, len) ->
            drawLine(
              CardColor,
              Offset(size.width * (0.5f - len / 2f), size.height * y),
              Offset(size.width * (0.5f + len / 2f), size.height * y),
              strokeWidth = 2.5.dp.toPx(),
              cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
          }
        }
        Text("Sarimul", color = accent, fontSize = 21.sp, fontWeight = FontWeight.Bold)
      }
      Text(
        text = SarimFormat.formatTime(message.at),
        color = Color.Black,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 34.dp, bottom = 7.dp),
      )
    }

    val bodyShape = RoundedCornerShape(topEnd = 12.dp, bottomStart = 38.dp, bottomEnd = 38.dp)
    Column(
      modifier = Modifier.fillMaxWidth().shadow(14.dp, bodyShape).clip(bodyShape).background(CardColor),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      val panelShape = RoundedCornerShape(24.dp)
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = 86.dp)
          .clip(panelShape)
          .border(1.dp, Color.White.copy(alpha = 0.18f), panelShape)
          .padding(start = 34.dp, end = 30.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Box(
          modifier = Modifier.size(68.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black),
          contentAlignment = Alignment.Center,
        ) {
          val icon = when (message.type) {
            SarimToastType.Success -> SolarIcons.CheckCircle
            SarimToastType.Warning -> SolarIcons.Warning
            SarimToastType.Error -> SolarIcons.Close
            SarimToastType.Info -> SolarIcons.Info
          }
          Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(32.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
              "• NEW MESSAGE",
              color = Color.White,
              fontSize = 11.sp,
              fontWeight = FontWeight.Bold,
              modifier = Modifier.weight(1f),
            )
            Box(Modifier.size(13.dp).clip(CircleShape).background(accent), contentAlignment = Alignment.Center) {
              Icon(SolarIcons.Check, contentDescription = null, tint = CardColor, modifier = Modifier.size(9.dp))
            }
          }
          Text(
            text = message.text,
            color = accent,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      Text(
        toastTitle(message.type),
        color = Color.White,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 6.dp),
      )
      Text(if (count == 1) "1 unread message" else "$count unread messages", color = Muted, fontSize = 13.sp)

      // Queue line: the dot moves along as fewer messages remain.
      Canvas(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 4.dp).height(6.dp)) {
        val y = size.height / 2f
        val x = size.width / count.coerceAtLeast(1)
        drawLine(Color(0xFF333333), Offset(0f, y), Offset(size.width, y), 2.dp.toPx())
        drawLine(accent, Offset(0f, y), Offset(x, y), 2.dp.toPx())
        drawCircle(accent, 3.dp.toPx(), Offset(x, y))
      }
      Row(Modifier.fillMaxWidth().padding(horizontal = 33.dp)) {
        Text("1", color = Dim, fontSize = 10.sp)
        Spacer(Modifier.weight(1f))
        Text(SarimInbox.badge(count), color = Dim, fontSize = 10.sp, textAlign = TextAlign.End)
      }
      Row(
        modifier = Modifier.padding(bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        SkipButton("Undo dismiss", forward = false, enabled = canUndo, onClick = onUndo)
        Box(
          modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClickLabel = "Dismiss message") { onDismiss(message.id) },
          contentAlignment = Alignment.Center,
        ) {
          Box(Modifier.size(32.dp).clip(CircleShape).background(accent), contentAlignment = Alignment.Center) {
            Icon(SolarIcons.Close, contentDescription = "Dismiss message", tint = CardColor, modifier = Modifier.size(16.dp))
          }
        }
        SkipButton("Next message", forward = true, enabled = count > 1, onClick = onNext)
      }
    }
  }
}

@Composable
private fun SkipButton(label: String, forward: Boolean, enabled: Boolean, onClick: () -> Unit) {
  Box(
    modifier = Modifier
      .size(48.dp)
      .clip(CircleShape)
      .clickable(enabled = enabled, onClickLabel = label, onClick = onClick)
      .semantics { contentDescription = label },
    contentAlignment = Alignment.Center,
  ) {
    val color = if (enabled) Muted else Color(0xFF454545)
    Canvas(Modifier.size(18.dp).graphicsLayer { scaleX = if (forward) 1f else -1f }) {
      val triangle = Path().apply {
        moveTo(0f, 0f)
        lineTo(size.width * 0.72f, size.height / 2f)
        lineTo(0f, size.height)
        close()
      }
      drawPath(triangle, color)
      drawRect(color, topLeft = Offset(size.width * 0.8f, 0f), size = Size(size.width * 0.16f, size.height))
    }
  }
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
