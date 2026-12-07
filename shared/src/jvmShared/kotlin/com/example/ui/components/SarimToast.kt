package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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

/**
 * Top-centre toast stack: one pill at a time, sliding down from the status bar, like the web app.
 * Show messages with [SnackbarHostState.showSnackbar] using SnackbarDuration.Indefinite and dismiss after
 * [SarimToastLogic.durationMs] (see AppShell), so the progress line and the dismissal use the same clock.
 */
@Composable
fun SarimToastHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
  SnackbarHost(
    hostState = hostState,
    modifier = modifier.statusBarsPadding().padding(top = 4.dp, start = 14.dp, end = 14.dp),
  ) { data ->
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) { SarimToast(data) }
  }
}

@Composable
private fun SarimToast(data: SnackbarData) {
  val palette = LocalSarimPalette.current
  val message = data.visuals.message
  val type = remember(message) { SarimToastLogic.classify(message) }
  val long = remember(message) { SarimToastLogic.isLong(message) }
  val accent: Color = when (type) {
    SarimToastType.Success -> palette.green
    SarimToastType.Warning -> palette.amber
    SarimToastType.Error -> palette.red
    SarimToastType.Info -> palette.cyan
  }
  val icon = when (type) {
    SarimToastType.Success -> Icons.Outlined.CheckCircle
    SarimToastType.Warning -> Icons.Outlined.WarningAmber
    SarimToastType.Error -> Icons.Outlined.ErrorOutline
    SarimToastType.Info -> Icons.Outlined.Info
  }
  val label = when (type) {
    SarimToastType.Success -> "Done"
    SarimToastType.Warning -> "Notice"
    SarimToastType.Error -> "Error"
    SarimToastType.Info -> "Updated"
  }

  // Slide down with a small overshoot (web: toastSlideDown 0.38s), then the line below the text runs out.
  val enter = remember(data) { Animatable(0f) }
  val remaining = remember(data) { Animatable(1f) }
  val durationMs = remember(message, type) { SarimToastLogic.durationMs(message, type).toInt() }
  LaunchedEffect(data) { enter.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 380f)) }
  LaunchedEffect(data) { remaining.animateTo(0f, tween(durationMs, easing = LinearEasing)) }

  val glass = if (palette.isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
  val top = palette.surfaceElevated
  val bottom = lerp(palette.surface, palette.cyan, 0.04f)
  val glow = palette.cyan.copy(alpha = if (palette.isDark) 0.12f else 0.08f)
  val pill = RoundedCornerShape(percent = 50)

  Surface(
    modifier = Modifier
      .graphicsLayer {
        val e = enter.value
        translationY = -(1f - e) * 22.dp.toPx()
        val s = 0.88f + 0.12f * e
        scaleX = s
        scaleY = s
        alpha = e.coerceIn(0f, 1f)
      }
      .defaultMinSize(minWidth = 150.dp)
      .widthIn(max = 340.dp)
      .semantics { liveRegion = LiveRegionMode.Polite }
      .testTag("sarim_snackbar")
      .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { data.dismiss() },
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
        data.visuals.actionLabel?.let { actionLabel ->
          TextButton(onClick = { data.performAction() }, modifier = Modifier.defaultMinSize(minHeight = 32.dp)) {
            Text(actionLabel, color = accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
          }
        }
      }
      Box(
        modifier = Modifier
          .align(Alignment.BottomStart)
          .fillMaxWidth(remaining.value)
          .height(2.dp)
          .background(accent.copy(alpha = 0.5f)),
      )
    }
  }
}
