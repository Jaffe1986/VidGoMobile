package com.videotbd.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.GLES30
import android.util.Log
import com.videotbd.core.Captions
import com.videotbd.core.Project
import com.videotbd.engine.audio.AudioMixer
import com.videotbd.engine.gl.Compositor
import com.videotbd.engine.gl.EglCore
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ExportSettings(
    /** Output size; the canvas aspect is kept (the short side is [resolution]: 720, 1080, 1440, 2160). */
    val resolution: Int = 1080,
    val fps: Int = 30,
    /** "low", "recommended", "high". */
    val quality: String = "recommended",
    val hevc: Boolean = false,
    val burnCaptions: Boolean = true,
    /** Also write an .srt next to the video. */
    val writeSrt: Boolean = false,
    val fromUs: Long = 0,
    val toUs: Long = Long.MAX_VALUE,
    /**
     * 10-bit HDR (HEVC Main10, BT.2020 HLG) when the device can encode it ([Exporter.supportsHdr]); HDR clips
     * keep their highlights and SDR material is placed at the standard SDR-white level. Ignored otherwise.
     */
    val hdr: Boolean = false,
)

data class ExportResult(val ok: Boolean, val file: File?, val srt: File?, val error: String? = null, val cancelled: Boolean = false)

/**
 * Renders a project to MP4: the compositor draws each frame into the video encoder's input surface
 * (H.264 or HEVC), the audio mixer's output goes to an AAC encoder, and MediaMuxer interleaves them.
 */
class Exporter(private val context: Context) {

    private class Sample(val track: Int, val data: ByteArray, val info: MediaCodec.BufferInfo)

    /** Renders to an MP4 in [output]; blocking (run it off the main thread). [onProgress] gets 0..1 and returns false to cancel. */
    fun export(project: Project, settings: ExportSettings, output: File, onProgress: (Float) -> Boolean): ExportResult {
        val from = settings.fromUs.coerceAtLeast(0)
        val to = min(settings.toUs, project.durationUs)
        if (to <= from) return ExportResult(false, null, null, "Nothing to export")
        val canvas = project.canvas
        val res = settings.resolution
        val (w, h) = if (canvas.width <= canvas.height) res to (res.toLong() * canvas.height / canvas.width).toInt()
        else (res.toLong() * canvas.width / canvas.height).toInt() to res
        val width = w and 1.inv()
        val height = h and 1.inv()
        val fps = settings.fps
        val hdr = settings.hdr && supportsHdr()
        val hevc = settings.hevc || hdr
        val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        // 10-bit HDR needs about a quarter more bits than 8-bit HEVC for the same quality.
        val bpp = when (settings.quality) { "low" -> 0.06; "high" -> 0.2; else -> 0.12 } * (if (hevc) 0.65 else 1.0) * (if (hdr) 1.25 else 1.0)
        val bitrate = min(120_000_000.0, width.toDouble() * height * fps * bpp).toInt()

        var video: MediaCodec? = null
        var audio: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var egl: EglCore? = null
        var comp: Compositor? = null
        val mixer = AudioMixer(context)
        var cancelled = false
        try {
            val vf = MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                if (hdr) {
                    setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                    setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                    setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                } else if (!hevc && supportsProfile(mime, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)) {
                    setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
                    setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel52)
                }
            }
            video = MediaCodec.createEncoderByType(mime)
            video.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface = video.createInputSurface()
            video.start()

            val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AudioMixer.RATE, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            audio = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            audio.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            audio.start()

            output.parentFile?.mkdirs()
            muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val e = EglCore(recordable = true, tenBit = hdr)
            egl = e
            val surf = if (hdr) e.hlgWindowSurface(inputSurface) else e.windowSurface(inputSurface)
            e.makeCurrent(surf)
            val c = Compositor(context)
            comp = c
            c.project = project.copy(captionsVisible = settings.burnCaptions)
            c.hdrOutput = hdr
            c.setSize(width, height)
            c.maxDecoders = 4
            var mixerOk = try { mixer.setProject(project); true } catch (t: Throwable) { Log.w("Exporter", "no audio mixer: $t"); false }

            var videoTrack = -1
            var audioTrack = -1
            var started = false
            val pending = ArrayList<Sample>()
            var videoDone = false
            var audioDone = false
            val info = MediaCodec.BufferInfo()

            fun write(track: Int, buf: ByteBuffer, i: MediaCodec.BufferInfo) {
                if (started) muxer.writeSampleData(track, buf, i)
                else {
                    val data = ByteArray(i.size)
                    buf.position(i.offset)
                    buf.get(data)
                    pending += Sample(track, data, MediaCodec.BufferInfo().apply { set(0, i.size, i.presentationTimeUs, i.flags) })
                }
            }

            fun maybeStart() {
                if (started || videoTrack < 0 || audioTrack < 0) return
                muxer.start()
                started = true
                for (s in pending) muxer.writeSampleData(s.track, ByteBuffer.wrap(s.data), s.info)
                pending.clear()
            }

