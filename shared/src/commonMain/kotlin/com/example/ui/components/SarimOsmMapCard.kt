package com.example.ui.components

import com.example.platform.epochMillis

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.SaleTransactionEntity
import com.example.platform.SarimHttp
import com.example.platform.SarimSyncMap
import com.example.platform.sarimIoDispatcher
import com.example.ui.theme.LocalSarimPalette
import com.example.util.SarimFormat
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private object SharedOsmTileCache {
  val cache = SarimSyncMap<String, ImageBitmap>(maxEntries = 72)
}

/** OSM's tile usage policy asks clients to keep to at most two simultaneous downloads. */
private val SharedOsmTileFetchGate = Semaphore(2)

private class SharedTileFailure(val count: Int, val retryAtMs: Long)

/**
 * Shared Compose Multiplatform interactive OpenStreetMap slippy-tile street map used across both
 * Android and Desktop: supports drag/pan, pinch zoom, mouse wheel zoom, zoom buttons, fit-to-pins,
 * dashed route polyline, and clickable pin inspection popups.
 */
@Composable
fun SarimOsmMapCard(
  mappedPins: List<SaleTransactionEntity>,
  dayPinsCount: Int,
  selectedDateEpoch: Long,
  selectedPinId: String?,
  hideMoney: Boolean,
  onSelectPin: (String?) -> Unit,
  modifier: Modifier = Modifier,
) {
  val palette = LocalSarimPalette.current
  val density = LocalDensity.current
  val tileSizePx = remember(density) { 256f * density.density.coerceIn(1.25f, 2.25f) }

  var zoomLevel by remember { mutableIntStateOf(13) }
  var centerLat by remember { mutableDoubleStateOf(32.9910) }
  var centerLng by remember { mutableDoubleStateOf(70.6055) }
  var canvasSize by remember { mutableStateOf(IntSize(1, 1)) }
  var showPopup by remember { mutableStateOf(false) }

  var loadedTileRevision by remember { mutableIntStateOf(0) }
  var tileLoadSuccessCount by remember { mutableIntStateOf(0) }
  var tileLoadErrorCount by remember { mutableIntStateOf(0) }
  val inFlightTiles = remember { mutableStateMapOf<String, Boolean>() }
  val tileScope = rememberCoroutineScope()
  val tileFailures = remember { mutableMapOf<String, SharedTileFailure>() }
  var retryTick by remember { mutableIntStateOf(0) }

  fun fitToPins() {
    if (mappedPins.isEmpty()) {
      centerLat = 32.9910
      centerLng = 70.6055
      zoomLevel = 13
      return
    }
    val lats = mappedPins.mapNotNull { it.latitude }
    val lngs = mappedPins.mapNotNull { it.longitude }
    val minLat = lats.minOrNull() ?: 32.9910
    val maxLat = lats.maxOrNull() ?: 32.9910
    val minLng = lngs.minOrNull() ?: 70.6055
    val maxLng = lngs.maxOrNull() ?: 70.6055
    centerLat = (minLat + maxLat) / 2.0
    centerLng = (minLng + maxLng) / 2.0
    val span = maxOf(maxLat - minLat, maxLng - minLng)
    zoomLevel = when {
      mappedPins.size == 1 -> 15
      span < 0.005 -> 16
      span < 0.015 -> 15
      span < 0.04 -> 14
      span < 0.10 -> 13
      span < 0.25 -> 12
      span < 0.60 -> 10
      else -> 8
    }
  }

  LaunchedEffect(mappedPins) {
    fitToPins()
  }

  val nTiles = remember(zoomLevel) { 2.0.pow(zoomLevel) }
  val centerTileX = remember(centerLng, nTiles) { lngToTileX(centerLng, nTiles) }
  val centerTileY = remember(centerLat, nTiles) { latToTileY(centerLat, nTiles) }

  val visibleTiles = remember(zoomLevel, centerTileX, centerTileY, canvasSize, tileSizePx) {
    val w = canvasSize.width.toFloat().coerceAtLeast(1f)
    val h = canvasSize.height.toFloat().coerceAtLeast(1f)
    val halfTilesX = (w / 2f) / tileSizePx
    val halfTilesY = (h / 2f) / tileSizePx
    val minTx = floor(centerTileX - halfTilesX).toInt()
    val maxTx = ceil(centerTileX + halfTilesX).toInt()
    val minTy = floor(centerTileY - halfTilesY).toInt()
    val maxTy = ceil(centerTileY + halfTilesY).toInt()
    val maxIdx = nTiles.toInt()
    buildList {
      for (ty in minTy..maxTy) {
        if (ty !in 0 until maxIdx) continue
        for (tx in minTx..maxTx) {
          val wrappedX = ((tx % maxIdx) + maxIdx) % maxIdx
          add(Triple(zoomLevel, tx, wrappedX to ty))
        }
      }
    }
  }

  LaunchedEffect(visibleTiles, retryTick) {
    val now = epochMillis()
    val ordered = visibleTiles.sortedBy { (_, txRaw, wrappedAndY) ->
      hypot(txRaw + 0.5 - centerTileX, wrappedAndY.second + 0.5 - centerTileY)
    }
    for ((z, _, wrappedAndY) in ordered) {
      val (txWrapped, ty) = wrappedAndY
      val key = "$z/$txWrapped/$ty"
      if (SharedOsmTileCache.cache[key] != null || inFlightTiles[key] == true) continue
      val failure = tileFailures[key]
      if (failure != null && now < failure.retryAtMs) continue
      inFlightTiles[key] = true
      tileScope.launch {
        var retryDelayMs = 0L
        try {
          val loaded = SharedOsmTileFetchGate.withPermit { fetchSharedOsmTile(z, txWrapped, ty) }
          if (loaded != null) {
            SharedOsmTileCache.cache[key] = loaded
            tileFailures.remove(key)
            tileLoadSuccessCount++
            loadedTileRevision++
          } else {
            val count = (tileFailures[key]?.count ?: 0) + 1
            retryDelayMs = (1_500L shl (count - 1).coerceAtMost(4)).coerceAtMost(20_000L)
            tileFailures[key] = SharedTileFailure(count, epochMillis() + retryDelayMs)
            tileLoadErrorCount++
          }
        } finally {
          inFlightTiles.remove(key)
        }
        if (retryDelayMs > 0L) {
          delay(retryDelayMs)
          retryTick++
        }
      }
    }
  }

  fun projectToCanvas(lat: Double, lng: Double, width: Float, height: Float): Offset {
    val n = 2.0.pow(zoomLevel)
    val tx = lngToTileX(lng, n)
    val ty = latToTileY(lat, n)
    val px = (width / 2f) + ((tx - centerTileX) * tileSizePx).toFloat()
    val py = (height / 2f) + ((ty - centerTileY) * tileSizePx).toFloat()
    return Offset(px, py)
  }

  val selectedPin = remember(mappedPins, selectedPinId) {
    mappedPins.firstOrNull { it.id == selectedPinId } ?: mappedPins.lastOrNull()
  }
  val tilesOffline = tileLoadSuccessCount == 0 && tileLoadErrorCount >= 2

  Surface(
    shape = SarimShapes.Card,
    color = Color.Transparent,
    modifier = modifier.fillMaxWidth().sarimDialogLook(lerp(MaterialTheme.colorScheme.surfaceContainerLowest, Color(0xFF0A2218), 0.90f), SarimShapes.Card),
    contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(256.dp)
        .clip(SarimShapes.Card)
        .clipToBounds()
        .onSizeChanged { canvasSize = it },
    ) {
      Canvas(
        modifier = Modifier
          .fillMaxSize()
          .testTag("rep_route_map_canvas")
          .pointerInput(zoomLevel, centerTileX, centerTileY, tileSizePx) {
            detectTransformGestures { _, pan, zoom, _ ->
              if (pan != Offset.Zero) {
                val nextCx = (centerTileX - pan.x / tileSizePx).coerceIn(0.0, nTiles)
                val nextCy = (centerTileY - pan.y / tileSizePx).coerceIn(0.0, nTiles)
                centerLng = tileXToLng(nextCx, nTiles)
                centerLat = tileYToLat(nextCy, nTiles).coerceIn(-85.0, 85.0)
              }
              if (zoom > 1.18f && zoomLevel < 18) {
                zoomLevel = (zoomLevel + 1).coerceAtMost(18)
              } else if (zoom < 0.84f && zoomLevel > 4) {
                zoomLevel = (zoomLevel - 1).coerceAtLeast(4)
              }
            }
          }
          .pointerInput(Unit) {
            var scrollAccum = 0f
            awaitPointerEventScope {
              while (true) {
                val event = awaitPointerEvent()
                if (event.type == PointerEventType.Scroll) {
                  val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                  if (dy != 0f) {
                    scrollAccum += dy
                    if (scrollAccum <= -0.6f) {
                      zoomLevel = (zoomLevel + 1).coerceAtMost(18)
                      scrollAccum = 0f
                    } else if (scrollAccum >= 0.6f) {
                      zoomLevel = (zoomLevel - 1).coerceAtLeast(4)
                      scrollAccum = 0f
                    }
                    event.changes.forEach { it.consume() }
                  }
                }
              }
            }
          }
          .pointerInput(mappedPins, zoomLevel, centerTileX, centerTileY) {
            detectTapGestures { tap ->
              if (mappedPins.isEmpty()) return@detectTapGestures
              val hit = mappedPins.minByOrNull { pin ->
                val lat = pin.latitude ?: return@minByOrNull Double.MAX_VALUE
                val lng = pin.longitude ?: return@minByOrNull Double.MAX_VALUE
                val p = projectToCanvas(lat, lng, size.width.toFloat(), size.height.toFloat())
                hypot((tap.x - p.x).toDouble(), (tap.y - p.y).toDouble())
              }
              val hitLat = hit?.latitude
              val hitLng = hit?.longitude
              if (hit != null && hitLat != null && hitLng != null) {
                val p = projectToCanvas(hitLat, hitLng, size.width.toFloat(), size.height.toFloat())
                val dist = hypot((tap.x - p.x).toDouble(), (tap.y - p.y).toDouble())
                if (dist <= 44.dp.toPx()) {
                  onSelectPin(hit.id)
                  showPopup = true
                } else {
                  showPopup = false
                }
              }
            }
          },
      ) {
        @Suppress("UNUSED_EXPRESSION")
        loadedTileRevision

        val w = size.width
        val h = size.height

        var drewAnyTile = false
        for ((z, txRaw, wrappedAndY) in visibleTiles) {
          val (txWrapped, ty) = wrappedAndY
          val img = SharedOsmTileCache.cache["$z/$txWrapped/$ty"] ?: continue
          drewAnyTile = true
          val left = (w / 2f + ((txRaw - centerTileX) * tileSizePx)).roundToInt()
          val top = (h / 2f + ((ty - centerTileY) * tileSizePx)).roundToInt()
          val tileDrawSize = ceil(tileSizePx).toInt()
          drawImage(
            image = img,
            dstOffset = IntOffset(left, top),
            dstSize = IntSize(tileDrawSize, tileDrawSize),
          )
        }

        if (!drewAnyTile) {
          for (i in 1..4) {
            val y = h * (i / 5f)
            drawLine(palette.green.copy(alpha = 0.14f), Offset(0f, y), Offset(w, y))
            val x = w * (i / 5f)
            drawLine(palette.green.copy(alpha = 0.14f), Offset(x, 0f), Offset(x, h))
          }
        }

        if (mappedPins.size >= 2) {
          val pts = mappedPins.mapNotNull { s ->
            val lat = s.latitude ?: return@mapNotNull null
            val lng = s.longitude ?: return@mapNotNull null
            projectToCanvas(lat, lng, w, h)
          }
          for (i in 0 until pts.lastIndex) {
            drawLine(
              color = Color(0xFF0284C7).copy(alpha = 0.78f),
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
          val pos = projectToCanvas(lat, lng, w, h)
          val pinColor = when {
            s.mode == "COLLECTION" -> palette.cyan
            s.paymentType == "CASH" -> palette.green
            else -> palette.amber
          }
          if (selectedPin?.id == s.id) {
            drawCircle(Color(0xFF0F172A).copy(alpha = 0.45f), radius = 14.dp.toPx(), center = pos)
          }
          drawCircle(Color.White, radius = 10.dp.toPx(), center = pos)
          drawCircle(pinColor, radius = 8.dp.toPx(), center = pos)
        }
      }

      if (mappedPins.isEmpty()) {
        Surface(
          shape = SarimShapes.Panel,
          color = Color.Transparent,
          modifier = Modifier.align(Alignment.Center).padding(horizontal = 20.dp).sarimDialogLook(Color.Black.copy(alpha = 0.65f), SarimShapes.Panel),
          contentColor = androidx.compose.material3.contentColorFor(Color.Black.copy(alpha = 0.65f)),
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

      if (tilesOffline) {
        Surface(
          shape = SarimShapes.Pill,
          color = Color.Transparent,
          modifier = Modifier.align(Alignment.TopStart).padding(10.dp).sarimDialogLook(Color.Black.copy(alpha = 0.70f), SarimShapes.Pill),
          contentColor = androidx.compose.material3.contentColorFor(Color.Black.copy(alpha = 0.70f)),
        ) {
          Text(
            "Offline coordinate view",
            color = palette.amber,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
      }

      val mapControlBg = Color(0xFF141915)
      val mapControlFg = Color(0xFFF2EFE9)
      val mapSubtleFg = Color(0xFFB5BDB0)
      Column(
        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        IconButton(
          onClick = { zoomLevel = (zoomLevel + 1).coerceAtMost(18) },
          modifier = Modifier
            .size(48.dp)
            .background(mapControlBg.copy(alpha = 0.84f), CircleShape)
            .testTag("osm_zoom_in_btn"),
        ) {
          Icon(SolarIcons.Add, contentDescription = "Zoom in map", tint = mapControlFg)
        }
        IconButton(
          onClick = { zoomLevel = (zoomLevel - 1).coerceAtLeast(4) },
          modifier = Modifier
            .size(48.dp)
            .background(mapControlBg.copy(alpha = 0.84f), CircleShape)
            .testTag("osm_zoom_out_btn"),
        ) {
          Icon(SolarIcons.Remove, contentDescription = "Zoom out map", tint = mapControlFg)
        }
        IconButton(
          onClick = { fitToPins() },
          modifier = Modifier
            .size(48.dp)
            .background(mapControlBg.copy(alpha = 0.84f), CircleShape)
            .testTag("osm_fit_btn"),
        ) {
          Icon(SolarIcons.FitScreen, contentDescription = "Fit route bounds", tint = palette.cyan)
        }
      }

      if (showPopup && selectedPin != null) {
        val dispVal = if (selectedPin.mode == "COLLECTION") {
          selectedPin.amountReceived.takeIf { it > 0.0 } ?: selectedPin.totalValue
        } else {
          selectedPin.totalValue
        }
        val typeText = when {
          selectedPin.mode == "COLLECTION" -> "Collection"
          selectedPin.paymentType == "CASH" -> "Cash Sale"
          else -> "Credit Sale"
        }
        Surface(
          shape = SarimShapes.Panel,
          color = Color.Transparent,
          tonalElevation = 4.dp,
          modifier = Modifier
            .align(Alignment.BottomStart)
            .padding(start = 10.dp, bottom = 10.dp, end = 72.dp)
            .testTag("osm_pin_popup").sarimDialogLook(mapControlBg.copy(alpha = 0.94f), SarimShapes.Panel),
          contentColor = androidx.compose.material3.contentColorFor(mapControlBg.copy(alpha = 0.94f)),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(selectedPin.customerName, color = mapControlFg, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
              Text(
                "$typeText · ${if (selectedPin.mode == "SALE") SarimFormat.formatKg(selectedPin.quantityKg) else ""} ${SarimFormat.formatRs(dispVal, false, hideMoney)}".trim(),
                color = palette.green,
                fontSize = 11.5.sp,
              )
              val pinTime = SarimFormat.formatDisplayTime(selectedPin.timeStr, selectedPin.createdAt.takeIf { it > 0L } ?: selectedPin.dateEpoch)
              if (pinTime.isNotBlank()) {
                Text(pinTime, color = mapSubtleFg, fontSize = 10.5.sp)
              }
            }
            IconButton(
              onClick = { showPopup = false },
              modifier = Modifier.size(48.dp),
            ) {
              Icon(SolarIcons.Close, contentDescription = "Close map popup", tint = mapControlFg, modifier = Modifier.size(16.dp))
            }
          }
        }
      }

      Surface(
        shape = RoundedCornerShape(topStart = 10.dp),
        color = Color.Transparent,
        modifier = Modifier.align(Alignment.BottomEnd).sarimDialogLook(mapControlBg.copy(alpha = 0.74f), RoundedCornerShape(topStart = 10.dp)),
        contentColor = androidx.compose.material3.contentColorFor(mapControlBg.copy(alpha = 0.74f)),
      ) {
        Text(
          "© OpenStreetMap contributors",
          color = Color(0xFFE4E1D8),
          fontSize = 9.5.sp,
          modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
      }
    }
  }
}

private fun lngToTileX(lng: Double, n: Double): Double = ((lng + 180.0) / 360.0) * n

private fun tileXToLng(x: Double, n: Double): Double = (x / n) * 360.0 - 180.0

private fun latToTileY(lat: Double, n: Double): Double {
  val rad = lat.coerceIn(-85.05112878, 85.05112878) * (PI / 180.0)
  return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * n
}

private fun tileYToLat(y: Double, n: Double): Double {
  val k = PI * (1.0 - 2.0 * y / n)
  return kotlin.math.atan(sinh(k)) * (180.0 / PI)
}

private suspend fun fetchSharedOsmTile(z: Int, x: Int, y: Int): ImageBitmap? = withContext(sarimIoDispatcher) {
  runCatching {
    val resp = SarimHttp.get(
      url = "https://tile.openstreetmap.org/$z/$x/$y.png",
      headers = mapOf("User-Agent" to "SarimDealersApp/1.0 (https://sarim.app)"),
      connectTimeoutMs = 8_000L,
      readTimeoutMs = 10_000L,
    )
    if (resp.isSuccessful) {
      SarimPlatformUiHooks.decodeOsmTileBitmap(resp.body)
    } else null
  }.getOrNull()
}
