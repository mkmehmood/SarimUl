package com.example.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.SaleTransactionEntity
import com.example.ui.components.SarimPhotoAttachments
import com.example.ui.components.SarimPlatformUiHooks
import com.example.ui.theme.LocalSarimPalette
import com.example.util.SarimFormat
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.Base64
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Installs desktop file dialogs, image picker, backup persistence, and interactive route map. */
fun installDesktopPlatformUiHooks(home: File = File(System.getProperty("user.home"), ".sarim")) {
  SarimPhotoAttachments.bar = { photoUris, onAddUris, onClearAll, onViewPhotos, modifier, onError ->
    DesktopPhotoAttachmentBar(photoUris, onAddUris, onClearAll, onViewPhotos, modifier, onError)
  }

  SarimPlatformUiHooks.rememberLocationSaveRunner = { { after -> after() } }
  SarimPlatformUiHooks.rememberAddressLocator = { onResult ->
    { onResult(null, "GPS address lookup is available on mobile devices; enter address manually.") }
  }

  SarimPlatformUiHooks.repMapCard = { mappedPins, dayPinsCount, selectedDateEpoch, selectedPinId, hideMoney, onSelectPin ->
    DesktopRepRouteMapCard(mappedPins, dayPinsCount, selectedDateEpoch, selectedPinId, hideMoney, onSelectPin)
  }

  SarimPlatformUiHooks.rememberBackupFilePicker = { onPicked, onError ->
    val scope = rememberCoroutineScope()
    remember {
      {
        scope.launch {
          val picked = withContext(Dispatchers.IO) {
            runCatching {
              val dialog = FileDialog(null as Frame?, "Select Encrypted Backup (.gznd)", FileDialog.LOAD).apply {
                file = "*.gznd;*.gnzd"
                isVisible = true
              }
              val dir = dialog.directory
              val name = dialog.file
              if (dir != null && name != null) File(dir, name) else null
            }
          }
          picked.fold(
            onSuccess = { f ->
              if (f != null && f.exists()) {
                val bytes = withContext(Dispatchers.IO) { f.readBytes() }
                onPicked(f.name, bytes)
              }
            },
            onFailure = { err ->
              onError(err.message ?: "Unable to open desktop file dialog.")
            },
          )
        }
      }
    }
  }

  SarimPlatformUiHooks.rememberBackupSaver = { preferDownloads, onSaved, onError ->
    val scope = rememberCoroutineScope()
    remember(preferDownloads) {
      { name, bytes ->
        scope.launch {
          val result = withContext(Dispatchers.IO) {
            runCatching {
              val targetFile = if (preferDownloads) {
                File(home, "backups").apply { mkdirs() }.let { File(it, name) }
              } else {
                val dialog = FileDialog(null as Frame?, "Save Backup File", FileDialog.SAVE).apply {
                  file = name
                  isVisible = true
                }
                val dir = dialog.directory
                val pickedName = dialog.file
                if (dir != null && pickedName != null) {
                  File(dir, pickedName)
                } else {
                  return@runCatching null
                }
              }
              targetFile.writeBytes(bytes)
              targetFile.absolutePath
            }
          }
          result.fold(
            onSuccess = { path -> if (path != null) onSaved(path) },
            onFailure = { err -> onError(err.message ?: "Unable to save backup file.") },
          )
        }
      }
    }
  }

  SarimPlatformUiHooks.shareBackupBytes = { fileName, bytes, _ ->
    runCatching {
      val dir = File(home, "exports").apply { mkdirs() }
      val file = File(dir, fileName).apply { writeBytes(bytes) }
      runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
          Desktop.getDesktop().open(dir)
        }
      }
      "Exported to ${file.absolutePath}"
    }
  }

  SarimPlatformUiHooks.persistYearCloseBackup = { fileName, bytes ->
    withContext(Dispatchers.IO) {
      runCatching {
        val dir = File(home, "year_close_backups").apply { mkdirs() }
        val file = File(dir, fileName).apply { writeBytes(bytes) }
        file.absolutePath
      }
    }
  }

  SarimPlatformUiHooks.updateAccountPassword = { _, _, _, _, _, onInlineError ->
    onInlineError("Account password changes sync through Firebase Sign-In on Android.")
  }
}

