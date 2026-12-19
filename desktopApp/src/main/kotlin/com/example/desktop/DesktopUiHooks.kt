package com.example.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.JsonCodecs
import com.example.data.local.ProductionEntryEntity
import com.example.ui.components.AuthSignInOutcome
import com.example.ui.components.SarimAuthController
import com.example.ui.components.SarimCallout
import com.example.ui.components.SarimGlassDialogShell
import com.example.ui.components.SarimPhotoAttachments
import com.example.ui.components.SarimPlatformUiHooks
import com.example.ui.components.SarimPrimaryButton
import com.example.ui.components.SarimSecondaryButton
import com.example.ui.components.SarimTextField
import com.example.ui.components.SolarIcons
import com.example.ui.theme.LocalSarimPalette
import com.example.util.AppLockGuard
import com.example.util.DialogTone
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
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.Base64
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage

private class DesktopBackEntry(var enabled: Boolean, var onBack: () -> Unit)
private val desktopBackStack = mutableListOf<DesktopBackEntry>()

/** Dispatches Esc / desktop navigation back to the innermost active composable handler. */
fun dispatchDesktopBack(): Boolean {
  val target = desktopBackStack.lastOrNull { it.enabled } ?: return false
  target.onBack()
  return true
}

/**
 * Installs desktop file dialogs, OSM route map, multi-photo picker & 1280px JPEG compressor,
 * production photo export, LIFO back stack, splash lock verification, brand artwork, and backup persistence.
 */
