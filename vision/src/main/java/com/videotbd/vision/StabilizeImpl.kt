package com.videotbd.vision

import android.content.Context
import com.videotbd.core.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.opencv.android.OpenCVLoader
import org.opencv.calib3d.Calib3d
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.core.TermCriteria
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.FileInputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Raw camera trajectory: for each analysed frame, the accumulated content motion since the first frame
 * (x, y in fractions of the upright frame width and height, angle in radians, clockwise on screen).
 * File: int magic 'VTST', int version, int width, int height, int count, then long pts[], float x[], y[], a[].
 */
internal class Trajectory(val width: Int, val height: Int, val pts: LongArray, val x: FloatArray, val y: FloatArray, val a: FloatArray) {
    fun write(file: File) {
        DataOutputStream(BufferedOutputStream(FileOutputStream(file))).use { o ->
            o.writeInt(MAGIC); o.writeInt(VERSION); o.writeInt(width); o.writeInt(height); o.writeInt(pts.size)
            pts.forEach { o.writeLong(it) }
            x.forEach { o.writeFloat(it) }
            y.forEach { o.writeFloat(it) }
            a.forEach { o.writeFloat(it) }
        }
    }

    companion object {
        const val MAGIC = 0x56545354 // VTST
        const val VERSION = 1

        fun read(file: File): Trajectory = DataInputStream(BufferedInputStream(FileInputStream(file), 1 shl 16)).use { i ->
            require(i.readInt() == MAGIC && i.readInt() == VERSION) { "not a stabilization track: $file" }
            val w = i.readInt()
            val h = i.readInt()
            val n = i.readInt()
            val pts = LongArray(n) { i.readLong() }
            val x = FloatArray(n) { i.readFloat() }
            val y = FloatArray(n) { i.readFloat() }
            val a = FloatArray(n) { i.readFloat() }
            Trajectory(w, h, pts, x, y, a)
        }
    }
}

internal object StabilizeImpl {
    const val TAG = "VisionStabilize"
    const val VERSION = 1
    const val SHORT_SIDE = 360
    /** Frames closer than this are skipped (high-speed video). */
    const val MAX_FPS = 60.0

    fun key(media: MediaItem) = VisionUtil.mediaKey("stab", VERSION, media)
    fun dir(context: Context) = File(context.filesDir, "stabilize")
    fun file(context: Context, key: String) = File(dir(context), VisionUtil.checkKey(key))

    private var cvReady = false
    @Synchronized fun initOpenCv() {
        if (cvReady) return
        cvReady = OpenCVLoader.initLocal()
        if (!cvReady) { System.loadLibrary("opencv_java4"); cvReady = true }
    }

    suspend fun analyze(context: Context, media: MediaItem, onProgress: (Float) -> Boolean): String = withContext(Dispatchers.Default) {
        val key = key(media)
        val dst = file(context, key)
        if (dst.exists()) return@withContext key
        VisionUtil.lockFor(dst.path).withLock {
            if (dst.exists()) return@withLock
            dst.parentFile!!.mkdirs()
            initOpenCv()
            val progress = Progress(coroutineContext, onProgress)
            progress.report(0f, true)
            val traj = track(context, media, progress)
            val tmp = File(dst.path + ".tmp")
            traj.write(tmp)
            VisionUtil.atomicReplace(tmp, dst)
            progress.report(1f, true)
        }
        key
    }

    private fun track(context: Context, media: MediaItem, progress: Progress): Trajectory {
        val pts = ArrayList<Long>()
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        val angs = ArrayList<Float>()
        var fw = 0
        var fh = 0
        VideoFrames(context, media.uri, media.rotation).use { vf ->
            val duration = maxOf(vf.durationUs, media.durationUs, 1L)
            val (uw, uh) = vf.uprightSize
            val (w, h) = MediaSource.fitShort(uw, uh, SHORT_SIDE)
            fw = w; fh = h
            val minGap = (1_000_000 / MAX_FPS).toLong() - 2_000
            var lastPts = Long.MIN_VALUE / 2
            val prev = Mat(h, w, CvType.CV_8UC1)
            val cur = Mat(h, w, CvType.CV_8UC1)
            val motion = MotionEstimator(w, h)
            var x = 0.0
            var y = 0.0
            var ang = 0.0
            var have = false
            try {
                var cvNs = 0L
                val start = System.nanoTime()
                vf.decodeAsync(0, Long.MAX_VALUE / 2, argb = false, grey = true, size = { _, _ -> w to h }, progress = progress,
                    want = { p -> (p - lastPts >= minGap).also { if (it) lastPts = p } },
                    onFrame = { p, fb ->
                        val t0 = System.nanoTime()
                        cur.put(0, 0, fb.grey!!)
                        if (have) {
                            val m = motion.estimate(prev, cur)
                            x += m[0]; y += m[1]; ang += m[2]
                        }
                        cur.copyTo(prev)
                        have = true
                        pts.add(p); xs.add(x.toFloat()); ys.add(y.toFloat()); angs.add(ang.toFloat())
                        cvNs += System.nanoTime() - t0
                        progress.report(p.toFloat() / duration)
                        true
                    })
                android.util.Log.i(TAG, "stabilize: ${pts.size} frames ${w}x$h in %d ms (convert %d ms, motion %d ms)".format(
                    (System.nanoTime() - start) / 1_000_000, vf.convertNs / 1_000_000, cvNs / 1_000_000))
            } finally {
                prev.release(); cur.release(); motion.release()
            }
        }
        require(pts.isNotEmpty()) { "no frames decoded from ${media.uri}" }
        return Trajectory(fw, fh, pts.toLongArray(), xs.toFloatArray(), ys.toFloatArray(), angs.toFloatArray())
    }
}

