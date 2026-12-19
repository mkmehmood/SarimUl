package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.IosSarimPlatform
import com.example.data.local.JsonCodecs
import com.example.data.local.ProductionEntryEntity
import com.example.platform.sarimIoDispatcher
import com.example.ui.theme.LocalSarimPalette
import com.example.util.SarimProductionCaptions
import com.example.util.ShareOutcome
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.roundToInt
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.withContext
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.create
import platform.Foundation.writeToFile
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.NSFontAttributeName
import platform.UIKit.NSForegroundColorAttributeName
import platform.UIKit.UIApplication
import platform.UIKit.UIBezierPath
import platform.UIKit.UIColor
import platform.UIKit.UIFont
import platform.UIKit.UIFontWeightBold
import platform.UIKit.UIFontWeightRegular
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsGetCurrentContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.drawAtPoint
import platform.UIKit.drawInRect
import platform.UIKit.sizeWithAttributes
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

private var activePhotoPickerDelegate: NSObject? = null

@OptIn(ExperimentalForeignApi::class, ExperimentalEncodingApi::class)
@Composable
internal fun IosPhotoAttachmentBar(
  photoUris: List<String>,
  onAddUris: (List<String>) -> Unit,
  onClearAll: () -> Unit,
  onViewPhotos: (Int) -> Unit,
  modifier: Modifier = Modifier,
  onError: ((String) -> Unit)? = null,
  compact: Boolean = false,
) {
  val palette = LocalSarimPalette.current
  val scheme = MaterialTheme.colorScheme
  val currentOnAdd by rememberUpdatedState(onAddUris)
  val currentOnError by rememberUpdatedState(onError)

  val pickPhotos: () -> Unit = remember {
    {
      dispatch_async(dispatch_get_main_queue()) {
        val root = UIApplication.sharedApplication.keyWindow?.rootViewController
        if (root == null) {
          currentOnError?.invoke("Unable to present photo picker.")
          return@dispatch_async
        }
        val config = PHPickerConfiguration().apply {
          selectionLimit = 6
          filter = PHPickerFilter.imagesFilter
        }
        val picker = PHPickerViewController(configuration = config)
        val delegate = object : NSObject(), PHPickerViewControllerDelegateProtocol {
          override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
            picker.dismissViewControllerAnimated(true, completion = null)
            activePhotoPickerDelegate = null
            val results = didFinishPicking.filterIsInstance<PHPickerResult>().take(6)
            if (results.isEmpty()) return
            val collected = mutableListOf<String>()
            var remaining = results.size
            results.forEach { result ->
              val provider = result.itemProvider
              if (!provider.hasItemConformingToTypeIdentifier("public.image")) {
                remaining -= 1
                if (remaining == 0 && collected.isNotEmpty()) {
                  dispatch_async(dispatch_get_main_queue()) { currentOnAdd(collected) }
                }
                return@forEach
              }
              provider.loadDataRepresentationForTypeIdentifier("public.image") { data, _ ->
                val encoded = if (data != null) compressIosImageDataToDataUrl(data) else null
                dispatch_async(dispatch_get_main_queue()) {
                  if (encoded != null) collected.add(encoded)
                  remaining -= 1
                  if (remaining == 0 && collected.isNotEmpty()) {
                    currentOnAdd(collected.toList())
                  }
                }
              }
            }
          }
        }
        activePhotoPickerDelegate = delegate
        picker.delegate = delegate
        root.presentViewController(picker, animated = true, completion = null)
      }
    }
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
          .clickable { if (photoUris.isEmpty()) pickPhotos() else menuOpen = true },
      ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
          Icon(SolarIcons.PhotoLibrary, contentDescription = "Choose photos", tint = palette.textPrimary, modifier = Modifier.size(22.dp))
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
        DropdownMenuItem(text = { Text("Add photos...") }, onClick = { menuOpen = false; pickPhotos() })
        DropdownMenuItem(text = { Text("View photos") }, onClick = { menuOpen = false; onViewPhotos(0) }, modifier = Modifier.testTag("photo_view_btn"))
        DropdownMenuItem(text = { Text("Remove all", color = palette.red) }, onClick = { menuOpen = false; onClearAll() }, modifier = Modifier.testTag("photo_clear_btn"))
      }
    }
  } else {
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
          .clickable { pickPhotos() },
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Box {
            Icon(SolarIcons.PhotoLibrary, contentDescription = "Choose photos", tint = palette.textPrimary, modifier = Modifier.size(20.dp))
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
            if (photoUris.isEmpty()) "Choose Photos" else "${photoUris.size} Photo(s)",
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
          Icon(SolarIcons.Close, contentDescription = "Remove attached photos", tint = palette.red, modifier = Modifier.size(18.dp))
        }
      }
    }
  }
}

