package com.videotbd.vision

import android.content.Context
import com.videotbd.core.MediaItem
import com.videotbd.core.Project
import java.io.File
import java.nio.ByteBuffer

/**
 * API CONTRACT (owned by the vision agent; the engine and UI build against these signatures).
 * Suspend functions work on background dispatchers; [onProgress] gets 0..1 and returns false to cancel
 * (then a CancellationException).
 *
 * Implementations: CutoutImpl.kt (MediaPipe selfie multiclass segmentation, 15 fps, 256 px masks),
 * StabilizeImpl.kt (OpenCV LK + RANSAC trajectory, Gaussian path smoothing), ReframeImpl.kt (MediaPipe face /
 * object / saliency tracking to transform keyframes), TtsImpl.kt (system TextToSpeech + sherpa-onnx Piper voices).
 */

/** Background removal: person segmentation of a whole video (or image), cached as low-res alpha masks. */
object Cutout {
    /** Analyses [media] and returns the cache key to store in Clip.cutout.maskCacheKey. Cached: a second call returns at once. */
    suspend fun analyze(context: Context, media: MediaItem, onProgress: (Float) -> Boolean): String = CutoutImpl.analyze(context, media, onProgress)
    fun isReady(context: Context, key: String): Boolean = key.isNotEmpty() && runCatching { MaskFile.file(context, key).exists() }.getOrDefault(false)
    /** The key [analyze] would return for [media] (whether or not it is analysed yet). */
    fun keyFor(media: MediaItem): String = CutoutImpl.key(media)
}

/** Reads cached cutout masks; used by the compositor on its GL thread (no GL calls inside). */
class CutoutReader(context: Context, key: String) : AutoCloseable {
    private val reader = MaskReader(MaskFile.file(context, key))
    /** Mask size (upright, as the media is displayed). */
    val width: Int get() = reader.width
    val height: Int get() = reader.height
    /** Number of mask frames (1 for an image). */
    val frameCount: Int get() = reader.pts.size
    /** Alpha (one byte per pixel, 255 = keep, rows top first) of the mask nearest [sourceUs]; null if missing. The buffer may be reused by the next call. */
    fun maskAt(sourceUs: Long): ByteBuffer? = reader.maskAt(sourceUs)
    override fun close(): Unit = reader.close()
}

/** Stabilization: tracks the camera motion of a video and smooths it. */
object Stabilizer {
    suspend fun analyze(context: Context, media: MediaItem, onProgress: (Float) -> Boolean): String = StabilizeImpl.analyze(context, media, onProgress)
    fun isReady(context: Context, key: String): Boolean = key.isNotEmpty() && runCatching { StabilizeImpl.file(context, key).exists() }.getOrDefault(false)
    /** The key [analyze] would return for [media] (whether or not it is analysed yet). */
    fun keyFor(media: MediaItem): String = StabilizeImpl.key(media)
}

class StabilizeReader(context: Context, key: String) : AutoCloseable {
    private val smoother = StabilizeSmoother(Trajectory.read(StabilizeImpl.file(context, key)))
    /**
     * Correction to apply to the displayed frame at [sourceUs] for [strength] 0..1: x and y shift as fractions
     * of the frame width and height, rotation in radians, and the zoom (>= 1) that hides the moving edges.
     *
     * Convention (y down, uv 0..1 over the upright frame): content at q is shown at
     * p = 0.5 + zoom * R(rot) * (q - 0.5) + (dx, dy), with the rotation rigid in pixels (clockwise positive).
     * The smoothing is computed once per strength (in 0.01 steps) and cached for the last strength.
     */
    fun correctionAt(sourceUs: Long, strength: Float): FloatArray = smoother.correctionAt(sourceUs, strength)
    override fun close(): Unit = Unit
}

/** Auto-reframe: keeps the subject (faces, else the most salient object) in frame for the project's canvas aspect. */
object AutoReframe {
    /** Returns the project with position/scale keyframes on the clip's transform. */
    suspend fun reframe(context: Context, project: Project, clipId: String, onProgress: (Float) -> Boolean): Project =
        ReframeImpl.reframe(context, project, clipId, onProgress)
}

/** Text-to-speech, on the device. */
object Tts {
    /** [id] is "sys:<engine voice name>" or "piper:<model>"; [language] is BCP-47; [sizeBytes] is the download size. */
    data class Voice(val id: String, val name: String, val language: String, val neural: Boolean, val sizeBytes: Long, val installed: Boolean)

    suspend fun voices(context: Context): List<Voice> = TtsImpl.voices(context)
    /** Downloads a neural voice (no-op for system voices). */
    suspend fun download(context: Context, voice: Voice, onProgress: (Float) -> Boolean): Unit = TtsImpl.download(context, voice, onProgress)
    /** Speaks [text] into a WAV file in the app's files (for an AUDIO clip). [speed] 0.5..2. */
    suspend fun synthesize(context: Context, text: String, voice: Voice, speed: Float = 1f): File = TtsImpl.synthesize(context, text, voice, speed)
}