/** Frame-to-frame similarity motion: good features + pyramidal LK + RANSAC partial affine. */
internal class MotionEstimator(private val w: Int, private val h: Int) {
    private val corners = MatOfPoint()
    private val p0 = MatOfPoint2f()
    private val p1 = MatOfPoint2f()
    private val status = MatOfByte()
    private val err = MatOfFloat()
    private val inliers = Mat()
    private val noMask = Mat()
    private val win = Size(21.0, 21.0)
    private val crit = TermCriteria(TermCriteria.COUNT + TermCriteria.EPS, 30, 0.01)
    private val minDist = max(8.0, min(w, h) / 30.0)

    /** Content motion from [prev] to [cur], about the frame centre: dx, dy (frame fractions), angle (radians). */
    fun estimate(prev: Mat, cur: Mat): DoubleArray {
        Imgproc.goodFeaturesToTrack(prev, corners, 400, 0.01, minDist, noMask, 3, false, 0.04)
        val c = corners.toArray()
        if (c.size < 8) return DoubleArray(3)
        p0.fromArray(*c)
        Video.calcOpticalFlowPyrLK(prev, cur, p0, p1, status, err, win, 3, crit, 0, 1e-4)
        val st = status.toArray()
        val a0 = p0.toArray()
        val a1 = p1.toArray()
        val g0 = ArrayList<Point>(st.size)
        val g1 = ArrayList<Point>(st.size)
        for (i in st.indices) if (st[i].toInt() != 0) { g0.add(a0[i]); g1.add(a1[i]) }
        if (g0.size < 8) return DoubleArray(3)
        val m0 = MatOfPoint2f(*g0.toTypedArray())
        val m1 = MatOfPoint2f(*g1.toTypedArray())
        val m = Calib3d.estimateAffinePartial2D(m0, m1, inliers, Calib3d.RANSAC, 1.5, 2000, 0.995, 10)
        m0.release(); m1.release()
        if (m.empty()) return DoubleArray(3)
        val a = m.get(0, 0)[0]
        val b = m.get(1, 0)[0]
        val tx = m.get(0, 2)[0]
        val ty = m.get(1, 2)[0]
        m.release()
        // Translation about the centre c: p' = A p + t = c + A (p - c) + (A c + t - c).
        val cx = w / 2.0
        val cy = h / 2.0
        val tcx = a * cx - b * cy + tx - cx
        val tcy = b * cx + a * cy + ty - cy
        return doubleArrayOf(tcx / w, tcy / h, atan2(b, a))
    }

    fun release() {
        corners.release(); p0.release(); p1.release(); status.release(); err.release(); inliers.release(); noMask.release()
    }
}

/** Smooths a trajectory for a strength and returns per-frame corrections plus the clip-wide zoom. */
internal class StabilizeSmoother(private val t: Trajectory) {
    private var lastStrength = Float.NaN
    private var cx = FloatArray(0)
    private var cy = FloatArray(0)
    private var ca = FloatArray(0)
    private var zoom = 1f

    /** Gaussian sigma for a strength: 1 means 2 s. */
    fun sigmaFrames(strength: Float): Double {
        val n = t.pts.size
        if (n < 2) return 0.0
        val frameUs = (t.pts[n - 1] - t.pts[0]).toDouble() / (n - 1)
        return strength * 2_000_000.0 / max(frameUs, 1.0)
    }

