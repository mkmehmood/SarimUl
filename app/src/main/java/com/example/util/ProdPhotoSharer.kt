package com.example.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.util.Base64
import com.example.data.local.JsonCodecs
import com.example.data.local.PhotoRecordEntity
import com.example.data.local.ProductionEntryEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Port of web `modules/prod-photos.js`:
 * Scales each selected production photo (max width 1280 px), renders a dark `#0F172A` bottom band
 * with Date, Gross Weight, Container, Net Weight, and Total Value (omitted when [hideMoney] is true),
 * copies the text summary to clipboard, and shares the JPEG files via WhatsApp / Android Share Sheet.
 */
object ProdPhotoSharer {
  private const val MAX_WIDTH = 1280
  private const val BAND_BG_COLOR = 0xFF0F172A.toInt()
  private const val BAND_TEXT_COLOR = 0xFFF8FAFC.toInt()

  data class PreparedShare(
    val files: List<File>,
    val summaryText: String,
    val photoCount: Int,
  )

  fun buildCaptionLines(entry: ProductionEntryEntity, hideMoney: Boolean): List<String> = buildList {
    val dateText = entry.dateStr.ifBlank { SarimFormat.dateInput(entry.dateEpoch) }
    add("Date: $dateText")
    add("Gross Weight: ${SarimFormat.formatQty(entry.grossWeightKg)} kg")
    add("Container: ${SarimFormat.formatQty(entry.containerWeightKg)} kg")
    add("Net Weight: ${SarimFormat.formatQty(entry.netWeightKg)} kg")
    if (!hideMoney) {
      add("Total Value: ${SarimFormat.formatRs(entry.totalValue)}")
    }
  }

  private fun decodeBitmap(
    context: Context,
    uriString: String,
    photoLookup: Map<String, PhotoRecordEntity>,
  ): Bitmap? {
    val clean = uriString.trim()
    if (clean.isEmpty()) return null
    val resolvedData = when {
      clean.startsWith("data:image", ignoreCase = true) -> clean
      clean.startsWith("prod:") -> photoLookup[clean]?.data ?: clean
      else -> clean
    }
    return runCatching {
      if (resolvedData.startsWith("data:image", ignoreCase = true)) {
        val comma = resolvedData.indexOf(',')
        if (comma <= 0) return@runCatching null
        val bytes = Base64.decode(resolvedData.substring(comma + 1), Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
      } else if (resolvedData.startsWith("/")) {
        BitmapFactory.decodeFile(resolvedData)
      } else {
        val uri = Uri.parse(resolvedData)
        context.contentResolver.openInputStream(uri)?.use { stream ->
          BitmapFactory.decodeStream(stream)
        }
      }
    }.getOrNull()
  }

  private fun wrapTextLines(paint: Paint, text: String, maxWidth: Float): List<String> {
    if (paint.measureText(text) <= maxWidth) return listOf(text)
    val words = text.split(' ')
    val lines = mutableListOf<String>()
    var current = StringBuilder()
    for (w in words) {
      val candidate = if (current.isEmpty()) w else "$current $w"
      if (paint.measureText(candidate) <= maxWidth) {
        current = StringBuilder(candidate)
      } else {
        if (current.isNotEmpty()) lines += current.toString()
        current = StringBuilder(w)
      }
    }
    if (current.isNotEmpty()) lines += current.toString()
    return lines
  }

  private fun renderCaptionedBitmap(source: Bitmap, captionLines: List<String>): Bitmap {
    val scale = if (source.width > MAX_WIDTH) MAX_WIDTH.toFloat() / source.width.toFloat() else 1f
    val w = (source.width * scale).toInt().coerceAtLeast(320)
    val h = (source.height * scale).toInt().coerceAtLeast(240)
    val scaled = if (scale < 1f) Bitmap.createScaledBitmap(source, w, h, true) else source

    val pad = (w * 0.03f).toInt().coerceAtLeast(16)
    val baseFontSize = (w * 0.034f).coerceAtLeast(20f)
    val bodyFontSize = baseFontSize * 0.9f
    val lineHeight = (baseFontSize * 1.32f)

    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = BAND_TEXT_COLOR
      textSize = baseFontSize
      typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    val wrapped = captionLines.flatMap { wrapTextLines(paint, it, (w - pad * 2).toFloat()) }
    val bandH = (pad * 2 + wrapped.size * lineHeight).toInt().coerceAtLeast(60)

    val out = Bitmap.createBitmap(w, h + bandH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(Color.BLACK)
    canvas.drawBitmap(scaled, 0f, 0f, null)

    val bandPaint = Paint().apply { color = BAND_BG_COLOR }
    canvas.drawRect(0f, h.toFloat(), w.toFloat(), (h + bandH).toFloat(), bandPaint)

    val fm = paint.fontMetrics
    var y = h.toFloat() + pad.toFloat() - fm.ascent
    wrapped.forEachIndexed { idx, line ->
      paint.textSize = if (idx == 0) baseFontSize else bodyFontSize
      paint.typeface = Typeface.create(Typeface.SANS_SERIF, if (idx == 0) Typeface.BOLD else Typeface.NORMAL)
      canvas.drawText(line, pad.toFloat(), y, paint)
      y += lineHeight
    }

    if (scaled !== source) scaled.recycle()
    return out
  }

  suspend fun prepareAndShare(
    context: Context,
    entries: List<ProductionEntryEntity>,
    photoRecords: List<PhotoRecordEntity>,
    hideMoney: Boolean,
  ): Result<String> = withContext(Dispatchers.IO) {
    if (entries.isEmpty()) {
      return@withContext Result.failure(IllegalArgumentException("Select at least one entry with photos."))
    }
    val photoLookup = photoRecords.associateBy { it.photoKey }
    val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
    val outFiles = mutableListOf<File>()
    val textBlocks = mutableListOf<String>()

    entries.forEach { entry ->
      val uris = JsonCodecs.decodeStrings(entry.photoUrisJson)
      if (uris.isEmpty()) return@forEach
      val capLines = buildCaptionLines(entry, hideMoney)
      textBlocks += capLines.joinToString("\n")
      val safeStore = entry.storeName.ifBlank { entry.storeKey }.replace(Regex("\\W+"), "")
      val dateSlug = entry.dateStr.ifBlank { SarimFormat.dateInput(entry.dateEpoch) }
      uris.forEach { uriStr ->
        val bmp = decodeBitmap(context, uriStr, photoLookup) ?: return@forEach
        val captioned = renderCaptionedBitmap(bmp, capLines)
        val file = File(exportDir, "production-$dateSlug-$safeStore-${outFiles.size + 1}.jpg")
        FileOutputStream(file).use { out ->
          captioned.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        captioned.recycle()
        bmp.recycle()
        outFiles += file
      }
    }

    if (outFiles.isEmpty()) {
      return@withContext Result.failure(IllegalStateException("No readable photos found for the selected entries."))
    }

    val summary = textBlocks.joinToString("\n\n")
    withContext(Dispatchers.Main) {
      runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("Production details", summary))
      }
      val outcome = DirectShare.shareFiles(
        context = context,
        files = outFiles,
        mime = "image/jpeg",
        text = summary,
        title = "Production photos",
      )
      if (outcome == ShareOutcome.FAILED) {
        Result.failure(IllegalStateException("Could not open share sheet."))
      } else {
        val plural = if (outFiles.size == 1) "" else "s"
        Result.success("Shared ${outFiles.size} photo$plural — details copied, paste if needed")
      }
    }
  }
}
