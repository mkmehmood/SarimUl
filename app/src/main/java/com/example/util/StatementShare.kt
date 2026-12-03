package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.io.File
import java.io.FileOutputStream


/**
 * Android ports of the web app's shareable artefacts: the invoice picture (`prepareInvoiceFile`)
 * and the Urdu statement message (`_buildStatementText`), both sent through [DirectShare].
 */
object StatementShare {
  private const val RLM = "\u200F"
  private const val LRM = "\u200E"

  /**
   * Draws the invoice to a PNG exactly like the web `invoicePaperHtml` (420 css px wide at 2x):
   * logo card, Cinzel brand, arc dial with end dots, dotted line-item panel and the large due amount.
   */
  fun renderInvoicePng(
    context: Context,
    fileBaseName: String,
    name: String,
    phone: String,
    dateLabel: String,
    previousBalance: String?,
    lines: List<InvoiceLine>,
    totalLines: List<InvoiceLine>,
    dueLabel: String,
    dueText: String,
    greeting: String = "Billed to",
    dueNegative: Boolean = false,
    progress: Float = 1f,
    showProgress: Boolean = true,
  ): Result<File> = runCatching {
    val S = InvoiceLayoutSpec.SCALE
    val W = InvoiceLayoutSpec.CANVAS_WIDTH
    val pad = InvoiceLayoutSpec.PAD
    val innerW = InvoiceLayoutSpec.INNER_WIDTH

    val ink = InvoiceLayoutSpec.COLOR_INK
    val strong = InvoiceLayoutSpec.COLOR_STRONG
    val danger = InvoiceLayoutSpec.COLOR_DANGER
    val accent = InvoiceLayoutSpec.COLOR_ACCENT
    val cyan = InvoiceLayoutSpec.COLOR_CYAN
    val amber = InvoiceLayoutSpec.COLOR_AMBER
    fun alpha(c: Int, a: Float) = InvoiceLayoutSpec.withAlpha(c, a)

    fun font(res: String, fallback: Typeface): Typeface {
      val id = context.resources.getIdentifier(res, "font", context.packageName)
      return if (id != 0) (androidx.core.content.res.ResourcesCompat.getFont(context, id) ?: fallback) else fallback
    }
    val cinzel = font("cinzel", Typeface.SERIF)
    val jakarta = font("plus_jakarta_sans", Typeface.SANS_SERIF)
    val playfair = font("playfair_display", Typeface.SERIF)

    fun mk(face: Typeface, size: Float, color: Int, weight: Int, letterEm: Float = 0f, italic: Boolean = false) =
      Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = if (italic) Typeface.create(face, Typeface.ITALIC) else face
        textSize = size * S
        this.color = color
        letterSpacing = letterEm
        if (android.os.Build.VERSION.SDK_INT >= 26) fontVariationSettings = "'wght' $weight"
        else if (weight >= 600) isFakeBoldText = true
      }

    fun wrap(text: String, p: Paint, maxPx: Float): List<String> =
      InvoiceLayoutSpec.wrapWords(text, maxPx) { p.measureText(it) }

    val logo = runCatching {
      val id = context.resources.getIdentifier("brand_logo", "drawable", context.packageName)
      if (id != 0) android.graphics.BitmapFactory.decodeResource(context.resources, id) else null
    }.getOrNull()

