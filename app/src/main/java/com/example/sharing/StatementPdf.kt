package com.example.sharing

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.res.ResourcesCompat
import com.example.R
import java.io.File
import java.io.FileOutputStream
import com.example.util.pdf.DocFontFamily
import com.example.util.pdf.DocTextAlign
import com.example.util.pdf.DocTextMeasurer
import com.example.util.pdf.PdfDocumentLayout
import com.example.util.pdf.PdfDrawCommand
import com.example.util.pdf.PdfPageLayout
import com.example.util.pdf.StatementPdfLayoutBuilder
import com.example.util.pdf.StatementPdfSpec

/**
 * Executes shared platform-neutral [PdfDrawCommand] lists onto any Android [Canvas]
 * (both [PdfDocument] pages and [Bitmap] invoice sheets).
 */
object AndroidDocCommandRenderer {
  class FontSet(
    val bodyNormal: Typeface,
    val bodyBold: Typeface,
    val cinzel: Typeface,
    val playfair: Typeface,
    val urdu: Typeface,
  )

  private fun readSharedResourceBytes(context: Context, path: String): ByteArray? =
    runCatching {
      kotlinx.coroutines.runBlocking { com.example.shared.resources.Res.readBytes(path) }
    }.getOrNull()
      ?: runCatching {
        context.assets.open("composeResources/com.example.shared.resources/$path").use { it.readBytes() }
      }.getOrNull()

  fun loadBrandLogoBitmap(context: Context): android.graphics.Bitmap? {
    val bytes = readSharedResourceBytes(context, "drawable/brand_logo.jpg") ?: return null
    return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
  }

  fun loadFonts(context: Context, loadBundledFonts: Boolean = true): FontSet {
    fun load(resName: String, fallback: Typeface): Typeface {
      if (!loadBundledFonts) return fallback
      val cacheDir = File(context.cacheDir, "sarim_fonts").apply { mkdirs() }
      val cached = File(cacheDir, "$resName.ttf")
      if (!cached.exists() || cached.length() == 0L) {
        val bytes = readSharedResourceBytes(context, "font/$resName.ttf")
        if (bytes != null && bytes.isNotEmpty()) {
          runCatching { cached.writeBytes(bytes) }
        }
      }
      if (cached.exists() && cached.length() > 0L) {
        runCatching { Typeface.createFromFile(cached) }.getOrNull()?.let { return it }
      }
      val id = context.resources.getIdentifier(resName, "font", context.packageName)
      return if (id != 0) runCatching { ResourcesCompat.getFont(context, id) }.getOrNull() ?: fallback else fallback
    }
    val jakarta = load("plus_jakarta_sans", Typeface.SANS_SERIF)
    val cinzel = load("cinzel", Typeface.SERIF)
    val playfair = load("playfair_display", Typeface.SERIF)
    val urdu = load("noto_nastaliq_urdu", Typeface.SANS_SERIF)
    return FontSet(
      bodyNormal = Typeface.create(jakarta, Typeface.NORMAL),
      bodyBold = Typeface.create(jakarta, Typeface.BOLD),
      cinzel = cinzel,
      playfair = playfair,
      urdu = urdu,
    )
  }

  fun measurer(fonts: FontSet): DocTextMeasurer = DocTextMeasurer { text, family, size, bold, italic, weight, tracking ->
    paintFor(
      fonts = fonts,
      family = family,
      sizePx = size,
      argb = Color.BLACK,
      bold = bold,
      italic = italic,
      weight = weight,
      letterSpacingEm = tracking,
      align = DocTextAlign.LEFT,
      tabularNums = false,
    ).measureText(text)
  }

