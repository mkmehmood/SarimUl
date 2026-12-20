package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

/** Shared timings so every screen, dialog and overlay opens and closes with the same soft fade. */
object SarimFade {
  /** How long something takes to fade in. */
  const val IN_MS = 200

  /** How long something takes to fade out. */
  const val OUT_MS = 110

  /** The incoming screen waits this long so it fades in as the outgoing one is already leaving (a fade-through). */
  const val IN_DELAY_MS = 70
}

/**
 * Fades the content in from transparent when it first appears. The alpha is read in the draw phase only, so the
 * animation repaints the content instead of recomposing it. Used by dialogs and full-screen overlays, whose own
 * window handles the way out.
 */
@Composable
fun Modifier.sarimFadeIn(durationMillis: Int = SarimFade.IN_MS): Modifier {
  val alpha = remember { Animatable(0f) }
  LaunchedEffect(Unit) { alpha.animateTo(1f, tween(durationMillis)) }
  return this.graphicsLayer { this.alpha = alpha.value }
}
