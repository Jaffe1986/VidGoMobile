package com.videotbd.ai

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.videotbd.nativelib.Resampler
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Decodes the first audio track of a media file (MediaExtractor + MediaCodec; WAV/raw PCM read directly),
 * downmixed to mono or stereo and resampled with the native band-limited [Resampler].
 */
internal object AudioDecoder {
    class Info(val sampleRate: Int, val channels: Int, val durationUs: Long)

    /** The first audio track's format, or null when there is none. */
    fun probe(context: Context, uri: String): Info? {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(context, Uri.parse(uri), null)
            val t = audioTrack(ex) ?: return null
            val f = ex.getTrackFormat(t)
            return Info(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L)
        } finally {
            ex.release()
        }
    }

    private fun audioTrack(ex: MediaExtractor): Int? =
        (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }

    /**
     * Decodes source [startUs, endUs) as [outChannels] (1 or 2) interleaved float at [outRate] (chosen from
     * the source rate), handing blocks to [sink] in order. Returns false when the file has no audio track.
     */
    fun decode(
        context: Context,
        uri: String,
        outChannels: Int,
        outRate: (Int) -> Int,
        startUs: Long = 0,
        endUs: Long = Long.MAX_VALUE,
        progress: Progress? = null,
        sink: (FloatArray) -> Unit,
    ): Boolean {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        var conv: Converter? = null
        try {
            ex.setDataSource(context, Uri.parse(uri), null)
            val track = audioTrack(ex) ?: return false
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            val end = if (duration > 0) min(endUs, duration) else endUs
            val span = if (end == Long.MAX_VALUE) 0L else max(1L, end - startUs)
            if (startUs > 0) ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            fun pcmEncoding(f: MediaFormat) = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
            fun report(ptsUs: Long) {
                if (span > 0) progress?.report(((ptsUs - startUs).toFloat() / span)) else progress?.check()
            }

            val c = Converter(
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                pcmEncoding(format), outChannels, outRate, startUs, end, sink,
            )
            conv = c

            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
                // WAV and other raw PCM: no codec needed.
                val buf = ByteBuffer.allocateDirect(1 shl 18).order(ByteOrder.LITTLE_ENDIAN)
                while (true) {
                    buf.clear()
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) break
                    val pts = ex.sampleTime
                    buf.position(0)
                    buf.limit(n)
                    if (!c.consume(buf, pts)) break
                    report(pts)
                    ex.advance()
                }
                c.finish()
                return true
            }

            val dec = MediaCodec.createDecoderByType(mime)
            codec = dec
            dec.configure(format, null, null, 0)
            dec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                progress?.check()
                if (!inputDone) {
                    val i = dec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val buf = dec.getInputBuffer(i)!!
                        val n = ex.readSampleData(buf, 0)
                        // Feed a little past the end for the decoder's delay.
                        if (n < 0 || (end != Long.MAX_VALUE && ex.sampleTime > end + 200_000)) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 5_000)
                if (o >= 0) {
                    var more = true
                    if (info.size > 0) {
                        val out = dec.getOutputBuffer(o)!!
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        more = c.consume(out.order(ByteOrder.nativeOrder()), info.presentationTimeUs)
                        report(info.presentationTimeUs)
                    }
                    dec.releaseOutputBuffer(o, false)
                    if (!more || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = dec.outputFormat
                    c.setFormat(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), pcmEncoding(f))
                }
            }
            c.finish()
            return true
        } finally {
            conv?.close()
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            codec?.release()
            ex.release()
        }
    }

    /** PCM bytes to float, trimmed to [startUs, endUs), channel-converted and resampled. */
    private class Converter(
        private var rate: Int,
        private var channels: Int,
        private var encoding: Int,
        private val outChannels: Int,
        private val outRate: (Int) -> Int,
        private val startUs: Long,
        private val endUs: Long,
        private val sink: (FloatArray) -> Unit,
    ) : AutoCloseable {
        private var resampler: Resampler? = null
        private var resamplerRate = 0

        fun setFormat(rate: Int, channels: Int, encoding: Int) {
            if (rate != this.rate) flushResampler()
            this.rate = rate
            this.channels = channels
            this.encoding = encoding
        }

        private fun bytesPerSample() = when (encoding) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            21 -> 3 // ENCODING_PCM_24BIT_PACKED
            22 -> 4 // ENCODING_PCM_32BIT
            else -> 2
        }

        /** Returns false once past the end. */
        fun consume(buf: ByteBuffer, ptsUs: Long): Boolean {
            if (ptsUs >= endUs) return false
            val bps = bytesPerSample()
            val frames = buf.remaining() / (bps * channels)
            if (frames == 0) return true
            // Frames to keep: those whose time is in [startUs, endUs).
            val first = if (ptsUs >= startUs) 0 else ceil((startUs - ptsUs) * rate / 1e6).toInt().coerceIn(0, frames)
            val last = if (endUs == Long.MAX_VALUE) frames else floor((endUs - ptsUs) * rate / 1e6).toInt().coerceIn(0, frames)
            if (last <= first) return ptsUs < endUs
            val n = last - first
            val out = FloatArray(n * outChannels)
            val base = buf.position()
            val stride = bps * channels
            fun sample(frame: Int, ch: Int): Float {
                val p = base + (first + frame) * stride + ch * bps
                return when (encoding) {
                    AudioFormat.ENCODING_PCM_8BIT -> ((buf.get(p).toInt() and 0xFF) - 128) / 128f
                    AudioFormat.ENCODING_PCM_FLOAT -> buf.getFloat(p)
                    21 -> {
                        val v = (buf.get(p).toInt() and 0xFF) or ((buf.get(p + 1).toInt() and 0xFF) shl 8) or (buf.get(p + 2).toInt() shl 16)
                        v / 8388608f
                    }
                    22 -> buf.getInt(p) / 2147483648f
                    else -> buf.getShort(p) / 32768f
                }
            }
            for (f in 0 until n) {
                if (outChannels == 1) {
                    var s = 0f
                    for (ch in 0 until channels) s += sample(f, ch)
                    out[f] = s / channels
                } else when (channels) {
                    1 -> {
                        val v = sample(f, 0)
                        out[2 * f] = v
                        out[2 * f + 1] = v
                    }
                    2 -> {
                        out[2 * f] = sample(f, 0)
                        out[2 * f + 1] = sample(f, 1)
                    }
                    else -> {
                        // Front left/right plus the centre at -3 dB (5.1 and similar layouts).
                        val c = sample(f, 2) * 0.7071f
                        out[2 * f] = sample(f, 0) + c
                        out[2 * f + 1] = sample(f, 1) + c
                    }
                }
            }
            emit(out)
            return true
        }

        private fun emit(data: FloatArray) {
            val target = outRate(rate)
            if (target == rate) {
                flushResampler()
                sink(data)
                return
            }
            if (resampler == null || resamplerRate != rate) {
                flushResampler()
                resampler = Resampler(outChannels, rate, target)
                resamplerRate = rate
            }
            val r = resampler!!.process(data)
            if (r.isNotEmpty()) sink(r)
        }

        private fun flushResampler() {
            val r = resampler ?: return
            val tail = r.flush()
            if (tail.isNotEmpty()) sink(tail)
            r.close()
            resampler = null
        }

        fun finish() = flushResampler()

        override fun close() {
            resampler?.close()
            resampler = null
        }
    }
}