fun installDesktopPlatformUiHooks(
  home: File = File(System.getProperty("user.home"), ".sarim"),
  prefs: DesktopPrefs? = null,
  cloud: DesktopFirebaseCloudBackend? = null,
  locationProvider: DesktopLocationProvider = DesktopLocationProvider(),
) {
  SarimPlatformUiHooks.showHeaderBackButton = true
  SarimPlatformUiHooks.locationIsApproximate = true

  SarimPlatformUiHooks.platformBackHandler = { enabled, onBack ->
    val entry = remember { DesktopBackEntry(enabled, onBack) }
    entry.enabled = enabled
    entry.onBack = onBack
    DisposableEffect(entry) {
      desktopBackStack.add(entry)
      onDispose { desktopBackStack.remove(entry) }
    }
  }

  SarimPlatformUiHooks.splashQuoteStore = object : com.example.util.SplashQuoteStore {
    private val quoteFile = File(home, "splash_quotes.properties")
    private fun load(): java.util.Properties = java.util.Properties().apply {
      if (quoteFile.exists()) runCatching { quoteFile.inputStream().use { load(it) } }
    }
    override fun get(key: String): String? = load().getProperty(key)
    override fun set(key: String, value: String) {
      runCatching {
        com.example.util.OwnerFilePermissions.restrictDir(home)
        val p = load()
        p.setProperty(key, value)
        quoteFile.outputStream().use { p.store(it, "Sarim splash quotes cache") }
        com.example.util.OwnerFilePermissions.restrictFile(quoteFile)
      }
    }
  }

  SarimPlatformUiHooks.rememberBiometricSetupVerifier = {
    remember(cloud, prefs) {
      { onResult ->
        val uid = cloud?.currentSyncUser()?.uid.orEmpty()
        if (uid.isNotBlank() && prefs != null && prefs.hasLockSecret(uid)) {
          onResult(true, null)
        } else if (uid.isNotBlank()) {
          onResult(true, null)
        } else {
          onResult(false, "Sign in with your account password before enabling Desktop App Lock.")
        }
      }
    }
  }

  val cachedLogo = runCatching {
    DesktopFonts::class.java.getResourceAsStream("/brand_logo.jpg")
      ?.use { ImageIO.read(it)?.toComposeImageBitmap() }
      ?: Thread.currentThread().contextClassLoader.getResourceAsStream("brand_logo.jpg")
        ?.use { ImageIO.read(it)?.toComposeImageBitmap() }
  }.getOrNull()

  SarimPlatformUiHooks.brandLogo = cachedLogo?.let { img ->
    { modifier ->
      val painter = remember(img) { BitmapPainter(img) }
      Image(
        painter = painter,
        contentDescription = "Gull And Zubair Naswar Dealers",
        contentScale = ContentScale.Fit,
        modifier = modifier,
      )
    }
  }

  SarimPlatformUiHooks.rememberAuthController = { backend, onAuthSuccess ->
    val currentOnAuthSuccess by rememberUpdatedState(onAuthSuccess)
    remember(backend, prefs) {
      SarimAuthController(
        supportsGoogleSignIn = false,
        attemptAutoSignIn = {},
        signInWithEmailPassword = { email, password ->
          backend.signInWithCredentials(email.trim(), password).fold(
            onSuccess = { user ->
              prefs?.saveLockSecret(user.uid, password)
              currentOnAuthSuccess(user)
              AuthSignInOutcome.Success
            },
            onFailure = { err ->
              AuthSignInOutcome.Failure(err.message ?: "Sign-in failed.")
            },
          )
        },
        signInWithGoogle = null,
        sendPasswordReset = { targetEmail -> backend.sendPasswordReset(targetEmail) },
      )
    }
  }

  SarimPlatformUiHooks.rememberSplashUnlockController = { locked, onUnlocked ->
    var promptVisible by remember(locked) { mutableStateOf(locked) }
    var password by remember(locked) { mutableStateOf("") }
    var passwordVisible by remember(locked) { mutableStateOf(false) }
    var errorMsg by remember(locked) { mutableStateOf("") }
    var busy by remember(locked) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val currentOnUnlocked by rememberUpdatedState(onUnlocked)
    val palette = LocalSarimPalette.current

    if (locked && promptVisible) {
      val activeUser = cloud?.currentSyncUser()
      val uid = activeUser?.uid.orEmpty()
      val emailLabel = activeUser?.email?.takeIf { it.isNotBlank() } ?: "signed-in account"

      val submitUnlock: () -> Unit = {
        if (!busy) {
          errorMsg = ""
          when {
            password.isEmpty() -> {
              errorMsg = "Enter your account password to unlock."
            }
            prefs != null && prefs.hasLockSecret(uid) -> {
              if (prefs.verifyLockSecret(uid, password)) {
                promptVisible = false
                password = ""
                currentOnUnlocked()
              } else {
                errorMsg = "Incorrect password."
              }
            }
            cloud != null -> {
              busy = true
              scope.launch {
                val res = cloud.verifyCurrentUserPassword(password)
                busy = false
                res.fold(
                  onSuccess = {
                    if (uid.isNotBlank()) prefs?.saveLockSecret(uid, password)
                    promptVisible = false
                    password = ""
                    currentOnUnlocked()
                  },
                  onFailure = { err ->
                    errorMsg = err.message ?: "Unable to verify password while offline."
                  },
                )
              }
            }
            else -> {
              promptVisible = false
              currentOnUnlocked()
            }
          }
        }
      }

      SarimGlassDialogShell(
        tone = DialogTone.CONFIRM,
        icon = SolarIcons.Lock,
        title = "App Locked",
        chipLabel = "SECURITY",
        subtitle = "Verify $emailLabel to resume your workspace",
        dismissOnClickOutside = false,
        containerTestTag = "desktop_unlock_dialog",
        onDismiss = { promptVisible = false },
        footerContent = {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            SarimSecondaryButton(
              text = "Hide",
              onClick = { promptVisible = false },
              modifier = Modifier.weight(1f),
              testTag = "desktop_unlock_hide",
            )
            SarimPrimaryButton(
              text = if (busy) "Verifying..." else "Unlock",
              enabled = !busy,
              onClick = submitUnlock,
              modifier = Modifier.weight(1.6f),
              testTag = "desktop_unlock_submit",
            )
          }
        },
        bodyContent = {
          SarimTextField(
            value = password,
            onValueChange = { password = it; errorMsg = "" },
            label = "Account Password",
            placeholder = "Enter your password",
            leadingIcon = SolarIcons.Lock,
            keyboardType = KeyboardType.Password,
            isPassword = true,
            passwordVisible = passwordVisible,
            trailingContent = {
              IconButton(
                onClick = { passwordVisible = !passwordVisible },
                modifier = Modifier.minimumInteractiveComponentSize(),
              ) {
                Icon(
                  imageVector = if (passwordVisible) SolarIcons.VisibilityOff else SolarIcons.Visibility,
                  contentDescription = if (passwordVisible) "Hide password" else "Show password",
                  tint = palette.textMuted,
                )
              }
            },
            testTag = "desktop_unlock_password",
          )
          if (errorMsg.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            SarimCallout(text = errorMsg, toneColor = palette.red)
          }
        },
      )
    }

    remember(locked) {
      {
        if (locked) promptVisible = true
      }
    }
  }

  SarimPhotoAttachments.bar = { photoUris, onAddUris, onClearAll, onViewPhotos, modifier, onError, compact ->
    DesktopPhotoAttachmentBar(photoUris, onAddUris, onClearAll, onViewPhotos, modifier, onError, compact)
  }

  SarimProductionPhotoShare.handler = { entries, privacyHidden, resolve ->
    shareDesktopCaptionedPhotos(home, entries, privacyHidden, resolve)
  }

  SarimPlatformUiHooks.decodeOsmTileBitmap = { bytes ->
    runCatching { SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
  }

  SarimPlatformUiHooks.rememberLocationSaveRunner = { { after -> after() } }
  SarimPlatformUiHooks.rememberAddressLocator = { onResult ->
    val scope = rememberCoroutineScope()
    val currentOnResult by rememberUpdatedState(onResult)
    remember(locationProvider) {
      {
        scope.launch {
          currentOnResult(null, "Locating approximate address via IP & OpenStreetMap...")
          val lookup = locationProvider.locateApproximateAddress()
          currentOnResult(lookup.address, lookup.statusMessage)
        }
      }
    }
  }

  SarimPlatformUiHooks.rememberBackupFilePicker = { onPicked, onError ->
    val scope = rememberCoroutineScope()
    remember {
      {
        scope.launch {
          val picked = withContext(Dispatchers.IO) {
            runCatching {
              AppLockGuard.suppressFor()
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
                AppLockGuard.suppressFor()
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
      AppLockGuard.suppressFor()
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
    val withPhotos = entries.filter { JsonCodecs.decodeStrings(it.photoUrisJson).isNotEmpty() }
    val summary = SarimProductionCaptions.buildSummaryText(withPhotos, privacyHidden)
    runCatching {
      if (!java.awt.GraphicsEnvironment.isHeadless()) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(summary), null)
      }
    }
    runCatching {
      AppLockGuard.suppressFor()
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

/** Matches Android [PhotoStore.toDataUrl] (max 1280px, JPEG 75% quality) so photos stay compact in Room & Firestore. */
private fun compressPhotoToDataUrl(file: File): String? = runCatching {
  val src = ImageIO.read(file) ?: return@runCatching null
  val maxDim = 1280
  val longest = maxOf(src.width, src.height).coerceAtLeast(1)
  val scale = if (longest > maxDim) maxDim.toDouble() / longest else 1.0
  val w = (src.width * scale).roundToInt().coerceAtLeast(1)
  val h = (src.height * scale).roundToInt().coerceAtLeast(1)
  val rgb = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
  val g = rgb.createGraphics()
  try {
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    g.color = AwtColor.WHITE
    g.fillRect(0, 0, w, h)
    g.drawImage(src, 0, 0, w, h, null)
  } finally {
    g.dispose()
  }
  val baos = ByteArrayOutputStream()
  val writer = ImageIO.getImageWritersByFormatName("jpeg").asSequence().firstOrNull()
  if (writer != null) {
    try {
      val param = writer.defaultWriteParam.apply {
        compressionMode = ImageWriteParam.MODE_EXPLICIT
        compressionQuality = 0.75f
      }
      MemoryCacheImageOutputStream(baos).use { mcios ->
        writer.output = mcios
        writer.write(null, IIOImage(rgb, null, null), param)
      }
    } finally {
      writer.dispose()
    }
  } else {
    ImageIO.write(rgb, "jpg", baos)
  }
  "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(baos.toByteArray())
}.getOrNull()

private fun renderDesktopCaptionedImage(src: BufferedImage, card: SarimProductionCaptions.CaptionCard): BufferedImage {
  val style = SarimProductionCaptions.CardStyle
  val m = style.computeMetrics(src.width, src.height)
  val fs = m.fs
  val pad = m.pad
  val contentW = m.contentW

  fun font(size: Float, bold: Boolean = false, tracking: Float = 0f): AwtFont =
    DesktopFonts.plusJakarta(size, bold = bold, tracking = tracking)

  val titleFont = font(fs * 0.85f, bold = true, tracking = 0.08f)
  val dateFont = font(fs * 0.9f)
  val labelFont = font(fs * 0.6f, bold = true, tracking = 0.12f)

  val scratch = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics()
  val titleLines = try {
    val fm = scratch.getFontMetrics(titleFont)
    style.wrapWords(card.title, contentW.toFloat()) { fm.stringWidth(it).toFloat() }
  } finally {
    scratch.dispose()
  }

  val titleLineH = (titleFont.size * 1.3f).roundToInt()
  val dateH = (dateFont.size * 1.6f).roundToInt()
  val bandH = style.computeBandHeight(m, titleLines.size, titleLineH, dateH, card.total != null)

  val canvas = BufferedImage(m.targetW, m.targetH + bandH, BufferedImage.TYPE_INT_RGB)
  val g: Graphics2D = canvas.createGraphics()
  try {
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.drawImage(src, 0, 0, m.targetW, m.targetH, null)

    g.color = AwtColor(style.COLOR_BG_SLATE, true)
    g.fillRect(0, m.targetH, m.targetW, bandH)
    g.color = AwtColor(style.COLOR_GREEN, true)
    g.fillRect(0, m.targetH, m.targetW, m.accentH)

    fun drawCentered(text: String, cx: Int, baseline: Int) {
      g.drawString(text, cx - g.fontMetrics.stringWidth(text) / 2, baseline)
    }

    var y = m.targetH + m.accentH + pad
    g.font = titleFont
    g.color = AwtColor(style.COLOR_WHITE, true)
    titleLines.forEach { line ->
      g.drawString(line, pad, y + titleFont.size)
      y += titleLineH
    }
    g.font = dateFont
    g.color = AwtColor(style.COLOR_DATE, true)
    g.drawString(card.date, pad, y + (dateFont.size * 1.1f).roundToInt())
    y += dateH + m.gap

    val n = card.stats.size.coerceAtLeast(1)
    val tileW = (contentW - m.tileGap * (n - 1)) / n
    val corner = (m.tileCorner * 2f).roundToInt()
    card.stats.forEachIndexed { i, stat ->
      val left = pad + i * (tileW + m.tileGap)
      g.color = AwtColor(if (stat.emphasized) style.COLOR_TILE_EMPH else style.COLOR_TILE_DEFAULT, true)
      g.fillRoundRect(left, y, tileW, m.tileH, corner, corner)
      g.font = labelFont
      g.color = AwtColor(style.COLOR_LABEL, true)
      drawCentered(stat.label.uppercase(), left + tileW / 2, y + (m.tileH * 0.36f).roundToInt())
      var size = fs * 1.05f
      var vf = font(size, bold = true)
      while (g.getFontMetrics(vf).stringWidth(stat.value) > tileW - fs && size > 10f) { size -= 1f; vf = font(size, bold = true) }
      g.font = vf
      g.color = AwtColor(if (stat.emphasized) style.COLOR_EMPH_TEXT else style.COLOR_WHITE, true)
      drawCentered(stat.value, left + tileW / 2, y + (m.tileH * 0.78f).roundToInt())
    }
    y += m.tileH

    card.total?.let { total ->
      y += m.gap
      g.color = AwtColor(style.COLOR_GREEN, true)
      g.fillRoundRect(pad, y, contentW, m.pillH, m.pillH, m.pillH)
      g.color = AwtColor(style.COLOR_PILL_DARK, true)
      val inner = (m.pillH * 0.6f).roundToInt()
      val lf = font(fs * 0.7f, bold = true, tracking = 0.1f)
      g.font = lf
      val labelW = g.fontMetrics.stringWidth(style.TOTAL_VALUE_LABEL)
      var size = fs * 1.35f
      var vf = font(size, bold = true)
      while (g.getFontMetrics(vf).stringWidth(total.value) > contentW - inner * 2 - labelW && size > 10f) { size -= 1f; vf = font(size, bold = true) }
      val midY = y + m.pillH / 2
      g.font = lf
      g.drawString(style.TOTAL_VALUE_LABEL, pad + inner, midY + (g.fontMetrics.ascent - g.fontMetrics.descent) / 2)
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

  val pickPhotos: () -> Unit = {
    scope.launch {
      val picked = withContext(Dispatchers.IO) {
        runCatching {
          AppLockGuard.suppressFor()
          val dialog = FileDialog(null as Frame?, "Choose Photos (up to 6)", FileDialog.LOAD).apply {
            isMultipleMode = true
            file = "*.jpg;*.jpeg;*.png;*.webp"
            isVisible = true
          }
          val files = dialog.files?.toList().orEmpty().ifEmpty {
            val d = dialog.directory
            val n = dialog.file
            if (d != null && n != null) listOf(File(d, n)) else emptyList()
          }
          files.take(6).mapNotNull { compressPhotoToDataUrl(it) }
        }
      }
      picked.fold(
        onSuccess = { urls -> if (urls.isNotEmpty()) onAddUris(urls) },
        onFailure = { err -> onError?.invoke(err.message ?: "Unable to open file chooser") },
      )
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
