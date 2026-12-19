package com.example.platform

import com.example.util.DocFontFamily
import com.example.util.DocTextAlign
import com.example.util.DocTextMeasurer
import com.example.util.PdfDocumentLayout
import com.example.util.PdfDrawCommand
import com.example.util.PdfPageLayout
import com.example.util.StatementPdfLayoutBuilder
import com.example.util.StatementPdfSpec
import kotlin.math.PI
import kotlin.math.min
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGContextAddArc
import platform.CoreGraphics.CGContextClipToRect
import platform.CoreGraphics.CGContextDrawLinearGradient
import platform.CoreGraphics.CGContextDrawRadialGradient
import platform.CoreGraphics.CGContextFillEllipseInRect
import platform.CoreGraphics.CGContextFillPath
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextMoveToPoint
import platform.CoreGraphics.CGContextRestoreGState
import platform.CoreGraphics.CGContextSaveGState
import platform.CoreGraphics.CGContextScaleCTM
import platform.CoreGraphics.CGContextSetLineCap
import platform.CoreGraphics.CGContextSetLineDash
import platform.CoreGraphics.CGContextSetLineWidth
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGContextSetRGBStrokeColor
import platform.CoreGraphics.CGContextStrokePath
import platform.CoreGraphics.CGContextAddLineToPoint
import platform.CoreGraphics.CGGradientCreateWithColorComponents
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGLineCap
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreGraphics.kCGGradientDrawsAfterEndLocation
import platform.CoreGraphics.kCGGradientDrawsBeforeStartLocation
import platform.Foundation.NSData
import platform.Foundation.NSMutableData
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.writeToFile
import platform.UIKit.NSFontAttributeName
import platform.UIKit.NSForegroundColorAttributeName
import platform.UIKit.UIBezierPath
import platform.UIKit.UIColor
import platform.UIKit.UIFont
import platform.UIKit.UIFontWeightBold
import platform.UIKit.UIFontWeightMedium
import platform.UIKit.UIFontWeightRegular
import platform.UIKit.UIFontWeightSemibold
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsBeginPDFContextToData
import platform.UIKit.UIGraphicsBeginPDFPageWithInfo
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsEndPDFContext
import platform.UIKit.UIGraphicsGetCurrentContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.UIKit.UIImagePNGRepresentation
import platform.UIKit.drawAtPoint
import platform.UIKit.sizeWithAttributes
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.set
import platform.CoreGraphics.CGFloatVar
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGGradientRelease

/**
 * Native iOS CoreGraphics / UIKit PDF renderer executing the exact same shared
 * [StatementPdfLayoutBuilder] and [PdfDrawCommand] lists used by Android and Desktop.
 */
@OptIn(ExperimentalForeignApi::class)
object IosPdfRenderer {

  private fun uiColor(argb: Int): UIColor {
    val a = ((argb ushr 24) and 0xFF) / 255.0
    val r = ((argb ushr 16) and 0xFF) / 255.0
    val g = ((argb ushr 8) and 0xFF) / 255.0
    val b = (argb and 0xFF) / 255.0
    return UIColor(red = r, green = g, blue = b, alpha = a)
  }

  private fun uiFont(
    family: DocFontFamily,
    size: Float,
    bold: Boolean,
    italic: Boolean,
    weight: Int,
  ): UIFont {
    val sz = size.toDouble().coerceAtLeast(1.0)
    if (italic) {
      return UIFont.italicSystemFontOfSize(sz)
    }
    val w = when {
      weight >= 700 || bold -> UIFontWeightBold
      weight >= 600 -> UIFontWeightSemibold
      weight >= 500 -> UIFontWeightMedium
      else -> UIFontWeightRegular
    }
    return when (family) {
      DocFontFamily.PLAYFAIR, DocFontFamily.CINZEL -> UIFont.systemFontOfSize(sz, weight = w)
      DocFontFamily.URDU, DocFontFamily.BODY -> UIFont.systemFontOfSize(sz, weight = w)
    }
  }

  val uiKitMeasurer: DocTextMeasurer = DocTextMeasurer { text, family, size, bold, italic, weight, _ ->
    val font = uiFont(family, size, bold, italic, weight)
    val attrs = mapOf<Any?, Any?>(NSFontAttributeName to font)
    (text as NSString).sizeWithAttributes(attrs).useContents { width.toFloat() }
  }

