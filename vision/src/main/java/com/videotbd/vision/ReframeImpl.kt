package com.videotbd.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facedetector.FaceDetector
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.videotbd.core.AnimFloat
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.Ease
import com.videotbd.core.Key
import com.videotbd.core.Keyframes
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.Speed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Finds the subject in an upright frame: its centre in frame fractions (0..1), or null. */
internal fun interface SubjectDetector {
    fun detect(frame: Bitmap): FloatArray?
}

/**
 * Faces first (MediaPipe short-range face detector), then objects (EfficientDet-Lite0, downloaded on first use:
 * skipped until it is there, and fetched in the background), then person saliency.
 */
internal class MediaPipeSubjectDetector(context: Context) : SubjectDetector, AutoCloseable {
    private val faces: FaceDetector? = create("faces") { d ->
        FaceDetector.createFromOptions(context, FaceDetector.FaceDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(FACE_MODEL).setDelegate(d).build())
            .setRunningMode(RunningMode.IMAGE).setMinDetectionConfidence(0.5f).build())
    }
    private val objects: ObjectDetector? = objectModel(context)?.let { file ->
        create("objects") { d ->
            ObjectDetector.createFromOptions(context, ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetBuffer(ModelStore.map(file)).setDelegate(d).build())
                .setRunningMode(RunningMode.IMAGE).setScoreThreshold(0.35f).setMaxResults(8).build())
        }
    }
    /** The object detector is in use (false while its model is not downloaded). */
    val hasObjects: Boolean get() = objects != null
    private val segmenter: PersonSegmenter? = try { PersonSegmenter(context, PersonSegmenter.MODEL_SELFIE) } catch (t: Throwable) { null }
    private var prob = FloatArray(0)

    private fun <T> create(what: String, make: (Delegate) -> T): T? {
        for (d in listOf(Delegate.CPU, Delegate.GPU)) {
            try { return make(d) } catch (t: Throwable) { Log.w(TAG, "$what detector on $d unavailable: $t") }
        }
        return null
    }

    override fun detect(frame: Bitmap): FloatArray? {
        val w = frame.width.toFloat()
        val h = frame.height.toFloat()
        val img = BitmapImageBuilder(frame).build()
        faces?.let { fd ->
            var boxes = fd.detect(img).detections().map { it.boundingBox() }
            if (boxes.isEmpty() && max(w, h) > 1.3f * min(w, h)) {
                // The short-range model sees a letterboxed 128 px square: retry on square tiles of a wide frame.
                val side = min(frame.width, frame.height)
                val span = max(frame.width, frame.height) - side
                val found = ArrayList<RectF>()
                for (k in 0..2) {
                    val off = span * k / 2
                    val tx = if (frame.width > frame.height) off else 0
                    val ty = if (frame.width > frame.height) 0 else off
                    val tile = Bitmap.createBitmap(frame, tx, ty, side, side)
                    fd.detect(BitmapImageBuilder(tile).build()).detections().forEach { d ->
                        val b = RectF(d.boundingBox())
                        b.offset(tx.toFloat(), ty.toFloat())
                        if (found.none { RectF.intersects(it, b) }) found.add(b)
                    }
                    tile.recycle()
                }
                boxes = found
            }
            if (boxes.isNotEmpty()) return facesCentre(boxes, w, h)
        }
        objects?.let { od ->
            val dets = od.detect(img).detections()
            var best: RectF? = null
            var bestScore = 0f
            for (d in dets) {
                val c = d.categories().firstOrNull() ?: continue
                val b = d.boundingBox()
                val area = (b.width() * b.height()) / (w * h)
                // People win over objects; big confident boxes over small ones.
                val s = c.score() * sqrt(area.coerceIn(0f, 1f)) * (if (c.categoryName() == "person") 2f else 1f)
                if (s > bestScore) { bestScore = s; best = b }
            }
            best?.let { b ->
                // Aim a little above the middle of a box (the head of a person).
                return floatArrayOf((b.centerX() / w).coerceIn(0f, 1f), ((b.top + b.height() * 0.4f) / h).coerceIn(0f, 1f))
            }
        }
        segmenter?.let { seg ->
            val n = frame.width * frame.height
            if (prob.size != n) prob = FloatArray(n)
            seg.segment(frame, prob)
            var m = 0.0; var sx = 0.0; var sy = 0.0
            for (yy in 0 until frame.height) for (xx in 0 until frame.width) {
                val p = prob[yy * frame.width + xx]
                if (p > 0.5f) { m += p; sx += p * xx; sy += p * yy }
            }
            if (m > n * 0.02) return floatArrayOf(((sx / m + 0.5) / w).toFloat(), ((sy / m + 0.5) / h).toFloat())
        }
        return null
    }

    override fun close() {
        faces?.close(); objects?.close(); segmenter?.close()
    }

    companion object {
        const val TAG = "VisionReframe"
        const val FACE_MODEL = "vision/blaze_face_short_range.tflite"

        /** Tests: pretend the object model is missing (as when offline before its first download). */
        @Volatile var objectsDisabled = false

        /** The downloaded EfficientDet file, or null (then a background download starts when online). */
        fun objectModel(context: Context): java.io.File? {
            if (objectsDisabled) return null
            val m = ModelStore.OBJECT_DETECTOR
            if (ModelStore.isDownloaded(context, m)) return ModelStore.file(context, m)
            ModelStore.downloadInBackground(context, m)
            return null
        }

        /** Centre of the biggest face, or of all faces at least half its size. */
        fun facesCentre(boxes: List<RectF>, w: Float, h: Float): FloatArray {
            val big = boxes.maxOf { it.width() * it.height() }
            val keep = boxes.filter { it.width() * it.height() >= big * 0.5f }
            val l = keep.minOf { it.left }; val r = keep.maxOf { it.right }
            val t = keep.minOf { it.top }; val b = keep.maxOf { it.bottom }
            return floatArrayOf((((l + r) / 2) / w).coerceIn(0f, 1f), (((t + b) / 2) / h).coerceIn(0f, 1f))
        }
    }
}

