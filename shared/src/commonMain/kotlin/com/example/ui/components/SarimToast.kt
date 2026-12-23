package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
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

  /** Foreground confirmations always show as in-app bubbles; backgrounded ones only fall back if OS delivery fails. */
  fun shouldShowInApp(message: String, isForeground: Boolean, osDelivered: Boolean): Boolean =
    message.isNotBlank() && (isForeground || !osDelivered)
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

/** One floating notification bubble: identity, animation clocks, and dismissal trigger. */
private class SarimBubbleRun(
  val id: Long,
  val message: String,
  val type: SarimToastType,
  val durationMs: Long,
) {
  val pop = Animatable(0f)
  val exit = Animatable(0f)
  val progress = Animatable(1f)
  val dragOffsetX = Animatable(0f)
  val dismissed = CompletableDeferred<Unit>()
  var leaving by mutableStateOf(false)
}

/**
 * Top-centre floating notification bubbles:
 * - displays up to 3 stacked glass bubbles at once (newest on top, older bubbles gently recede),
 * - additional arrivals wait in a clean FIFO queue with a subtle "+N more" bubble counter,
 * - each bubble pops in with a bouncy spring, floats with translucent micro-bubble bokeh & sheen,
 *   and drains a circular countdown ring around its glowing tone orb,
 * - tap, swipe horizontally, or tap the close icon to pop a bubble away.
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
          run.pop.animateTo(
            targetValue = 1f,
            animationSpec = spring(
              dampingRatio = 0.58f,
              stiffness = Spring.StiffnessMediumLow,
            ),
          )
        }
        val progressJob = launch {
          run.progress.animateTo(
            targetValue = 0f,
            animationSpec = tween(run.durationMs.toInt(), easing = LinearEasing),
          )
        }
        withTimeoutOrNull(run.durationMs) { run.dismissed.await() }
        enterJob.cancel()
        progressJob.cancel()
        run.leaving = true
        run.exit.animateTo(
          targetValue = 1f,
          animationSpec = tween(durationMillis = 190, easing = FastOutSlowInEasing),
        )
        delay(20L)
      }
      visible.remove(run)
      // Promote the next waiting message immediately as soon as a slot opens.
      while (visible.size < MAX_VISIBLE_BUBBLES && waiting.isNotEmpty()) {
        val next = waiting.removeAt(0)
        launchBubble(next)
      }
    }
  }

  LaunchedEffect(toasts) {
    toasts.collect { message ->
      if (visible.size < MAX_VISIBLE_BUBBLES) {
        launchBubble(message)
      } else {
        waiting.add(message)
      }
    }
  }

  if (visible.isEmpty() && waiting.isEmpty()) return

  Box(
    modifier = modifier
      .fillMaxWidth()
      .statusBarsPadding()
      .padding(top = 6.dp, start = 14.dp, end = 14.dp),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      visible.forEachIndexed { index, run ->
        key(run.id) {
          SarimNotificationBubble(
            run = run,
            stackIndex = index,
            isPrimary = index == 0,
          )
        }
      }

      AnimatedVisibility(
        visible = waiting.isNotEmpty(),
        enter = fadeIn(tween(150)) + scaleIn(initialScale = 0.8f, animationSpec = spring(dampingRatio = 0.65f)),
        exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.8f),
      ) {
        SarimQueuedBubbleCounter(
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
private fun SarimQueuedBubbleCounter(
  count: Int,
  onClearAll: () -> Unit,
) {
  val palette = LocalSarimPalette.current
  val glassBorder = if (palette.isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.08f)
  Surface(
    shape = RoundedCornerShape(percent = 50),
    color = palette.surfaceElevated.copy(alpha = if (palette.isDark) 0.90f else 0.96f),
    border = BorderStroke(1.dp, glassBorder),
    shadowElevation = 6.dp,
    modifier = Modifier
      .defaultMinSize(minHeight = 48.dp)
      .clip(RoundedCornerShape(percent = 50))
      .clickable(onClick = onClearAll)
      .padding(horizontal = 2.dp),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Box(
        modifier = Modifier
          .size(18.dp)
          .clip(CircleShape)
          .background(palette.cyan.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = "+$count",
          color = palette.cyan,
          fontSize = 9.5.sp,
          fontWeight = FontWeight.Bold,
        )
      }
      Text(
        text = if (count == 1) "1 more · tap to clear" else "$count more · tap to clear",
        color = palette.textMuted,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
      )
    }
  }
}

@Composable
private fun SarimNotificationBubble(
  run: SarimBubbleRun,
  stackIndex: Int,
  isPrimary: Boolean,
) {
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()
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

  val targetDepthScale = when (stackIndex) {
    0 -> 1f
    1 -> 0.96f
    else -> 0.92f
  }
  val targetDepthAlpha = when (stackIndex) {
    0 -> 1f
    1 -> 0.94f
    else -> 0.86f
  }
  val depthScale by animateFloatAsState(
    targetValue = targetDepthScale,
    animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
    label = "bubble_depth_scale",
  )
  val depthAlpha by animateFloatAsState(
    targetValue = targetDepthAlpha,
    animationSpec = tween(180),
    label = "bubble_depth_alpha",
  )
  val elevation by animateDpAsState(
    targetValue = when (stackIndex) {
      0 -> 12.dp
      1 -> 8.dp
      else -> 5.dp
    },
    animationSpec = tween(180),
    label = "bubble_elevation",
  )

  // Gentle breathing pulse around the circular icon orb.
  val pulseTransition = rememberInfiniteTransition(label = "bubble_orb_pulse")
  val orbPulse by pulseTransition.animateFloat(
    initialValue = 0.84f,
    targetValue = 1.0f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
      repeatMode = RepeatMode.Reverse,
    ),
    label = "bubble_orb_glow",
  )

  var dragAccum by remember(run.id) { mutableFloatStateOf(0f) }

  val glassRim = if (palette.isDark) Color.White.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.85f)
  val topColor = lerp(palette.surfaceElevated, Color.White, if (palette.isDark) 0.05f else 0.35f)
  val bottomColor = lerp(palette.surface, accent, if (palette.isDark) 0.09f else 0.06f)
  val bubbleShape = if (long) RoundedCornerShape(28.dp) else RoundedCornerShape(percent = 50)
  val specularColor = Color.White.copy(alpha = if (palette.isDark) 0.14f else 0.45f)
  val bokehPrimary = accent.copy(alpha = if (palette.isDark) 0.16f else 0.11f)
  val bokehSecondary = accent.copy(alpha = if (palette.isDark) 0.10f else 0.06f)

  Surface(
    modifier = Modifier
      .offset { IntOffset(run.dragOffsetX.value.roundToInt(), 0) }
      .graphicsLayer {
        val enterProgress = run.pop.value
        val exitProgress = run.exit.value
        val swipeFade = (1f - (abs(run.dragOffsetX.value) / 280f)).coerceIn(0.2f, 1f)
        val popScale = lerpFloat(0.68f, 1f, enterProgress)
        val exitScale = lerpFloat(1f, 0.84f, exitProgress)
        val enterDropDp = lerpFloat(-18f, 0f, enterProgress.coerceIn(0f, 1f))
        val exitLiftDp = lerpFloat(0f, -12f, exitProgress)
        alpha = enterProgress.coerceIn(0f, 1f) * (1f - exitProgress) * depthAlpha * swipeFade
        translationY = (enterDropDp + exitLiftDp) * density
        scaleX = popScale * exitScale * depthScale
        scaleY = popScale * exitScale * depthScale
      }
      .defaultMinSize(minWidth = 176.dp, minHeight = 48.dp)
      .widthIn(max = 368.dp)
      .semantics { liveRegion = LiveRegionMode.Polite }
      .let { base -> if (isPrimary) base.testTag("sarim_snackbar") else base }
      .pointerInput(run.id) {
        detectHorizontalDragGestures(
          onDragStart = {
            if (!run.leaving) dragAccum = run.dragOffsetX.value
          },
          onHorizontalDrag = { _, dragAmount ->
            if (run.leaving) return@detectHorizontalDragGestures
            dragAccum += dragAmount
            scope.launch { run.dragOffsetX.snapTo(dragAccum) }
          },
          onDragEnd = {
            if (run.leaving) return@detectHorizontalDragGestures
            if (abs(dragAccum) > 96f) {
              val target = if (dragAccum > 0f) 420f else -420f
              scope.launch {
                run.dragOffsetX.animateTo(target, tween(160, easing = FastOutLinearInEasing))
              }
              run.dismissed.complete(Unit)
            } else {
              scope.launch {
                run.dragOffsetX.animateTo(
                  0f,
                  spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
                )
              }
            }
          },
          onDragCancel = {
            if (run.leaving) return@detectHorizontalDragGestures
            scope.launch {
              run.dragOffsetX.animateTo(0f, spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium))
            }
          },
        )
      }
      .clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
      ) { if (!run.leaving) run.dismissed.complete(Unit) },
    shape = bubbleShape,
    color = palette.surfaceElevated,
    border = BorderStroke(1.dp, lerp(glassRim, accent, 0.34f)),
    shadowElevation = elevation,
  ) {
    Box(
      modifier = Modifier
        .background(Brush.verticalGradient(listOf(topColor, bottomColor)))
        .drawBehind {
          // Soft top specular glass sheen
          drawRect(
            brush = Brush.verticalGradient(
              colors = listOf(specularColor, Color.Transparent),
              startY = 0f,
              endY = size.height * 0.48f,
            ),
          )
          // Translucent floating micro-bubbles (bokeh) inside the glass pill
          drawCircle(
            brush = Brush.radialGradient(
              colors = listOf(bokehPrimary, Color.Transparent),
              center = Offset(size.width * 0.86f, size.height * 0.22f),
              radius = size.height * 0.95f,
            ),
            radius = size.height * 0.95f,
            center = Offset(size.width * 0.86f, size.height * 0.22f),
          )
          drawCircle(
            brush = Brush.radialGradient(
              colors = listOf(bokehSecondary, Color.Transparent),
              center = Offset(size.width * 0.24f, size.height * 0.92f),
              radius = size.height * 0.72f,
            ),
            radius = size.height * 0.72f,
            center = Offset(size.width * 0.24f, size.height * 0.92f),
          )
        },
    ) {
      Row(
        modifier = Modifier.padding(start = 8.dp, top = 6.dp, bottom = 6.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        // Floating circular icon orb with breathing glow and radial countdown ring.
        Box(
          modifier = Modifier.size(36.dp),
          contentAlignment = Alignment.Center,
        ) {
          Canvas(modifier = Modifier.size(36.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            // Soft outer halo pulse
            drawCircle(
              color = accent.copy(alpha = if (palette.isDark) 0.14f else 0.10f),
              radius = (size.minDimension / 2f) * orbPulse,
              center = center,
            )
            // Subtle full ring track
            val strokePx = 2.2.dp.toPx()
            val inset = strokePx / 2f + 1.dp.toPx()
            val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
            val topLeft = Offset(inset, inset)
            drawArc(
              color = accent.copy(alpha = 0.20f),
              startAngle = -90f,
              sweepAngle = 360f,
              useCenter = false,
              topLeft = topLeft,
              size = arcSize,
              style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            // Draining countdown progress arc
            drawArc(
              color = accent,
              startAngle = -90f,
              sweepAngle = 360f * run.progress.value.coerceIn(0f, 1f),
              useCenter = false,
              topLeft = topLeft,
              size = arcSize,
              style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            // Glossy orb fill
            val innerR = (size.minDimension / 2f) - 4.5.dp.toPx()
            drawCircle(
              brush = Brush.radialGradient(
                colors = listOf(
                  lerp(accent, Color.White, if (palette.isDark) 0.28f else 0.45f).copy(alpha = 0.32f),
                  accent.copy(alpha = 0.16f),
                ),
                center = Offset(center.x - innerR * 0.35f, center.y - innerR * 0.35f),
                radius = innerR * 1.45f,
              ),
              radius = innerR,
              center = center,
            )
            // Tiny bubble specular highlight dot
            drawCircle(
              color = Color.White.copy(alpha = if (palette.isDark) 0.55f else 0.80f),
              radius = 2.dp.toPx(),
              center = Offset(center.x - innerR * 0.42f, center.y - innerR * 0.42f),
            )
          }
          Icon(
            imageVector = icon,
            contentDescription = label,
            tint = accent,
            modifier = Modifier.size(16.dp),
          )
        }

        Column(
          modifier = Modifier
            .weight(1f, fill = false)
            .let { if (long) it.widthIn(max = 260.dp) else it }
            .padding(vertical = 2.dp),
          verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
          Text(
            text = label.uppercase(),
            color = accent,
            fontSize = 9.5.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.7.sp,
            maxLines = 1,
          )
          Text(
            text = message,
            color = palette.textPrimary,
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.1.sp,
            maxLines = if (long) 3 else 1,
            overflow = TextOverflow.Ellipsis,
          )
        }

        // Dedicated 48dp accessible close button with compact visual bubble dot.
        IconButton(
          onClick = { if (!run.leaving) run.dismissed.complete(Unit) },
        ) {
          Box(
            modifier = Modifier
              .size(22.dp)
              .clip(CircleShape)
              .background(
                if (palette.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f),
              ),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = SolarIcons.Close,
              contentDescription = "Dismiss notification",
              tint = palette.textMuted,
              modifier = Modifier.size(12.dp),
            )
          }
        }
      }
    }
  }
}
