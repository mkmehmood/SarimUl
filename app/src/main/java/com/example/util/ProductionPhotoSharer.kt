package com.example.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.text.TextPaint
import android.util.Base64
import com.example.data.local.JsonCodecs
import com.example.data.local.ProductionEntryEntity
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Port of web `modules/prod-photos.js`: renders a statement-green metadata caption footer onto each
 * production photo (Date, Gross/Container/Net weight, and Value unless redacted; never store, cost or profit),
 * saves JPEG files into cache, copies summary text to the clipboard, and shares multi-file intents.
 */
object ProductionPhotoSharer {
  fun buildCaptionLines(entry: ProductionEntryEntity, privacyHidden: Boolean): List<String> =
    SarimProductionCaptions.buildCaptionLines(entry, privacyHidden)

  fun buildCaptionRows(entry: ProductionEntryEntity, privacyHidden: Boolean): List<SarimProductionCaptions.CaptionRow> =
    SarimProductionCaptions.buildCaptionRows(entry, privacyHidden)

  /** Details shared with the photos (web `shareProdPhotos` text): one block per store per day, no store name. */
  fun formatSummaryText(entries: List<ProductionEntryEntity>, privacyHidden: Boolean): String =
    SarimProductionCaptions.buildSummaryText(entries, privacyHidden)