  fun createTablePdf(spec: StatementPdfSpec): Result<String> = runCatching {
    val layout = StatementPdfLayoutBuilder.build(spec, uiKitMeasurer)
    val safeName = spec.fileBaseName.replace(Regex("[^A-Za-z0-9_.\\-]"), "_").ifBlank { "statement" }
    val path = "${NSTemporaryDirectory()}$safeName.pdf"
    val data = renderDocumentToPdfData(layout)
    check(data.writeToFile(path, atomically = true)) { "Unable to write PDF to $path" }
    path
  }

  fun renderPageToPngPath(
    page: PdfPageLayout,
    fileBaseName: String,
    scale: Float = 1f,
  ): Result<String> = runCatching {
    val safeScale = scale.toDouble().coerceIn(0.5, 4.0)
    val width = (page.width * safeScale).coerceAtLeast(1.0)
    val height = (page.height * safeScale).coerceAtLeast(1.0)
    UIGraphicsBeginImageContextWithOptions(CGSizeMake(width, height), false, 1.0)
    val image = try {
      val ctx = UIGraphicsGetCurrentContext() ?: error("Unable to acquire CoreGraphics context")
      CGContextScaleCTM(ctx, safeScale, safeScale)
      for (cmd in page.commands) {
        drawCommand(ctx, cmd)
      }
      UIGraphicsGetImageFromCurrentImageContext()
    } finally {
      UIGraphicsEndImageContext()
    } ?: error("Unable to capture rendered invoice image")
    val pngData = UIImagePNGRepresentation(image) ?: error("Unable to encode invoice PNG")
    val safeName = fileBaseName.replace(Regex("[^A-Za-z0-9_.\\-]"), "_").ifBlank { "invoice" }
    val path = "${NSTemporaryDirectory()}$safeName.png"
    check(pngData.writeToFile(path, atomically = true)) { "Unable to write PNG to $path" }
    path
  }

  fun renderDocumentToPdfData(layout: PdfDocumentLayout): NSData {
    val data = NSMutableData()
    val first = layout.pages.firstOrNull()
    val defaultRect = CGRectMake(
      0.0,
      0.0,
      (first?.width ?: StatementPdfLayoutBuilder.PAGE_W).toDouble(),
      (first?.height ?: StatementPdfLayoutBuilder.PAGE_H).toDouble(),
    )
    UIGraphicsBeginPDFContextToData(data, defaultRect, null)
    try {
      for (page in layout.pages) {
        val bounds = CGRectMake(0.0, 0.0, page.width.toDouble(), page.height.toDouble())
        UIGraphicsBeginPDFPageWithInfo(bounds, null)
        val ctx = UIGraphicsGetCurrentContext() ?: continue
        for (cmd in page.commands) {
          drawCommand(ctx, cmd)
        }
      }
    } finally {
      UIGraphicsEndPDFContext()
    }
    return data
  }

  private fun setFillArgb(ctx: platform.CoreGraphics.CGContextRef, argb: Int) {
    CGContextSetRGBFillColor(
      ctx,
      ((argb ushr 16) and 0xFF) / 255.0,
      ((argb ushr 8) and 0xFF) / 255.0,
      (argb and 0xFF) / 255.0,
      ((argb ushr 24) and 0xFF) / 255.0,
    )
  }

  private fun setStrokeArgb(ctx: platform.CoreGraphics.CGContextRef, argb: Int) {
    CGContextSetRGBStrokeColor(
      ctx,
      ((argb ushr 16) and 0xFF) / 255.0,
      ((argb ushr 8) and 0xFF) / 255.0,
      (argb and 0xFF) / 255.0,
      ((argb ushr 24) and 0xFF) / 255.0,
    )
  }

