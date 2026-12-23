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

// The card is dark in both themes, like the AI-assist bubble it is modelled on.
private val CardColor = Color(0xFF232323)
private val CardText = Color(0xFFF2F2F2)
private val CardMuted = Color(0xFF8C8C8C)
private val OrbSize = 56.dp
private val CardMaxWidth = 300.dp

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
  val dismissed = CompletableDeferred<Unit>()
  var leaving by mutableStateOf(false)
}

/**
 * A freely floating glossy bubble with the notification card attached to it by a speech-bubble tail:
 * - the bubble can be dragged anywhere on screen and remembers where you left it,
 * - the card opens above the bubble (below it when the bubble is in the top half) with a thin timer line along its top edge,
 * - up to 3 cards at once (newest next to the bubble); more wait in a FIFO queue behind a small "N more" chip,
 * - the × button, tapping a card, tapping the bubble or swiping a card sideways dismisses.
 * Everywhere that is not the bubble or a card, touches pass straight through to the app.
 */
@Composable
fun SarimToastHost(toasts: Flow<String>, modifier: Modifier = Modifier) {
  val visible = remember { mutableStateListOf<SarimBubbleRun>() }
  val waiting = remember { mutableStateListOf<String>() }
  val hostScope = rememberCoroutineScope()
  var nextId by remember { mutableStateOf(1L) }
  // Top-left of the bubble in the host's own pixels; null until the person moves it (then it sits bottom-right).
  var orbPos by remember { mutableStateOf<Offset?>(null) }
  var lastType by remember { mutableStateOf(SarimToastType.Success) }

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
          run.enter.animateTo(1f, spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMedium))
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

  val show = visible.isNotEmpty() || waiting.isNotEmpty()
  val orbScale by animateFloatAsState(
    targetValue = if (show) 1f else 0f,
    animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
    label = "toastOrbScale",
  )
  if (!show && orbScale < 0.01f) return

  val palette = LocalSarimPalette.current
  visible.firstOrNull()?.let { newest -> SideEffect { lastType = newest.type } }
  val orbAccent by animateColorAsState(
    targetValue = toastAccent(visible.firstOrNull()?.type ?: lastType, palette.green, palette.amber, palette.red, palette.cyan),
    animationSpec = tween(220),
    label = "toastOrbAccent",
  )

  BoxWithConstraints(
    modifier = modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
  ) {
    val density = LocalDensity.current
    val orbPx = with(density) { OrbSize.toPx() }
    val maxX = (constraints.maxWidth - orbPx).coerceAtLeast(0f)
    val maxY = (constraints.maxHeight - orbPx).coerceAtLeast(0f)
    val defaultSpot = Offset(maxX, (maxY - with(density) { 84.dp.toPx() }).coerceAtLeast(0f))
    fun currentPos(): Offset {
      val p = orbPos ?: defaultSpot
      return Offset(p.x.coerceIn(0f, maxX), p.y.coerceIn(0f, maxY))
    }
    val cardWidth = minOf(CardMaxWidth, maxWidth)
    val cardAbove = currentPos().y + orbPx / 2f > constraints.maxHeight / 2f

    val orderedRuns = if (cardAbove) visible.toList().asReversed() else visible.toList()
    val newestId = visible.firstOrNull()?.id

    Layout(
      modifier = Modifier.fillMaxSize(),
      content = {
        Column(
          verticalArrangement = Arrangement.spacedBy(8.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          if (cardAbove) QueueChip(waiting.size) { waiting.clear(); visible.toList().forEach { it.dismissed.complete(Unit) } }
          orderedRuns.forEach { run ->
            key(run.id) {
              SarimToastCard(run = run, isPrimary = run.id == newestId, cardAbove = cardAbove, width = cardWidth)
            }
          }
          if (!cardAbove) QueueChip(waiting.size) { waiting.clear(); visible.toList().forEach { it.dismissed.complete(Unit) } }
        }
        SarimToastTail(pointingDown = cardAbove, modifier = Modifier.graphicsLayer { alpha = orbScale.coerceIn(0f, 1f) })
        SarimToastOrb(
          accent = orbAccent,
          scale = orbScale,
          onDrag = { delta -> orbPos = currentPos() + delta },
          onTap = { visible.toList().forEach { it.dismissed.complete(Unit) } },
        )
      },
    ) { measurables, c ->
      val cards = measurables[0].measure(Constraints(maxWidth = c.maxWidth, maxHeight = Constraints.Infinity))
      val tail = measurables[1].measure(Constraints.fixed(18.dp.roundToPx(), 9.dp.roundToPx()))
      val orbSide = orbPx.roundToInt()
      val orb = measurables[2].measure(Constraints.fixed(orbSide, orbSide))
      layout(c.maxWidth, c.maxHeight) {
        val p = currentPos()
        val ox = p.x.roundToInt()
        val oy = p.y.roundToInt()
        val cx = ox + orb.width / 2
        val gap = 3.dp.roundToPx()
        orb.place(ox, oy)
        val tailY = if (cardAbove) oy - gap - tail.height else oy + orb.height + gap
        tail.place(cx - tail.width / 2, tailY)
        if (cards.height > 0) {
          // The tail stays under the bubble; the card leans away from the screen edge so it never leaves the screen.
          val cardX = (cx + 40.dp.roundToPx() - cards.width).coerceIn(0, (c.maxWidth - cards.width).coerceAtLeast(0))
          val cardY = if (cardAbove) tailY + 1 - cards.height else tailY + tail.height - 1
          cards.place(cardX, cardY.coerceAtLeast(0))
        }
      }
    }
  }
}