    // ---- paints ----
    val brandP = mk(cinzel, InvoiceLayoutSpec.BRAND_SIZE, strong, 600, 0.1f)
    val tagP = mk(jakarta, InvoiceLayoutSpec.TAG_SIZE, ink, 700, 0.3f)
    val greetP = mk(jakarta, InvoiceLayoutSpec.GREET_SIZE, ink, 700, 0.26f)
    val nameP = mk(cinzel, InvoiceLayoutSpec.NAME_SIZE, strong, 600, 0.03f)
    val phoneP = mk(jakarta, InvoiceLayoutSpec.PHONE_SIZE, strong, 600, 0.16f)
    val whenKP = mk(jakarta, InvoiceLayoutSpec.WHEN_SIZE, ink, 700, 0.22f)
    val whenVP = mk(jakarta, InvoiceLayoutSpec.WHEN_SIZE, strong, 700, 0.22f)
    val titleP = mk(jakarta, InvoiceLayoutSpec.TITLE_SIZE, strong, 700)
    val subP = mk(jakarta, InvoiceLayoutSpec.SUB_SIZE, strong, 500)
    val dueKP = mk(jakarta, InvoiceLayoutSpec.DUE_KEY_SIZE, ink, 700, 0.26f)
    val dueVP = mk(cinzel, InvoiceLayoutSpec.DUE_VALUE_SIZE, if (dueNegative) ink else strong, 600, 0.02f)
    val thanksP = mk(playfair, InvoiceLayoutSpec.THANKS_SIZE, strong, 500, 0f, italic = true)

    // ---- line items ----
    val rows = InvoiceLayoutSpec.buildRows(previousBalance, lines, totalLines)
    val textLeft = InvoiceLayoutSpec.TEXT_LEFT
    val textRight = InvoiceLayoutSpec.TEXT_RIGHT
    class Laid(val r: InvoiceLayoutSpec.RowSpec, val titleLines: List<String>, val subLines: List<String>, val h: Float, val amountPaint: Paint, val titlePaint: Paint)
    val laid = rows.map { r ->
      val amtPaint = mk(
        jakarta,
        InvoiceLayoutSpec.AMOUNT_SIZE,
        when {
          r.kind == InvoiceLayoutSpec.RowKind.PREVIOUS -> danger
          r.incoming -> ink
          else -> strong
        },
        800,
      )
      amtPaint.fontFeatureSettings = "tnum"
      val tp = when (r.kind) {
        InvoiceLayoutSpec.RowKind.PREVIOUS -> mk(jakarta, InvoiceLayoutSpec.TITLE_SIZE, danger, 700)
        InvoiceLayoutSpec.RowKind.TOTAL -> mk(jakarta, InvoiceLayoutSpec.TITLE_SIZE, strong, 600)
        InvoiceLayoutSpec.RowKind.NORMAL -> titleP
      }
      val maxW = (textRight - textLeft - 12f) * S - amtPaint.measureText(r.displayAmount)
      val tl = wrap(r.title, tp, maxW.coerceAtLeast(80f))
      val sl = if (r.sub.isBlank()) emptyList() else wrap(r.sub, subP, maxW.coerceAtLeast(80f))
      Laid(r, tl, sl, InvoiceLayoutSpec.rowHeight(tl.size, sl.size), amtPaint, tp)
    }

    // ---- vertical layout ----
    val nameLines = wrap(name.uppercase(), nameP, (innerW - 60f) * S)
    val logoH = if (logo != null) innerW * logo.height / logo.width else 0f
    val hasPhone = phone.isNotBlank() && phone != "N/A"
    val m = InvoiceLayoutSpec.computeVerticalMetrics(
      logoH = logoH,
      nameLineCount = nameLines.size,
      hasPhone = hasPhone,
      rowHeights = laid.map { it.h },
    )

    val bmp = Bitmap.createBitmap((W * S).toInt(), (m.totalH * S).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    c.drawColor(Color.WHITE)

    // glow (web .invp-glow)
    run {
      val cx = W / 2f * S; val cy = (-60f + 0.42f * 520f) * S
      val rad = 398.2f * S
      val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.RadialGradient(
          cx, cy, rad,
          intArrayOf(alpha(accent, 0.26f), alpha(cyan, 0.14f), alpha(cyan, 0f)),
          floatArrayOf(0f, 0.38f, 0.68f), android.graphics.Shader.TileMode.CLAMP,
        )
      }
      c.drawRect(0f, 0f, W * S, m.totalH * S, glow)
    }