@Composable
private fun DesktopPhotoAttachmentBar(
  photoUris: List<String>,
  onAddUris: (List<String>) -> Unit,
  onClearAll: () -> Unit,
  onViewPhotos: (Int) -> Unit,
  modifier: Modifier = Modifier,
  onError: ((String) -> Unit)? = null,
) {
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()
  val scheme = MaterialTheme.colorScheme
  Row(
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
          scope.launch {
            val encoded = withContext(Dispatchers.IO) {
              runCatching {
                val dialog = FileDialog(null as Frame?, "Choose Photo", FileDialog.LOAD).apply {
                  file = "*.jpg;*.jpeg;*.png;*.webp"
                  isVisible = true
                }
                val dir = dialog.directory ?: return@runCatching null
                val name = dialog.file ?: return@runCatching null
                val f = File(dir, name)
                val ext = f.extension.lowercase().let { if (it == "png" || it == "webp") it else "jpeg" }
                val b64 = Base64.getEncoder().encodeToString(f.readBytes())
                "data:image/$ext;base64,$b64"
              }
            }
            encoded.fold(
              onSuccess = { url -> if (!url.isNullOrBlank()) onAddUris(listOf(url)) },
              onFailure = { err -> onError?.invoke(err.message ?: "Unable to open file chooser") },
            )
          }
        },
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Choose photo", tint = palette.textPrimary, modifier = Modifier.size(20.dp))
        Text(
          if (photoUris.isEmpty()) "Choose Photo" else "${photoUris.size} Photo(s)",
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
        Icon(Icons.Rounded.Close, contentDescription = "Remove attached photos", tint = palette.red, modifier = Modifier.size(18.dp))
      }
    }
  }
}