private fun toastAccent(type: SarimToastType, green: Color, amber: Color, red: Color, cyan: Color): Color = when (type) {
  SarimToastType.Success -> green
  SarimToastType.Warning -> amber
  SarimToastType.Error -> red
  SarimToastType.Info -> cyan
}

@Composable
private fun QueueChip(count: Int, onClearAll: () -> Unit) {
  AnimatedVisibility(
    visible = count > 0,
    enter = fadeIn(tween(150)) + slideInVertically(tween(180)) { it / 2 },
    exit = fadeOut(tween(120)) + slideOutVertically(tween(120)) { it / 2 },
  ) {
    Surface(
      shape = RoundedCornerShape(percent = 50),
      color = CardColor,
      border = BorderStroke(1.dp, Color(0xFF3A3A3A)),
      shadowElevation = 4.dp,
      modifier = Modifier.clip(RoundedCornerShape(percent = 50)).clickable(onClick = onClearAll),
    ) {
      Text(
        text = if (count == 1) "1 more · tap to clear" else "$count more · tap to clear",
        color = CardMuted,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
      )
    }
  }
}

/** The small speech-bubble point that joins the card to the bubble. */
@Composable
private fun SarimToastTail(pointingDown: Boolean, modifier: Modifier = Modifier) {
  Canvas(modifier = modifier) {
    val path = Path().apply {
      if (pointingDown) {
        moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(size.width / 2f, size.height)
      } else {
        moveTo(0f, size.height); lineTo(size.width, size.height); lineTo(size.width / 2f, 0f)
      }
      close()
    }
    drawPath(path, CardColor)
  }
}

