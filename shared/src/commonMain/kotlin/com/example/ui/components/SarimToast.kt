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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp as lerpFloat
import com.example.platform.epochMillis
import com.example.ui.theme.LocalSarimPalette
import com.example.ui.theme.TabularNumberStyle
import com.example.ui.theme.contrastInkOn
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

private const val MAX_VISIBLE_BUBBLES = 3

/**
 * Folder-tabbed card silhouette matching the layered notification concept:
 * left shoulder rises higher, curves down smoothly via an S-curve onto the lower
 * right shoulder where the bright accent time tab peeks out from behind.
 */
private class TabbedNotificationShape(
  private val cornerRadius: Dp = 24.dp,
  private val tabDrop: Dp = 20.dp,
  private val shoulderFraction: Float = 0.56f,
  private val curveSpan: Dp = 30.dp,
) : Shape {
  override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
    val w = size.width
    val h = size.height
    val r = with(density) { cornerRadius.toPx() }.coerceAtMost(minOf(w, h) * 0.45f)
    val drop = with(density) { tabDrop.toPx() }.coerceAtMost(h * 0.35f)
    val curveW = with(density) { curveSpan.toPx() }
    val splitX = (w * shoulderFraction).coerceIn(r + 12f, w - r - curveW)
    val path = Path().apply {
      moveTo(0f, r)
      arcTo(Rect(0f, 0f, 2f * r, 2f * r), 180f, 90f, false)
      lineTo(splitX, 0f)
      cubicTo(
        splitX + curveW * 0.55f, 0f,
        splitX + curveW * 0.45f, drop,
        splitX + curveW, drop,
      )
      lineTo(w - r, drop)
      arcTo(Rect(w - 2f * r, drop, w, drop + 2f * r), 270f, 90f, false)
      lineTo(w, h - r)
      arcTo(Rect(w - 2f * r, h - 2f * r, w, h), 0f, 90f, false)
      lineTo(r, h)
      arcTo(Rect(0f, h - 2f * r, 2f * r, h), 90f, 90f, false)
      close()
    }
    return Outline.Generic(path)
  }
}