internal object ReframeImpl {
    /** Detection rate over the clip's timeline. */
    const val SAMPLE_US = 200_000L
    const val SMOOTH_SIGMA_US = 300_000.0
    /** Largest error the reduced keyframes may make, in canvas fractions. */
    const val TOLERANCE = 0.012f
    const val DETECT_LONG_SIDE = 640

    suspend fun reframe(context: Context, project: Project, clipId: String, onProgress: (Float) -> Boolean): Project =
        withContext(Dispatchers.Default) { MediaPipeSubjectDetector(context).use { reframeWith(context, project, clipId, it, onProgress) } }

    suspend fun reframeWith(context: Context, project: Project, clipId: String, detector: SubjectDetector, onProgress: (Float) -> Boolean): Project =
        withContext(Dispatchers.Default) {
            val clip = project.clipById(clipId) ?: throw IllegalArgumentException("no clip $clipId")
            val media = project.mediaById(clip.mediaId) ?: throw IllegalArgumentException("clip $clipId has no media")
            require(clip.kind == ClipKind.VIDEO || clip.kind == ClipKind.IMAGE) { "clip $clipId has no picture to reframe" }
            val progress = Progress(coroutineContext, onProgress)
            progress.report(0f, true)

            val times: LongArray
            val centres: Array<FloatArray?>
            var uw = 0
            var uh = 0
            if (media.kind == MediaKind.IMAGE || clip.kind == ClipKind.IMAGE) {
                val bmp = MediaSource.loadImageUpright(context, media.uri, media.rotation) { w, h -> MediaSource.fitLong(w, h, DETECT_LONG_SIDE) }
                times = longArrayOf(0)
                centres = arrayOf(detector.detect(bmp))
                val swap = media.rotation % 180 != 0
                uw = if (media.width > 0) (if (swap) media.height else media.width) else bmp.width
                uh = if (media.height > 0) (if (swap) media.width else media.height) else bmp.height
                bmp.recycle()
            } else {
                val n = max(1, ceil(clip.durationUs.toDouble() / SAMPLE_US).toInt())
                times = LongArray(n + 1) { min(clip.durationUs, it * SAMPLE_US) }
                val src = LongArray(times.size) { Speed.sourceTimeUs(clip, times[it]) }
                centres = arrayOfNulls(times.size)
                val order = src.indices.sortedBy { src[it] }
                VideoFrames(context, media.uri, media.rotation).use { vf ->
                    val (w, h) = vf.uprightSize
                    uw = w; uh = h
                    val half = (500_000 / maxOf(vf.frameRate, 1f)).toLong() + 1
                    // The clip end lies one frame past the last frame: aim at the last frame there.
                    val lastFrame = maxOf(vf.durationUs, media.durationUs) - 2 * half
                    if (lastFrame > 0) for (i in src.indices) src[i] = min(src[i], lastFrame)
                    val lo = src.min()
                    val hi = src.max()
                    var j = 0
                    var last: FloatArray? = null
                    var decoded = false
                    var bitmap: Bitmap? = null
                    try {
                        vf.decode(max(0, lo - half), hi + half, argb = true, grey = false,
                            size = { a, b -> MediaSource.fitLong(a, b, DETECT_LONG_SIDE) }, progress = progress,
                            want = { pts -> j < order.size && pts + half >= src[order[j]] },
                            onFrame = { pts, fb ->
                                val bmp = bitmap?.takeIf { it.width == fb.width && it.height == fb.height }
                                    ?: Bitmap.createBitmap(fb.width, fb.height, Bitmap.Config.ARGB_8888).also { bitmap = it }
                                bmp.setPixels(fb.argb!!, 0, fb.width, 0, 0, fb.width, fb.height)
                                val c = detector.detect(bmp)
                                last = c
                                decoded = true
                                while (j < order.size && src[order[j]] <= pts + half) { centres[order[j]] = c; j++ }
                                progress.report(j.toFloat() / order.size * 0.95f)
                                j < order.size
                            })
                    } finally {
                        bitmap?.recycle()
                    }
                    // Times past the last frame (the clip end) show the last frame.
                    if (decoded) while (j < order.size) { centres[order[j]] = last; j++ }
                }
            }
            progress.report(0.97f, true)
            val result = applyKeys(project, clip, media, uw, uh, times, centres)
            progress.report(1f, true)
            result
        }

