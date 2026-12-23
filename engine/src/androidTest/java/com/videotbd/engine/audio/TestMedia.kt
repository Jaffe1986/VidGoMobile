package com.videotbd.engine.audio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.Track
import com.videotbd.core.TrackKind
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Test media written into the test app's cache, and signal measurements. */
object TestMedia {
    val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    val dir: File by lazy { File(context.cacheDir, "audiotest").apply { mkdirs() } }

    fun file(name: String) = File(dir, name)

    // ---- signals --------------------------------------------------------------------------------

    fun sine(freq: Double, rate: Int, seconds: Double, amp: Double, ch: Int = 1): FloatArray {
        val n = (rate * seconds).toInt()
        return FloatArray(n * ch) { (amp * sin(2 * PI * freq * (it / ch) / rate)).toFloat() }
    }

    /** Silence with single-sample clicks of [amp] at [timesS]. */
    fun clicks(rate: Int, seconds: Double, timesS: List<Double>, amp: Float = 0.8f, ch: Int = 1): FloatArray {
        val x = FloatArray((rate * seconds).toInt() * ch)
        for (t in timesS) {
            val i = (t * rate).toInt()
            for (c in 0 until ch) x[i * ch + c] = amp
        }
        return x
    }

    fun noise(rate: Int, seconds: Double, rms: Double, seed: Int = 1, ch: Int = 1): FloatArray {
        val r = Random(seed)
        // Uniform noise: rms = a / sqrt(3).
        val a = rms * sqrt(3.0)
        return FloatArray((rate * seconds).toInt() * ch) { ((r.nextDouble() * 2 - 1) * a).toFloat() }
    }

    // ---- files ----------------------------------------------------------------------------------

    fun writeWav(f: File, x: FloatArray, rate: Int, ch: Int): File {
        val data = x.size * 2
        val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(ch.toShort()).putInt(rate).putInt(rate * ch * 2)
            .putShort((ch * 2).toShort()).putShort(16)
        b.put("data".toByteArray()).putInt(data)
        for (v in x) b.putShort((v.coerceIn(-1f, 1f) * 32767).toInt().toShort())
        f.writeBytes(b.array())
        return f
    }

