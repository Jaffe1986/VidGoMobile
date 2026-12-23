package com.videotbd.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.FileInputStream
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

internal object MediaSource {
    fun extractor(context: Context, uri: String): MediaExtractor {
        val ex = MediaExtractor()
        val u = Uri.parse(uri)
        when (u.scheme) {
            null, "file" -> ex.setDataSource(u.path ?: uri)
            else -> ex.setDataSource(context, u, null)
        }
        return ex
    }

    fun open(context: Context, uri: String): InputStream {
        val u = Uri.parse(uri)
        return when (u.scheme) {
            null, "file" -> FileInputStream(u.path ?: uri)
            else -> context.contentResolver.openInputStream(u) ?: throw java.io.FileNotFoundException(uri)
        }
    }

    /** Output size with the long side at most [longSide] for an upright [w] x [h] picture (never upscaled). */
    fun fitLong(w: Int, h: Int, longSide: Int): Pair<Int, Int> {
        val s = minOf(1f, longSide.toFloat() / max(w, h))
        return max(1, (w * s).roundToInt()) to max(1, (h * s).roundToInt())
    }

    /** Output size with the short side at most [shortSide]. */
    fun fitShort(w: Int, h: Int, shortSide: Int): Pair<Int, Int> {
        val s = minOf(1f, shortSide.toFloat() / minOf(w, h))
        return max(1, (w * s).roundToInt()) to max(1, (h * s).roundToInt())
    }

    /** Decodes an image upright (rotated clockwise by [rotation]) and scaled by [size] (upright w, h -> out w, h). */
    fun loadImageUpright(context: Context, uri: String, rotation: Int, size: (Int, Int) -> Pair<Int, Int>): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(context, uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0) { "cannot decode image $uri" }
        val r = ((rotation % 360) + 360) % 360
        val swap = r == 90 || r == 270
        val uw = if (swap) bounds.outHeight else bounds.outWidth
        val uh = if (swap) bounds.outWidth else bounds.outHeight
        val (ow, oh) = size(uw, uh)
        var sample = 1
        while (uw / (sample * 2) >= ow && uh / (sample * 2) >= oh) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val src = open(context, uri).use { BitmapFactory.decodeStream(it, null, opts) } ?: error("cannot decode image $uri")
        val out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        val m = Matrix()
        // Stored -> upright (rotate about the origin, then shift back into view) -> output size.
        m.postRotate(r.toFloat())
        when (r) {
            90 -> m.postTranslate(src.height.toFloat(), 0f)
            180 -> m.postTranslate(src.width.toFloat(), src.height.toFloat())
            270 -> m.postTranslate(0f, src.width.toFloat())
        }
        val sw = if (swap) src.height else src.width
        val sh = if (swap) src.width else src.height
        m.postScale(ow.toFloat() / sw, oh.toFloat() / sh)
        android.graphics.Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        src.recycle()
        return out
    }
}

/** A decoded, upright, downscaled frame. Buffers are reused between callbacks: copy to keep. */
internal class FrameBuffers(val width: Int, val height: Int, wantArgb: Boolean, wantGrey: Boolean) {
    val argb: IntArray? = if (wantArgb) IntArray(width * height) else null
    val grey: ByteArray? = if (wantGrey) ByteArray(width * height) else null
}

/**
 * Decodes the first video track with MediaCodec to YUV images and converts the frames it is asked for to
 * small upright ARGB and/or grey pictures (box-filtered 2x2 samples per output pixel).
 */
internal class VideoFrames(context: Context, uri: String, rotationHint: Int) : AutoCloseable {
    private val extractor = MediaSource.extractor(context, uri)
    private val track: Int
    val format: MediaFormat
    val durationUs: Long
    /** Clockwise display rotation. */
    val rotation: Int
    val frameRate: Float
    /** Time spent converting YUV frames (ns), for diagnostics. */
    var convertNs = 0L
        private set