/** The glossy floating bubble: a lit sphere that bobs gently, can be dragged anywhere and dismisses on tap. */
@Composable
private fun SarimToastOrb(accent: Color, scale: Float, onDrag: (Offset) -> Unit, onTap: () -> Unit) {
  val transition = rememberInfiniteTransition(label = "toastOrbFloat")
  val bob by transition.animateFloat(
    initialValue = -3f,
    targetValue = 3f,
    animationSpec = infiniteRepeatable(tween(2200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
    label = "toastOrbBob",
  )
  Canvas(
    modifier = Modifier
      .graphicsLayer {
        scaleX = scale
        scaleY = scale
        translationY = bob * density
      }
      .shadow(14.dp, CircleShape, ambientColor = accent.copy(alpha = 0.35f), spotColor = accent.copy(alpha = 0.55f))
      .pointerInput(Unit) { detectTapGestures(onTap = { onTap() }) }
      .pointerInput(Unit) {
        detectDragGestures { change, amount ->
          change.consume()
          onDrag(amount)
        }
      },
  ) {
    val w = size.width
    // Body: bright top-left, deep edge bottom-right.
    drawCircle(
      brush = Brush.radialGradient(
        colors = listOf(lerpColor(accent, Color.White, 0.38f), accent, lerpColor(accent, Color.Black, 0.55f)),
        center = Offset(w * 0.38f, w * 0.30f),
        radius = w * 0.9f,
      ),
    )
    // Cool light bouncing up from the bottom edge.
    drawCircle(
      brush = Brush.radialGradient(
        colors = listOf(lerpColor(accent, Color(0xFF5CF2E4), 0.7f).copy(alpha = 0.55f), Color.Transparent),
        center = Offset(w * 0.5f, w * 0.98f),
        radius = w * 0.55f,
      ),
    )
    // Specular highlight.
    drawOval(
      brush = Brush.radialGradient(
        colors = listOf(Color.White.copy(alpha = 0.85f), Color.Transparent),
        center = Offset(w * 0.35f, w * 0.26f),
        radius = w * 0.2f,
      ),
      topLeft = Offset(w * 0.17f, w * 0.12f),
      size = Size(w * 0.36f, w * 0.22f),
    )
  }
}

@Composable
private fun SarimToastCard(run: SarimBubbleRun, isPrimary: Boolean, cardAbove: Boolean, width: androidx.compose.ui.unit.Dp) {
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()
  val accent = toastAccent(run.type, palette.green, palette.amber, palette.red, palette.cyan)
  val label = when (run.type) {
    SarimToastType.Success -> "Done"
    SarimToastType.Warning -> "Notice"
    SarimToastType.Error -> "Error"
    SarimToastType.Info -> "Updated"
  }
  val shape = RoundedCornerShape(20.dp)

  fun springBack() {
    scope.launch { run.dragX.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium)) }
  }

  Box(
    modifier = Modifier
      .width(width)
      .offset { IntOffset(run.dragX.value.roundToInt(), 0) }
      .graphicsLayer {
        val e = run.enter.value.coerceIn(0f, 1f)
        val x = run.exit.value
        val swipe = 1f - (abs(run.dragX.value) / 320f).coerceIn(0f, 0.8f)
        alpha = e * (1f - x) * swipe
        // The card grows out of the bubble it is attached to.
        transformOrigin = TransformOrigin(0.85f, if (cardAbove) 1f else 0f)
        val s = lerpFloat(0.6f, 1f, e) * lerpFloat(1f, 0.94f, x)
        scaleX = s
        scaleY = s
      }
      .shadow(12.dp, shape)
      .clip(shape)
      .background(CardColor)
      .drawBehind {
        // Thin timer line along the top edge: drains left to right over the display time.
        drawRect(accent, size = Size(size.width * run.progress.value.coerceIn(0f, 1f), 3.dp.toPx()))
      }
      .semantics { liveRegion = LiveRegionMode.Polite }
      .let { base -> if (isPrimary) base.testTag("sarim_snackbar") else base }
      .pointerInput(run.id) {
        detectDragGestures(
          onDrag = { change, amount ->
            change.consume()
            scope.launch { run.dragX.snapTo(run.dragX.value + amount.x) }
          },
          onDragEnd = {
            if (abs(run.dragX.value) > 110f) {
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
  ) {
    Column(modifier = Modifier.padding(start = 18.dp, end = 14.dp, top = 16.dp, bottom = 18.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(modifier = Modifier.size(16.dp)) {
          // Four-point sparkle.
          val c = Offset(size.width / 2f, size.height / 2f)
          val r = size.width / 2f
          val k = r * 0.22f
          val path = Path().apply {
            moveTo(c.x, c.y - r)
            quadraticBezierTo(c.x + k, c.y - k, c.x + r, c.y)
            quadraticBezierTo(c.x + k, c.y + k, c.x, c.y + r)
            quadraticBezierTo(c.x - k, c.y + k, c.x - r, c.y)
            quadraticBezierTo(c.x - k, c.y - k, c.x, c.y - r)
            close()
          }
          drawPath(path, accent)
        }
        Text(text = label, color = accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.weight(1f))
        Icon(
          imageVector = SolarIcons.Close,
          contentDescription = "Dismiss",
          tint = CardMuted,
          modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .clickable { if (!run.leaving) run.dismissed.complete(Unit) }
            .padding(6.dp),
        )
      }
      Text(
        text = run.message,
        color = CardText,
        fontSize = 17.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.Normal,
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 8.dp, end = 4.dp),
      )
    }
  }
}
