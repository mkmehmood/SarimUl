package com.example.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.SaleTransactionEntity
import com.example.ui.theme.LocalSarimPalette
import com.example.util.SarimFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.*

private object OsmTileCache {
  private val memoryCache = LruCache<String, ImageBitmap>(96)

  fun getMemory(key: String): ImageBitmap? = memoryCache.get(key)

  suspend fun fetchTile(context: Context, z: Int, x: Int, y: Int): ImageBitmap? {
    val maxIdx = 1 shl z
    if (z !in 1..18 || y < 0 || y >= maxIdx) return null
    val wrappedX = ((x % maxIdx) + maxIdx) % maxIdx
    val key = "$z/$wrappedX/$y"
    memoryCache.get(key)?.let { return it }

    return withContext(Dispatchers.IO) {
      val dir = File(context.cacheDir, "osm_tiles/$z/$wrappedX").apply { mkdirs() }
      val file = File(dir, "$y.png")
      if (file.exists() && file.length() > 128L) {
        val bmp = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        if (bmp != null) {
          val img = bmp.asImageBitmap()
          memoryCache.put(key, img)
          return@withContext img
        }
      }
      runCatching {
        val url = URL("https://tile.openstreetmap.org/$z/$wrappedX/$y.png")
        val conn = (url.openConnection() as HttpURLConnection).apply {
          connectTimeout = 6_000
          readTimeout = 6_000
          setRequestProperty("User-Agent", "SarimDealersApp/1.0 (android)")
        }
        try {
          if (conn.responseCode == 200) {
            val bytes = conn.inputStream.readBytes()
            if (bytes.size > 128) {
              file.writeBytes(bytes)
              val bmp: Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
              if (bmp != null) {
                val img = bmp.asImageBitmap()
                memoryCache.put(key, img)
                return@withContext img
              }
            }
          }
        } finally {
          conn.disconnect()
        }
        null
      }.getOrNull()
    }
  }
}

private fun latToTileY(lat: Double, zoom: Double): Double {
  val rad = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
  val n = 2.0.pow(zoom)
  return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * n
}

private fun lngToTileX(lng: Double, zoom: Double): Double {
  val n = 2.0.pow(zoom)
  return (lng + 180.0) / 360.0 * n
}

private fun tileXToLng(tileX: Double, zoom: Double): Double =
  tileX / 2.0.pow(zoom) * 360.0 - 180.0

private fun tileYToLat(tileY: Double, zoom: Double): Double {
  val n = PI - 2.0 * PI * tileY / 2.0.pow(zoom)
  return Math.toDegrees(atan(sinh(n)))
}

/**
 * Interactive Slippy-Map OpenStreetMap widget with pan, pinch/button zoom,
 * chronological dashed route polyline, color-coded pins, and tap selection.
 */