            fun drain(codec: MediaCodec, isVideo: Boolean, eos: Boolean) {
                var idle = 0
                while (true) {
                    val i = codec.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
                    when {
                        i == MediaCodec.INFO_TRY_AGAIN_LATER -> { if (!eos || ++idle > 300) return }
                        i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (isVideo) videoTrack = muxer.addTrack(codec.outputFormat) else audioTrack = muxer.addTrack(codec.outputFormat)
                            maybeStart()
                        }
                        i >= 0 -> {
                            val buf = codec.getOutputBuffer(i)!!
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                            if (info.size > 0) write(if (isVideo) videoTrack else audioTrack, buf, info)
                            codec.releaseOutputBuffer(i, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                if (isVideo) videoDone = true else audioDone = true
                                return
                            }
                        }
                    }
                }
            }

            val pcm = FloatArray(1024 * 2)
            var audioFrames = 0L
            val totalUs = to - from
            fun feedAudio(untilUs: Long, eos: Boolean) {
                while (audioFrames * 1_000_000 / AudioMixer.RATE < untilUs) {
                    val i = audio.dequeueInputBuffer(10_000)
                    if (i < 0) { drain(audio, false, false); continue }
                    val ptsUs = audioFrames * 1_000_000 / AudioMixer.RATE
                    if (mixerOk) mixerOk = try { mixer.render(from + ptsUs, pcm); true } catch (t: Throwable) { Log.w("Exporter", "audio failed: $t"); pcm.fill(0f); false }
                    else pcm.fill(0f)
                    val buf = audio.getInputBuffer(i)!!.order(ByteOrder.nativeOrder())
                    buf.clear()
                    for (v in pcm) buf.putShort((v.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
                    audio.queueInputBuffer(i, 0, pcm.size * 2, ptsUs, 0)
                    audioFrames += 1024
                    drain(audio, false, false)
                }
                if (eos) {
                    var i: Int
                    do { i = audio.dequeueInputBuffer(10_000); if (i < 0) drain(audio, false, false) } while (i < 0)
                    audio.queueInputBuffer(i, 0, 0, audioFrames * 1_000_000 / AudioMixer.RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
            }

            val frames = max(1, ceil(totalUs * fps / 1e6).toInt())
            Thermal.init(context)
            for (n in 0 until frames) {
                val ptsUs = n * 1_000_000L / fps
                c.render(from + ptsUs, settings.burnCaptions)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                c.present(0, 0, width, height)
                e.setPresentationTime(surf, ptsUs * 1000)
                e.swap(surf)
                drain(video, true, false)
                feedAudio(min(totalUs, (n + 1) * 1_000_000L / fps), false)
                // A hot phone gets breathing room between frames instead of a thermal shutdown.
                val pause = Thermal.exportPauseMs()
                if (pause > 0) Thread.sleep(pause)
                if (!onProgress((n + 1).toFloat() / frames)) {
                    cancelled = true
                    break
                }
            }
            if (!cancelled) {
                video.signalEndOfInputStream()
                feedAudio(totalUs, true)
                while (!videoDone) drain(video, true, true)
                while (!audioDone) drain(audio, false, true)
                e.releaseSurface(surf)
            }
        } catch (t: Throwable) {
            Log.e("Exporter", "export failed", t)
            cleanup(video, audio, muxer, egl, comp, mixer, started = false)
            output.delete()
            return ExportResult(false, null, null, t.message ?: t.toString())
        }
        cleanup(video, audio, muxer, egl, comp, mixer, started = !cancelled)
        if (cancelled) {
            output.delete()
            return ExportResult(false, null, null, cancelled = true)
        }
        var srt: File? = null
        if (settings.writeSrt && project.captions.isNotEmpty()) {
            srt = File(output.parentFile, output.nameWithoutExtension + ".srt")
            srt.writeText(Captions.toSrt(Captions.range(project.captions, from, to)))
        }
        return ExportResult(true, output, srt)
    }

    private fun cleanup(video: MediaCodec?, audio: MediaCodec?, muxer: MediaMuxer?, egl: EglCore?, comp: Compositor?, mixer: AudioMixer, started: Boolean) {
        try { comp?.release() } catch (_: Throwable) {}
        try { egl?.release() } catch (_: Throwable) {}
        for (c in listOf(video, audio)) {
            try { c?.stop() } catch (_: Throwable) {}
            try { c?.release() } catch (_: Throwable) {}
        }
        try { if (started) muxer?.stop() } catch (t: Throwable) { Log.w("Exporter", "muxer stop: $t") }
        try { muxer?.release() } catch (_: Throwable) {}
        try { mixer.close() } catch (_: Throwable) {}
    }

    companion object {
        private fun encoders(mime: String) = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, true) } }

        private fun supportsProfile(mime: String, profile: Int) = encoders(mime).any { info ->
            info.getCapabilitiesForType(mime).profileLevels.any { it.profile == profile }
        }

        /**
         * Whether the device can make 10-bit HDR (HLG) video from GL: an HEVC encoder with HDR editing
         * (Android 13+), which takes 10-bit RGBA from a surface, and the Main10 profile.
         */
        fun supportsHdr(): Boolean {
            if (android.os.Build.VERSION.SDK_INT < 33) return false
            val mime = MediaFormat.MIMETYPE_VIDEO_HEVC
            return encoders(mime).any { info ->
                val caps = info.getCapabilitiesForType(mime)
                caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_HdrEditing) &&
                    caps.profileLevels.any { it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 }
            }
        }

        /** Whether a project has HDR video worth exporting as HDR. */
        fun projectHasHdr(project: Project): Boolean =
            project.tracks.any { t -> t.clips.any { c -> c.kind == com.videotbd.core.ClipKind.VIDEO && project.mediaById(c.mediaId)?.hdr?.isNotEmpty() == true } }

        /** Whether the device can encode HEVC. */
        fun supportsHevc(): Boolean = encoders(MediaFormat.MIMETYPE_VIDEO_HEVC).isNotEmpty()

        /** The largest export resolution (short side) the encoder takes. */
        fun maxResolution(hevc: Boolean): Int {
            val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            val caps = encoders(mime).mapNotNull { it.getCapabilitiesForType(mime).videoCapabilities }
            return when {
                caps.any { it.isSizeSupported(3840, 2160) || it.isSizeSupported(2160, 3840) } -> 2160
                caps.any { it.isSizeSupported(2560, 1440) || it.isSizeSupported(1440, 2560) } -> 1440
                else -> 1080
            }
        }
    }
}