/** One notification card: identity, animation clocks and the dismissal trigger. */
private class SarimBubbleRun(
  val id: Long,
  val message: String,
  val type: SarimToastType,
  val durationMs: Long,
  val timestampMs: Long,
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
 * Layered tabbed top notification cards:
 * - dark folder-tab shell with status badge on the raised left shoulder and a bright accent time tab peeking on the right,
 * - elevated inset message card with tone icon tile, eyebrow status label, checkmark pill, and crisp message text,
 * - glowing progress scrubber track with a thumb dot draining smoothly over the display duration,
 * - tap, dismiss button, swipe sideways, or swipe up to dismiss.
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
      timestampMs = epochMillis(),
    )
    visible.add(0, run)
    hostScope.launch {
      coroutineScope {
        val enterJob = launch {
          run.enter.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow))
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
      verticalArrangement = Arrangement.spacedBy(10.dp),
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
    color = if (palette.isDark) lerp(palette.background, palette.surfaceElevated, 0.72f) else palette.surfaceElevated,
    border = BorderStroke(1.dp, palette.textPrimary.copy(alpha = 0.12f)),
    shadowElevation = 6.dp,
    modifier = Modifier
      .minimumInteractiveComponentSize()
      .clip(RoundedCornerShape(percent = 50))
      .clickable(onClick = onClearAll),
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
  val statusTitle = when (run.type) {
    SarimToastType.Success -> "Done"
    SarimToastType.Warning -> "Notice"
    SarimToastType.Error -> "Error"
    SarimToastType.Info -> "Updated"
  }
  val eyebrow = when (run.type) {
    SarimToastType.Success -> "COMPLETED"
    SarimToastType.Warning -> "ATTENTION"
    SarimToastType.Error -> "ACTION FAILED"
    SarimToastType.Info -> "SYNC & UPDATE"
  }

  val shellTopColor = if (palette.isDark) lerp(Color(0xFF0E110F), palette.surface, 0.35f) else palette.surface
  val shellBottomColor = if (palette.isDark) lerp(Color(0xFF0B0D0C), palette.background, 0.35f) else lerp(palette.surface, palette.surfaceElevated, 0.55f)
  val insetCardTop = if (palette.isDark) Color(0xFF1E2220) else Color(0xFFFFFEFB)
  val insetCardBottom = if (palette.isDark) Color(0xFF141716) else palette.surface
  val shellShape = remember { TabbedNotificationShape(cornerRadius = 24.dp, tabDrop = 22.dp, shoulderFraction = 0.50f, curveSpan = 34.dp) }

  val timeLabel = remember(run.timestampMs) {
    val raw = SarimFormat.formatTime(run.timestampMs).trim().removePrefix("0")
    val split = raw.split(" ")
    val clock = split.firstOrNull().orEmpty()
    val period = split.getOrNull(1).orEmpty()
    buildAnnotatedString {
      withStyle(SpanStyle(fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold)) {
        append(clock)
      }
      if (period.isNotEmpty()) {
        withStyle(SpanStyle(fontSize = 8.5.sp, fontWeight = FontWeight.Bold, baselineShift = BaselineShift(0.28f))) {
          append(period)
        }
      }
    }
  }

  val totalSec = remember(run.durationMs) { (run.durationMs / 1000L).coerceAtLeast(1L) }
  val remainingFraction = run.progress.value.coerceIn(0f, 1f)
  val elapsedFraction = 1f - remainingFraction
  val elapsedSec = ((elapsedFraction * run.durationMs) / 1000f).roundToInt().coerceIn(0, totalSec.toInt())

  fun dismissNow() {
    if (!run.leaving) run.dismissed.complete(Unit)
  }

  fun springBack() {
    scope.launch { run.dragX.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium)) }
    scope.launch { run.dragY.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium)) }
  }

  Box(
    modifier = Modifier
      .fillMaxWidth()
      .widthIn(max = 410.dp)
      .offset { IntOffset(run.dragX.value.roundToInt(), run.dragY.value.roundToInt()) }
      .graphicsLayer {
        val e = run.enter.value.coerceIn(0f, 1f)
        val x = run.exit.value
        val swipe = 1f - (abs(run.dragX.value) / 320f + abs(run.dragY.value) / 160f).coerceIn(0f, 0.8f)
        alpha = e * (1f - x) * swipe
        translationY = (lerpFloat(-32f, 0f, e) + lerpFloat(0f, -18f, x)) * density
        val s = lerpFloat(0.95f, 1f, e) * lerpFloat(1f, 0.96f, x)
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
              scope.launch {
                run.dragX.animateTo(if (run.dragX.value >= 0f) 420f else -420f, tween(160, easing = FastOutLinearInEasing))
              }
              dismissNow()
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
      ) { dismissNow() },
  ) {
    // 1. Vibrant accent time tab peeking from behind the top-right curve of the dark folder shell.
    Box(
      modifier = Modifier
        .align(Alignment.TopEnd)
        .padding(top = 6.dp, end = 6.dp)
        .fillMaxWidth(0.56f)
        .height(48.dp)
        .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 22.dp, bottomEnd = 10.dp))
        .background(
          Brush.horizontalGradient(
            colors = listOf(lerp(accent, Color.White, 0.14f), accent),
          ),
        )
        .padding(end = 16.dp, top = 7.dp),
      contentAlignment = Alignment.TopEnd,
    ) {
      Text(
        text = timeLabel,
        color = contrastInkOn(accent),
        maxLines = 1,
      )
    }

    // 2. Main folder-tabbed body shell.
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .shadow(
          elevation = 16.dp,
          shape = shellShape,
          ambientColor = Color.Black.copy(alpha = if (palette.isDark) 0.65f else 0.20f),
          spotColor = accent.copy(alpha = if (palette.isDark) 0.24f else 0.12f),
        )
        .clip(shellShape)
        .background(Brush.verticalGradient(listOf(shellTopColor, shellBottomColor)))
        .border(1.dp, palette.textPrimary.copy(alpha = if (palette.isDark) 0.10f else 0.08f), shellShape),
    ) {
      // Raised top-left shoulder header (mirrors the bold app mark + title in the reference).
      Row(
        modifier = Modifier
          .fillMaxWidth(0.56f)
          .padding(start = 16.dp, top = 11.dp, bottom = 8.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Box(
          modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(accent),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = icon,
            contentDescription = statusTitle,
            tint = contrastInkOn(accent),
            modifier = Modifier.size(13.dp),
          )
        }
        Text(
          text = statusTitle,
          color = accent,
          fontSize = 14.5.sp,
          fontWeight = FontWeight.ExtraBold,
          letterSpacing = (-0.2).sp,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }

      // Elevated inset card spanning edge-to-edge under the curved header shoulder.
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 4.dp)
          .shadow(
            elevation = 10.dp,
            shape = RoundedCornerShape(18.dp),
            ambientColor = Color.Black.copy(alpha = 0.55f),
            spotColor = Color.Black.copy(alpha = 0.45f),
          )
          .clip(RoundedCornerShape(18.dp))
          .background(Brush.verticalGradient(listOf(insetCardTop, insetCardBottom)))
          .border(
            width = 1.dp,
            brush = Brush.verticalGradient(
              listOf(
                palette.textPrimary.copy(alpha = if (palette.isDark) 0.22f else 0.16f),
                palette.textPrimary.copy(alpha = 0.05f),
              ),
            ),
            shape = RoundedCornerShape(18.dp),
          )
          .padding(horizontal = 12.dp, vertical = 11.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          // Square rounded media/status tile.
          Box(
            modifier = Modifier
              .size(44.dp)
              .clip(RoundedCornerShape(12.dp))
              .background(
                Brush.radialGradient(
                  colors = listOf(accent.copy(alpha = 0.28f), accent.copy(alpha = 0.08f)),
                ),
              )
              .border(1.dp, accent.copy(alpha = 0.28f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = icon,
              contentDescription = null,
              tint = accent,
              modifier = Modifier.size(22.dp),
            )
          }

          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
              ) {
                Box(
                  modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(accent),
                )
                Text(
                  text = eyebrow,
                  color = palette.textPrimary.copy(alpha = 0.90f),
                  fontSize = 10.sp,
                  fontWeight = FontWeight.Bold,
                  letterSpacing = 0.85.sp,
                  maxLines = 1,
                )
              }
              Box(
                modifier = Modifier
                  .size(16.dp)
                  .clip(CircleShape)
                  .background(accent),
                contentAlignment = Alignment.Center,
              ) {
                Icon(
                  imageVector = SolarIcons.Check,
                  contentDescription = null,
                  tint = contrastInkOn(accent),
                  modifier = Modifier.size(10.dp),
                )
              }
            }
            Text(
              text = run.message,
              color = palette.textPrimary,
              fontSize = 13.5.sp,
              lineHeight = 18.sp,
              fontWeight = FontWeight.SemiBold,
              maxLines = 3,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }

      // Bottom scrubber track + elapsed/total timestamps + centered accent dismiss button.
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(10.dp)) {
          val trackY = size.height / 2f
          val trackH = 3.dp.toPx()
          val thumbR = 4.dp.toPx()
          drawRoundRect(
            color = palette.textPrimary.copy(alpha = 0.16f),
            topLeft = Offset(0f, trackY - trackH / 2f),
            size = Size(size.width, trackH),
            cornerRadius = CornerRadius(trackH, trackH),
          )
          val fillW = (size.width * elapsedFraction.coerceIn(0f, 1f))
          if (fillW > 0f) {
            drawRoundRect(
              color = accent,
              topLeft = Offset(0f, trackY - trackH / 2f),
              size = Size(fillW, trackH),
              cornerRadius = CornerRadius(trackH, trackH),
            )
          }
          val cx = fillW.coerceIn(thumbR, (size.width - thumbR).coerceAtLeast(thumbR))
          drawCircle(
            color = accent.copy(alpha = 0.28f),
            radius = thumbR * 1.65f,
            center = Offset(cx, trackY),
          )
          drawCircle(
            color = accent,
            radius = thumbR,
            center = Offset(cx, trackY),
          )
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = "0:${elapsedSec.toString().padStart(2, '0')}",
            color = palette.textMuted.copy(alpha = 0.72f),
            style = TabularNumberStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Medium),
          )

          // Tactile centered accent action pill (mirrors the center circular green control in the reference).
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Box(
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(28.dp)
                .clip(CircleShape)
                .background(accent)
                .clickable(
                  interactionSource = remember { MutableInteractionSource() },
                  indication = null,
                  onClickLabel = "Dismiss notification",
                ) { dismissNow() },
              contentAlignment = Alignment.Center,
            ) {
              Icon(
                imageVector = SolarIcons.Close,
                contentDescription = "Dismiss notification",
                tint = contrastInkOn(accent),
                modifier = Modifier.size(14.dp),
              )
            }
          }

          Text(
            text = "0:${totalSec.toString().padStart(2, '0')}",
            color = palette.textMuted.copy(alpha = 0.72f),
            style = TabularNumberStyle.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Medium),
          )
        }
      }
    }
  }
}