/** Matches Android & Desktop photo compression (max 1280px longest side, JPEG 75%). */
@OptIn(ExperimentalForeignApi::class, ExperimentalEncodingApi::class)
private fun compressIosImageDataToDataUrl(data: NSData): String? = runCatching {
  val image = UIImage.imageWithData(data) ?: return@runCatching null
  val srcW = image.size.useContents { width }.coerceAtLeast(1.0)
  val srcH = image.size.useContents { height }.coerceAtLeast(1.0)
  val maxDim = 1280.0
  val longest = maxOf(srcW, srcH)
  val scale = if (longest > maxDim) maxDim / longest else 1.0
  val dstW = (srcW * scale).coerceAtLeast(1.0)
  val dstH = (srcH * scale).coerceAtLeast(1.0)
  UIGraphicsBeginImageContextWithOptions(CGSizeMake(dstW, dstH), true, 1.0)
  val resized = try {
    UIColor.whiteColor.setFill()
    val rect = CGRectMake(0.0, 0.0, dstW, dstH)
    UIBezierPath.bezierPathWithRect(rect).fill()
    image.drawInRect(rect)
    UIGraphicsGetImageFromCurrentImageContext()
  } finally {
    UIGraphicsEndImageContext()
  } ?: return@runCatching null
  val jpeg = UIImageJPEGRepresentation(resized, 0.75) ?: return@runCatching null
  val bytes = jpeg.bytes?.readBytes(jpeg.length.toInt()) ?: return@runCatching null
  "data:image/jpeg;base64," + Base64.encode(bytes)
}.getOrNull()