    // logo card
    if (logo != null) {
      val rect = RectF(pad * S, m.logoTop * S, (pad + innerW) * S, (m.logoTop + logoH) * S)
      val r = 14f * S
      val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        setShadowLayer(30f * S / 2f, 0f, 12f * S, alpha(accent, 0.22f))
      }
      c.drawRoundRect(rect, r, r, shadow)
      val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5f * S; color = alpha(accent, 0.14f) }
      val ringRect = RectF(rect); ringRect.inset(-2.5f * S, -2.5f * S)
      c.drawRoundRect(ringRect, r + 2.5f * S, r + 2.5f * S, ring)
      c.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
      c.save()
      val clip = android.graphics.Path().apply { addRoundRect(rect, r, r, android.graphics.Path.Direction.CW) }
      c.clipPath(clip)
      val img = RectF(rect); img.inset(2f * S, 2f * S)
      c.drawBitmap(logo, null, img, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
      c.restore()
      c.drawRoundRect(
        RectF(rect).apply { inset(1f * S, 1f * S) }, r - S, r - S,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * S; color = alpha(ink, 0.55f) },
      )
    }

    fun drawCentered(text: String, p: Paint, baselineCss: Float) {
      p.textAlign = Paint.Align.LEFT
      val w = p.measureText(text)
      c.drawText(text, W * S / 2f - w / 2f, baselineCss * S, p)
    }

    drawCentered(InvoiceLayoutSpec.BRAND_TITLE, brandP, InvoiceLayoutSpec.baseline(m.brandTop, InvoiceLayoutSpec.BRAND_SIZE, m.brandH))
    drawCentered(InvoiceLayoutSpec.BRAND_TAGLINE, tagP, InvoiceLayoutSpec.baseline(m.tagTop, InvoiceLayoutSpec.TAG_SIZE, m.tagH))

    // rule (gradient line with dot)
    run {
      val x0 = (W / 2f - 60f) * S; val x1 = (W / 2f + 60f) * S
      val sh = android.graphics.LinearGradient(
        x0, 0f, x1, 0f,
        intArrayOf(alpha(strong, 0f), alpha(strong, 0.32f), alpha(strong, 0f)), floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP,
      )
      c.drawRect(x0, m.ruleTop * S, x1, (m.ruleTop + 1f) * S, Paint().apply { shader = sh })
      val cx = W / 2f * S; val cy = (m.ruleTop + 0.5f) * S
      c.drawCircle(cx, cy, 4.5f * S, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = alpha(accent, 0.14f) })
      c.drawCircle(cx, cy, 2.5f * S, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink })
    }

    // dial svg
    run {
      val k = m.dialW / 300f
      val svgH = 80f * k
      val left = (W - m.dialW) / 2f
      val svgTop = m.dialTop + m.dialH - svgH
      c.save()
      c.clipRect((left - 20f) * S, svgTop * S, (left + m.dialW + 20f) * S, (svgTop + svgH + 20f) * S)
      fun vx(x: Float) = (left + x * k) * S
      fun vy(yv: Float) = (svgTop + (yv - 70f) * k) * S
      val arc = RectF(vx(150f - 124f), vy(150f - 124f), vx(150f + 124f), vy(150f + 124f))
      val layer = c.saveLayer(RectF((left - 20f) * S, svgTop * S, (left + m.dialW + 20f) * S, (svgTop + svgH + 20f) * S), null)
      val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.4f * k * S; color = alpha(strong, 0.32f)
        strokeCap = Paint.Cap.BUTT
        val total = (Math.PI * 124.0 * k * S).toFloat()
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(total * 0.0045f, total * 0.0135f), 0f)
      }
      val path = android.graphics.Path().apply { moveTo(vx(26f), vy(150f)); arcTo(arc, 180f, 180f, false) }
      c.drawPath(path, track)
      if (showProgress) {
        val p = progress.coerceIn(0f, 1f)
        val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * k * S; color = ink; strokeCap = Paint.Cap.ROUND }
        if (p > 0f) c.drawArc(arc, 180f, 180f * p, false, fillP)
      }
      val fade = Paint().apply {
        shader = android.graphics.LinearGradient(0f, vy(70f), 0f, vy(100f), Color.TRANSPARENT, Color.BLACK, android.graphics.Shader.TileMode.CLAMP)
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
      }
      c.drawRect((left - 20f) * S, svgTop * S, (left + m.dialW + 20f) * S, vy(100f), fade)
      c.restoreToCount(layer)
      fun dot(cx: Float, cy: Float, r: Float) {
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          shader = android.graphics.RadialGradient(cx, cy, 11f * k * S, alpha(amber, 0.55f), alpha(amber, 0f), android.graphics.Shader.TileMode.CLAMP)
        }
        c.drawCircle(cx, cy, 11f * k * S, glow)
        c.drawCircle(cx, cy, r * k * S, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = amber })
      }
      dot(vx(26f), vy(150f), 3.8f); dot(vx(274f), vy(150f), 3.8f)
      if (showProgress) {
        val pt = InvoiceLayoutSpec.dialMarkerPoint(progress)
        dot(vx(pt.x), vy(pt.y), 3.6f)
      }
      c.restore()
    }

    // dial text block
    run {
      var ty = m.dialTop + m.dialH - m.dialContent
      drawCentered(greeting.uppercase(), greetP, InvoiceLayoutSpec.baseline(ty, InvoiceLayoutSpec.GREET_SIZE, m.greetH))
      ty += m.greetH + 2f
      nameLines.forEachIndexed { i, ln ->
        drawCentered(ln, nameP, ty + i * InvoiceLayoutSpec.NAME_SIZE * 1.12f + InvoiceLayoutSpec.NAME_SIZE * 0.92f)
      }
      ty += m.nameH
      if (m.phoneH > 0f) {
        ty += 2f
        drawCentered(phone, phoneP, InvoiceLayoutSpec.baseline(ty, InvoiceLayoutSpec.PHONE_SIZE, InvoiceLayoutSpec.PHONE_SIZE * 1.3f))
        ty += InvoiceLayoutSpec.PHONE_SIZE * 1.3f
      }
      ty += 5f
      val kW = whenKP.measureText("DATE"); val vW = whenVP.measureText(dateLabel.uppercase())
      val total = kW + 10f * S + vW
      val sx = W * S / 2f - total / 2f
      val bl = InvoiceLayoutSpec.baseline(ty, InvoiceLayoutSpec.WHEN_SIZE, InvoiceLayoutSpec.WHEN_SIZE * 1.3f) * S
      c.drawText("DATE", sx, bl, whenKP)
      c.drawText(dateLabel.uppercase(), sx + kW + 10f * S, bl, whenVP)
    }

    // panel
    run {
      val rect = RectF(pad * S, m.panelTop * S, (pad + innerW) * S, (m.panelTop + m.panelH) * S)
      c.drawRoundRect(rect, 20f * S, 20f * S, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = alpha(Color.WHITE, 0.72f) })
      c.drawRoundRect(
        RectF(rect).apply { inset(0.5f * S, 0.5f * S) }, 20f * S, 20f * S,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * S; color = alpha(strong, 0.22f) },
      )
      var ry = m.panelTop + 1f
      laid.forEachIndexed { i, L ->
        val isLast = i == laid.lastIndex
        if (L.r.kind == InvoiceLayoutSpec.RowKind.TOTAL) {
          c.drawLine(textLeft * S, ry * S, textRight * S, ry * S, Paint().apply { color = alpha(strong, 0.30f); strokeWidth = 1f * S })
        }
        var ty = ry + 5f
        L.titleLines.forEach { ln ->
          c.drawText(ln, textLeft * S, (ty + InvoiceLayoutSpec.TITLE_SIZE * 1.05f) * S, L.titlePaint)
          ty += InvoiceLayoutSpec.TITLE_LINE_HEIGHT
        }
        if (L.subLines.isNotEmpty()) {
          ty += 1f
          L.subLines.forEach { ln ->
            c.drawText(ln, textLeft * S, (ty + InvoiceLayoutSpec.SUB_SIZE * 1.02f) * S, subP)
            ty += InvoiceLayoutSpec.SUB_LINE_HEIGHT
          }
        }
        val aw = L.amountPaint.measureText(L.r.displayAmount)
        val firstBaseline = ry + 5f + InvoiceLayoutSpec.TITLE_SIZE * 1.05f
        c.drawText(
          L.r.displayAmount,
          textRight * S - aw,
          (if (L.r.kind == InvoiceLayoutSpec.RowKind.TOTAL) firstBaseline else firstBaseline + 0.4f) * S,
          L.amountPaint,
        )
        ry += L.h
        if (!isLast && L.r.kind != InvoiceLayoutSpec.RowKind.TOTAL && laid[i + 1].r.kind != InvoiceLayoutSpec.RowKind.TOTAL) {
          val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2f * S; color = alpha(strong, 0.26f); strokeCap = Paint.Cap.ROUND
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(0.01f, 4f * S), 0f)
          }
          c.drawLine(textLeft * S, (ry - 1f) * S, textRight * S, (ry - 1f) * S, dot)
        }
      }
    }

    // due
    drawCentered(dueLabel.uppercase(), dueKP, InvoiceLayoutSpec.baseline(m.dueKTop, InvoiceLayoutSpec.DUE_KEY_SIZE, InvoiceLayoutSpec.DUE_KEY_SIZE * 1.3f))
    run {
      val glowP = mk(cinzel, InvoiceLayoutSpec.DUE_VALUE_SIZE, alpha(accent, 0.25f), 600, 0.02f).apply { setShadowLayer(30f * S / 2f, 0f, 0f, alpha(accent, 0.25f)) }
      val w = dueVP.measureText(dueText)
      c.drawText(dueText, W * S / 2f - w / 2f, (m.dueVTop + InvoiceLayoutSpec.DUE_VALUE_SIZE * 0.95f) * S, glowP)
      c.drawText(dueText, W * S / 2f - w / 2f, (m.dueVTop + InvoiceLayoutSpec.DUE_VALUE_SIZE * 0.95f) * S, dueVP)
    }
    drawCentered(InvoiceLayoutSpec.THANK_YOU_TEXT, thanksP, InvoiceLayoutSpec.baseline(m.thanksTop, InvoiceLayoutSpec.THANKS_SIZE, InvoiceLayoutSpec.THANKS_SIZE * 1.3f))
    c.drawCircle(W * S / 2f, (m.footTop + 3f) * S, 5f * S, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = alpha(accent, 0.14f) })
    c.drawCircle(W * S / 2f, (m.footTop + 3f) * S, 3f * S, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink })

    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    val safe = fileBaseName.replace(Regex("[^A-Za-z0-9_.\\-]"), "_")
    val file = File(dir, "$safe.png")
    FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bmp.recycle()
    file
  }


  /** Port of the web `_buildStatementText`: an RTL Urdu WhatsApp/SMS-friendly statement. */
  fun buildStatementText(
    kind: StatementKind,
    name: String,
    phone: String,
    dateLabel: String,
    rangeLabel: String,
    lines: List<StatementLine>,
    closing: String,
  ): String = StatementTextBuilder.buildStatementText(
    kind = kind,
    name = name,
    phone = phone,
    dateLabel = dateLabel,
    rangeLabel = rangeLabel,
    lines = lines,
    closing = closing,
  )

  /** The same RTL Urdu WhatsApp / SMS layout as [buildStatementText], for any [ReportSpec] table. */
  fun buildReportText(
    title: String,
    name: String,
    phone: String,
    dateLabel: String,
    rangeLabel: String,
    columns: List<PdfColumn>,
    rows: List<List<String>>,
    summary: List<Pair<String, String>>,
    closingLabel: String,
    closingValue: String,
  ): String = StatementTextBuilder.buildReportText(
    title = title,
    name = name,
    phone = phone,
    dateLabel = dateLabel,
    rangeLabel = rangeLabel,
    columns = columns,
    rows = rows,
    summary = summary,
    closingLabel = closingLabel,
    closingValue = closingValue,
  )
}