    /** AAC-LC in an .m4a, encoded with MediaCodec and muxed with MediaMuxer. */
    fun writeAac(f: File, x: FloatArray, rate: Int, ch: Int): File {
        f.delete()
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, ch).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        val mux = MediaMuxer(f.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        val total = x.size / ch
        var pos = 0
        var inDone = false
        val info = MediaCodec.BufferInfo()
        while (true) {
            if (!inDone) {
                val ii = enc.dequeueInputBuffer(10_000)
                if (ii >= 0) {
                    val buf = enc.getInputBuffer(ii)!!.order(ByteOrder.LITTLE_ENDIAN)
                    val n = min(min(buf.capacity() / (2 * ch), 1024), total - pos)
                    for (i in 0 until n * ch) buf.putShort((x[pos * ch + i].coerceIn(-1f, 1f) * 32767).toInt().toShort())
                    val pts = pos * 1_000_000L / rate
                    pos += n
                    inDone = pos >= total
                    enc.queueInputBuffer(ii, 0, n * ch * 2, pts, if (inDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                }
            }
            val oi = enc.dequeueOutputBuffer(info, 10_000)
            if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = mux.addTrack(enc.outputFormat)
                mux.start()
            } else if (oi >= 0) {
                val buf = enc.getOutputBuffer(oi)!!
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) mux.writeSampleData(track, buf, info)
                enc.releaseOutputBuffer(oi, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        enc.stop()
        enc.release()
        mux.stop()
        mux.release()
        return f
    }

    /** H.264 .mp4 of solid colours (frame i gets colour(i)), with a rotation hint. */
    fun writeH264(f: File, w: Int, h: Int, frames: Int, fps: Int, rotation: Int, colour: (Int) -> Int): File {
        f.delete()
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 1_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        val mux = MediaMuxer(f.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        mux.setOrientationHint(rotation)
        var track = -1
        var i = 0
        val info = MediaCodec.BufferInfo()
        while (true) {
            if (i <= frames) {
                val ii = enc.dequeueInputBuffer(10_000)
                if (ii >= 0) {
                    if (i == frames) {
                        enc.queueInputBuffer(ii, 0, 0, i * 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    } else {
                        val img = enc.getInputImage(ii)!!
                        val c = colour(i)
                        val r = Color.red(c)
                        val g = Color.green(c)
                        val b = Color.blue(c)
                        val yv = (0.299 * r + 0.587 * g + 0.114 * b).toInt().coerceIn(0, 255)
                        val uv = (-0.169 * r - 0.331 * g + 0.5 * b + 128).toInt().coerceIn(0, 255)
                        val vv = (0.5 * r - 0.419 * g - 0.081 * b + 128).toInt().coerceIn(0, 255)
                        val planes = img.planes
                        for ((pi, v) in listOf(yv, uv, vv).withIndex()) {
                            val p = planes[pi]
                            val pw = if (pi == 0) w else w / 2
                            val ph = if (pi == 0) h else h / 2
                            val buf = p.buffer
                            for (y in 0 until ph) for (x in 0 until pw) buf.put(y * p.rowStride + x * p.pixelStride, v.toByte())
                        }
                        enc.queueInputBuffer(ii, 0, w * h * 3 / 2, i * 1_000_000L / fps, 0)
                    }
                    i++
                }
            }
            val oi = enc.dequeueOutputBuffer(info, 10_000)
            if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = mux.addTrack(enc.outputFormat)
                mux.start()
            } else if (oi >= 0) {
                val buf = enc.getOutputBuffer(oi)!!
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) mux.writeSampleData(track, buf, info)
                enc.releaseOutputBuffer(oi, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        enc.stop()
        enc.release()
        mux.stop()
        mux.release()
        return f
    }

    /** A JPEG, left half red and right half green, with an EXIF orientation. */
    fun writeJpeg(f: File, w: Int, h: Int, exifOrientation: Int): File {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawRect(0f, 0f, w / 2f, h.toFloat(), Paint().apply { color = Color.RED })
        c.drawRect(w / 2f, 0f, w.toFloat(), h.toFloat(), Paint().apply { color = Color.GREEN })
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(f.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, exifOrientation.toString())
            saveAttributes()
        }
        return f
    }

    // ---- projects -------------------------------------------------------------------------------

    fun media(f: File, kind: MediaKind, durationUs: Long, hasAudio: Boolean = true) =
        MediaItem(uri = "file://${f.path}", kind = kind, durationUs = durationUs, hasAudio = hasAudio)

    fun audioClip(m: MediaItem, startUs: Long, durationUs: Long, sourceInUs: Long = 0, f: (Clip) -> Clip = { it }) =
        f(Clip(kind = ClipKind.AUDIO, mediaId = m.id, startUs = startUs, durationUs = durationUs, sourceInUs = sourceInUs))

    /** A project with each clip on its own audio track (plus an empty main track). */
    fun project(media: List<MediaItem>, vararg clips: Clip) = Project(
        media = media,
        tracks = listOf(Track(kind = TrackKind.MAIN)) + clips.map { Track(kind = TrackKind.AUDIO, clips = listOf(it)) },
    )

    /** Renders [seconds] from [startUs] in blocks of [block] frames. */
    fun render(mixer: AudioMixer, startUs: Long, seconds: Double, block: Int = 2048): FloatArray {
        val total = (AudioMixer.RATE * seconds).toInt()
        val out = FloatArray(total * 2)
        var done = 0
        val buf = FloatArray(block * 2)
        val f0 = AudioMixer.usToFrames(startUs)
        while (done < total) {
            val n = min(block, total - done)
            val b = if (n == block) buf else FloatArray(n * 2)
            mixer.render(AudioMixer.framesToUs(f0 + done), b)
            System.arraycopy(b, 0, out, done * 2, n * 2)
            done += n
        }
        return out
    }

    fun renderProject(p: Project, startUs: Long, seconds: Double, block: Int = 2048): FloatArray =
        AudioMixer(context).use { m ->
            m.setProject(p)
            render(m, startUs, seconds, block)
        }

    // ---- measurements (on interleaved stereo, left channel unless said) -------------------------

    fun frameOfS(s: Double) = (s * AudioMixer.RATE).toInt()

    fun rms(x: FloatArray, fromS: Double, toS: Double): Double {
        val a = frameOfS(fromS)
        val b = frameOfS(toS)
        var s = 0.0
        for (i in a until b) s += x[2 * i].toDouble() * x[2 * i]
        return sqrt(s / (b - a))
    }

    fun db(v: Double) = 20 * log10(v + 1e-12)

    fun maxAbs(x: FloatArray): Float = x.maxOf { abs(it) }

    /** Frame of the largest |sample| (left) in [fromS, toS). */
    fun argmax(x: FloatArray, fromS: Double, toS: Double): Int {
        var best = frameOfS(fromS)
        for (i in frameOfS(fromS) until min(frameOfS(toS), x.size / 2)) if (abs(x[2 * i]) > abs(x[2 * best])) best = i
        return best
    }

    /** Amplitude of a [freq] sinusoid in the left channel over [fromS, toS) (Goertzel). */
    fun toneAmp(x: FloatArray, freq: Double, fromS: Double, toS: Double): Double {
        val a = frameOfS(fromS)
        val b = frameOfS(toS)
        val w = 2 * PI * freq / AudioMixer.RATE
        var re = 0.0
        var im = 0.0
        for (i in a until b) {
            re += x[2 * i] * cos(w * i)
            im += x[2 * i] * sin(w * i)
        }
        return 2 * sqrt(re * re + im * im) / (b - a)
    }

    /** Zero crossings per second -> frequency of a clean tone. */
    fun frequency(x: FloatArray, fromS: Double, toS: Double): Double {
        val a = frameOfS(fromS)
        val b = frameOfS(toS)
        var n = 0
        for (i in a + 1 until b) if ((x[2 * i - 2] < 0) != (x[2 * i] < 0)) n++
        return n / 2.0 / (toS - fromS)
    }
}