    /** Turns subject centres (upright media fractions, null = not found) at clip times into transform keyframes. */
    fun applyKeys(project: Project, clip: Clip, media: MediaItem, uw: Int, uh: Int, times: LongArray, centres: Array<FloatArray?>): Project {
        val n = times.size
        val u = fill(FloatArray(n) { centres[it]?.get(0) ?: Float.NaN })
        val v = fill(FloatArray(n) { centres[it]?.get(1) ?: Float.NaN })
        val sigma = SMOOTH_SIGMA_US / SAMPLE_US
        val su = smooth(u, sigma)
        val sv = smooth(v, sigma)

        // Displayed (cropped) media size and the cover fit relative to the default contain fit.
        val cr = clip.crop
        val cw = uw * (1f - cr.left - cr.right)
        val ch = uh * (1f - cr.top - cr.bottom)
        val canvasW = project.canvas.width.toFloat()
        val canvasH = project.canvas.height.toFloat()
        val contain = min(canvasW / cw, canvasH / ch)
        val cover = max(canvasW / cw, canvasH / ch)
        val scale = cover / contain
        // Media size on the canvas at that scale, in canvas fractions (one side is 1, the other >= 1).
        val dispW = cw * cover / canvasW
        val dispH = ch * cover / canvasH

        fun place(sub: Float, lo: Float, size: Float, disp: Float, flip: Boolean): Float {
            var f = (sub - lo) / size
            if (flip) f = 1f - f
            val x = 0.5f - (f - 0.5f) * disp
            val half = disp / 2f
            return x.coerceIn(min(1f - half, half), max(1f - half, half))
        }
        val xs = FloatArray(n) { place(su[it], cr.left, 1f - cr.left - cr.right, dispW, clip.flipH) }
        val ys = FloatArray(n) { place(sv[it], cr.top, 1f - cr.top - cr.bottom, dispH, clip.flipV) }

        val t = clip.transform
        val newT = if (n == 1) {
            t.copy(x = AnimFloat(xs[0]), y = AnimFloat(ys[0]), scale = AnimFloat(scale))
        } else {
            val keys = reduceKeys(times, xs, ys)
            t.copy(
                x = AnimFloat(xs[0], keys.map { Key(times[it], xs[it], Ease.SMOOTH) }),
                y = AnimFloat(ys[0], keys.map { Key(times[it], ys[it], Ease.SMOOTH) }),
                scale = AnimFloat(scale),
            )
        }
        val newClip = clip.copy(transform = newT)
        return project.copy(tracks = project.tracks.map { tr ->
            if (tr.clips.none { it.id == clip.id }) tr else tr.copy(clips = tr.clips.map { if (it.id == clip.id) newClip else it })
        })
    }

