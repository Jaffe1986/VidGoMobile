package com.videotbd.engine.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.videotbd.core.TextAlign
import com.videotbd.core.TextStyle
import java.io.File
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Draws a text layer into a bitmap, as the desktop TitleRenderer: background box (rounded, radius a third of
 * the padding), then a blurred shadow, then the stroke at double width under the fill (so it sits outside
 * the glyphs), then glow, then the fill. Sizes are fractions of the canvas height.
 */
class TextRenderer(private val context: Context) {
    private val fonts = HashMap<String, Typeface>()

    fun typeface(style: TextStyle): Typeface {
        val key = style.fontUri.ifEmpty { style.fontFamily } + "|" + style.bold + style.italic
        return fonts.getOrPut(key) {
            val base = when {
                style.fontUri.isNotEmpty() -> try {
                    val f = if (style.fontUri.startsWith("file:")) File(Uri.parse(style.fontUri).path!!) else null
                    f?.let { Typeface.createFromFile(it) } ?: Typeface.DEFAULT
                } catch (_: Exception) { Typeface.DEFAULT }
                style.fontFamily.isNotEmpty() -> Typeface.create(style.fontFamily, Typeface.NORMAL)
                else -> Typeface.create("sans-serif", Typeface.NORMAL)
            }
            val s = (if (style.bold) Typeface.BOLD else 0) or (if (style.italic) Typeface.ITALIC else 0)
            Typeface.create(base, s)
        }
    }

    /** Renders [text] (defaults to the style's) for a canvas of [canvasHeight] pixels. */
    fun render(style: TextStyle, canvasWidth: Int, canvasHeight: Int, text: String = style.text): Bitmap {
        val fontPx = max(4f, style.size * canvasHeight)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = typeface(style)
            textSize = fontPx
            letterSpacing = style.letterSpacing
        }
        val align = when (style.align) {
            TextAlign.LEFT -> Layout.Alignment.ALIGN_NORMAL
            TextAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlign.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
        }
        val shown = text.ifEmpty { " " }
        val maxWidth = (canvasWidth * 0.9f).toInt()
        val natural = shown.split('\n').maxOf { paint.measureText(it) }.toInt() + 2
        val layoutWidth = natural.coerceIn(1, maxWidth)
        val layout = StaticLayout.Builder.obtain(shown, 0, shown.length, paint, layoutWidth)
            .setAlignment(align).setLineSpacing(0f, style.lineSpacing).setIncludePad(true).build()
        val pad = if (style.background) style.backgroundPadding * fontPx else 0f
        val strokePx = if (style.stroke) style.strokeWidth * fontPx else 0f
        val shadowDist = if (style.shadow) style.shadowDistance * fontPx else 0f
        val shadowBlur = if (style.shadow) style.shadowSoftness * fontPx else 0f
        val glowPx = if (style.glow) fontPx * 0.25f else 0f
        val margin = (max(pad, strokePx) + shadowDist + shadowBlur * 2 + glowPx * 2 + 4).toInt()
        val w = layoutWidth + margin * 2
        val h = layout.height + margin * 2
        val bmp = Bitmap.createBitmap(max(1, w), max(1, h), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.translate(margin.toFloat(), margin.toFloat())
        if (style.background) {
            val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = style.backgroundColor }
            var left = Float.MAX_VALUE
            var right = 0f
            for (i in 0 until layout.lineCount) { left = minOf(left, layout.getLineLeft(i)); right = max(right, layout.getLineRight(i)) }
            canvas.drawRoundRect(RectF(left - pad, -pad * 0.6f, right + pad, layout.height + pad * 0.6f), pad / 3 + fontPx * 0.1f, pad / 3 + fontPx * 0.1f, box)
        }
        // StaticLayout draws with its own paint (the one given to it), so each pass swaps that paint's whole state
        // in and back out. Restoring only the colour left the shadow's blur on it, blurring the fill.
        val pristine = TextPaint(layout.paint)
        fun drawWith(p: TextPaint) {
            layout.paint.set(p)
            layout.draw(canvas)
            layout.paint.set(pristine)
        }
        if (style.shadow) {
            val a = Math.toRadians(style.shadowAngle.toDouble())
            canvas.save()
            canvas.translate((cos(a) * shadowDist).toFloat() * -1f * -1f, (sin(a) * shadowDist).toFloat())
            drawWith(TextPaint(paint).apply {
                color = style.shadowColor
                if (shadowBlur > 0.5f) maskFilter = BlurMaskFilter(shadowBlur, BlurMaskFilter.Blur.NORMAL)
                if (style.stroke) { this.style = Paint.Style.FILL_AND_STROKE; strokeWidth = strokePx * 2; strokeJoin = Paint.Join.ROUND }
            })
            canvas.restore()
        }
        if (style.glow) drawWith(TextPaint(paint).apply { color = style.glowColor; maskFilter = BlurMaskFilter(glowPx, BlurMaskFilter.Blur.NORMAL); this.style = Paint.Style.FILL_AND_STROKE; strokeWidth = glowPx * 0.5f })
        if (style.stroke) drawWith(TextPaint(paint).apply { color = style.strokeColor; this.style = Paint.Style.STROKE; strokeWidth = strokePx * 2; strokeJoin = Paint.Join.ROUND })
        drawWith(TextPaint(paint).apply { color = style.fill })
        return if (style.curve != 0f && layout.lineCount == 1) curved(style, paint, shown, fontPx, strokePx) else bmp
    }

    /** Single-line text along an arc (curve -1..1: bends down..up). */
    private fun curved(style: TextStyle, paint: TextPaint, text: String, fontPx: Float, strokePx: Float): Bitmap {
        val width = paint.measureText(text)
        val sweep = 300f * kotlin.math.abs(style.curve)
        val radius = max(width / Math.toRadians(sweep.toDouble()).toFloat(), fontPx)
        val size = (radius * 2 + fontPx * 3 + strokePx * 4).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f
        val oval = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        val path = Path().apply {
            if (style.curve > 0) addArc(oval, 270f - sweep / 2, sweep) else { addArc(oval, 90f + sweep / 2, -sweep) }
        }
        val p = TextPaint(paint).apply { textAlign = Paint.Align.CENTER }
        val off = if (style.curve > 0) 0f else fontPx * 0.8f
        if (style.stroke) c.drawTextOnPath(text, path, 0f, off, TextPaint(p).apply { color = style.strokeColor; this.style = Paint.Style.STROKE; strokeWidth = strokePx * 2 })
        c.drawTextOnPath(text, path, 0f, off, TextPaint(p).apply { color = style.fill; if (style.shadow) setShadowLayer(style.shadowSoftness * fontPx, 0f, style.shadowDistance * fontPx, style.shadowColor) })
        return bmp
    }
}
