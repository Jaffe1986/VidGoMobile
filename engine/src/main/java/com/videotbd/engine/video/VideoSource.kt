package com.videotbd.engine.video

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.view.Surface
import com.videotbd.core.MediaItem
import com.videotbd.engine.gl.Gl

/**
 * Decodes one video file into an OES texture, frame-accurately. Call [frameAt] on the GL thread with
 * source times. Sequential times decode forward; a jump back or far ahead seeks to the previous sync frame
 * and decodes forward. Frames earlier than the target are dropped and a frame later than it is held for
 * the next call, so the texture always shows the frame at the target time.
 */
class VideoSource(
    context: Context,
    override val media: MediaItem,
    frameHandler: Handler,
    /** Ask the decoder to tone-map HDR to SDR (preview and SDR export). False keeps the HDR signal (HDR export). */
    toneMapHdr: Boolean = true,
) : VideoFrames {
    val texture: Int = Gl.textureOes()
    val texMatrix = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    /** True when the decoder tone-maps HDR itself; otherwise the shader does. */
    override var decoderToneMaps = false
        private set
    override var currentPtsUs = -1L
        private set

    private val lock = Object()
    private var frameAvailable = false
    private val surfaceTexture = SurfaceTexture(texture).apply {
        setOnFrameAvailableListener({ synchronized(lock) { frameAvailable = true; lock.notifyAll() } }, frameHandler)
    }
    private val surface = Surface(surfaceTexture)
    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var inputDone = false
    private var outputDone = false
    private var pendingIndex = -1
    private var pendingPts = 0L
    private val frameUs: Long = if (media.frameRate > 1) (1_000_000 / media.frameRate).toLong() else 33_333

    init {
        extractor.setDataSource(context, Uri.parse(media.uri), null)
        val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        if (toneMapHdr && media.hdr.isNotEmpty() && Build.VERSION.SDK_INT >= 31) {
            // Ask the decoder for SDR output (tone-mapped by the device, as the camera app's own player does).
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        // Phones store portrait video landscape with a rotation flag. Given the flag, the decoder rotates the
        // frames itself (the SurfaceTexture matrix then includes it), and the compositor would rotate them again.
        // The compositor does the rotation, so the decoder must not.
        format.setInteger(MediaFormat.KEY_ROTATION, 0)
        codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, surface, null, 0)
        codec.start()
    }

    private fun feedInput() {
        while (!inputDone) {
            val i = codec.dequeueInputBuffer(0)
            if (i < 0) return
            val buf = codec.getInputBuffer(i)!!
            val n = extractor.readSampleData(buf, 0)
            if (n < 0) {
                codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputDone = true
            } else {
                codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                extractor.advance()
            }
        }
    }

    /** Dequeues the next decoded frame into pendingIndex/pendingPts. False if none is ready yet. */
    private fun nextOutput(timeoutUs: Long): Boolean {
        while (true) {
            val i = codec.dequeueOutputBuffer(info, timeoutUs)
            when {
                i == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val f = codec.outputFormat
                    decoderToneMaps = media.hdr.isNotEmpty() && f.containsKey(MediaFormat.KEY_COLOR_TRANSFER) &&
                        f.getInteger(MediaFormat.KEY_COLOR_TRANSFER) == MediaFormat.COLOR_TRANSFER_SDR_VIDEO
                }
                i >= 0 -> {
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    if (info.size == 0 && outputDone) {
                        codec.releaseOutputBuffer(i, false)
                        return false
                    }
                    pendingIndex = i
                    pendingPts = info.presentationTimeUs
                    return true
                }
            }
        }
    }

    private fun seek(targetUs: Long) {
        if (pendingIndex >= 0) {
            codec.releaseOutputBuffer(pendingIndex, false)
            pendingIndex = -1
        }
        extractor.seekTo(targetUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        codec.flush()
        inputDone = false
        outputDone = false
    }

    /** Makes the texture show the frame at [targetUs] (source time). Returns true if the texture changed. */
    override fun frameAt(targetUs: Long): Boolean {
        val tol = frameUs / 2
        val target = targetUs.coerceIn(0, maxOf(0, media.durationUs - 1))
        if (currentPtsUs >= 0 && (target < currentPtsUs - tol || target > currentPtsUs + 1_500_000)) seek(target)
        else if (currentPtsUs < 0 && pendingIndex < 0 && target > 0) seek(target)
        var waits = 0
        while (true) {
            if (pendingIndex < 0) {
                feedInput()
                if (!nextOutput(4_000)) {
                    if (outputDone || ++waits > 250) return false // end of stream (keep the last frame) or stalled
                    continue
                }
            }
            if (pendingPts < target - tol && !outputDone) {
                codec.releaseOutputBuffer(pendingIndex, false)
                pendingIndex = -1
                continue
            }
            if (pendingPts > target + tol && currentPtsUs >= 0) return false // a later frame: keep it for later
            codec.releaseOutputBuffer(pendingIndex, true)
            pendingIndex = -1
            awaitFrame()
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(texMatrix)
            currentPtsUs = pendingPts
            return true
        }
    }

    private fun awaitFrame() {
        synchronized(lock) {
            val until = System.nanoTime() + 500_000_000
            while (!frameAvailable) {
                val left = (until - System.nanoTime()) / 1_000_000
                if (left <= 0) break
                lock.wait(left)
            }
            frameAvailable = false
        }
    }

    override fun release() {
        try { codec.stop() } catch (_: Exception) {}
        codec.release()
        extractor.release()
        surface.release()
        surfaceTexture.release()
        Gl.deleteTexture(texture)
    }
}