  /** Renders every photo of each store/day group with that group's combined caption. */
  suspend fun createCaptionedFiles(
    context: Context,
    entries: List<ProductionEntryEntity>,
    privacyHidden: Boolean,
    resolve: (suspend (String) -> String?)? = null,
  ): List<File> = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "photos").apply { mkdirs() }
    val outFiles = mutableListOf<File>()
    var counter = 0
    for (group in SarimProductionCaptions.groupByDayAndStore(entries)) {
      val captionCard = SarimProductionCaptions.buildCaptionCard(group, privacyHidden)
      for (entry in group.entries) {
        val uris = JsonCodecs.decodeStrings(entry.photoUrisJson)
        for ((idx, uriStr) in uris.withIndex()) {
          // Direct data / URI first; then the photo store (web-synced entries hold photo keys, and
          // Android mirrors every attached photo under "prod:<id>:<index>").
          var src = decodeSourceBitmap(context, uriStr)
          if (src == null && resolve != null) {
            for (key in listOf(uriStr, "prod:${entry.id}:$idx")) {
              val data = resolve(key) ?: continue
              src = decodeSourceBitmap(context, data)
              if (src != null) break
            }
          }
          if (src == null) continue
          val captioned = renderCaptionedBitmap(src, captionCard)
          if (captioned !== src) src.recycle()
          counter++
          val outFile = File(dir, "production-${group.dateLabel}-$counter.jpg")
          runCatching {
            FileOutputStream(outFile).use { fos ->
              captioned.compress(Bitmap.CompressFormat.JPEG, 90, fos)
            }
            outFiles.add(outFile)
          }
          captioned.recycle()
        }
      }
    }
    outFiles
  }

  suspend fun shareCaptionedPhotos(
    context: Context,
    entries: List<ProductionEntryEntity>,
    privacyHidden: Boolean,
    resolve: (suspend (String) -> String?)? = null,
  ): Result<Pair<Int, ShareOutcome>> = runCatching {
    val files = createCaptionedFiles(context, entries, privacyHidden, resolve)
    require(files.isNotEmpty()) {
      "The saved photo(s) can no longer be read (the original file was removed). Re-attach the photo to this record and try again."
    }
    val summary = formatSummaryText(entries.filter { JsonCodecs.decodeStrings(it.photoUrisJson).isNotEmpty() }, privacyHidden)
    withContext(Dispatchers.Main) {
      runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("Production details", summary))
      }
    }
    val outcome = DirectShare.shareFiles(
      context = context,
      files = files,
      mime = "image/jpeg",
      text = summary,
      title = if (files.size == 1) "Share Production Photo" else "Share ${files.size} Production Photos",
    )
    files.size to outcome
  }

  private fun decodeSourceBitmap(context: Context, uriStr: String): Bitmap? {
    val raw = uriStr.trim()
    if (raw.isEmpty()) return null
    val trimmed = if (raw.startsWith("/")) "file://$raw" else raw
    return runCatching {
      val rawBytes: ByteArray? = if (trimmed.startsWith("data:", ignoreCase = true)) {
        val comma = trimmed.indexOf(',')
        if (comma > 0) Base64.decode(trimmed.substring(comma + 1), Base64.DEFAULT) else null
      } else {
        null
      }
      if (rawBytes != null) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val sample = computeInSampleSize(bounds.outWidth, bounds.outHeight, 1600)
        BitmapFactory.decodeByteArray(
          rawBytes,
          0,
          rawBytes.size,
          BitmapFactory.Options().apply { inSampleSize = sample },
        )
      } else {
        val uri = Uri.parse(trimmed)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val sample = computeInSampleSize(bounds.outWidth, bounds.outHeight, 1600)
        val bmp = context.contentResolver.openInputStream(uri)?.use {
          BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val orientation = context.contentResolver.openInputStream(uri)?.use {
          ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        rotateIfNeeded(bmp, orientation)
      }
    }.getOrNull()
  }

  private fun computeInSampleSize(w: Int, h: Int, maxDim: Int): Int {
    var sample = 1
    while ((w / sample) > maxDim * 2 || (h / sample) > maxDim * 2) {
      sample *= 2
    }
    return sample.coerceAtLeast(1)
  }

  private fun rotateIfNeeded(bmp: Bitmap, orientation: Int): Bitmap {
    val deg = when (orientation) {
      ExifInterface.ORIENTATION_ROTATE_90 -> 90f
      ExifInterface.ORIENTATION_ROTATE_180 -> 180f
      ExifInterface.ORIENTATION_ROTATE_270 -> 270f
      else -> 0f
    }
    if (deg == 0f) return bmp
    val m = Matrix().apply { postRotate(deg) }
    val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    if (rotated !== bmp) bmp.recycle()
    return rotated
  }

  /**
   * Card-style caption: green accent bar, letter-spaced business title with the date beneath, one rounded tile
   * per weight (Gross / Container / Net — Net highlighted) and a full-width green "Total value" strip.
   * The store name is never drawn.
   */
  private fun renderCaptionedBitmap(src: Bitmap, card: SarimProductionCaptions.CaptionCard): Bitmap {
    val targetW = src.width.coerceAtMost(1280).coerceAtLeast(480)
    val scale = targetW.toFloat() / src.width.toFloat().coerceAtLeast(1f)
    val targetH = (src.height * scale).roundToInt().coerceAtLeast(240)
    val pad = (targetW * 0.04f).roundToInt().coerceAtLeast(20)
    val fs = (targetW * 0.03f).coerceIn(20f, 36f)
    val contentW = (targetW - pad * 2).toFloat()

    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.WHITE; textSize = fs * 0.85f; isFakeBoldText = true; letterSpacing = 0.08f
    }
    val datePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.argb(200, 203, 213, 225); textSize = fs * 0.9f
    }
    val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.argb(200, 148, 163, 184); textSize = fs * 0.6f; isFakeBoldText = true
      letterSpacing = 0.12f; textAlign = Paint.Align.CENTER
    }
    val statPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.WHITE; textSize = fs * 1.05f; isFakeBoldText = true; textAlign = Paint.Align.CENTER
    }

    val titleLines = wrapWords(card.title, titlePaint, contentW)
    val titleLineH = (titlePaint.textSize * 1.3f).roundToInt()
    val dateH = (datePaint.textSize * 1.6f).roundToInt()
    val gap = (pad * 0.5f).roundToInt()
    val tileGap = (pad * 0.35f).roundToInt()
    val tileH = (fs * 3.0f).roundToInt()
    val pillH = (fs * 2.5f).roundToInt()
    val accentH = (fs * 0.2f).roundToInt().coerceAtLeast(5)
    val bandH = accentH + pad + titleLines.size * titleLineH + dateH + gap + tileH +
      (if (card.total != null) gap + pillH else 0) + pad

    val out = Bitmap.createBitmap(targetW, targetH + bandH, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    c.drawBitmap(src, null, android.graphics.Rect(0, 0, targetW, targetH), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    c.drawRect(0f, targetH.toFloat(), targetW.toFloat(), (targetH + bandH).toFloat(), Paint().apply { color = Color.rgb(15, 23, 42) })
    c.drawRect(0f, targetH.toFloat(), targetW.toFloat(), (targetH + accentH).toFloat(), Paint().apply { color = Color.rgb(40, 167, 69) })

    var y = (targetH + accentH + pad).toFloat()
    titleLines.forEach { line ->
      c.drawText(line, pad.toFloat(), y + titlePaint.textSize, titlePaint)
      y += titleLineH
    }
    c.drawText(card.date, pad.toFloat(), y + datePaint.textSize * 1.1f, datePaint)
    y += dateH + gap

    // Weight tiles
    val n = card.stats.size.coerceAtLeast(1)
    val tileW = (contentW - tileGap * (n - 1)) / n
    val corner = fs * 0.55f
    card.stats.forEachIndexed { i, stat ->
      val left = pad + i * (tileW + tileGap)
      val rect = android.graphics.RectF(left, y, left + tileW, y + tileH)
      c.drawRoundRect(
        rect, corner, corner,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (stat.emphasized) Color.rgb(22, 101, 52) else Color.rgb(30, 41, 59) },
      )
      c.drawText(stat.label.uppercase(), rect.centerX(), y + tileH * 0.36f, labelPaint)
      val vp = TextPaint(statPaint).apply { if (stat.emphasized) color = Color.rgb(134, 239, 172) }
      while (vp.measureText(stat.value) > tileW - fs && vp.textSize > 10f) vp.textSize -= 1f
      c.drawText(stat.value, rect.centerX(), y + tileH * 0.78f, vp)
    }
    y += tileH

    // Total value strip
    card.total?.let { total ->
      y += gap
      val rect = android.graphics.RectF(pad.toFloat(), y, (targetW - pad).toFloat(), y + pillH)
      c.drawRoundRect(rect, pillH / 2f, pillH / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(40, 167, 69) })
      val dark = Color.rgb(4, 22, 11)
      val lp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = dark; textSize = fs * 0.7f; isFakeBoldText = true; letterSpacing = 0.1f
      }
      val vp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = dark; textSize = fs * 1.35f; isFakeBoldText = true; textAlign = Paint.Align.RIGHT
      }
      val inner = pillH * 0.6f
      while (vp.measureText(total.value) > contentW - inner * 2 - lp.measureText("TOTAL VALUE") && vp.textSize > 10f) vp.textSize -= 1f
      val base = rect.centerY() - (vp.ascent() + vp.descent()) / 2f
      c.drawText("TOTAL VALUE", rect.left + inner, rect.centerY() - (lp.ascent() + lp.descent()) / 2f, lp)
      c.drawText(total.value, rect.right - inner, base, vp)
    }
    return out
  }

  private fun wrapWords(text: String, paint: Paint, maxW: Float): List<String> {
    val words = text.split(" ")
    val out = mutableListOf<String>()
    var cur = ""
    for (w in words) {
      val next = if (cur.isEmpty()) w else "$cur $w"
      if (paint.measureText(next) > maxW && cur.isNotEmpty()) {
        out.add(cur)
        cur = w
      } else {
        cur = next
      }
    }
    if (cur.isNotEmpty()) out.add(cur)
    return out
  }
}
