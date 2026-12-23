package com.videotbd.engine.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import com.videotbd.core.Caption
import com.videotbd.core.CaptionPosition
import com.videotbd.core.CaptionStyle
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Burned-in captions with the desktop CaptionOverlay layout: DemiBold sans, a size in % of the frame
 * height, wrapped to 80 % of the width, a 6 % margin, and a rounded box (or an outline when the box is off).
 * Adds the active-word highlight for karaoke-style captions.
 */
class CaptionRenderer {
    data class Rendered(val bitmap: Bitmap, val x: Int, val y: Int)

    fun render(caption: Caption, style: CaptionStyle, activeWord: Int, w: Int, h: Int, visibleChars: Int = Int.MAX_VALUE): Rendered {
        val px = max(6f, (h * style.size).roundToInt().toFloat())
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = px
            typeface = Typeface.create(Typeface.create(style.fontFamily.ifEmpty { "sans-serif-medium" }, Typeface.NORMAL), Typeface.BOLD)
            color = style.textColor
        }
        val text = if (style.uppercase) caption.text.uppercase() else caption.text
        val spannable = SpannableString(text)
        if (style.wordHighlight && activeWord >= 0 && activeWord < caption.words.size) {
            // Find the word in the text (words follow the text's order).
            var from = 0
            for ((i, word) in caption.words.withIndex()) {
                val token = if (style.uppercase) word.text.trim().uppercase() else word.text.trim()
                val at = text.indexOf(token, from)
                if (at < 0) continue
                if (i == activeWord) {
                    spannable.setSpan(ForegroundColorSpan(style.highlightColor), at, at + token.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    break
                }
                from = at + token.length
            }
        }
        // Typewriter: the rest of the text is laid out but not drawn, so the shown part doesn't move.
        if (visibleChars < text.length) spannable.setSpan(ForegroundColorSpan(Color.TRANSPARENT), visibleChars.coerceAtLeast(0), text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val maxWidth = (w * 0.8f).toInt()
        val natural = text.split('\n').maxOf { paint.measureText(it) }.toInt() + 2
        val layout = StaticLayout.Builder.obtain(spannable, 0, spannable.length, paint, natural.coerceIn(1, maxWidth))
            .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
        val pad = px * 0.3f
        val bw = (layout.width + pad * 2).toInt() + 2
        val bh = (layout.height + pad * 1.2f).toInt() + 2
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (style.boxOpacity > 0f && !style.outline) {
            var left = Float.MAX_VALUE
            var right = 0f
            for (i in 0 until layout.lineCount) { left = minOf(left, layout.getLineLeft(i)); right = max(right, layout.getLineRight(i)) }
            val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((style.boxOpacity * 255).roundToInt(), 0, 0, 0) }
            c.drawRoundRect(RectF(left, 0f, right + pad * 2, bh.toFloat()), pad * 0.5f, pad * 0.5f, box)
        }
        c.translate(pad, pad * 0.6f)
        if (style.outline || style.boxOpacity <= 0f) {
            val stroke = TextPaint(paint).apply { this.style = Paint.Style.STROKE; strokeWidth = max(2f, px / 10f); strokeJoin = Paint.Join.ROUND; color = Color.argb(220, 0, 0, 0) }
            val outlined = if (visibleChars < text.length) SpannableString(text).apply { setSpan(ForegroundColorSpan(Color.TRANSPARENT), visibleChars.coerceAtLeast(0), text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) } else text
            StaticLayout.Builder.obtain(outlined, 0, outlined.length, stroke, layout.width).setAlignment(Layout.Alignment.ALIGN_CENTER).build().draw(c)
        }
        layout.draw(c)
        val margin = (h * 0.06f).roundToInt()
        val y = when (style.position) {
            CaptionPosition.BOTTOM -> h - margin - bh
            CaptionPosition.TOP -> margin
            CaptionPosition.MIDDLE -> (h - bh) / 2
        }
        return Rendered(bmp, (w - bw) / 2, y)
    }
}
