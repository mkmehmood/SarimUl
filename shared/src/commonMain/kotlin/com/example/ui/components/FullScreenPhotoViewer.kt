package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.theme.LocalSarimPalette
@Composable
fun FullScreenPhotoViewer(
  uris: List<String>,
  initialIndex: Int,
  onClose: () -> Unit,
) {
  if (LocalSarimAppLocked.current) return
  val renderer = LocalSarimPhotoRenderer.current
  val palette = LocalSarimPalette.current
  var currentIndex by remember(uris, initialIndex) {
    mutableIntStateOf(initialIndex.coerceIn(0, (uris.size - 1).coerceAtLeast(0)))
  }
  var scale by remember { mutableFloatStateOf(1f) }
  var offsetX by remember { mutableFloatStateOf(0f) }
  var offsetY by remember { mutableFloatStateOf(0f) }

  Dialog(
    onDismissRequest = onClose,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .background(Color.Black),
    ) {
      val currentUri = uris.getOrNull(currentIndex).orEmpty()
      val photoModel = if (currentUri.isNotBlank() && renderer != null) renderer.rememberModel(currentUri, 1600) else null
      val gestureMod = Modifier
        .fillMaxSize()
        .graphicsLayer(
          scaleX = scale,
          scaleY = scale,
          translationX = offsetX,
          translationY = offsetY,
        )
        .pointerInput(Unit) {
          detectTransformGestures { _, pan, zoom, _ ->
            scale = (scale * zoom).coerceIn(1f, 5f)
            if (scale > 1f) {
              offsetX += pan.x
              offsetY += pan.y
            } else {
              offsetX = 0f
              offsetY = 0f
            }
          }
        }
        .pointerInput(Unit) {
          detectTapGestures(
            onDoubleTap = {
              if (scale > 1.2f) {
                scale = 1f; offsetX = 0f; offsetY = 0f
              } else {
                scale = 2.5f
              }
            },
          )
        }

      if (photoModel != null && renderer != null) {
        renderer.Image(
          model = photoModel,
          contentDescription = "Full screen photo",
          modifier = gestureMod,
          contentScale = ContentScale.Fit,
        )
      } else {
        Box(modifier = gestureMod, contentAlignment = Alignment.Center) {
          Text(
            text = "Photo preview unavailable",
            color = palette.textMuted,
            fontSize = 14.sp,
          )
        }
      }

      // Top Controls
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .statusBarsPadding()
          .padding(16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Surface(
          shape = SarimShapes.Pill,
          color = Color.Transparent,
          modifier = Modifier.sarimDialogLook(Color.Black.copy(alpha = 0.65f), SarimShapes.Pill),
          contentColor = androidx.compose.material3.contentColorFor(Color.Black.copy(alpha = 0.65f)),
        ) {
          Text(
            "${com.example.platform.SarimNumberFormat.fixed(scale.toDouble(), 1)}x",
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
          )
        }
        IconButton(
          onClick = onClose,
          modifier = Modifier
            .size(48.dp)
            .background(Color.Black.copy(alpha = 0.65f), CircleShape),
        ) {
          Icon(SolarIcons.Close, contentDescription = "Close viewer", tint = Color.White)
        }
      }

      // Bottom Controls
      Column(
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .navigationBarsPadding()
          .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          FilledTonalButton(onClick = { scale = (scale - 0.5f).coerceAtLeast(1f) }) {
            Icon(SolarIcons.Remove, contentDescription = "Zoom out")
          }
          FilledTonalButton(onClick = { scale = 1f; offsetX = 0f; offsetY = 0f }) { Text("Fit") }
          FilledTonalButton(onClick = { scale = (scale + 0.5f).coerceAtMost(5f) }) {
            Icon(SolarIcons.Add, contentDescription = "Zoom in")
          }
        }
        if (uris.size > 1) {
          Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = { if (currentIndex > 0) currentIndex-- }, enabled = currentIndex > 0) {
              Text("Prev", color = Color.White)
            }
            Text("${currentIndex + 1} / ${uris.size}", color = Color.White, modifier = Modifier.align(Alignment.CenterVertically))
            TextButton(onClick = { if (currentIndex < uris.lastIndex) currentIndex++ }, enabled = currentIndex < uris.lastIndex) {
              Text("Next", color = Color.White)
            }
          }
        }
        Text(
          "Pinch to zoom · double-tap to zoom in or out",
          color = Color.White.copy(alpha = 0.65f),
          fontSize = 11.5.sp,
        )
      }
    }
  }
}
