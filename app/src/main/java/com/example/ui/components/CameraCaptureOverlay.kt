package com.example.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.theme.LocalSarimPalette
import kotlinx.coroutines.delay
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Port of web `#photo-capture-modal` (`modules/utilities-core.js`):
 * In-app CameraX capture overlay with 3x3 grid toggle, tap-to-focus reticle,
 * zoom pills + pinch-to-zoom + double-tap 2x toggle, flashlight/torch toggle,
 * front/back camera flip, and gallery shortcut.
 */
@Composable
fun CameraCaptureOverlay(
  onCaptured: (String) -> Unit,
  onGalleryPicked: (List<String>) -> Unit,
  onDismiss: () -> Unit,
  onError: (String) -> Unit,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val palette = LocalSarimPalette.current
  val onExternalLaunch = LocalExternalLaunchGuard.current

  var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
  var gridEnabled by remember { mutableStateOf(true) }
  var torchEnabled by remember { mutableStateOf(false) }
  var hasFlash by remember { mutableStateOf(false) }
  var minZoom by remember { mutableFloatStateOf(1f) }
  var maxZoom by remember { mutableFloatStateOf(4f) }
  var zoomRatio by remember { mutableFloatStateOf(1f) }
  var isCapturing by remember { mutableStateOf(false) }
  var focusPoint by remember { mutableStateOf<Offset?>(null) }

  var boundCamera by remember { mutableStateOf<Camera?>(null) }
  var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
  var previewView by remember { mutableStateOf<PreviewView?>(null) }

  val galleryLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 6),
  ) { uris ->
    if (uris.isNotEmpty()) {
      onGalleryPicked(uris.map { it.toString() })
      onDismiss()
    }
  }

  LaunchedEffect(focusPoint) {
    if (focusPoint != null) {
      delay(1100L)
      focusPoint = null
    }
  }

  fun bindCamera(pv: PreviewView, facing: Int) {
    val providerFuture = ProcessCameraProvider.getInstance(context)
    providerFuture.addListener(
      {
        runCatching {
          val provider = providerFuture.get()
          val preview = Preview.Builder().build().also {
            it.surfaceProvider = pv.surfaceProvider
          }
          val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
          val selector = CameraSelector.Builder().requireLensFacing(facing).build()
          provider.unbindAll()
          val cam = provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
          boundCamera = cam
          imageCapture = capture
          hasFlash = cam.cameraInfo.hasFlashUnit()
          torchEnabled = false
          val zs = cam.cameraInfo.zoomState.value
          minZoom = zs?.minZoomRatio ?: 1f
          maxZoom = (zs?.maxZoomRatio ?: 4f).coerceAtLeast(minZoom)
          zoomRatio = 1f.coerceIn(minZoom, maxZoom)
          cam.cameraControl.setZoomRatio(zoomRatio)
        }.onFailure { err ->
          onError(err.localizedMessage ?: "Camera initialization failed")
          onDismiss()
        }
      },
      ContextCompat.getMainExecutor(context),
    )
  }

  LaunchedEffect(previewView, lensFacing) {
    val pv = previewView ?: return@LaunchedEffect
    bindCamera(pv, lensFacing)
  }

  fun setZoom(target: Float) {
    val clamped = target.coerceIn(minZoom, maxZoom)
    zoomRatio = clamped
    boundCamera?.cameraControl?.setZoomRatio(clamped)
  }

  val zoomPresets = remember(minZoom, maxZoom) {
    listOf(1f, 2f, 3f).filter { it in minZoom..maxZoom }.ifEmpty { listOf(minZoom) }
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
  ) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .background(Color.Black),
    ) {
      AndroidView(
        factory = { ctx ->
          PreviewView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.MATCH_PARENT,
            )
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            previewView = this
          }
        },
        modifier = Modifier
          .fillMaxSize()
          .pointerInput(boundCamera, maxZoom, minZoom) {
            detectTransformGestures { _, _, zoom, _ ->
              if (zoom != 1f) {
                setZoom(zoomRatio * zoom)
              }
            }
          }
          .pointerInput(boundCamera, previewView) {
            detectTapGestures(
              onTap = { tapOffset ->
                focusPoint = tapOffset
                val pv = previewView ?: return@detectTapGestures
                val cam = boundCamera ?: return@detectTapGestures
                val point = pv.meteringPointFactory.createPoint(tapOffset.x, tapOffset.y)
                val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                  .setAutoCancelDuration(3, TimeUnit.SECONDS)
                  .build()
                cam.cameraControl.startFocusAndMetering(action)
              },
              onDoubleTap = {
                val next = if (zoomRatio < 1.6f && maxZoom >= 2f) 2f else minZoom
                setZoom(next)
              },
            )
          },
      )

      // Optional 3x3 Rule-of-Thirds Grid
      if (gridEnabled) {
        Canvas(modifier = Modifier.fillMaxSize()) {
          val lineColor = Color.White.copy(alpha = 0.28f)
          val w3 = size.width / 3f
          val h3 = size.height / 3f
          drawLine(lineColor, Offset(w3, 0f), Offset(w3, size.height), strokeWidth = 1.dp.toPx())
          drawLine(lineColor, Offset(w3 * 2f, 0f), Offset(w3 * 2f, size.height), strokeWidth = 1.dp.toPx())
          drawLine(lineColor, Offset(0f, h3), Offset(size.width, h3), strokeWidth = 1.dp.toPx())
          drawLine(lineColor, Offset(0f, h3 * 2f), Offset(size.width, h3 * 2f), strokeWidth = 1.dp.toPx())
        }
      }

      // Tap-to-focus Reticle
      AnimatedVisibility(
        visible = focusPoint != null,
        enter = fadeIn(),
        exit = fadeOut(),
      ) {
        focusPoint?.let { pt ->
          Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
              color = palette.green,
              radius = 30.dp.toPx(),
              center = pt,
              style = Stroke(width = 2.dp.toPx()),
            )
            drawCircle(
              color = Color.White.copy(alpha = 0.85f),
              radius = 4.dp.toPx(),
              center = pt,
            )
          }
        }
      }

      // Top Controls Bar
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .statusBarsPadding()
          .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          IconButton(
            onClick = { gridEnabled = !gridEnabled },
            modifier = Modifier
              .size(48.dp)
              .background(Color.Black.copy(alpha = 0.55f), CircleShape)
              .testTag("camera_grid_toggle"),
          ) {
            Icon(
              if (gridEnabled) Icons.Rounded.GridOn else Icons.Rounded.GridOff,
              contentDescription = "Toggle camera grid",
              tint = if (gridEnabled) palette.green else Color.White,
            )
          }
          if (hasFlash && lensFacing == CameraSelector.LENS_FACING_BACK) {
            IconButton(
              onClick = {
                val next = !torchEnabled
                torchEnabled = next
                boundCamera?.cameraControl?.enableTorch(next)
              },
              modifier = Modifier
                .size(48.dp)
                .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                .testTag("camera_torch_toggle"),
            ) {
              Icon(
                if (torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                contentDescription = "Toggle flashlight",
                tint = if (torchEnabled) palette.amber else Color.White,
              )
            }
          }
        }

        IconButton(
          onClick = onDismiss,
          modifier = Modifier
            .size(48.dp)
            .background(Color.Black.copy(alpha = 0.55f), CircleShape)
            .testTag("camera_close_btn"),
        ) {
          Icon(Icons.Rounded.Close, contentDescription = "Close camera", tint = Color.White)
        }
      }

      // Bottom Zoom Pills + Shutter Controls
      Column(
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .fillMaxWidth()
          .navigationBarsPadding()
          .padding(horizontal = 20.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        // Zoom preset pills
        Row(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
          zoomPresets.forEach { preset ->
            val selected = kotlin.math.abs(zoomRatio - preset) < 0.25f
            Surface(
              shape = CircleShape,
              color = if (selected) palette.green else Color.White.copy(alpha = 0.14f),
              modifier = Modifier
                .defaultMinSize(minWidth = 40.dp, minHeight = 34.dp)
                .clip(CircleShape)
                .clickable { setZoom(preset) },
            ) {
              Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                Text(
                  "${preset.toInt()}×",
                  color = if (selected) Color.Black else Color.White,
                  fontSize = 12.sp,
                  fontWeight = FontWeight.Bold,
                )
              }
            }
          }
          if (zoomPresets.none { kotlin.math.abs(zoomRatio - it) < 0.25f }) {
            Text(
              "${String.format(java.util.Locale.US, "%.1f", zoomRatio)}×",
              color = palette.green,
              fontSize = 12.sp,
              fontWeight = FontWeight.Bold,
              modifier = Modifier.padding(horizontal = 6.dp),
            )
          }
        }

        // Gallery + Shutter + Switch Camera
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceEvenly,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(
            onClick = {
              onExternalLaunch()
              galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            modifier = Modifier
              .size(52.dp)
              .background(Color.Black.copy(alpha = 0.55f), CircleShape)
              .testTag("camera_gallery_btn"),
          ) {
            Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Pick from gallery", tint = Color.White)
          }

          // Shutter Button
          Box(
            modifier = Modifier
              .size(76.dp)
              .clip(CircleShape)
              .border(BorderStroke(3.dp, Color.White), CircleShape)
              .padding(6.dp)
              .clip(CircleShape)
              .background(if (isCapturing) Color.Gray else Color.White)
              .testTag("camera_shutter_btn")
              .clickable(enabled = !isCapturing) {
                val cap = imageCapture ?: return@clickable
                isCapturing = true
                val dir = File(context.cacheDir, "photos").apply { mkdirs() }
                val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
                val opts = ImageCapture.OutputFileOptions.Builder(file).build()
                cap.takePicture(
                  opts,
                  ContextCompat.getMainExecutor(context),
                  object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                      isCapturing = false
                      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                      onCaptured(uri.toString())
                      onDismiss()
                    }

                    override fun onError(exception: ImageCaptureException) {
                      isCapturing = false
                      onError(exception.localizedMessage ?: "Failed to capture photo")
                    }
                  },
                )
              },
          )

          IconButton(
            onClick = {
              lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
              } else {
                CameraSelector.LENS_FACING_BACK
              }
            },
            modifier = Modifier
              .size(52.dp)
              .background(Color.Black.copy(alpha = 0.55f), CircleShape)
              .testTag("camera_flip_btn"),
          ) {
            Icon(Icons.Rounded.Cameraswitch, contentDescription = "Flip camera", tint = Color.White)
          }
        }
      }
    }
  }
}

fun hasCameraPermission(context: Context): Boolean =
  ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
