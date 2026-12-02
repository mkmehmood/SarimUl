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

  /** Statement-style (Urdu, RTL) message shared with the photos: one block per store per day. */
  fun formatSummaryText(entries: List<ProductionEntryEntity>, privacyHidden: Boolean): String =
    SarimProductionCaptions.groupByDayAndStore(entries).joinToString("\n\n") { group ->
      val columns = listOf(
        PdfColumn("Item", 100f),
        PdfColumn("Value", 100f, right = true),
      )
      val rows = buildList {
        add(listOf("Gross Weight", SarimFormat.formatKg(group.grossWeightKg)))
        add(listOf("Container", SarimFormat.formatKg(group.containerWeightKg)))
        add(listOf("Net Weight", SarimFormat.formatKg(group.netWeightKg)))
        if (!privacyHidden) {
          add(listOf("Total Value", SarimFormat.formatRs(group.totalValue, false, false)))
        }
      }
      StatementShare.buildReportText(
        title = "Production Record",
        name = group.storeName,
        phone = "",
        dateLabel = group.dateLabel,
        rangeLabel = group.dateLabel,
        columns = columns,
        rows = rows,
        summary = emptyList(),
        closingLabel = "",
        closingValue = "",
      )
    }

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
      val captionRows = SarimProductionCaptions.buildCaptionRows(group, privacyHidden)
      val safeStore = group.storeName.replace(Regex("\\W+"), "")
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
          val captioned = renderCaptionedBitmap(src, captionRows)
          if (captioned !== src) src.recycle()
          counter++
          val outFile = File(dir, "production-${group.dateLabel}-${safeStore}-$counter.jpg")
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
   * Dark slate caption band with a green accent bar: letter-spaced business title, hairline divider, then
   * label / value rows (muted label left, bold value right-aligned). Net and Value are emphasised in mint.
   * The store name is never drawn.
   */
  private fun renderCaptionedBitmap(src: Bitmap, rows: List<SarimProductionCaptions.CaptionRow>): Bitmap {
    val targetW = src.width.coerceAtMost(1280).coerceAtLeast(480)
    val scale = targetW.toFloat() / src.width.toFloat().coerceAtLeast(1f)
    val targetH = (src.height * scale).roundToInt().coerceAtLeast(240)
    val pad = (targetW * 0.04f).roundToInt().coerceAtLeast(20)
    val fontSize = (targetW * 0.03f).coerceIn(20f, 36f)

    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.WHITE
      textSize = fontSize * 0.9f
      isFakeBoldText = true
      letterSpacing = 0.08f
    }
    val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.argb(185, 226, 232, 240)
      textSize = fontSize * 0.88f
    }
    val valuePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.WHITE
      textSize = fontSize
      isFakeBoldText = true
    }
    val emphasisPaint = TextPaint(valuePaint).apply {
      color = Color.rgb(134, 239, 172)
      textSize = fontSize * 1.12f
    }

    val titleLines = wrapWords(SarimProductionCaptions.BUSINESS_TITLE, titlePaint, (targetW - pad * 2).toFloat())
    val titleLineH = (titlePaint.textSize * 1.3f).roundToInt()
    val rowH = (fontSize * 1.65f).roundToInt()
    val dividerGap = (pad * 0.55f).roundToInt()
    val accentH = (fontSize * 0.2f).roundToInt().coerceAtLeast(5)
    val bandH = accentH + pad + titleLines.size * titleLineH + dividerGap * 2 + rows.size * rowH + pad / 2

    val out = Bitmap.createBitmap(targetW, targetH + bandH, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    c.drawBitmap(src, null, android.graphics.Rect(0, 0, targetW, targetH), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))

    c.drawRect(0f, targetH.toFloat(), targetW.toFloat(), (targetH + bandH).toFloat(), Paint().apply { color = Color.rgb(15, 23, 42) })
    c.drawRect(0f, targetH.toFloat(), targetW.toFloat(), (targetH + accentH).toFloat(), Paint().apply { color = Color.rgb(40, 167, 69) })

    var y = targetH + accentH + pad + titlePaint.textSize
    titleLines.forEach { line ->
      c.drawText(line, pad.toFloat(), y, titlePaint)
      y += titleLineH
    }
    y += dividerGap - titlePaint.textSize * 0.35f
    c.drawRect(
      pad.toFloat(), y, (targetW - pad).toFloat(), y + 2f,
      Paint().apply { color = Color.argb(70, 148, 163, 184) },
    )
    y += dividerGap + fontSize * 0.7f

    rows.forEach { row ->
      val vp = if (row.emphasized) emphasisPaint else valuePaint
      c.drawText(row.label, pad.toFloat(), y, labelPaint)
      c.drawText(row.value, targetW - pad - vp.measureText(row.value), y, vp)
      y += rowH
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
