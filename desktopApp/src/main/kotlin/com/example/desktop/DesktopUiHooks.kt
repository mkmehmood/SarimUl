package com.example.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.JsonCodecs
import com.example.data.local.ProductionEntryEntity
import com.example.ui.components.SarimPhotoAttachments
import com.example.ui.components.SarimPlatformUiHooks
import com.example.ui.theme.LocalSarimPalette
import com.example.util.SarimFormat
import com.example.util.SarimProductionCaptions
import com.example.util.SarimProductionPhotoShare
import com.example.util.ShareOutcome
import java.awt.Color as AwtColor
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Font as AwtFont
import java.awt.Frame
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Installs desktop file dialogs, OSM route map, photo picker, production photo export, and backup persistence. */
fun installDesktopPlatformUiHooks(home: File = File(System.getProperty("user.home"), ".sarim")) {
  SarimPhotoAttachments.bar = { photoUris, onAddUris, onClearAll, onViewPhotos, modifier, onError, compact ->
    DesktopPhotoAttachmentBar(photoUris, onAddUris, onClearAll, onViewPhotos, modifier, onError, compact)
  }

  SarimProductionPhotoShare.handler = { entries, privacyHidden, resolve ->
    shareDesktopCaptionedPhotos(home, entries, privacyHidden, resolve)
  }

  SarimPlatformUiHooks.repMapCard = { mappedPins, dayPinsCount, selectedDateEpoch, selectedPinId, hideMoney, onSelectPin ->
    DesktopOsmMapCard(
      mappedPins = mappedPins,
      dayPinsCount = dayPinsCount,
      selectedDateEpoch = selectedDateEpoch,
      selectedPinId = selectedPinId,
      hideMoney = hideMoney,
      onSelectPin = onSelectPin,
    )
  }

  SarimPlatformUiHooks.rememberLocationSaveRunner = { { after -> after() } }
  SarimPlatformUiHooks.rememberAddressLocator = { onResult ->
    { onResult(null, "GPS address lookup is available on mobile devices; enter address manually.") }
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

  SarimPlatformUiHooks.updateAccountPassword = { viewModel, acct, currentPassword, newPassword, onDismissDialog, onInlineError ->
    viewModel.updateRegisteredAccountPassword(
      context = Unit,
      credentialManager = Unit,
      acct = acct,
      currentPassword = currentPassword,
      newPassword = newPassword,
      onDismissDialog = onDismissDialog,
      onInlineError = onInlineError,
    )
  }
}

private suspend fun shareDesktopCaptionedPhotos(
  home: File,
  entries: List<ProductionEntryEntity>,
  privacyHidden: Boolean,
  resolve: (suspend (String) -> String?)?,
): Result<Pair<Int, ShareOutcome>> = withContext(Dispatchers.IO) {
  runCatching {
    val exportDir = File(home, "exports").apply { mkdirs() }
    val outFiles = mutableListOf<File>()
    var counter = 0
    for (group in SarimProductionCaptions.groupByDayAndStore(entries)) {
      val captionCard = SarimProductionCaptions.buildCaptionCard(group, privacyHidden)
      for (entry in group.entries) {
        val uris = JsonCodecs.decodeStrings(entry.photoUrisJson)
        for ((idx, uriStr) in uris.withIndex()) {
          var src = decodeDesktopImage(uriStr)
          if (src == null && resolve != null) {
            for (key in listOf(uriStr, "prod:${entry.id}:$idx")) {
              val resolved = resolve(key) ?: continue
              src = decodeDesktopImage(resolved)
              if (src != null) break
            }
          }
          if (src == null) continue
          val captioned = renderDesktopCaptionedImage(src, captionCard)
          counter++
          val outFile = File(exportDir, "production-${group.dateLabel}-$counter.jpg")
          ImageIO.write(captioned, "jpg", outFile)
          outFiles.add(outFile)
        }
      }
    }
    require(outFiles.isNotEmpty()) {
      "The saved photo(s) could not be read on this computer. Re-attach the photo and try again."
    }
    runCatching {
      if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
        Desktop.getDesktop().open(if (outFiles.size == 1) outFiles.first() else exportDir)
      }
    }
    outFiles.size to ShareOutcome.SHARED_CHOOSER
  }
}