  private fun paintFor(
    fonts: FontSet,
    family: DocFontFamily,
    sizePx: Float,
    argb: Int,
    bold: Boolean,
    italic: Boolean,
    weight: Int,
    letterSpacingEm: Float,
    align: DocTextAlign,
    tabularNums: Boolean,
  ): Paint {
    val baseFace = when (family) {
      DocFontFamily.CINZEL -> fonts.cinzel
      DocFontFamily.PLAYFAIR -> fonts.playfair
      DocFontFamily.URDU -> fonts.urdu
      DocFontFamily.BODY -> if (bold || weight >= 600) fonts.bodyBold else fonts.bodyNormal
    }
    val resolvedFace = when {
      italic -> Typeface.create(baseFace, Typeface.ITALIC)
      family != DocFontFamily.BODY && family != DocFontFamily.URDU && (bold || weight >= 600) -> Typeface.create(baseFace, Typeface.BOLD)
      else -> baseFace
    }
    return Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
      typeface = resolvedFace
      textSize = sizePx
      color = argb
      textAlign = when (align) {
        DocTextAlign.LEFT -> Paint.Align.LEFT
        DocTextAlign.CENTER -> Paint.Align.CENTER
        DocTextAlign.RIGHT -> Paint.Align.RIGHT
      }
      if (letterSpacingEm != 0f) letterSpacing = letterSpacingEm
      if (tabularNums) fontFeatureSettings = "tnum"
      if (weight > 0) {
        fontVariationSettings = "'wght' $weight"
      } else if (bold || weight >= 600) {
        isFakeBoldText = true
      }
    }
  }

  fun drawPage(
    canvas: Canvas,
    commands: List<PdfDrawCommand>,
    fonts: FontSet,
    logo: Bitmap?,
    scale: Float = 1f,
  ) {
    commands.forEach { cmd ->
      when (cmd) {
        is PdfDrawCommand.RectCmd -> {
          val rect = RectF(
            cmd.x * scale,
            cmd.y * scale,
            (cmd.x + cmd.width) * scale,
            (cmd.y + cmd.height) * scale,
          )
          val rx = cmd.cornerRadius * scale
          cmd.fillArgb?.let { fill ->
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
              color = fill
              style = Paint.Style.FILL
            }
            if (rx > 0f) canvas.drawRoundRect(rect, rx, rx, p) else canvas.drawRect(rect, p)
          }
          cmd.strokeArgb?.let { stroke ->
            if (cmd.strokeWidth > 0f) {
              val insetRect = if (rx > 0f && cmd.cornerRadius >= 10f) {
                RectF(rect).apply { inset(cmd.strokeWidth * scale * 0.5f, cmd.strokeWidth * scale * 0.5f) }
              } else {
                rect
              }
              val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = stroke
                style = Paint.Style.STROKE
                strokeWidth = cmd.strokeWidth * scale
              }
              if (rx > 0f) canvas.drawRoundRect(insetRect, rx, rx, p) else canvas.drawRect(insetRect, p)
            }
          }
        }

        is PdfDrawCommand.LineCmd -> {
          val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cmd.argb
            style = Paint.Style.STROKE
            strokeWidth = cmd.strokeWidth * scale
            strokeCap = if (cmd.roundCap) Paint.Cap.ROUND else Paint.Cap.BUTT
            if (cmd.dashGap > 0f) {
              pathEffect = DashPathEffect(
                floatArrayOf((cmd.dashOn * scale).coerceAtLeast(0.01f), cmd.dashGap * scale),
                0f,
              )
            }
          }
          canvas.drawLine(cmd.x1 * scale, cmd.y1 * scale, cmd.x2 * scale, cmd.y2 * scale, p)
        }

        is PdfDrawCommand.CircleCmd -> {
          canvas.drawCircle(
            cmd.cx * scale,
            cmd.cy * scale,
            cmd.radius * scale,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cmd.fillArgb },
          )
        }

        is PdfDrawCommand.RadialWashCmd -> {
          val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
              cmd.cx * scale,
              cmd.cy * scale,
              (cmd.radius * scale).coerceAtLeast(1f),
              cmd.colors,
              cmd.stops,
              Shader.TileMode.CLAMP,
            )
          }
          canvas.drawRect(
            cmd.x * scale,
            cmd.y * scale,
            (cmd.x + cmd.width) * scale,
            (cmd.y + cmd.height) * scale,
            p,
          )
        }

        is PdfDrawCommand.LinearGradientRectCmd -> {
          val x0 = cmd.x * scale
          val x1 = (cmd.x + cmd.width) * scale
          val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(x0, 0f, x1, 0f, cmd.colors, cmd.stops, Shader.TileMode.CLAMP)
          }
          canvas.drawRect(x0, cmd.y * scale, x1, (cmd.y + cmd.height) * scale, p)
        }

        is PdfDrawCommand.DialArcCmd -> {
          canvas.save()
          val clip = RectF(
            cmd.clipX * scale,
            cmd.clipY * scale,
            (cmd.clipX + cmd.clipW) * scale,
            (cmd.clipY + cmd.clipH) * scale,
          )
          canvas.clipRect(clip)
          val arc = RectF(
            cmd.arcLeft * scale,
            cmd.arcTop * scale,
            (cmd.arcLeft + cmd.arcSize) * scale,
            (cmd.arcTop + cmd.arcSize) * scale,
          )
          val layer = canvas.saveLayer(clip, null)
          val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = cmd.trackWidth * scale
            color = cmd.trackArgb
            strokeCap = Paint.Cap.BUTT
            if (cmd.trackDashGap > 0f) {
              pathEffect = DashPathEffect(
                floatArrayOf((cmd.trackDashOn * scale).coerceAtLeast(0.5f), cmd.trackDashGap * scale),
                0f,
              )
            }
          }
          val path = Path().apply { arcTo(arc, 180f, 180f, false) }
          canvas.drawPath(path, track)
          if (cmd.showProgress && cmd.progress > 0f) {
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
              style = Paint.Style.STROKE
              strokeWidth = cmd.fillWidth * scale
              color = cmd.fillArgb
              strokeCap = Paint.Cap.ROUND
            }
            canvas.drawArc(arc, 180f, 180f * cmd.progress.coerceIn(0f, 1f), false, fillPaint)
          }
          val fade = Paint().apply {
            shader = LinearGradient(
              0f,
              cmd.fadeTopY * scale,
              0f,
              cmd.fadeBottomY * scale,
              Color.TRANSPARENT,
              Color.BLACK,
              Shader.TileMode.CLAMP,
            )
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
          }
          canvas.drawRect(clip.left, clip.top, clip.right, cmd.fadeBottomY * scale, fade)
          canvas.restoreToCount(layer)
          canvas.restore()
        }

        is PdfDrawCommand.ImageCmd -> {
          val rect = RectF(
            cmd.x * scale,
            cmd.y * scale,
            (cmd.x + cmd.width) * scale,
            (cmd.y + cmd.height) * scale,
          )
          val r = cmd.cornerRadius * scale
          val shadowArgb = cmd.shadowArgb
          if (shadowArgb != null && cmd.shadowRadius > 0f) {
            val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
              color = Color.WHITE
              setShadowLayer(cmd.shadowRadius * scale, 0f, cmd.shadowOffsetY * scale, shadowArgb)
            }
            if (r > 0f) canvas.drawRoundRect(rect, r, r, shadowPaint) else canvas.drawRect(rect, shadowPaint)
          }
          val ringArgb = cmd.ringArgb
          if (ringArgb != null && cmd.ringWidth > 0f) {
            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
              style = Paint.Style.STROKE
              strokeWidth = cmd.ringWidth * scale
              color = ringArgb
            }
            val insetDelta = -(cmd.ringWidth * 0.5f) * scale
            val ringRect = RectF(rect).apply { inset(insetDelta, insetDelta) }
            canvas.drawRoundRect(ringRect, r + cmd.ringWidth * 0.5f * scale, r + cmd.ringWidth * 0.5f * scale, ringPaint)
          }
          if (r > 0f) {
            canvas.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
          }
          logo?.let { bmp ->
            if (r > 0f) {
              canvas.save()
              val clipPath = Path().apply { addRoundRect(rect, r, r, Path.Direction.CW) }
              canvas.clipPath(clipPath)
              val imgRect = RectF(rect).apply { inset(2f * scale, 2f * scale) }
              canvas.drawBitmap(bmp, null, imgRect, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
              canvas.restore()
            } else {
              canvas.drawBitmap(bmp, null, rect, Paint(Paint.FILTER_BITMAP_FLAG))
            }
          }
          val borderArgb = cmd.borderArgb
          if (borderArgb != null && cmd.borderWidth > 0f) {
            val borderRect = RectF(rect).apply { inset(scale, scale) }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
              style = Paint.Style.STROKE
              strokeWidth = cmd.borderWidth * scale
              color = borderArgb
            }
            if (r > 0f) {
              canvas.drawRoundRect(borderRect, (r - scale).coerceAtLeast(0f), (r - scale).coerceAtLeast(0f), borderPaint)
            } else {
              canvas.drawRect(borderRect, borderPaint)
            }
          }
        }

        is PdfDrawCommand.TextCmd -> {
          val p = paintFor(
            fonts = fonts,
            family = cmd.fontFamily,
            sizePx = cmd.fontSize * scale,
            argb = cmd.argb,
            bold = cmd.bold,
            italic = cmd.italic,
            weight = cmd.weight,
            letterSpacingEm = cmd.letterSpacingEm,
            align = cmd.align,
            tabularNums = cmd.tabularNums,
          )
          val textShadowArgb = cmd.shadowArgb
          if (textShadowArgb != null && cmd.shadowRadius > 0f) {
            val glowP = Paint(p).apply {
              color = textShadowArgb
              setShadowLayer(cmd.shadowRadius * scale, 0f, 0f, textShadowArgb)
            }
            canvas.drawText(cmd.text, cmd.x * scale, cmd.y * scale, glowP)
          }
          canvas.drawText(cmd.text, cmd.x * scale, cmd.y * scale, p)
        }
      }
    }
  }
}