@OptIn(ExperimentalForeignApi::class)
internal suspend fun shareIosCaptionedPhotos(
  platform: IosSarimPlatform,
  entries: List<ProductionEntryEntity>,
  privacyHidden: Boolean,
  resolve: (suspend (String) -> String?)?,
): Result<Pair<Int, ShareOutcome>> = withContext(sarimIoDispatcher) {
  runCatching {
    val urls = mutableListOf<NSURL>()
    var counter = 0
    for (group in SarimProductionCaptions.groupByDayAndStore(entries)) {
      val card = SarimProductionCaptions.buildCaptionCard(group, privacyHidden)
      for (entry in group.entries) {
        val uris = JsonCodecs.decodeStrings(entry.photoUrisJson)
        for ((idx, uriStr) in uris.withIndex()) {
          var bytes = IosPhotoRenderer.decodeRawPhotoBytes(uriStr)
          if (bytes == null && resolve != null) {
            for (key in listOf(uriStr, "prod:${entry.id}:$idx")) {
              val resolved = resolve(key) ?: continue
              bytes = IosPhotoRenderer.decodeRawPhotoBytes(resolved)
              if (bytes != null) break
            }
          }
          val nsData = bytes?.toIosNSData() ?: continue
          val src = UIImage.imageWithData(nsData) ?: continue
          val rendered = renderIosCaptionedImage(src, card) ?: continue
          val jpeg = UIImageJPEGRepresentation(rendered, 0.85) ?: continue
          counter++
          val safeDate = group.dateLabel.replace(Regex("[^A-Za-z0-9_-]"), "_")
          val path = "${NSTemporaryDirectory()}production-$safeDate-$counter.jpg"
          if (jpeg.writeToFile(path, atomically = true)) {
            urls.add(NSURL.fileURLWithPath(path))
          }
        }
      }
    }
    require(urls.isNotEmpty()) {
      "The saved photo(s) could not be read on this device. Re-attach the photo and try again."
    }
    val withPhotos = entries.filter { JsonCodecs.decodeStrings(it.photoUrisJson).isNotEmpty() }
    val summary = SarimProductionCaptions.buildSummaryText(withPhotos, privacyHidden)
    val items = buildList<Any> {
      if (summary.isNotBlank()) add(summary)
      addAll(urls)
    }
    platform.presentShareSheet(items)
    urls.size to ShareOutcome.SHARED_CHOOSER
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun renderIosCaptionedImage(
  src: UIImage,
  card: SarimProductionCaptions.CaptionCard,
): UIImage? {
  val style = SarimProductionCaptions.CardStyle
  val srcW = src.size.useContents { width }.toInt().coerceAtLeast(1)
  val srcH = src.size.useContents { height }.toInt().coerceAtLeast(1)
  val m = style.computeMetrics(srcW, srcH)
  val fs = m.fs
  val pad = m.pad
  val contentW = m.contentW

  fun uiColor(argb: Int): UIColor = UIColor(
    red = ((argb ushr 16) and 0xFF) / 255.0,
    green = ((argb ushr 8) and 0xFF) / 255.0,
    blue = (argb and 0xFF) / 255.0,
    alpha = ((argb ushr 24) and 0xFF) / 255.0,
  )

  fun font(size: Float, bold: Boolean = false): UIFont =
    UIFont.systemFontOfSize(size.toDouble(), weight = if (bold) UIFontWeightBold else UIFontWeightRegular)

  fun textWidth(text: String, f: UIFont): Double =
    (text as NSString).sizeWithAttributes(mapOf<Any?, Any?>(NSFontAttributeName to f)).useContents { width }

  val titleFont = font(fs * 0.85f, bold = true)
  val dateFont = font(fs * 0.9f)
  val labelFont = font(fs * 0.6f, bold = true)
  val titleLines = style.wrapWords(card.title, contentW.toFloat()) { textWidth(it, titleFont).toFloat() }
  val titleLineH = (fs * 0.85f * 1.3f).roundToInt()
  val dateH = (fs * 0.9f * 1.6f).roundToInt()
  val bandH = style.computeBandHeight(m, titleLines.size, titleLineH, dateH, card.total != null)

  val canvasW = m.targetW.toDouble()
  val canvasH = (m.targetH + bandH).toDouble()
  UIGraphicsBeginImageContextWithOptions(CGSizeMake(canvasW, canvasH), true, 1.0)
  return try {
    val ctx = UIGraphicsGetCurrentContext() ?: return null
    src.drawInRect(CGRectMake(0.0, 0.0, canvasW, m.targetH.toDouble()))

    fun fillRect(x: Double, y: Double, w: Double, h: Double, argb: Int) {
      CGContextSetRGBFillColor(
        ctx,
        ((argb ushr 16) and 0xFF) / 255.0,
        ((argb ushr 8) and 0xFF) / 255.0,
        (argb and 0xFF) / 255.0,
        ((argb ushr 24) and 0xFF) / 255.0,
      )
      CGContextFillRect(ctx, CGRectMake(x, y, w, h))
    }

    fillRect(0.0, m.targetH.toDouble(), canvasW, bandH.toDouble(), style.COLOR_BG_SLATE)
    fillRect(0.0, m.targetH.toDouble(), canvasW, m.accentH.toDouble(), style.COLOR_GREEN)

    var y = (m.targetH + m.accentH + pad).toDouble()
    val titleAttrs = mapOf<Any?, Any?>(
      NSFontAttributeName to titleFont,
      NSForegroundColorAttributeName to uiColor(style.COLOR_WHITE),
    )
    titleLines.forEach { line ->
      (line as NSString).drawAtPoint(CGPointMake(pad.toDouble(), y), withAttributes = titleAttrs)
      y += titleLineH
    }
    val dateAttrs = mapOf<Any?, Any?>(
      NSFontAttributeName to dateFont,
      NSForegroundColorAttributeName to uiColor(style.COLOR_DATE),
    )
    (card.date as NSString).drawAtPoint(CGPointMake(pad.toDouble(), y), withAttributes = dateAttrs)
    y += dateH + m.gap

    val n = card.stats.size.coerceAtLeast(1)
    val tileW = (contentW - m.tileGap * (n - 1)) / n
    card.stats.forEachIndexed { i, stat ->
      val left = (pad + i * (tileW + m.tileGap)).toDouble()
      val rect = CGRectMake(left, y, tileW.toDouble(), m.tileH.toDouble())
      val path = UIBezierPath.bezierPathWithRoundedRect(rect, cornerRadius = m.tileCorner.toDouble())
      uiColor(if (stat.emphasized) style.COLOR_TILE_EMPH else style.COLOR_TILE_DEFAULT).setFill()
      path.fill()

      val lbl = stat.label.uppercase()
      val lblAttrs = mapOf<Any?, Any?>(
        NSFontAttributeName to labelFont,
        NSForegroundColorAttributeName to uiColor(style.COLOR_LABEL),
      )
      val lw = textWidth(lbl, labelFont)
      (lbl as NSString).drawAtPoint(
        CGPointMake(left + (tileW - lw) / 2.0, y + m.tileH * 0.16),
        withAttributes = lblAttrs,
      )

      var size = fs * 1.05f
      var vf = font(size, bold = true)
      while (textWidth(stat.value, vf) > tileW - fs && size > 10f) {
        size -= 1f
        vf = font(size, bold = true)
      }
      val vAttrs = mapOf<Any?, Any?>(
        NSFontAttributeName to vf,
        NSForegroundColorAttributeName to uiColor(if (stat.emphasized) style.COLOR_EMPH_TEXT else style.COLOR_WHITE),
      )
      val vw = textWidth(stat.value, vf)
      (stat.value as NSString).drawAtPoint(
        CGPointMake(left + (tileW - vw) / 2.0, y + m.tileH * 0.48),
        withAttributes = vAttrs,
      )
    }
    y += m.tileH

    card.total?.let { total ->
      y += m.gap
      val pillRect = CGRectMake(pad.toDouble(), y, contentW.toDouble(), m.pillH.toDouble())
      val pillPath = UIBezierPath.bezierPathWithRoundedRect(pillRect, cornerRadius = (m.pillH / 2.0))
      uiColor(style.COLOR_GREEN).setFill()
      pillPath.fill()

      val inner = m.pillH * 0.6
      val lf = font(fs * 0.7f, bold = true)
      val lAttrs = mapOf<Any?, Any?>(
        NSFontAttributeName to lf,
        NSForegroundColorAttributeName to uiColor(style.COLOR_PILL_DARK),
      )
      val labelW = textWidth(style.TOTAL_VALUE_LABEL, lf)
      (style.TOTAL_VALUE_LABEL as NSString).drawAtPoint(
        CGPointMake(pad + inner, y + (m.pillH - lf.lineHeight) / 2.0),
        withAttributes = lAttrs,
      )
      var size = fs * 1.35f
      var vf = font(size, bold = true)
      while (textWidth(total.value, vf) > contentW - inner * 2 - labelW && size > 10f) {
        size -= 1f
        vf = font(size, bold = true)
      }
      val vAttrs = mapOf<Any?, Any?>(
        NSFontAttributeName to vf,
        NSForegroundColorAttributeName to uiColor(style.COLOR_PILL_DARK),
      )
      val vw = textWidth(total.value, vf)
      (total.value as NSString).drawAtPoint(
        CGPointMake(pad + contentW - inner - vw, y + (m.pillH - vf.lineHeight) / 2.0),
        withAttributes = vAttrs,
      )
    }

    UIGraphicsGetImageFromCurrentImageContext()
  } finally {
    UIGraphicsEndImageContext()
  }
}

@OptIn(ExperimentalForeignApi::class)
private fun ByteArray.toIosNSData(): NSData {
  if (isEmpty()) return NSData()
  return usePinned { pinned ->
    NSData.create(bytes = pinned.addressOf(0), length = size.toULong())
  }
}