@Composable
private fun DesktopRepRouteMapCard(
  mappedPins: List<SaleTransactionEntity>,
  dayPinsCount: Int,
  selectedDateEpoch: Long,
  selectedPinId: String?,
  hideMoney: Boolean,
  onSelectPin: (String?) -> Unit,
) {
  val palette = LocalSarimPalette.current
  var zoomScale by remember { mutableFloatStateOf(1f) }
  var panOffset by remember { mutableStateOf(Offset.Zero) }
  var showPopup by remember { mutableStateOf(false) }

  val bounds = remember(mappedPins) {
    if (mappedPins.isEmpty()) null
    else {
      val lats = mappedPins.mapNotNull { it.latitude }
      val lngs = mappedPins.mapNotNull { it.longitude }
      val minLat = lats.minOrNull() ?: 0.0
      val maxLat = lats.maxOrNull() ?: 0.0
      val minLng = lngs.minOrNull() ?: 0.0
      val maxLng = lngs.maxOrNull() ?: 0.0
      listOf(minLat, maxLat, minLng, maxLng)
    }
  }

  LaunchedEffect(mappedPins) {
    zoomScale = 1f
    panOffset = Offset.Zero
  }

  val selectedPin = remember(mappedPins, selectedPinId) {
    mappedPins.firstOrNull { it.id == selectedPinId } ?: mappedPins.lastOrNull()
  }

  Surface(
    shape = RoundedCornerShape(24.dp),
    color = lerp(MaterialTheme.colorScheme.surfaceContainerLowest, Color(0xFF0A2218), 0.90f),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(248.dp)
        .clip(RoundedCornerShape(24.dp))
        .clipToBounds(),
    ) {
      Canvas(
        modifier = Modifier
          .fillMaxSize()
          .pointerInput(Unit) {
            detectDragGestures { change, dragAmount ->
              change.consume()
              panOffset += dragAmount
            }
          }
          .pointerInput(mappedPins, bounds, zoomScale, panOffset) {
            detectTapGestures { tap ->
              val b = bounds ?: return@detectTapGestures
              val w = size.width.toFloat()
              val h = size.height.toFloat()
              val minLat = b[0]; val maxLat = b[1]; val minLng = b[2]; val maxLng = b[3]
              val latSpan = (maxLat - minLat).coerceAtLeast(0.005)
              val lngSpan = (maxLng - minLng).coerceAtLeast(0.005)
              fun project(lat: Double, lng: Double): Offset {
                val nx = ((lng - minLng) / lngSpan).toFloat()
                val ny = 1f - ((lat - minLat) / latSpan).toFloat()
                val baseX = (w * 0.14f) + nx * (w * 0.72f)
                val baseY = (h * 0.16f) + ny * (h * 0.68f)
                return Offset((baseX - w / 2f) * zoomScale + w / 2f + panOffset.x, (baseY - h / 2f) * zoomScale + h / 2f + panOffset.y)
              }
              val hit = mappedPins.minByOrNull { p ->
                val pt = project(p.latitude ?: 0.0, p.longitude ?: 0.0)
                hypot((tap.x - pt.x).toDouble(), (tap.y - pt.y).toDouble())
              }
              if (hit != null) {
                val pt = project(hit.latitude ?: 0.0, hit.longitude ?: 0.0)
                if (hypot((tap.x - pt.x).toDouble(), (tap.y - pt.y).toDouble()) <= 36.dp.toPx()) {
                  onSelectPin(hit.id)
                  showPopup = true
                } else {
                  showPopup = false
                }
              }
            }
          },
      ) {
        val w = size.width
        val h = size.height
        for (i in 1..4) {
          val y = h * (i / 5f)
          drawLine(palette.green.copy(alpha = 0.15f), Offset(0f, y), Offset(w, y))
          val x = w * (i / 5f)
          drawLine(palette.green.copy(alpha = 0.15f), Offset(x, 0f), Offset(x, h))
        }
        val b = bounds ?: return@Canvas
        val minLat = b[0]; val maxLat = b[1]; val minLng = b[2]; val maxLng = b[3]
        val latSpan = (maxLat - minLat).coerceAtLeast(0.005)
        val lngSpan = (maxLng - minLng).coerceAtLeast(0.005)
        fun project(lat: Double, lng: Double): Offset {
          val nx = ((lng - minLng) / lngSpan).toFloat()
          val ny = 1f - ((lat - minLat) / latSpan).toFloat()
          val baseX = (w * 0.14f) + nx * (w * 0.72f)
          val baseY = (h * 0.16f) + ny * (h * 0.68f)
          return Offset((baseX - w / 2f) * zoomScale + w / 2f + panOffset.x, (baseY - h / 2f) * zoomScale + h / 2f + panOffset.y)
        }
        if (mappedPins.size >= 2) {
          val pts = mappedPins.mapNotNull { s ->
            val lat = s.latitude ?: return@mapNotNull null
            val lng = s.longitude ?: return@mapNotNull null
            project(lat, lng)
          }
          for (i in 0 until pts.lastIndex) {
            drawLine(
              color = Color(0xFF0284C7).copy(alpha = 0.85f),
              start = pts[i],
              end = pts[i + 1],
              strokeWidth = 3.dp.toPx(),
              pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f)),
            )
          }
        }
        mappedPins.forEach { s ->
          val lat = s.latitude ?: return@forEach
          val lng = s.longitude ?: return@forEach
          val pos = project(lat, lng)
          val pinColor = when {
            s.mode == "COLLECTION" -> palette.cyan
            s.paymentType == "CASH" -> palette.green
            else -> palette.amber
          }
          if (selectedPin?.id == s.id) {
            drawCircle(Color(0xFF0F172A).copy(alpha = 0.55f), radius = 14.dp.toPx(), center = pos)
          }
          drawCircle(Color.White, radius = 10.dp.toPx(), center = pos)
          drawCircle(pinColor, radius = 8.dp.toPx(), center = pos)
        }
      }

      if (mappedPins.isEmpty()) {
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = Color.Black.copy(alpha = 0.65f),
          modifier = Modifier.align(Alignment.Center).padding(horizontal = 20.dp),
        ) {
          Text(
            if (dayPinsCount == 0) "No field visits recorded on ${SarimFormat.formatDate(selectedDateEpoch)}"
            else "$dayPinsCount visit(s) on ${SarimFormat.formatDate(selectedDateEpoch)}, none with GPS coordinates",
            color = Color.White,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
          )
        }
      }

      Column(modifier = Modifier.align(Alignment.TopEnd).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        IconButton(onClick = { zoomScale = (zoomScale * 1.25f).coerceAtMost(4f) }, modifier = Modifier.size(40.dp).background(Color(0xFF0F172A).copy(alpha = 0.82f), CircleShape)) {
          Icon(Icons.Rounded.Add, contentDescription = "Zoom in", tint = Color.White)
        }
        IconButton(onClick = { zoomScale = (zoomScale / 1.25f).coerceAtLeast(0.5f) }, modifier = Modifier.size(40.dp).background(Color(0xFF0F172A).copy(alpha = 0.82f), CircleShape)) {
          Icon(Icons.Rounded.Remove, contentDescription = "Zoom out", tint = Color.White)
        }
        IconButton(onClick = { zoomScale = 1f; panOffset = Offset.Zero }, modifier = Modifier.size(40.dp).background(Color(0xFF0F172A).copy(alpha = 0.82f), CircleShape)) {
          Icon(Icons.Rounded.FitScreen, contentDescription = "Reset view", tint = palette.cyan)
        }
      }

      if (showPopup && selectedPin != null) {
        val dispVal = if (selectedPin.mode == "COLLECTION") (selectedPin.amountReceived.takeIf { it > 0.0 } ?: selectedPin.totalValue) else selectedPin.totalValue
        Surface(
          shape = RoundedCornerShape(16.dp),
          color = Color(0xFF0F172A).copy(alpha = 0.94f),
          modifier = Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 10.dp, end = 64.dp),
        ) {
          Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(modifier = Modifier.weight(1f)) {
              Text(selectedPin.customerName, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
              Text("${selectedPin.mode} · ${SarimFormat.formatRs(dispVal, false, hideMoney)}", color = palette.green, fontSize = 11.5.sp)
            }
            IconButton(onClick = { showPopup = false }, modifier = Modifier.size(36.dp)) {
              Icon(Icons.Rounded.Close, contentDescription = "Close map popup", tint = Color.White, modifier = Modifier.size(16.dp))
            }
          }
        }
      }
    }
  }
}