private fun decodeDesktopImage(uriOrData: String): BufferedImage? = runCatching {
  val raw = uriOrData.trim()
  if (raw.isEmpty()) return null
  when {
    raw.startsWith("data:", ignoreCase = true) -> {
      val comma = raw.indexOf(',')
      if (comma <= 0) return null
      val bytes = Base64.getDecoder().decode(raw.substring(comma + 1).replace("\\s+".toRegex(), ""))
      ImageIO.read(ByteArrayInputStream(bytes))
    }
    raw.startsWith("file:", ignoreCase = true) -> ImageIO.read(File(URI(raw)))
    raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true) ->
      ImageIO.read(URI(raw).toURL())
    else -> File(raw).takeIf { it.exists() }?.let { ImageIO.read(it) }
  }
}.getOrNull()

private fun renderDesktopCaptionedImage(src: BufferedImage, card: SarimProductionCaptions.CaptionCard): BufferedImage {
  val targetW = src.width.coerceAtMost(1280).coerceAtLeast(480)
  val scale = targetW.toFloat() / src.width.toFloat().coerceAtLeast(1f)
  val targetH = (src.height * scale).roundToInt().coerceAtLeast(240)
  val pad = (targetW * 0.04f).roundToInt().coerceAtLeast(20)
  val fs = (targetW * 0.03f).coerceIn(20f, 36f)
  val contentW = targetW - pad * 2

  fun font(size: Float, bold: Boolean = false, tracking: Float = 0f): AwtFont =
    AwtFont(AwtFont.SANS_SERIF, if (bold) AwtFont.BOLD else AwtFont.PLAIN, size.roundToInt())
      .let { if (tracking != 0f) it.deriveFont(mapOf(java.awt.font.TextAttribute.TRACKING to tracking)) else it }

  val titleFont = font(fs * 0.85f, bold = true, tracking = 0.08f)
  val dateFont = font(fs * 0.9f)
  val labelFont = font(fs * 0.6f, bold = true, tracking = 0.12f)

  // Wrap the business title (needs font metrics, so measure on a scratch graphics).
  val scratch = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics()
  val titleLines = try {
    val fm = scratch.getFontMetrics(titleFont)
    val lines = mutableListOf<String>()
    var cur = ""
    for (w in card.title.split(" ")) {
      val next = if (cur.isEmpty()) w else "$cur $w"
      if (fm.stringWidth(next) > contentW && cur.isNotEmpty()) { lines += cur; cur = w } else cur = next
    }
    if (cur.isNotEmpty()) lines += cur
    lines
  } finally {
    scratch.dispose()
  }

  val titleLineH = (titleFont.size * 1.3f).roundToInt()
  val dateH = (dateFont.size * 1.6f).roundToInt()
  val gap = (pad * 0.5f).roundToInt()
  val tileGap = (pad * 0.35f).roundToInt()
  val tileH = (fs * 3.0f).roundToInt()
  val pillH = (fs * 2.5f).roundToInt()
  val accentH = (fs * 0.2f).roundToInt().coerceAtLeast(5)
  val bandH = accentH + pad + titleLines.size * titleLineH + dateH + gap + tileH +
    (if (card.total != null) gap + pillH else 0) + pad

  val canvas = BufferedImage(targetW, targetH + bandH, BufferedImage.TYPE_INT_RGB)
  val g: Graphics2D = canvas.createGraphics()
  try {
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.drawImage(src, 0, 0, targetW, targetH, null)

    g.color = AwtColor(15, 23, 42)
    g.fillRect(0, targetH, targetW, bandH)
    g.color = AwtColor(40, 167, 69)
    g.fillRect(0, targetH, targetW, accentH)

    fun drawCentered(text: String, cx: Int, baseline: Int) {
      g.drawString(text, cx - g.fontMetrics.stringWidth(text) / 2, baseline)
    }

    var y = targetH + accentH + pad
    g.font = titleFont
    g.color = AwtColor.WHITE
    titleLines.forEach { line ->
      g.drawString(line, pad, y + titleFont.size)
      y += titleLineH
    }
    g.font = dateFont
    g.color = AwtColor(203, 213, 225, 200)
    g.drawString(card.date, pad, y + (dateFont.size * 1.1f).roundToInt())
    y += dateH + gap

    val n = card.stats.size.coerceAtLeast(1)
    val tileW = (contentW - tileGap * (n - 1)) / n
    val corner = (fs * 1.1f).roundToInt()
    card.stats.forEachIndexed { i, stat ->
      val left = pad + i * (tileW + tileGap)
      g.color = if (stat.emphasized) AwtColor(22, 101, 52) else AwtColor(30, 41, 59)
      g.fillRoundRect(left, y, tileW, tileH, corner, corner)
      g.font = labelFont
      g.color = AwtColor(148, 163, 184, 200)
      drawCentered(stat.label.uppercase(), left + tileW / 2, y + (tileH * 0.36f).roundToInt())
      var size = fs * 1.05f
      var vf = font(size, bold = true)
      while (g.getFontMetrics(vf).stringWidth(stat.value) > tileW - fs && size > 10f) { size -= 1f; vf = font(size, bold = true) }
      g.font = vf
      g.color = if (stat.emphasized) AwtColor(134, 239, 172) else AwtColor.WHITE
      drawCentered(stat.value, left + tileW / 2, y + (tileH * 0.78f).roundToInt())
    }
    y += tileH

    card.total?.let { total ->
      y += gap
      g.color = AwtColor(40, 167, 69)
      g.fillRoundRect(pad, y, contentW, pillH, pillH, pillH)
      g.color = AwtColor(4, 22, 11)
      val inner = (pillH * 0.6f).roundToInt()
      val lf = font(fs * 0.7f, bold = true, tracking = 0.1f)
      g.font = lf
      val labelW = g.fontMetrics.stringWidth("TOTAL VALUE")
      var size = fs * 1.35f
      var vf = font(size, bold = true)
      while (g.getFontMetrics(vf).stringWidth(total.value) > contentW - inner * 2 - labelW && size > 10f) { size -= 1f; vf = font(size, bold = true) }
      val midY = y + pillH / 2
      g.font = lf
      g.drawString("TOTAL VALUE", pad + inner, midY + (g.fontMetrics.ascent - g.fontMetrics.descent) / 2)
      g.font = vf
      val fm = g.fontMetrics
      g.drawString(total.value, pad + contentW - inner - fm.stringWidth(total.value), midY + (fm.ascent - fm.descent) / 2)
    }
  } finally {
    g.dispose()
  }
  return canvas
}

@Composable
private fun DesktopPhotoAttachmentBar(
  photoUris: List<String>,
  onAddUris: (List<String>) -> Unit,
  onClearAll: () -> Unit,
  onViewPhotos: (Int) -> Unit,
  modifier: Modifier = Modifier,
  onError: ((String) -> Unit)? = null,
  compact: Boolean = false,
) {
  val palette = LocalSarimPalette.current
  val scope = rememberCoroutineScope()
  val scheme = MaterialTheme.colorScheme
  Row(
    modifier = if (compact) modifier else modifier.fillMaxWidth(),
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
          if (photoUris.isEmpty()) (if (compact) "" else "Choose Photo") else if (compact) "${photoUris.size}" else "${photoUris.size} Photo(s)",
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