@Composable
fun OsmRouteMap(
  pins: List<SaleTransactionEntity>,
  selectedPinId: String?,
  onSelectPin: (SaleTransactionEntity?) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()

  val defaultLat = pins.mapNotNull { it.latitude }.average().takeIf { !it.isNaN() } ?: 31.5204
  val defaultLng = pins.mapNotNull { it.longitude }.average().takeIf { !it.isNaN() } ?: 74.3587

  var centerLat by remember { mutableDoubleStateOf(defaultLat) }
  var centerLng by remember { mutableDoubleStateOf(defaultLng) }
  var zoom by remember { mutableFloatStateOf(if (pins.size <= 1) 14f else 12.5f) }
  var viewSize by remember { mutableStateOf(IntSize.Zero) }
  var tileVersion by remember { mutableIntStateOf(0) }

  fun fitToPins() {
    val lats = pins.mapNotNull { it.latitude }
    val lngs = pins.mapNotNull { it.longitude }
    if (lats.isEmpty() || lngs.isEmpty()) {
      centerLat = 31.5204
      centerLng = 74.3587
      zoom = 12f
      return
    }
    val minLat = lats.minOrNull() ?: defaultLat
    val maxLat = lats.maxOrNull() ?: defaultLat
    val minLng = lngs.minOrNull() ?: defaultLng
    val maxLng = lngs.maxOrNull() ?: defaultLng
    centerLat = (minLat + maxLat) / 2.0
    centerLng = (minLng + maxLng) / 2.0
    val span = maxOf(maxLat - minLat, maxLng - minLng)
    zoom = when {
      pins.size <= 1 || span < 0.002 -> 14.5f
      span < 0.01 -> 13.5f
      span < 0.04 -> 12f
      span < 0.15 -> 10.5f
      else -> 9f
    }
  }

  LaunchedEffect(pins) {
    fitToPins()
  }

  val intZoom = zoom.roundToInt().coerceIn(3, 18)
  val tilePx = (256f * 2f.pow(zoom - intZoom)).coerceIn(128f, 512f)

  val centerTileX = lngToTileX(centerLng, intZoom.toDouble())
  val centerTileY = latToTileY(centerLat, intZoom.toDouble())

  val tilesNeeded = remember(intZoom, centerTileX, centerTileY, viewSize, tilePx) {
    if (viewSize.width <= 0 || viewSize.height <= 0) emptyList()
    else {
      val halfCols = ceil(viewSize.width / (2f * tilePx)).toInt() + 1
      val halfRows = ceil(viewSize.height / (2f * tilePx)).toInt() + 1
      val cX = floor(centerTileX).toInt()
      val cY = floor(centerTileY).toInt()
      val maxIdx = 1 shl intZoom
      buildList {
        for (ty in (cY - halfRows)..(cY + halfRows)) {
          if (ty in 0 until maxIdx) {
            for (tx in (cX - halfCols)..(cX + halfCols)) {
              add(Triple(intZoom, tx, ty))
            }
          }
        }
      }
    }
  }

  val loadedTiles = remember { mutableStateMapOf<String, ImageBitmap>() }
  LaunchedEffect(tilesNeeded) {
    tilesNeeded.forEach { (z, tx, ty) ->
      val maxIdx = 1 shl z
      val wx = ((tx % maxIdx) + maxIdx) % maxIdx
      val k = "$z/$wx/$ty"
      if (k !in loadedTiles) {
        val cached = OsmTileCache.getMemory(k)
        if (cached != null) {
          loadedTiles[k] = cached
        } else {
          scope.launch {
            OsmTileCache.fetchTile(context, z, tx, ty)?.let { bmp ->
              loadedTiles[k] = bmp
              tileVersion++
            }
          }
        }
      }
    }
  }

  fun projectToScreen(lat: Double, lng: Double, width: Float, height: Float): Offset {
    val tx = lngToTileX(lng, intZoom.toDouble())
    val ty = latToTileY(lat, intZoom.toDouble())
    val dx = ((tx - centerTileX) * tilePx).toFloat()
    val dy = ((ty - centerTileY) * tilePx).toFloat()
    return Offset(width / 2f + dx, height / 2f + dy)
  }

  Box(
    modifier = modifier
      .clip(RoundedCornerShape(22.dp))
      .clipToBounds()
      .background(if (palette.isDark) Color(0xFF0A1612) else Color(0xFFE9F2EC))
      .onSizeChanged { viewSize = it },
  ) {
    Canvas(
      modifier = Modifier
        .fillMaxSize()
        .testTag("rep_route_map_canvas")
        .pointerInput(intZoom, tilePx) {
          detectTransformGestures { _, pan, zoomFactor, _ ->
            if (zoomFactor != 1f) {
              zoom = (zoom + ln(zoomFactor) / ln(2f)).coerceIn(4f, 18f)
            }
            if (pan != Offset.Zero) {
              val curX = lngToTileX(centerLng, intZoom.toDouble()) - pan.x / tilePx
              val curY = latToTileY(centerLat, intZoom.toDouble()) - pan.y / tilePx
              centerLng = tileXToLng(curX, intZoom.toDouble()).coerceIn(-179.9, 179.9)
              centerLat = tileYToLat(curY, intZoom.toDouble()).coerceIn(-85.0, 85.0)
            }
          }
        }
        .pointerInput(pins, zoom, centerLat, centerLng, viewSize) {
          detectTapGestures { tap ->
            if (pins.isEmpty()) return@detectTapGestures
            val w = size.width.toFloat()
            val h = size.height.toFloat()
            val nearest = pins.minByOrNull { s ->
              val p = projectToScreen(s.latitude ?: 0.0, s.longitude ?: 0.0, w, h)
              hypot((tap.x - p.x).toDouble(), (tap.y - p.y).toDouble())
            }
            if (nearest != null) {
              val p = projectToScreen(nearest.latitude ?: 0.0, nearest.longitude ?: 0.0, w, h)
              val d = hypot((tap.x - p.x).toDouble(), (tap.y - p.y).toDouble())
              if (d <= 44.dp.toPx()) onSelectPin(nearest)
              else onSelectPin(null)
            }
          }
        },
    ) {
      // Reference tileVersion so redraw occurs when tiles arrive asynchronously
      val _v = tileVersion
      if (_v >= 0) {
        val maxIdx = 1 shl intZoom
        tilesNeeded.forEach { (z, tx, ty) ->
          val wx = ((tx % maxIdx) + maxIdx) % maxIdx
          val k = "$z/$wx/$ty"
          val bmp = loadedTiles[k]
          val px = size.width / 2f + ((tx - centerTileX) * tilePx).toFloat()
          val py = size.height / 2f + ((ty - centerTileY) * tilePx).toFloat()
          if (bmp != null) {
            drawImage(
              image = bmp,
              dstOffset = IntOffset(px.roundToInt(), py.roundToInt()),
              dstSize = IntSize(ceil(tilePx).toInt() + 1, ceil(tilePx).toInt() + 1),
              alpha = if (palette.isDark) 0.78f else 0.96f,
            )
          } else {
            drawRect(
              color = if (palette.isDark) Color(0xFF10211B) else Color(0xFFDCE8DF),
              topLeft = Offset(px, py),
              size = androidx.compose.ui.geometry.Size(tilePx, tilePx),
            )
            drawLine(
              color = palette.green.copy(alpha = 0.08f),
              start = Offset(px, py),
              end = Offset(px + tilePx, py),
            )
            drawLine(
              color = palette.green.copy(alpha = 0.08f),
              start = Offset(px, py),
              end = Offset(px, py + tilePx),
            )
          }
        }
      }

      if (pins.size >= 2) {
        val pts = pins.map { projectToScreen(it.latitude ?: 0.0, it.longitude ?: 0.0, size.width, size.height) }
        for (i in 0 until pts.lastIndex) {
          drawLine(
            color = palette.cyan,
            start = pts[i],
            end = pts[i + 1],
            strokeWidth = 3.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)),
          )
        }
      }

      pins.forEachIndexed { idx, s ->
        val pos = projectToScreen(s.latitude ?: 0.0, s.longitude ?: 0.0, size.width, size.height)
        val pinColor = when {
          s.mode == "COLLECTION" -> palette.cyan
          s.paymentType == "CASH" -> palette.green
          else -> palette.amber
        }
        val isSelected = selectedPinId == s.id
        if (isSelected) {
          drawCircle(Color.White, radius = 14.dp.toPx(), center = pos)
        }
        drawCircle(pinColor, radius = if (isSelected) 10.dp.toPx() else 8.dp.toPx(), center = pos)
        drawCircle(
          color = Color.Black.copy(alpha = 0.45f),
          radius = if (isSelected) 10.dp.toPx() else 8.dp.toPx(),
          center = pos,
          style = Stroke(width = 1.8.dp.toPx()),
        )
        // Small center dot on first & latest visit
        if (idx == 0 || idx == pins.lastIndex) {
          drawCircle(Color.White, radius = 2.5.dp.toPx(), center = pos)
        }
      }
    }

    // Floating Map Controls (+ / - / Fit)
    Column(
      modifier = Modifier
        .align(Alignment.TopEnd)
        .padding(8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
        shadowElevation = 2.dp,
      ) {
        IconButton(
          onClick = { zoom = (zoom + 1f).coerceAtMost(18f) },
          modifier = Modifier.size(40.dp).testTag("rep_map_zoom_in_btn"),
        ) {
          Icon(Icons.Rounded.Add, contentDescription = "Zoom in map", tint = palette.textPrimary)
        }
      }
      Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
        shadowElevation = 2.dp,
      ) {
        IconButton(
          onClick = { zoom = (zoom - 1f).coerceAtLeast(4f) },
          modifier = Modifier.size(40.dp).testTag("rep_map_zoom_out_btn"),
        ) {
          Icon(Icons.Rounded.Remove, contentDescription = "Zoom out map", tint = palette.textPrimary)
        }
      }
      if (pins.isNotEmpty()) {
        Surface(
          shape = CircleShape,
          color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
          shadowElevation = 2.dp,
        ) {
          IconButton(
            onClick = { fitToPins() },
            modifier = Modifier.size(40.dp).testTag("rep_map_fit_btn"),
          ) {
            Icon(Icons.Rounded.MyLocation, contentDescription = "Fit route pins", tint = palette.cyan)
          }
        }
      }
    }

    // Attribution badge per OSM policy
    Surface(
      shape = RoundedCornerShape(8.dp),
      color = Color.Black.copy(alpha = 0.55f),
      modifier = Modifier
        .align(Alignment.BottomStart)
        .padding(6.dp),
    ) {
      Text(
        "© OpenStreetMap",
        color = Color.White.copy(alpha = 0.85f),
        fontSize = 9.5.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
      )
    }
  }
}