    @Synchronized
    fun correctionAt(sourceUs: Long, strength: Float): FloatArray {
        val s = (strength.coerceIn(0f, 1f) * 100f).roundToInt() / 100f
        val n = t.pts.size
        if (s <= 0f || n < 2) return floatArrayOf(0f, 0f, 0f, 1f)
        if (s != lastStrength) compute(s)
        val p = t.pts
        if (sourceUs <= p[0]) return floatArrayOf(cx[0], cy[0], ca[0], zoom)
        if (sourceUs >= p[n - 1]) return floatArrayOf(cx[n - 1], cy[n - 1], ca[n - 1], zoom)
        var lo = 0
        var hi = n - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (p[mid] <= sourceUs) lo = mid else hi = mid
        }
        val f = ((sourceUs - p[lo]).toDouble() / (p[hi] - p[lo]).coerceAtLeast(1)).toFloat()
        return floatArrayOf(cx[lo] + (cx[hi] - cx[lo]) * f, cy[lo] + (cy[hi] - cy[lo]) * f, ca[lo] + (ca[hi] - ca[lo]) * f, zoom)
    }

    private fun compute(strength: Float) {
        val sigma = sigmaFrames(strength)
        val sx = gaussian(t.x, sigma)
        val sy = gaussian(t.y, sigma)
        val sa = gaussian(t.a, sigma)
        val n = t.pts.size
        cx = FloatArray(n) { sx[it] - t.x[it] }
        cy = FloatArray(n) { sy[it] - t.y[it] }
        ca = FloatArray(n) { sa[it] - t.a[it] }
        zoom = requiredZoom(cx, cy, ca, t.width.toFloat(), t.height.toFloat())
        lastStrength = strength
    }

    companion object {
        /**
         * Gaussian smoothing. The ends are extended by odd reflection about a line fitted to the first and last
         * sigma frames, which keeps pans straight up to the ends while still averaging out the shake there.
         */
        fun gaussian(v: FloatArray, sigma: Double): FloatArray {
            val n = v.size
            if (sigma < 0.3 || n < 3) return v.copyOf()
            val r = ceil(3 * sigma).toInt()
            val k = DoubleArray(2 * r + 1) { val d = (it - r).toDouble(); exp(-d * d / (2 * sigma * sigma)) }
            val ks = k.sum()
            for (i in k.indices) k[i] /= ks
            val fit = max(2, min(n, sigma.roundToInt() * 2))
            val start = lineAt(v, 0, fit, 0.0)
            val end = lineAt(v, n - fit, n, (n - 1).toDouble())
            fun at(i: Int): Double = when {
                i < 0 -> 2 * start - v[min(n - 1, -i)]
                i >= n -> 2 * end - v[max(0, 2 * (n - 1) - i)]
                else -> v[i].toDouble()
            }
            val out = FloatArray(n)
            for (i in 0 until n) {
                var acc = 0.0
                for (j in -r..r) acc += k[j + r] * at(i + j)
                out[i] = acc.toFloat()
            }
            return out
        }

        /** Least-squares line through v[from until to], evaluated at index [x]. */
        private fun lineAt(v: FloatArray, from: Int, to: Int, x: Double): Double {
            val m = to - from
            if (m < 2) return v[from].toDouble()
            var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
            for (i in from until to) { sx += i; sy += v[i]; sxx += i.toDouble() * i; sxy += i * v[i].toDouble() }
            val den = m * sxx - sx * sx
            if (abs(den) < 1e-9) return sy / m
            val slope = (m * sxy - sx * sy) / den
            val icpt = (sy - slope * sx) / m
            return icpt + slope * x
        }

        /**
         * The smallest zoom (about the centre) for which every corrected frame still covers the whole output, with
         * p = c + zoom R(rot) (q - c) + d in pixels: each output corner must map back inside the source frame.
         */
        fun requiredZoom(dx: FloatArray, dy: FloatArray, da: FloatArray, w: Float, h: Float): Float {
            var z = 1.0
            val hw = w / 2.0
            val hh = h / 2.0
            for (i in dx.indices) {
                val tx = dx[i] * w.toDouble()
                val ty = dy[i] * h.toDouble()
                val c = cos(-da[i].toDouble())
                val s = sin(-da[i].toDouble())
                for (sxs in intArrayOf(-1, 1)) for (sys in intArrayOf(-1, 1)) {
                    val px = sxs * hw - tx
                    val py = sys * hh - ty
                    val qx = c * px - s * py
                    val qy = s * px + c * py
                    z = max(z, max(abs(qx) / hw, abs(qy) / hh))
                }
            }
            return min(z, 4.0).toFloat()
        }
    }
}
