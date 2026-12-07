package com.example.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.ui.theme.LocalSarimPalette
import com.example.util.AppLockGuard
import com.example.util.PhotoStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun createTempCameraUri(context: Context): Uri {
  val dir = File(context.cacheDir, "photos").apply { mkdirs() }
  val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
  return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}

@Composable
fun AndroidPhotoAttachmentBar(
  photoUris: List<String>,
  onAddUris: (List<String>) -> Unit,
  onClearAll: () -> Unit,
  onViewPhotos: (Int) -> Unit,
  modifier: Modifier = Modifier,
  onError: ((String) -> Unit)? = null,
  compact: Boolean = false,
) {
  val context = LocalContext.current
  val palette = LocalSarimPalette.current
  val photoScope = rememberCoroutineScope()
  var showInAppCamera by remember { mutableStateOf(false) }
  // Copy every attached photo into a permanent data URL so it stays readable after restart / cache clean.
  val addPhotos: (List<String>) -> Unit = { raw ->
    photoScope.launch {
      val saved = withContext(Dispatchers.IO) { raw.map { PhotoStore.toDataUrl(context, it) } }
      onAddUris(saved)
    }
  }
  fun reportError(msg: String) {
    if (onError != null) {
      onError(msg)
    } else {
      Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }
  }

  val galleryLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 6),
  ) { uris ->
    if (uris.isNotEmpty()) {
      addPhotos(uris.map { it.toString() })
    }
  }

  val launchGalleryRef = remember { mutableStateOf<() -> Unit>({}) }
  val cameraPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission(),
  ) { granted ->
    if (granted) {
      showInAppCamera = true
    } else {
      reportError("Camera permission denied. Opening your photo library instead.")
      launchGalleryRef.value()
    }
  }

  val launchGallery: () -> Unit = {
    runCatching {
      AppLockGuard.suppressFor()
      galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }.onFailure { err ->
      reportError(err.localizedMessage ?: "Photo picker unavailable on this device")
    }
  }

  launchGalleryRef.value = launchGallery
  val scheme = MaterialTheme.colorScheme
  val openCamera: () -> Unit = {
    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    if (granted) showInAppCamera = true else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
  }
  if (compact) {
    var menuOpen by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
      Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (photoUris.isNotEmpty()) lerp(scheme.surfaceContainerHigh, palette.green, 0.16f) else scheme.surfaceContainerHigh,
        modifier = Modifier
          .size(48.dp)
          .clip(RoundedCornerShape(16.dp))
          .testTag("photo_camera_btn")
          .clickable { if (photoUris.isEmpty()) openCamera() else menuOpen = true },
      ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
          Icon(Icons.Outlined.PhotoCamera, contentDescription = "Take photo", tint = palette.textPrimary, modifier = Modifier.size(22.dp))
          if (photoUris.isNotEmpty()) {
            Box(
              Modifier
                .align(Alignment.TopEnd)
                .padding(5.dp)
                .defaultMinSize(minWidth = 15.dp, minHeight = 15.dp)
                .clip(CircleShape)
                .background(palette.green),
              contentAlignment = Alignment.Center,
            ) {
              Text("${photoUris.size}", color = scheme.surface, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
          }
        }
      }
      DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
        DropdownMenuItem(text = { Text("Take photo") }, onClick = { menuOpen = false; openCamera() })
        DropdownMenuItem(text = { Text("Choose from gallery") }, onClick = { menuOpen = false; launchGallery() }, modifier = Modifier.testTag("photo_gallery_btn"))
        DropdownMenuItem(text = { Text("View photos") }, onClick = { menuOpen = false; onViewPhotos(0) }, modifier = Modifier.testTag("photo_view_btn"))
        DropdownMenuItem(text = { Text("Remove all", color = palette.red) }, onClick = { menuOpen = false; onClearAll() }, modifier = Modifier.testTag("photo_clear_btn"))
      }
    }
  } else Row(
    modifier = modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Surface(
      shape = RoundedCornerShape(20.dp),
      color = if (photoUris.isNotEmpty()) lerp(scheme.surfaceContainerHigh, palette.green, 0.16f) else scheme.surfaceContainerHigh,
      modifier = Modifier
        .defaultMinSize(minHeight = 48.dp)
        .clip(RoundedCornerShape(20.dp))
        .testTag("photo_camera_btn")
        .clickable {
          val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
          if (granted) {
            showInAppCamera = true
          } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
          }
        },
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Box {
          Icon(Icons.Outlined.PhotoCamera, contentDescription = "Take photo", tint = palette.textPrimary, modifier = Modifier.size(20.dp))
          if (photoUris.isNotEmpty()) {
            Box(
              Modifier
                .size(8.dp)
                .align(Alignment.TopEnd)
                .clip(CircleShape)
                .background(palette.green),
            )
          }
        }
        Text(
          if (photoUris.isEmpty()) "Photo" else "${photoUris.size} Photo(s)",
          color = palette.textPrimary,
          fontSize = 12.5.sp,
          fontWeight = FontWeight.Medium,
        )
      }
    }

    if (photoUris.isNotEmpty()) {
      TextButton(
        onClick = { onViewPhotos(0) },
        modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("photo_view_btn"),
      ) {
        Text("View", color = palette.green, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
      }
      IconButton(onClick = onClearAll, modifier = Modifier.size(48.dp).testTag("photo_clear_btn")) {
        Icon(Icons.Outlined.Close, contentDescription = "Remove attached photos", tint = palette.red, modifier = Modifier.size(18.dp))
      }
    }
  }

  if (showInAppCamera) {
    InAppCameraOverlay(
      onDismiss = { showInAppCamera = false },
      onCaptured = { uriStr ->
        showInAppCamera = false
        addPhotos(listOf(uriStr))
      },
      onOpenGallery = launchGallery,
      onError = { msg ->
        showInAppCamera = false
        reportError(msg)
      },
    )
  }
}

/** Wires the Android photo picker / camera into the shared [PhotoAttachmentBar]. */
fun installSarimPhotoAttachments() {
  SarimPhotoAttachments.bar = { uris, onAdd, onClear, onView, modifier, onError, compact ->
    AndroidPhotoAttachmentBar(uris, onAdd, onClear, onView, modifier, onError, compact)
  }
}