    init {
        var t = -1
        for (i in 0 until extractor.trackCount) {
            if (extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) { t = i; break }
        }
        require(t >= 0) { "no video track in $uri" }
        track = t
        format = extractor.getTrackFormat(t)
        durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        val fr = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else rotationHint
        rotation = ((fr % 360) + 360) % 360
        frameRate = try {
            if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) (format.getNumber(MediaFormat.KEY_FRAME_RATE)?.toFloat() ?: 30f) else 30f
        } catch (_: Exception) { 30f }
        extractor.selectTrack(t)
    }

    /** Upright size of the coded picture (before any crop). */
    val uprightSize: Pair<Int, Int>
        get() {
            val w = format.getInteger(MediaFormat.KEY_WIDTH)
            val h = format.getInteger(MediaFormat.KEY_HEIGHT)
            return if (rotation == 90 || rotation == 270) h to w else w to h
        }

    /**
     * Decodes [startUs]..[endUs]. For each frame with [want] (pts) true, converts it to [size] (upright w, h ->
     * out w, h) and calls [onFrame]; stops early when that returns false.
     */
    fun decode(
        startUs: Long, endUs: Long, argb: Boolean, grey: Boolean,
        size: (Int, Int) -> Pair<Int, Int>,
        progress: Progress?,
        want: (Long) -> Boolean,
        onFrame: (Long, FrameBuffers) -> Boolean,
    ) {
        extractor.seekTo(max(0L, startUs), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val codec = MediaCodec.createDecoderByType(mime)
        try {
            val f = MediaFormat(format)
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            f.setInteger(MediaFormat.KEY_PRIORITY, 1)
            try {
                f.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
                codec.configure(f, null, null, 0)
            } catch (e: Exception) {
                codec.reset()
                f.removeKey(MediaFormat.KEY_OPERATING_RATE)
                codec.configure(f, null, null, 0)
            }
            codec.start()
            val info = MediaCodec.BufferInfo()
            val conv = YuvConverter()
            var buffers: FrameBuffers? = null
            var inputDone = false
            var done = false
            while (!done) {
                progress?.check()
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(2000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        val n = extractor.readSampleData(buf, 0)
                        val t = extractor.sampleTime
                        if (n < 0 || t > endUs + 1_000_000) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, t, 0)
                            extractor.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 2000)
                if (oi >= 0) {
                    val pts = info.presentationTimeUs
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
                    var keep = true
                    if (info.size > 0 && pts in startUs..endUs && want(pts)) {
                        val img = codec.getOutputImage(oi)
                        if (img != null) {
                            try {
                                val c = img.cropRect
                                val sw = if (rotation == 90 || rotation == 270) c.height() else c.width()
                                val sh = if (rotation == 90 || rotation == 270) c.width() else c.height()
                                val (ow, oh) = size(sw, sh)
                                val b = buffers?.takeIf { it.width == ow && it.height == oh } ?: FrameBuffers(ow, oh, argb, grey).also { buffers = it }
                                val t0 = System.nanoTime()
                                conv.convert(img, rotation, b)
                                convertNs += System.nanoTime() - t0
                            } finally {
                                img.close()
                            }
                            keep = onFrame(pts, buffers!!)
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (pts > endUs || !keep) done = true
                }
            }
            codec.stop()
        } finally {
            codec.release()
        }
    }

    /**
     * Like [decode], but [onFrame] runs on a second thread while the next frames decode (frames are copied into a
     * small pool). [want] still runs on the calling thread, once per frame in order.
     */
    fun decodeAsync(
        startUs: Long, endUs: Long, argb: Boolean, grey: Boolean,
        size: (Int, Int) -> Pair<Int, Int>,
        progress: Progress?,
        want: (Long) -> Boolean,
        onFrame: (Long, FrameBuffers) -> Boolean,
    ) {
        class Item(val pts: Long, val fb: FrameBuffers?)
        val queue = java.util.concurrent.ArrayBlockingQueue<Item>(3)
        val pool = java.util.concurrent.ConcurrentLinkedQueue<FrameBuffers>()
        val stopFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        val errorRef = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val worker = Thread({
            try {
                while (true) {
                    val it = queue.take()
                    val fb = it.fb ?: break
                    if (!stopFlag.get() && !onFrame(it.pts, fb)) stopFlag.set(true)
                    pool.add(fb)
                }
            } catch (t: Throwable) {
                errorRef.set(t)
                stopFlag.set(true)
                queue.clear()
            }
        }, "vision-frames")
        worker.start()
        try {
            decode(startUs, endUs, argb, grey, size, progress, want) { pts, fb ->
                if (stopFlag.get()) return@decode false
                val copy = pool.poll()?.takeIf { it.width == fb.width && it.height == fb.height } ?: FrameBuffers(fb.width, fb.height, argb, grey)
                fb.argb?.copyInto(copy.argb!!)
                fb.grey?.copyInto(copy.grey!!)
                while (!queue.offer(Item(pts, copy), 50, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    if (stopFlag.get()) return@decode false
                    progress?.check()
                }
                !stopFlag.get()
            }
        } finally {
            while (!queue.offer(Item(0, null), 50, java.util.concurrent.TimeUnit.MILLISECONDS)) { if (!worker.isAlive) break }
            worker.join()
        }
        errorRef.get()?.let { throw it }
    }

    override fun close() = extractor.release()
}

/** YUV 420 (8-bit flexible or P010) to small upright ARGB / grey with a 2x2 box filter. */
internal class YuvConverter {
    private var key: List<Int> = emptyList()
    private lateinit var colY0: IntArray
    private lateinit var colY1: IntArray
    private lateinit var rowY0: IntArray
    private lateinit var rowY1: IntArray
    private lateinit var colC: IntArray
    private lateinit var rowC: IntArray

    fun convert(img: Image, rotation: Int, out: FrameBuffers) {
        val planes = img.planes
        val crop = img.cropRect
        val hi = if (img.format == ImageFormat.YCBCR_P010) 1 else 0
        val yRs = planes[0].rowStride
        val yPs = planes[0].pixelStride
        val cRs = planes[1].rowStride
        val cPs = planes[1].pixelStride
        val ow = out.width
        val oh = out.height
        val k = listOf(crop.left, crop.top, crop.width(), crop.height(), rotation, ow, oh, yRs, yPs, cRs, cPs)
        if (k != key) {
            key = k
            buildTables(crop.left, crop.top, crop.width(), crop.height(), rotation, ow, oh, yRs, yPs, cRs, cPs)
        }
        // Bulk-copy the planes: element reads from the codec's direct buffers cost ~70 ns each.
        val yb = copyPlane(planes[0].buffer, 0)
        val ub = copyPlane(planes[1].buffer, 1)
        val vb = copyPlane(planes[2].buffer, 2)
        val argb = out.argb
        val grey = out.grey
        val yLim = yLen - 1
        val uLim = uLen - 1
        val vLim = vLen - 1
        val cY0 = colY0; val cY1 = colY1; val cC = colC
        var o = 0
        for (oy in 0 until oh) {
            val r0 = rowY0[oy] + hi
            val r1 = rowY1[oy] + hi
            val rc = rowC[oy] + hi
            for (ox in 0 until ow) {
                val c0 = cY0[ox]
                val c1 = cY1[ox]
                val y = ((yb[minOf(r0 + c0, yLim)].toInt() and 0xFF) + (yb[minOf(r0 + c1, yLim)].toInt() and 0xFF) +
                    (yb[minOf(r1 + c0, yLim)].toInt() and 0xFF) + (yb[minOf(r1 + c1, yLim)].toInt() and 0xFF) + 2) shr 2
                if (grey != null) grey[o] = y.toByte()
                if (argb != null) {
                    val ci = rc + cC[ox]
                    val u = (ub[minOf(ci, uLim)].toInt() and 0xFF) - 128
                    val v = (vb[minOf(ci, vLim)].toInt() and 0xFF) - 128
                    // BT.709 limited range.
                    val yy = 1192 * (y - 16).coerceAtLeast(0)
                    val r = (yy + 1836 * v) shr 10
                    val g = (yy - 218 * u - 546 * v) shr 10
                    val b = (yy + 2163 * u) shr 10
                    argb[o] = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
                }
                o++
            }
        }
    }

    private val planeBufs = arrayOfNulls<ByteArray>(3)
    private var yLen = 0
    private var uLen = 0
    private var vLen = 0

    private fun copyPlane(buf: java.nio.ByteBuffer, i: Int): ByteArray {
        val d = buf.duplicate()
        d.position(0)
        val n = d.limit()
        val arr = planeBufs[i]?.takeIf { it.size >= n } ?: ByteArray(n).also { planeBufs[i] = it }
        d.get(arr, 0, n)
        when (i) { 0 -> yLen = n; 1 -> uLen = n; else -> vLen = n }
        return arr
    }

    private fun buildTables(left: Int, top: Int, cw: Int, ch: Int, rot: Int, ow: Int, oh: Int, yRs: Int, yPs: Int, cRs: Int, cPs: Int) {
        val swap = rot == 90 || rot == 270
        val uw = if (swap) ch else cw
        val uh = if (swap) cw else ch
        // Upright x (column) and y (row) contributions to the stored luma / chroma offsets.
        fun colOffset(ux: Int, chroma: Boolean): Int {
            val x = ux.coerceIn(0, uw - 1)
            return when (rot) {
                90 -> off(0, top + ch - 1 - x, chroma, yRs, yPs, cRs, cPs)
                180 -> off(left + cw - 1 - x, 0, chroma, yRs, yPs, cRs, cPs)
                270 -> off(0, top + x, chroma, yRs, yPs, cRs, cPs)
                else -> off(left + x, 0, chroma, yRs, yPs, cRs, cPs)
            }
        }
        fun rowOffset(uy: Int, chroma: Boolean): Int {
            val y = uy.coerceIn(0, uh - 1)
            return when (rot) {
                90 -> off(left + y, 0, chroma, yRs, yPs, cRs, cPs)
                180 -> off(0, top + ch - 1 - y, chroma, yRs, yPs, cRs, cPs)
                270 -> off(left + cw - 1 - y, 0, chroma, yRs, yPs, cRs, cPs)
                else -> off(0, top + y, chroma, yRs, yPs, cRs, cPs)
            }
        }
        colY0 = IntArray(ow) { colOffset(((it + 0.25f) * uw / ow).toInt(), false) }
        colY1 = IntArray(ow) { colOffset(((it + 0.75f) * uw / ow).toInt(), false) }
        colC = IntArray(ow) { colOffset(((it + 0.5f) * uw / ow).toInt(), true) }
        rowY0 = IntArray(oh) { rowOffset(((it + 0.25f) * uh / oh).toInt(), false) }
        rowY1 = IntArray(oh) { rowOffset(((it + 0.75f) * uh / oh).toInt(), false) }
        rowC = IntArray(oh) { rowOffset(((it + 0.5f) * uh / oh).toInt(), true) }
    }

    private fun off(sx: Int, sy: Int, chroma: Boolean, yRs: Int, yPs: Int, cRs: Int, cPs: Int): Int =
        if (chroma) (sy / 2) * cRs + (sx / 2) * cPs else sy * yRs + sx * yPs
}
