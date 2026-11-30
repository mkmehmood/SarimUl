package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Port of web `modules/prod-photos.js`:
 * Bakes a dark slate caption footer with production record metadata onto each selected image,
 * writes temporary JPEGs into `cacheDir/exports/`, and shares via [DirectShare].
 */
object CaptionedPhotoRenderer {
  data class CaptionField(val label: String, val value: String)

  private fun decodeUriBitmap(context: Context, uriStr: String): Bitmap? {
    val clean = uriStr.trim()
    if (clean.isEmpty()) return null
    if (clean.startsWith("data:image", ignoreCase = true)) {
      val commaIdx = clean.indexOf(',')
      if (commaIdx > 0) {
        val rawBytes = runCatching { Base64.decode(clean.substring(commaIdx + 1), Base64.DEFAULT) }.getOrNull()
        if (rawBytes != null) {
          return decodeBoundedBytes(rawBytes)
        }
      }
      return null
    }
    val uri = Uri.parse(clean)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { stream ->
      BitmapFactory.decodeStream(stream, null, bounds)
    } ?: return null
    var sample = 1
    while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 1600) {
      sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return context.contentResolver.openInputStream(uri)?.use { stream ->
      BitmapFactory.decodeStream(stream, null, opts)
    }
  }

  private fun decodeBoundedBytes(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 1600) {
      sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
  }

  fun bakeCaptionFooter(
    source: Bitmap,
    headerTitle: String,
    fields: List<CaptionField>,
  ): Bitmap {
    val w = source.width.coerceAtLeast(600)
    val scale = w.toFloat() / source.width.coerceAtLeast(1).toFloat()
    val imgH = (source.height * scale).toInt().coerceAtLeast(360)

    val rows = fields.chunked(2)
    val padX = (w * 0.045f).coerceAtLeast(24f)
    val headerSize = (w * 0.026f).coerceIn(18f, 34f)
    val labelSize = (w * 0.020f).coerceIn(14f, 24f)
    val valueSize = (w * 0.024f).coerceIn(16f, 28f)
    val lineGap = valueSize * 2.15f
    val footerH = (padX * 1.4f + headerSize * 1.8f + rows.size * lineGap + padX * 0.6f).toInt().coerceAtLeast(130)

    val out = Bitmap.createBitmap(w, imgH + footerH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)

    val scaledRect = android.graphics.Rect(0, 0, w, imgH)
    canvas.drawBitmap(source, null, scaledRect, Paint(Paint.FILTER_BITMAP_FLAG))

    val bgPaint = Paint().apply {
      color = Color.rgb(15, 23, 42) // #0f172a matching web prod-photos.js
      style = Paint.Style.FILL
    }
    canvas.drawRect(0f, imgH.toFloat(), w.toFloat(), (imgH + footerH).toFloat(), bgPaint)

    val accentLine = Paint().apply {
      color = Color.rgb(52, 211, 153)
      strokeWidth = (w * 0.004f).coerceAtLeast(3f)
    }
    canvas.drawLine(0f, imgH.toFloat(), w.toFloat(), imgH.toFloat(), accentLine)

    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.rgb(52, 211, 153)
      textSize = headerSize
      isFakeBoldText = true
    }
    val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.rgb(148, 163, 184)
      textSize = labelSize
    }
    val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.rgb(248, 250, 252) // #f8fafc
      textSize = valueSize
      isFakeBoldText = true
    }

    var y = imgH + padX * 0.9f + headerSize
    canvas.drawText(headerTitle, padX, y, titlePaint)
    y += headerSize * 0.95f

    val colW = (w - padX * 2f) / 2f
    rows.forEach { pair ->
      pair.forEachIndexed { idx, field ->
        val x = padX + idx * colW
        canvas.drawText(field.label.uppercase(), x, y + labelSize, labelPaint)
        canvas.drawText(field.value, x, y + labelSize + valueSize + 4f, valPaint)
      }
      y += lineGap
    }

    return out
  }

  suspend fun renderAndShare(
    context: Context,
    uris: List<String>,
    headerTitle: String,
    fields: List<CaptionField>,
    summaryText: String = "",
    filePrefix: String = "production_photo",
  ): ShareOutcome = withContext(Dispatchers.IO) {
    val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
    val ts = System.currentTimeMillis()
    val files = mutableListOf<File>()
    uris.forEachIndexed { idx, uriStr ->
      val bmp = runCatching { decodeUriBitmap(context, uriStr) }.getOrNull() ?: return@forEachIndexed
      val rendered = bakeCaptionFooter(bmp, headerTitle, fields)
      val outFile = File(exportDir, "${filePrefix}_${idx + 1}_$ts.jpg")
      FileOutputStream(outFile).use { fos ->
        rendered.compress(Bitmap.CompressFormat.JPEG, 92, fos)
      }
      if (rendered !== bmp) rendered.recycle()
      bmp.recycle()
      files += outFile
    }
    if (files.isEmpty()) return@withContext ShareOutcome.FAILED
    withContext(Dispatchers.Main) {
      DirectShare.shareFiles(
        context = context,
        files = files,
        mime = "image/jpeg",
        text = summaryText,
        title = headerTitle,
      )
    }
  }
}
