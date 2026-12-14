package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalSarimPalette

@Composable
fun rememberSkeletonShimmerBrush(): Brush {
  val palette = LocalSarimPalette.current
  val transition = rememberInfiniteTransition(label = "skeleton_shimmer")
  val shift by transition.animateFloat(
    initialValue = -350f,
    targetValue = 950f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 1250, easing = FastOutSlowInEasing),
      repeatMode = RepeatMode.Restart,
    ),
    label = "skeleton_shift",
  )
  return Brush.linearGradient(
    colors = listOf(
      palette.surfaceElevated,
      palette.border.copy(alpha = 0.78f),
      palette.green.copy(alpha = 0.16f),
      palette.border.copy(alpha = 0.78f),
      palette.surfaceElevated,
    ),
    start = Offset(shift, 0f),
    end = Offset(shift + 320f, 180f),
  )
}

@Composable
fun ShimmerPlaceholder(
  modifier: Modifier = Modifier,
  shape: Shape = RoundedCornerShape(14.dp),
) {
  val brush = rememberSkeletonShimmerBrush()
  Box(
    modifier = modifier
      .clip(shape)
      .background(brush),
  )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SyncingSkeletonBanner(
  message: String,
  isSyncing: Boolean,
  modifier: Modifier = Modifier,
) {
  val palette = LocalSarimPalette.current
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(20.dp),
    color = palette.cyan.copy(alpha = 0.14f),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      LoadingIndicator(
        modifier = Modifier.size(28.dp),
        color = palette.cyan,
      )
      Text(
        text = if (isSyncing) message else "Loading workspace data...",
        color = palette.cyan,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.weight(1f),
      )
      SarimChip(text = if (isSyncing) "SYNCING" else "LOADING", color = palette.green)
    }
  }
}

@Composable
fun LedgerSkeletonContent(
  isSyncing: Boolean,
  modifier: Modifier = Modifier,
) {
  val palette = LocalSarimPalette.current
  Column(
    modifier = modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(SarimLayout.ScreenPadding)
      .testTag("ledger_skeleton_loader"),
    verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
  ) {
    SyncingSkeletonBanner(
      message = "Syncing daily ledger with Firestore...",
      isSyncing = isSyncing,
    )

    // Wide Summary Card Skeleton (combines hero + summary tiles without nested cards)
    SarimCard(tonalAccent = palette.green) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
      ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          ShimmerPlaceholder(Modifier.width(105.dp).height(12.dp))
          ShimmerPlaceholder(Modifier.width(185.dp).height(28.dp))
        }
        ShimmerPlaceholder(Modifier.size(44.dp), shape = RoundedCornerShape(12.dp))
      }
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(3) {
          Column(
            modifier = Modifier.weight(1f).padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            ShimmerPlaceholder(Modifier.width(46.dp).height(10.dp))
            ShimmerPlaceholder(Modifier.fillMaxWidth(0.85f).height(16.dp))
          }
        }
      }
      HorizontalDivider(color = androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(3) {
          Column(
            modifier = Modifier.weight(1f).padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            ShimmerPlaceholder(Modifier.width(64.dp).height(10.dp))
            ShimmerPlaceholder(Modifier.fillMaxWidth(0.9f).height(17.dp))
            ShimmerPlaceholder(Modifier.width(50.dp).height(10.dp))
          }
        }
      }
    }

    // Wide Entry & Records Card Skeleton
    SarimCard {
      ShimmerPlaceholder(Modifier.width(110.dp).height(18.dp))
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(3) {
          ShimmerPlaceholder(Modifier.weight(1f).height(44.dp), shape = RoundedCornerShape(50))
        }
      }
      ShimmerPlaceholder(Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(14.dp))
      ShimmerPlaceholder(Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(14.dp))
      ShimmerPlaceholder(Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(50))
      HorizontalDivider(color = androidx.compose.material3.MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
      ShimmerPlaceholder(Modifier.width(142.dp).height(17.dp))
      repeat(3) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          ShimmerPlaceholder(Modifier.width(110.dp).height(14.dp))
          ShimmerPlaceholder(Modifier.width(86.dp).height(14.dp))
        }
      }
    }

    Spacer(Modifier.height(24.dp))
  }
}

/**
 * Whole-app sync skeleton: sits on top of whatever screen is showing (the screen stays composed underneath,
 * so typed form input is never lost) while the workspace syncs. Very short syncs never flash it.
 */
@Composable
fun AppSyncSkeletonOverlay(
  syncing: Boolean,
  modifier: Modifier = Modifier,
) {
  var show by remember { mutableStateOf(false) }
  LaunchedEffect(syncing) {
    if (syncing) {
      delay(250)
      show = true
    } else {
      show = false
    }
  }
  AnimatedVisibility(
    visible = show,
    enter = fadeIn(tween(180)),
    exit = fadeOut(tween(220)),
    modifier = modifier,
  ) {
    val source = remember { MutableInteractionSource() }
    Column(
      modifier = Modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        // Swallow touches so nothing underneath is tapped while the skeleton is up.
        .clickable(interactionSource = source, indication = null, onClick = {})
        .verticalScroll(rememberScrollState())
        .padding(SarimLayout.ScreenPadding)
        .testTag("app_sync_skeleton"),
      verticalArrangement = Arrangement.spacedBy(SarimLayout.CardGap),
    ) {
      SyncingSkeletonBanner(message = "Syncing your workspace with Firestore...", isSyncing = true)
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(3) { ShimmerPlaceholder(Modifier.weight(1f).height(44.dp), shape = RoundedCornerShape(50)) }
      }
      SarimCard {
        ShimmerPlaceholder(Modifier.width(120.dp).height(18.dp))
        ShimmerPlaceholder(Modifier.fillMaxWidth().height(48.dp))
        ShimmerPlaceholder(Modifier.fillMaxWidth().height(48.dp))
        ShimmerPlaceholder(Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(50))
      }
      repeat(2) {
        SarimCard {
          ShimmerPlaceholder(Modifier.width(150.dp).height(17.dp))
          repeat(3) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
              ShimmerPlaceholder(Modifier.width(120.dp).height(14.dp))
              ShimmerPlaceholder(Modifier.width(80.dp).height(14.dp))
            }
          }
        }
      }
      Spacer(Modifier.height(24.dp))
    }
  }
}