    /**
     * Keyframe sample indices: starts from every sample and repeatedly drops the key whose removal changes the
     * SMOOTH curve least, while the curve stays within [TOLERANCE] of the path at every sample. Removal costs are
     * evaluated locally (the spline only looks two keys either side) and updated around each removal.
     */
    fun reduceKeys(times: LongArray, xs: FloatArray, ys: FloatArray): List<Int> {
        val n = times.size
        val keys = ArrayList<Int>((0 until n).toList())
        fun valueAt(local: List<Int>, v: FloatArray, t: Long): Float {
            var lo = 0
            while (lo + 1 < local.size && times[local[lo + 1]] <= t) lo++
            if (lo >= local.size - 1) return v[local.last()]
            val a = local[lo]; val b = local[lo + 1]
            val p0 = v[if (lo > 0) local[lo - 1] else a]
            val p3 = v[if (lo + 2 < local.size) local[lo + 2] else b]
            val f = (t - times[a]).toDouble() / (times[b] - times[a])
            return Keyframes.catmullRom(p0.toDouble(), v[a].toDouble(), v[b].toDouble(), p3.toDouble(), f).toFloat()
        }
        /** Largest error near key k if it were removed (Float.MAX_VALUE for the end keys). */
        fun cost(k: Int): Float {
            if (k <= 0 || k >= keys.size - 1) return Float.MAX_VALUE
            val local = ArrayList<Int>(6)
            for (j in max(0, k - 3)..min(keys.size - 1, k + 3)) if (j != k) local.add(keys[j])
            var e = 0f
            for (i in keys[max(0, k - 2)]..keys[min(keys.size - 1, k + 2)]) {
                e = max(e, max(abs(valueAt(local, xs, times[i]) - xs[i]), abs(valueAt(local, ys, times[i]) - ys[i])))
                if (e > TOLERANCE) return e
            }
            return e
        }
        val costs = ArrayList<Float>(n)
        for (k in 0 until n) costs.add(cost(k))
        while (keys.size > 2) {
            var best = -1
            var bestCost = TOLERANCE
            for (k in 1 until keys.size - 1) if (costs[k] <= bestCost) { bestCost = costs[k]; best = k }
            if (best < 0) break
            keys.removeAt(best)
            costs.removeAt(best)
            for (k in max(1, best - 3)..min(keys.size - 2, best + 2)) costs[k] = cost(k)
        }
        // A path that never moves needs just its first key.
        if (keys.size == 2 && abs(xs[keys[0]] - xs[keys[1]]) < 1e-4f && abs(ys[keys[0]] - ys[keys[1]]) < 1e-4f) keys.removeAt(1)
        return keys
    }

    /** Fills NaN gaps by linear interpolation (ends hold); all missing -> the centre. */
    fun fill(a: FloatArray): FloatArray {
        val known = a.indices.filter { !a[it].isNaN() }
        if (known.isEmpty()) return FloatArray(a.size) { 0.5f }
        val out = a.copyOf()
        for (i in a.indices) {
            if (!out[i].isNaN()) continue
            val prev = known.lastOrNull { it < i }
            val next = known.firstOrNull { it > i }
            out[i] = when {
                prev == null -> a[next!!]
                next == null -> a[prev]
                else -> a[prev] + (a[next] - a[prev]) * (i - prev).toFloat() / (next - prev)
            }
        }
        return out
    }

    /**
     * Local quadratic regression with Gaussian weights: removes detection jitter without cutting corners on
     * curved paths or lagging at the ends (a plain moving average would, and the cover zoom magnifies it).
     */
    fun smooth(a: FloatArray, sigma: Double): FloatArray {
        val n = a.size
        if (n < 4 || sigma < 0.3) return a.copyOf()
        val r = ceil(2.5 * sigma).toInt()
        val out = FloatArray(n)
        for (i in 0 until n) {
            // Weighted sums of d^0..d^4 and a*d^0..d^2 for d = k - i.
            var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var s3 = 0.0; var s4 = 0.0
            var t0 = 0.0; var t1 = 0.0; var t2 = 0.0
            for (k in max(0, i - r)..min(n - 1, i + r)) {
                val d = (k - i).toDouble()
                val w = exp(-d * d / (2 * sigma * sigma))
                val d2 = d * d
                s0 += w; s1 += w * d; s2 += w * d2; s3 += w * d2 * d; s4 += w * d2 * d2
                t0 += w * a[k]; t1 += w * d * a[k]; t2 += w * d2 * a[k]
            }
            // Solve [s0 s1 s2; s1 s2 s3; s2 s3 s4] c = t for c0 (Cramer's rule).
            val det = s0 * (s2 * s4 - s3 * s3) - s1 * (s1 * s4 - s3 * s2) + s2 * (s1 * s3 - s2 * s2)
            out[i] = if (abs(det) < 1e-9) (t0 / s0).toFloat() else {
                val d0 = t0 * (s2 * s4 - s3 * s3) - s1 * (t1 * s4 - s3 * t2) + s2 * (t1 * s3 - s2 * t2)
                (d0 / det).toFloat()
            }
        }
        return out
    }
}