/**
 * Android renderer for shared [StatementPdfLayoutBuilder] command lists using [PdfDocument].
 */
object StatementPdf {
  interface PdfTarget {
    fun startPage(width: Int, height: Int, pageNumber: Int): Canvas
    fun finishPage()
    fun writeTo(out: FileOutputStream)
    fun close()
  }

  private class RealPdfDocumentTarget : PdfTarget {
    private val doc = PdfDocument()
    private var currentPage: PdfDocument.Page? = null

    override fun startPage(width: Int, height: Int, pageNumber: Int): Canvas {
      val page = doc.startPage(PdfDocument.PageInfo.Builder(width, height, pageNumber).create())
      currentPage = page
      return page.canvas
    }

    override fun finishPage() {
      currentPage?.let { doc.finishPage(it) }
      currentPage = null
    }

    override fun writeTo(out: FileOutputStream) {
      doc.writeTo(out)
    }

    override fun close() {
      doc.close()
    }
  }

  fun buildPlan(
    context: Context,
    spec: StatementPdfSpec,
    measurer: DocTextMeasurer? = null,
  ): PdfDocumentLayout {
    val fonts = AndroidDocCommandRenderer.loadFonts(context, loadBundledFonts = true)
    return StatementPdfLayoutBuilder.build(spec, measurer ?: AndroidDocCommandRenderer.measurer(fonts))
  }

