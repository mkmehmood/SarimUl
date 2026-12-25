package com.example.ui.components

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

/** An open message goes back to the bubble by itself after this many seconds (it stays unread until dismissed). */
private const val AUTO_CLOSE_SEC = 12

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
      burst.animateTo(1f, tween(320))
    }
  }

  val scheme = MaterialTheme.colorScheme
  val palette = LocalSarimPalette.current
  val accent = when (current.type) {
    SarimToastType.Warning -> palette.amber
    SarimToastType.Error -> palette.red
    SarimToastType.Success, SarimToastType.Info -> scheme.primary
  }

  var secondsLeft by remember { mutableStateOf(AUTO_CLOSE_SEC) }
  LaunchedEffect(open, current.id) {
    if (open) {
      secondsLeft = AUTO_CLOSE_SEC
      while (secondsLeft > 0) {
        delay(1_000L)
        secondsLeft -= 1
      }
      open = false
    }
  }

  Box(modifier.fillMaxSize()) {
    if (open) {
      // Soft scrim: tapping outside the card sends the message back to the bubble.
      Box(
        Modifier
          .fillMaxSize()
          .background(Color.Black.copy(alpha = 0.28f * burst.value))
          .pointerInput(Unit) { detectTapGestures { open = false } },
      )
      SarimMessageCard(
        message = current,
        count = inbox.unread.size,
        accent = accent,
        secondsLeft = secondsLeft,
        modifier = Modifier
          .align(Alignment.TopCenter)
          .statusBarsPadding()
          .padding(horizontal = 12.dp, vertical = 12.dp)
          .graphicsLayer {
            alpha = burst.value
            translationY = -(1f - burst.value) * 28.dp.toPx()
            val sc = lerpFloat(0.94f, 1f, burst.value)
            scaleX = sc
            scaleY = sc
          },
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
    } else {
      BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp)) {
        val density = LocalDensity.current
        val orbPx = with(density) { OrbSize.toPx() }
        val maxX = (constraints.maxWidth - orbPx).coerceAtLeast(0f)
        val maxY = (constraints.maxHeight - orbPx).coerceAtLeast(0f)
        val defaultSpot = Offset(maxX, (maxY - with(density) { 84.dp.toPx() }).coerceAtLeast(0f))
        fun currentPos(): Offset {
          val p = orbPos ?: defaultSpot
          return Offset(p.x.coerceIn(0f, maxX), p.y.coerceIn(0f, maxY))
        }
        Box(
          Modifier
            .offset { IntOffset(currentPos().x.roundToInt(), currentPos().y.roundToInt()) }
            .size(OrbSize),
        ) {
          SarimToastOrb(accent, inbox.unread.size, onDrag = { orbPos = currentPos() + it }, onTap = { open = true })
        }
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

/**
 * The open message: a tinted frame around a white card with the tone icon, title, text, action buttons and a close
 * button, and a line under it counting down to the automatic return to the bubble.
 */
@Composable
private fun SarimMessageCard(
  message: SarimMessage,
  count: Int,
  accent: Color,
  secondsLeft: Int,
  modifier: Modifier,
  onMinimize: () -> Unit,
  onDismiss: () -> Unit,
  onUndoSave: () -> Unit,
) {
  val scheme = MaterialTheme.colorScheme
  val palette = LocalSarimPalette.current
  val frameShape = RoundedCornerShape(30.dp)
  val cardShape = RoundedCornerShape(22.dp)
  val icon = when (message.type) {
    SarimToastType.Success -> SolarIcons.CheckCircle
    SarimToastType.Warning -> SolarIcons.Warning
    SarimToastType.Error, SarimToastType.Info -> SolarIcons.Info
  }
  Column(
    modifier = modifier
      .widthIn(max = 460.dp)
      .fillMaxWidth()
      .shadow(14.dp, frameShape, ambientColor = accent.copy(alpha = 0.35f), spotColor = accent.copy(alpha = 0.35f))
      .clip(frameShape)
      .background(lerpColor(scheme.surface, accent, if (palette.isDark) 0.22f else 0.16f))
      .padding(start = 9.dp, end = 9.dp, top = 9.dp, bottom = 10.dp)
      .testTag("sarim_snackbar")
      .semantics { liveRegion = LiveRegionMode.Polite },
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .shadow(4.dp, cardShape)
        .clip(cardShape)
        .background(scheme.surface)
        .padding(start = 14.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(accent.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
          Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(toastTitle(message.type), color = scheme.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Bold)
          Text(message.text, color = scheme.onSurfaceVariant, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 6)
          Text(
            if (count > 1) "1 of $count · ${SarimFormat.formatTime(message.at)}" else SarimFormat.formatTime(message.at),
            color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
            fontSize = 11.5.sp,
            modifier = Modifier.padding(top = 2.dp),
          )
        }
        Box(
          Modifier
            .size(34.dp)
            .clip(CircleShape)
            .border(1.dp, sarimHairline(0.16f), CircleShape)
            .clickable(onClickLabel = "Dismiss", onClick = onDismiss)
            .testTag("toast_close_btn"),
          contentAlignment = Alignment.Center,
        ) {
          Icon(SolarIcons.Close, contentDescription = "Dismiss", tint = scheme.onSurface, modifier = Modifier.size(16.dp))
        }
      }
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
      ) {
        if (message.undoSave != null) ToastActionButton("Undo save", strong = true, onClick = onUndoSave)
        ToastActionButton("Later", strong = false, onClick = onMinimize)
      }
    }
    Text(
      text = buildAnnotatedString {
        append("This message will automatically close in ")
        withStyle(SpanStyle(color = accent, fontWeight = FontWeight.Bold)) { append("$secondsLeft sec") }
      },
      color = scheme.onSurfaceVariant,
      fontSize = 12.5.sp,
      textAlign = androidx.compose.ui.text.style.TextAlign.Center,
      modifier = Modifier.fillMaxWidth(),
    )
  }
}

/** Small rounded action button of the notification card: [strong] is the filled one, the other is outlined. */
@Composable
private fun ToastActionButton(label: String, strong: Boolean, onClick: () -> Unit) {
  val scheme = MaterialTheme.colorScheme
  val shape = RoundedCornerShape(12.dp)
  Text(
    label,
    color = scheme.onSurface,
    fontSize = 13.sp,
    fontWeight = if (strong) FontWeight.Bold else FontWeight.Medium,
    modifier = Modifier
      .clip(shape)
      .background(if (strong) scheme.surfaceContainerHigh else Color.Transparent)
      .border(1.dp, sarimHairline(if (strong) 0.10f else 0.16f), shape)
      .clickable(onClick = onClick)
      .padding(horizontal = 16.dp, vertical = 9.dp),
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
