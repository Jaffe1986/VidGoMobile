package com.videotbd.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Test media: videos encoded from Canvas-drawn frames (H.264 + MP4). */
object TestMedia {
    fun makeVideo(file: File, w: Int, h: Int, fps: Int, frames: Int, rotation: Int = 0, draw: (Canvas, Int) -> Unit): MediaItem {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, w * h * 8)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        file.delete()
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer.setOrientationHint(rotation)
        var track = -1
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val px = IntArray(w * h)
        val info = MediaCodec.BufferInfo()
        var inFrame = 0
        var done = false
        while (!done) {
            if (inFrame <= frames) {
                val ii = codec.dequeueInputBuffer(10_000)
                if (ii >= 0) {
                    if (inFrame == frames) {
                        codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    } else {
                        draw(canvas, inFrame)
                        bmp.getPixels(px, 0, w, 0, 0, w, h)
                        val cap = codec.getInputBuffer(ii)!!.capacity()
                        val img = codec.getInputImage(ii)!!
                        fillYuv(img, px, w, h)
                        codec.queueInputBuffer(ii, 0, cap, inFrame * 1_000_000L / fps, 0)
                    }
                    inFrame++
                }
            }
            val oi = codec.dequeueOutputBuffer(info, 10_000)
            if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
            } else if (oi >= 0) {
                val buf = codec.getOutputBuffer(oi)!!
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) muxer.writeSampleData(track, buf, info)
                codec.releaseOutputBuffer(oi, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
            }
        }
        codec.stop(); codec.release()
        muxer.stop(); muxer.release()
        bmp.recycle()
        return MediaItem(
            uri = "file://" + file.path, kind = MediaKind.VIDEO, durationUs = frames * 1_000_000L / fps,
            width = w, height = h, rotation = rotation, frameRate = fps.toDouble(),
        )
    }

    private fun fillYuv(img: android.media.Image, px: IntArray, w: Int, h: Int) {
        val yP = img.planes[0]; val uP = img.planes[1]; val vP = img.planes[2]
        val yb = yP.buffer; val ub = uP.buffer; val vb = vP.buffer
        for (y in 0 until h) for (x in 0 until w) {
            val c = px[y * w + x]
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            yb.put(y * yP.rowStride + x * yP.pixelStride, (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte())
            if (y % 2 == 0 && x % 2 == 0) {
                val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                ub.put((y / 2) * uP.rowStride + (x / 2) * uP.pixelStride, u.toByte())
                vb.put((y / 2) * vP.rowStride + (x / 2) * vP.pixelStride, v.toByte())
            }
        }
    }

    /** A public-domain NASA portrait (Ellen Ochoa, Wikimedia Commons), or null when offline. */
    fun portrait(dir: File): Bitmap? {
        val f = File(dir, "portrait.jpg")
        if (!f.exists() || f.length() < 10_000) {
            try {
                val c = URL("https://upload.wikimedia.org/wikipedia/commons/thumb/e/e8/Ellen_Ochoa.jpg/960px-Ellen_Ochoa.jpg").openConnection() as HttpURLConnection
                c.setRequestProperty("User-Agent", "VisionTest/1.0")
                c.connectTimeout = 15_000
                c.inputStream.use { i -> f.outputStream().use { i.copyTo(it) } }
            } catch (e: Exception) {
                return null
            }
        }
        return BitmapFactory.decodeFile(f.path)
    }
}
