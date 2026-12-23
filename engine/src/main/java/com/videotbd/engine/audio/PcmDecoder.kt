package com.videotbd.engine.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Decodes the first audio track of a file (MediaExtractor + MediaCodec, synchronous) to interleaved
 * **stereo** float at the decoder's own output rate ([sampleRate]); mono is duplicated, more channels are
 * folded down. Seeks are sample exact: decoding restarts at the previous sync sample and everything before
 * the target is dropped, using the first output buffer's timestamp as the anchor (a stream that starts late
 * gets leading silence instead).
 *
 * Not thread-safe. Throws from the constructor when the file can't be opened or has no audio; read errors
 * later end the stream (silence) instead of throwing.
 */
internal class PcmDecoder(context: Context, uri: String) : Closeable {
    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private val info = MediaCodec.BufferInfo()

    /** Output sample rate (the real one, after the decoder reported its output format). */
    var sampleRate: Int = 0
        private set
    var sourceChannels: Int = 1
        private set
    private var encoding = AudioFormat.ENCODING_PCM_16BIT
    val durationUs: Long
    /** Decoded frames before the real start (encoder delay / AAC priming), dropped. */
    var priming = 0
        private set
    /** Frames to decode before a seek target, so the codec's overlap state is warm. */
    private var preroll = 0
    /** Source frames in the stream (after priming and padding), or -1 when unknown. */
    private var lengthFrames = -1L

    private var inputEos = false
    private var outputEos = false
    /** Source frame the next returned sample has (valid once [anchored]). */
    private var cursor = 0L
    private var anchored = false
    /** Frames before this are dropped. */
    private var target = 0L
    private var failed = false

    // Scratch.
    private var shorts = ShortArray(0)
    private var floats = FloatArray(0)
    private var bytes = ByteArray(0)

    init {
        try {
            val u = Uri.parse(uri)
            if (u.scheme == null || u.scheme == "file") extractor.setDataSource(u.path ?: uri) else extractor.setDataSource(context, u, null)
            var track = -1
            for (i in 0 until extractor.trackCount) {
                if (extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i
                    break
                }
            }
            require(track >= 0) { "no audio track in $uri" }
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            sourceChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            // Encoder delay: from the container (edit list / iTunSMPB / LAME tag) when it says, else AAC's
            // priming as Android's encoders write it (2048 frames, measured; such files carry no edit list).
            // The key is removed from the codec's format so a decoder that honours it doesn't trim twice.
            val aac = mime == MediaFormat.MIMETYPE_AUDIO_AAC
            priming = when {
                format.containsKey(MediaFormat.KEY_ENCODER_DELAY) -> format.getInteger(MediaFormat.KEY_ENCODER_DELAY)
                aac -> AAC_PRIMING
                else -> 0
            }
            val padding = if (format.containsKey(MediaFormat.KEY_ENCODER_PADDING)) format.getInteger(MediaFormat.KEY_ENCODER_PADDING) else -1
            format.removeKey(MediaFormat.KEY_ENCODER_DELAY)
            format.removeKey(MediaFormat.KEY_ENCODER_PADDING)
            preroll = if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) 0 else 2048
            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(format, null, null, 0)
            c.start()
            // Learn the real output format (HE-AAC reports half the rate in the container) before anyone
            // computes positions from it, then start from the beginning.
            primeFormat()
            if (padding >= 0 && format.containsKey("frame-count") && aac) {
                lengthFrames = format.getInteger("frame-count") * 1024L - priming - padding
            }
            seek(0)
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun primeFormat() {
        val c = codec ?: return
        var tries = 0
        while (tries++ < 400) {
            feedInput(c)
            val oi = c.dequeueOutputBuffer(info, 5_000)
            if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                applyFormat(c.outputFormat)
                return
            }
            if (oi >= 0) {
                applyFormat(c.getOutputFormat(oi))
                c.releaseOutputBuffer(oi, false)
                return
            }
            if (inputEos && tries > 100) return
        }
    }

