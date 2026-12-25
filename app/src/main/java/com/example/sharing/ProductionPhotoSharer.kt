package com.example.sharing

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
import com.example.data.local.codec.JsonCodecs
import com.example.data.local.ProductionEntryEntity
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.util.SarimProductionCaptions
import com.example.util.ShareOutcome

/**
 * Renders a statement-green metadata caption footer onto each
 * production photo (Date, Gross/Container/Net weight, and Value unless redacted; never store, cost or profit),
 * saves JPEG files into cache, copies summary text to the clipboard, and shares multi-file intents.
 */
object ProductionPhotoSharer {
  fun buildCaptionLines(entry: ProductionEntryEntity, privacyHidden: Boolean): List<String> =
    SarimProductionCaptions.buildCaptionLines(entry, privacyHidden)

  fun buildCaptionRows(entry: ProductionEntryEntity, privacyHidden: Boolean): List<SarimProductionCaptions.CaptionRow> =
    SarimProductionCaptions.buildCaptionRows(entry, privacyHidden)

  /** Details shared with the photos: one block per store per day, no store name. */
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
          // Direct data / URI first; then the photo store (cloud-synced entries hold photo keys, and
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
    val style = SarimProductionCaptions.CardStyle
    val m = style.computeMetrics(src.width, src.height)
    val fs = m.fs
    val pad = m.pad
    val contentW = m.contentW.toFloat()

    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      color = style.COLOR_WHITE; textSize = fs * 0.85f; isFakeBoldText = true; letterSpacing = 0.08f
    }
    val datePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      color = style.COLOR_DATE; textSize = fs * 0.9f
    }
    val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      color = style.COLOR_LABEL; textSize = fs * 0.6f; isFakeBoldText = true
      letterSpacing = 0.12f; textAlign = Paint.Align.CENTER
    }
    val statPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      color = style.COLOR_WHITE; textSize = fs * 1.05f; isFakeBoldText = true; textAlign = Paint.Align.CENTER
    }

    val titleLines = style.wrapWords(card.title, contentW) { titlePaint.measureText(it) }
    val titleLineH = (titlePaint.textSize * 1.3f).roundToInt()
    val dateH = (datePaint.textSize * 1.6f).roundToInt()
    val bandH = style.computeBandHeight(m, titleLines.size, titleLineH, dateH, card.total != null)

    val out = Bitmap.createBitmap(m.targetW, m.targetH + bandH, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    c.drawBitmap(src, null, android.graphics.Rect(0, 0, m.targetW, m.targetH), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    c.drawRect(0f, m.targetH.toFloat(), m.targetW.toFloat(), (m.targetH + bandH).toFloat(), Paint().apply { color = style.COLOR_BG_SLATE })
    c.drawRect(0f, m.targetH.toFloat(), m.targetW.toFloat(), (m.targetH + m.accentH).toFloat(), Paint().apply { color = style.COLOR_GREEN })

    var y = (m.targetH + m.accentH + pad).toFloat()
    titleLines.forEach { line ->
      c.drawText(line, pad.toFloat(), y + titlePaint.textSize, titlePaint)
      y += titleLineH
    }
    c.drawText(card.date, pad.toFloat(), y + datePaint.textSize * 1.1f, datePaint)
    y += dateH + m.gap

    // Weight tiles
    val n = card.stats.size.coerceAtLeast(1)
    val tileW = (contentW - m.tileGap * (n - 1)) / n
    card.stats.forEachIndexed { i, stat ->
      val left = pad + i * (tileW + m.tileGap)
      val rect = android.graphics.RectF(left, y, left + tileW, y + m.tileH)
      c.drawRoundRect(
        rect, m.tileCorner, m.tileCorner,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (stat.emphasized) style.COLOR_TILE_EMPH else style.COLOR_TILE_DEFAULT },
      )
      c.drawText(stat.label.uppercase(), rect.centerX(), y + m.tileH * 0.36f, labelPaint)
      val vp = TextPaint(statPaint).apply { if (stat.emphasized) color = style.COLOR_EMPH_TEXT }
      while (vp.measureText(stat.value) > tileW - fs && vp.textSize > 10f) vp.textSize -= 1f
      c.drawText(stat.value, rect.centerX(), y + m.tileH * 0.78f, vp)
    }
    y += m.tileH

    // Total value strip
    card.total?.let { total ->
      y += m.gap
      val rect = android.graphics.RectF(pad.toFloat(), y, (m.targetW - pad).toFloat(), y + m.pillH)
      c.drawRoundRect(rect, m.pillH / 2f, m.pillH / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = style.COLOR_GREEN })
      val lp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = style.COLOR_PILL_DARK; textSize = fs * 0.7f; isFakeBoldText = true; letterSpacing = 0.1f
      }
      val vp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = style.COLOR_PILL_DARK; textSize = fs * 1.35f; isFakeBoldText = true; textAlign = Paint.Align.RIGHT
      }
      val inner = m.pillH * 0.6f
      while (vp.measureText(total.value) > contentW - inner * 2 - lp.measureText(style.TOTAL_VALUE_LABEL) && vp.textSize > 10f) vp.textSize -= 1f
      val base = rect.centerY() - (vp.ascent() + vp.descent()) / 2f
      c.drawText(style.TOTAL_VALUE_LABEL, rect.left + inner, rect.centerY() - (lp.ascent() + lp.descent()) / 2f, lp)
      c.drawText(total.value, rect.right - inner, base, vp)
    }
    return out
  }
}