  fun renderPlan(
    context: Context,
    plan: PdfDocumentLayout,
    onPageRendered: ((pageIndex: Int, page: PdfPageLayout) -> Unit)? = null,
    targetFactory: () -> PdfTarget = { RealPdfDocumentTarget() },
  ): Result<File> = runCatching {
    val fonts = AndroidDocCommandRenderer.loadFonts(context, loadBundledFonts = true)
    val logo = AndroidDocCommandRenderer.loadBrandLogoBitmap(context)
    val target = targetFactory()
    try {
      plan.pages.forEachIndexed { pi, pagePlan ->
        val canvas = target.startPage(pagePlan.width.toInt(), pagePlan.height.toInt(), pi + 1)
        AndroidDocCommandRenderer.drawPage(
          canvas = canvas,
          commands = pagePlan.commands,
          fonts = fonts,
          logo = logo,
          scale = 1f,
        )
        onPageRendered?.invoke(pi, pagePlan)
        target.finishPage()
      }
      val dir = File(context.cacheDir, "exports").apply { mkdirs() }
      val safe = plan.fileBaseName.replace(Regex("[^A-Za-z0-9_.\\-]"), "_")
      val file = File(dir, "$safe.pdf")
      FileOutputStream(file).use { target.writeTo(it) }
      file
    } finally {
      target.close()
    }
  }

  fun create(context: Context, spec: StatementPdfSpec): Result<File> =
    renderPlan(context, buildPlan(context, spec))
}