    private fun applyFormat(f: MediaFormat) {
        if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) sourceChannels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        encoding = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
    }

    /** The next [read] returns source frame [frame] (at [sampleRate]); negative frames are silence. */
    fun seek(frame: Long) {
        val c = codec ?: return
        if (failed) return
        try {
            // Container time of the wanted frame is (frame + priming); start a little earlier so the decoder is
            // warmed up (the frames before the target are dropped).
            val f = frame + priming - preroll
            val us = if (f <= 0) 0L else f * 1_000_000L / sampleRate
            extractor.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            c.flush()
            inputEos = false
            outputEos = false
            anchored = false
            target = frame
        } catch (e: Exception) {
            fail(e)
        }
    }

    val ended: Boolean get() = outputEos || failed

    /** The next chunk of interleaved stereo frames (never empty), or null at the end of the stream or on an error. */
    fun read(): FloatArray? {
        val c = codec ?: return null
        if (failed || outputEos) return null
        try {
            var idle = 0
            while (true) {
                feedInput(c)
                val oi = c.dequeueOutputBuffer(info, if (inputEos) 10_000 else 2_000)
                when {
                    oi >= 0 -> {
                        idle = 0
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        val out = if (info.size > 0) convert(c.getOutputBuffer(oi)!!, info.offset, info.size, info.presentationTimeUs) else null
                        c.releaseOutputBuffer(oi, false)
                        if (eos) outputEos = true
                        if (out != null && out.isNotEmpty()) return out
                        if (outputEos) return null
                    }
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> applyFormat(c.outputFormat)
                    else -> {
                        // A stuck decoder (no output for ~2 s after the input ended) ends the stream.
                        if (++idle > (if (inputEos) 200 else 2000)) {
                            outputEos = true
                            return null
                        }
                    }
                }
            }
        } catch (e: Exception) {
            fail(e)
            return null
        }
    }

    private fun feedInput(c: MediaCodec) {
        while (!inputEos) {
            val ii = c.dequeueInputBuffer(0)
            if (ii < 0) return
            val buf = c.getInputBuffer(ii)!!
            val size = extractor.readSampleData(buf, 0)
            if (size < 0) {
                c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputEos = true
            } else {
                c.queueInputBuffer(ii, 0, size, extractor.sampleTime, 0)
                extractor.advance()
            }
        }
    }

    /** Converts one output buffer to stereo float, dropping what lies before [target]. */
    private fun convert(buf: ByteBuffer, offset: Int, size: Int, ptsUs: Long): FloatArray? {
        val ch = sourceChannels.coerceAtLeast(1)
        val bps = when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_8BIT -> 1
            else -> 2
        }
        val decoded = size / (bps * ch)
        if (decoded <= 0) return null
        if (!anchored) {
            anchored = true
            cursor = (ptsUs * sampleRate / 1_000_000.0).roundToLong() - priming
        }
        val start = cursor
        cursor += decoded
        // Encoder padding at the end, when known.
        val len = lengthFrames
        val frames = if (len >= 0 && cursor > len) (decoded - (cursor - len)).toInt().coerceAtLeast(0) else decoded
        if (frames <= 0) return null
        // Leading silence when the stream starts after the target (late audio start, or a negative target).
        val lead = if (start > target) min(start - target, sampleRate * 10L).toInt() else 0
        val skip = if (target > start) min(target - start, frames.toLong()).toInt() else 0
        if (target < cursor) target = cursor // only the first buffer after a seek gets leading silence
        val keep = frames - skip
        if (keep <= 0 && lead == 0) return null
        val out = FloatArray((lead + keep) * 2)
        if (keep <= 0) return out
        val samples = keep * ch
        if (floats.size < samples) floats = FloatArray(samples)
        val src = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        src.position(offset + skip * ch * bps)
        src.limit(offset + size)
        when (bps) {
            4 -> if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                src.asFloatBuffer().get(floats, 0, samples)
            } else {
                val ib = src.asIntBuffer()
                for (i in 0 until samples) floats[i] = ib.get() / 2147483648f
            }
            2 -> {
                if (shorts.size < samples) shorts = ShortArray(samples)
                src.asShortBuffer().get(shorts, 0, samples)
                for (i in 0 until samples) floats[i] = shorts[i] / 32768f
            }
            3 -> {
                if (bytes.size < samples * 3) bytes = ByteArray(samples * 3)
                src.get(bytes, 0, samples * 3)
                for (i in 0 until samples) {
                    val v = (bytes[i * 3].toInt() and 0xFF) or ((bytes[i * 3 + 1].toInt() and 0xFF) shl 8) or (bytes[i * 3 + 2].toInt() shl 16)
                    floats[i] = v / 8388608f
                }
            }
            else -> {
                if (bytes.size < samples) bytes = ByteArray(samples)
                src.get(bytes, 0, samples)
                for (i in 0 until samples) floats[i] = ((bytes[i].toInt() and 0xFF) - 128) / 128f
            }
        }
        downmix(floats, keep, ch, out, lead * 2)
        return out
    }

    override fun close() {
        try {
            codec?.stop()
        } catch (_: Exception) {
        }
        try {
            codec?.release()
        } catch (_: Exception) {
        }
        codec = null
        try {
            extractor.release()
        } catch (_: Exception) {
        }
    }

    private fun fail(e: Exception) {
        if (!failed) Log.w(TAG, "decode error, the rest is silence", e)
        failed = true
    }

    companion object {
        private const val TAG = "PcmDecoder"
        const val AAC_PRIMING = 2048

        /** Interleaved [ch]-channel to interleaved stereo. */
        fun downmix(src: FloatArray, frames: Int, ch: Int, dst: FloatArray, dstOff: Int) {
            when (ch) {
                1 -> for (i in 0 until frames) {
                    val v = src[i]
                    dst[dstOff + 2 * i] = v
                    dst[dstOff + 2 * i + 1] = v
                }
                2 -> System.arraycopy(src, 0, dst, dstOff, frames * 2)
                else -> {
                    // ITU-style fold-down (FL FR FC LFE BL BR SL SR ...): centre and surrounds at -3 dB,
                    // LFE dropped, normalized so a full-scale centre stays full scale.
                    val c = 0.70710677f
                    val norm = 1f / (1f + c + if (ch >= 5) c else 0f)
                    for (i in 0 until frames) {
                        val b = i * ch
                        var l = src[b]
                        var r = src[b + 1]
                        if (ch >= 3) {
                            l += c * src[b + 2]
                            r += c * src[b + 2]
                        }
                        var k = 4
                        while (k < ch) {
                            if ((k and 1) == 0) l += c * src[b + k] else r += c * src[b + k]
                            k++
                        }
                        dst[dstOff + 2 * i] = l * norm
                        dst[dstOff + 2 * i + 1] = r * norm
                    }
                }
            }
        }
    }
}