  private fun drawCommand(ctx: platform.CoreGraphics.CGContextRef, cmd: PdfDrawCommand) {
    when (cmd) {
      is PdfDrawCommand.RectCmd -> {
        val rect = CGRectMake(cmd.x.toDouble(), cmd.y.toDouble(), cmd.width.toDouble(), cmd.height.toDouble())
        if (cmd.cornerRadius > 0f) {
          val path = UIBezierPath.bezierPathWithRoundedRect(rect, cornerRadius = cmd.cornerRadius.toDouble())
          cmd.fillArgb?.let {
            uiColor(it).setFill()
            path.fill()
          }
          cmd.strokeArgb?.let {
            uiColor(it).setStroke()
            path.lineWidth = cmd.strokeWidth.toDouble().coerceAtLeast(0.5)
            path.stroke()
          }
        } else {
          cmd.fillArgb?.let {
            setFillArgb(ctx, it)
            CGContextFillRect(ctx, rect)
          }
          cmd.strokeArgb?.let {
            setStrokeArgb(ctx, it)
            CGContextSetLineWidth(ctx, cmd.strokeWidth.toDouble().coerceAtLeast(0.5))
            platform.CoreGraphics.CGContextStrokeRect(ctx, rect)
          }
        }
      }

      is PdfDrawCommand.LineCmd -> {
        CGContextSaveGState(ctx)
        setStrokeArgb(ctx, cmd.argb)
        CGContextSetLineWidth(ctx, cmd.strokeWidth.toDouble().coerceAtLeast(0.5))
        if (cmd.roundCap) CGContextSetLineCap(ctx, CGLineCap.kCGLineCapRound)
        if (cmd.dashOn > 0f && cmd.dashGap > 0f) {
          memScoped {
            val lengths = allocArray<CGFloatVar>(2)
            lengths[0] = cmd.dashOn.toDouble()
            lengths[1] = cmd.dashGap.toDouble()
            CGContextSetLineDash(ctx, 0.0, lengths, 2u)
          }
        }
        CGContextMoveToPoint(ctx, cmd.x1.toDouble(), cmd.y1.toDouble())
        CGContextAddLineToPoint(ctx, cmd.x2.toDouble(), cmd.y2.toDouble())
        CGContextStrokePath(ctx)
        CGContextRestoreGState(ctx)
      }

      is PdfDrawCommand.CircleCmd -> {
        val d = (cmd.radius * 2f).toDouble()
        setFillArgb(ctx, cmd.fillArgb)
        CGContextFillEllipseInRect(
          ctx,
          CGRectMake((cmd.cx - cmd.radius).toDouble(), (cmd.cy - cmd.radius).toDouble(), d, d),
        )
      }

      is PdfDrawCommand.TextCmd -> {
        val font = uiFont(cmd.fontFamily, cmd.fontSize, cmd.bold, cmd.italic, cmd.weight)
        val attrs = mapOf<Any?, Any?>(
          NSFontAttributeName to font,
          NSForegroundColorAttributeName to uiColor(cmd.argb),
        )
        val nsText = cmd.text as NSString
        val sz = nsText.sizeWithAttributes(attrs)
        val textW = sz.useContents { width }
        val drawX = when (cmd.align) {
          DocTextAlign.LEFT -> cmd.x.toDouble()
          DocTextAlign.CENTER -> cmd.x.toDouble() - textW / 2.0
          DocTextAlign.RIGHT -> cmd.x.toDouble() - textW
        }
        // Shared draw commands pass baseline y; UIKit drawAtPoint expects top-left y.
        val drawY = cmd.y.toDouble() - font.ascender
        nsText.drawAtPoint(CGPointMake(drawX, drawY), withAttributes = attrs)
      }

      is PdfDrawCommand.ImageCmd -> {
        // Reserve framed badge placeholder when raster logo isn't loaded into CGImage.
        val rect = CGRectMake(cmd.x.toDouble(), cmd.y.toDouble(), cmd.width.toDouble(), cmd.height.toDouble())
        cmd.borderArgb?.let {
          val path = UIBezierPath.bezierPathWithRoundedRect(rect, cornerRadius = cmd.cornerRadius.toDouble())
          uiColor(it).setStroke()
          path.lineWidth = cmd.borderWidth.toDouble().coerceAtLeast(1.0)
          path.stroke()
        }
      }

      is PdfDrawCommand.LinearGradientRectCmd -> {
        if (cmd.colors.size < 2) return
        CGContextSaveGState(ctx)
        val rect = CGRectMake(cmd.x.toDouble(), cmd.y.toDouble(), cmd.width.toDouble(), cmd.height.toDouble())
        CGContextClipToRect(ctx, rect)
        val cs = CGColorSpaceCreateDeviceRGB()
        memScoped {
          val count = cmd.colors.size
          val comps = allocArray<CGFloatVar>(count * 4)
          val locs = allocArray<CGFloatVar>(count)
          for (i in 0 until count) {
            val c = cmd.colors[i]
            comps[i * 4] = ((c ushr 16) and 0xFF) / 255.0
            comps[i * 4 + 1] = ((c ushr 8) and 0xFF) / 255.0
            comps[i * 4 + 2] = (c and 0xFF) / 255.0
            comps[i * 4 + 3] = ((c ushr 24) and 0xFF) / 255.0
            locs[i] = cmd.stops.getOrElse(i) { i.toFloat() / (count - 1).coerceAtLeast(1) }.toDouble()
          }
          val grad = CGGradientCreateWithColorComponents(cs, comps, locs, count.toULong())
          if (grad != null) {
            CGContextDrawLinearGradient(
              ctx,
              grad,
              CGPointMake(cmd.x.toDouble(), cmd.y.toDouble()),
              CGPointMake(cmd.x.toDouble(), (cmd.y + cmd.height).toDouble()),
              kCGGradientDrawsBeforeStartLocation or kCGGradientDrawsAfterEndLocation,
            )
            CGGradientRelease(grad)
          }
        }
        CGColorSpaceRelease(cs)
        CGContextRestoreGState(ctx)
      }

      is PdfDrawCommand.RadialWashCmd -> {
        if (cmd.colors.size < 2) return
        CGContextSaveGState(ctx)
        val rect = CGRectMake(cmd.x.toDouble(), cmd.y.toDouble(), cmd.width.toDouble(), cmd.height.toDouble())
        CGContextClipToRect(ctx, rect)
        val cs = CGColorSpaceCreateDeviceRGB()
        memScoped {
          val count = cmd.colors.size
          val comps = allocArray<CGFloatVar>(count * 4)
          val locs = allocArray<CGFloatVar>(count)
          for (i in 0 until count) {
            val c = cmd.colors[i]
            comps[i * 4] = ((c ushr 16) and 0xFF) / 255.0
            comps[i * 4 + 1] = ((c ushr 8) and 0xFF) / 255.0
            comps[i * 4 + 2] = (c and 0xFF) / 255.0
            comps[i * 4 + 3] = ((c ushr 24) and 0xFF) / 255.0
            locs[i] = cmd.stops.getOrElse(i) { i.toFloat() / (count - 1).coerceAtLeast(1) }.toDouble()
          }
          val grad = CGGradientCreateWithColorComponents(cs, comps, locs, count.toULong())
          if (grad != null) {
            val center = CGPointMake(cmd.cx.toDouble(), cmd.cy.toDouble())
            CGContextDrawRadialGradient(
              ctx,
              grad,
              center,
              0.0,
              center,
              cmd.radius.toDouble(),
              kCGGradientDrawsAfterEndLocation,
            )
            CGGradientRelease(grad)
          }
        }
        CGColorSpaceRelease(cs)
        CGContextRestoreGState(ctx)
      }

      is PdfDrawCommand.DialArcCmd -> {
        CGContextSaveGState(ctx)
        CGContextClipToRect(ctx, CGRectMake(cmd.clipX.toDouble(), cmd.clipY.toDouble(), cmd.clipW.toDouble(), cmd.clipH.toDouble()))
        val r = (cmd.arcSize / 2f).toDouble()
        val cx = cmd.arcLeft.toDouble() + r
        val cy = cmd.arcTop.toDouble() + r
        setStrokeArgb(ctx, cmd.trackArgb)
        CGContextSetLineWidth(ctx, cmd.trackWidth.toDouble())
        CGContextAddArc(ctx, cx, cy, r, PI, 2.0 * PI, 0)
        CGContextStrokePath(ctx)
        if (cmd.showProgress && cmd.progress > 0f) {
          setStrokeArgb(ctx, cmd.fillArgb)
          CGContextSetLineWidth(ctx, cmd.fillWidth.toDouble())
          CGContextSetLineCap(ctx, CGLineCap.kCGLineCapRound)
          val sweep = min(1f, cmd.progress.coerceAtLeast(0f)).toDouble() * PI
          CGContextAddArc(ctx, cx, cy, r, PI, PI + sweep, 0)
          CGContextStrokePath(ctx)
        }
        CGContextRestoreGState(ctx)
      }
    }
  }
}
