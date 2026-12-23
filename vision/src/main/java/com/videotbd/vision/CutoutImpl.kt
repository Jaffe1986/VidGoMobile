package com.videotbd.vision

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Person segmentation with MediaPipe ImageSegmenter: GPU delegate when it works, else CPU. [model] is an asset
 * path (the bundled models) or an absolute file path (a downloaded one).
 */
internal class PersonSegmenter(context: Context, model: String = MODEL_SELFIE) : AutoCloseable {
    private val segmenter: ImageSegmenter
    val gpu: Boolean
    private val multi: Boolean

    init {
        var s: ImageSegmenter? = null
        var onGpu = false
        for (delegate in listOf(Delegate.GPU, Delegate.CPU)) {
            try {
                val opts = ImageSegmenter.ImageSegmenterOptions.builder()
                    .setBaseOptions(baseOptions(context, model, delegate))
                    .setRunningMode(RunningMode.IMAGE)
                    .setOutputConfidenceMasks(true)
                    .setOutputCategoryMask(false)
                    .build()
                val cand = ImageSegmenter.createFromOptions(context, opts)
                // A GPU delegate can fail at the first inference: warm it up here.
                val probe = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                cand.segment(BitmapImageBuilder(probe).build()).confidenceMasks().ifPresent { l -> l.forEach { it.close() } }
                s = cand
                onGpu = delegate == Delegate.GPU
                break
            } catch (t: Throwable) {
                Log.w(TAG, "segmenter on $delegate unavailable: $t")
            }
        }
        segmenter = s ?: error("no segmenter available")
        gpu = onGpu
        // The multiclass model gives background, hair, body skin, face skin, clothes and others; the selfie model
        // one sigmoid channel for the person.
        multi = model.endsWith(MULTICLASS_FILE)
    }

    /** Person probability (0..1) for each pixel of [bitmap] into [out] (bitmap width x height). */
    fun segment(bitmap: Bitmap, out: FloatArray) {
        val result = segmenter.segment(BitmapImageBuilder(bitmap).build())
        val masks = result.confidenceMasks().orElse(null) ?: error("no confidence masks")
        try {
            val n = bitmap.width * bitmap.height
            if (multi || masks.size > 1) {
                val bg: FloatBuffer = ByteBufferExtractor.extract(masks[0]).order(ByteOrder.nativeOrder()).asFloatBuffer()
                for (i in 0 until n) out[i] = 1f - bg.get(i)
            } else {
                val fg: FloatBuffer = ByteBufferExtractor.extract(masks[0]).order(ByteOrder.nativeOrder()).asFloatBuffer()
                fg.get(out, 0, n)
            }
        } finally {
            masks.forEach { it.close() }
        }
    }

    override fun close() = segmenter.close()

    companion object {
        const val TAG = "VisionCutout"

        /** Base options; on GPU the compiled kernels and serialized model are cached so later runs start fast. */
        fun baseOptions(context: Context, model: String, delegate: Delegate): BaseOptions {
            val b = BaseOptions.builder().setDelegate(delegate)
            if (model.startsWith("/")) b.setModelAssetBuffer(ModelStore.map(File(model))) else b.setModelAssetPath(model)
            if (delegate == Delegate.GPU) {
                val dir = File(context.cacheDir, "mediapipe_gpu").also { it.mkdirs() }
                val token = model.substringAfterLast('/').substringBeforeLast('.')
                b.setDelegateOptions(BaseOptions.DelegateOptions.GpuOptions.builder()
                    .setCachedKernelPath(dir.path).setSerializedModelDir(dir.path).setModelToken(token).build())
            }
            return b.build()
        }
        /** The multiclass model's file name (downloaded on first use, see ModelStore). */
        const val MULTICLASS_FILE = "selfie_multiclass_256x256.tflite"
        /** Bundled: the offline fallback. */
        const val MODEL_SELFIE = "vision/selfie_segmenter.tflite"
    }
}

/**
 * Mask cache file: header, deflated 8-bit frames, then an index.
 *   int magic 'VTCM', int version, int width, int height, int count, long indexOffset
 *   frames ... (each deflated width*height bytes)
 *   index: long pts[count], long offset[count + 1]
 */
internal object MaskFile {
    const val MAGIC = 0x5654434D // VTCM
    const val VERSION = 1
    const val HEADER = 28

    fun dir(context: Context) = File(context.filesDir, "cutout")
    fun file(context: Context, key: String) = File(dir(context), VisionUtil.checkKey(key))

    class Writer(private val tmp: File, val width: Int, val height: Int) : AutoCloseable {
        private val raf = RandomAccessFile(tmp, "rw").also { it.setLength(0); it.write(ByteArray(HEADER)) }
        private val pts = ArrayList<Long>()
        private val offsets = ArrayList<Long>()
        private val deflater = Deflater(4)
        private val out = ByteArray(width * height + 1024)

        fun add(ptsUs: Long, alpha: ByteArray) {
            deflater.reset()
            deflater.setInput(alpha, 0, width * height)
            deflater.finish()
            offsets.add(raf.filePointer)
            pts.add(ptsUs)
            while (!deflater.finished()) {
                val n = deflater.deflate(out)
                raf.write(out, 0, n)
            }
        }

        val count get() = pts.size

        fun finish(dst: File) {
            val indexOffset = raf.filePointer
            offsets.add(indexOffset)
            val bb = ByteBuffer.allocate(8 * (pts.size + offsets.size)).order(ByteOrder.LITTLE_ENDIAN)
            pts.forEach { bb.putLong(it) }
            offsets.forEach { bb.putLong(it) }
            raf.write(bb.array())
            val h = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
            h.putInt(MAGIC).putInt(VERSION).putInt(width).putInt(height).putInt(pts.size).putLong(indexOffset)
            raf.seek(0)
            raf.write(h.array())
            raf.fd.sync()
            raf.close()
            deflater.end()
            VisionUtil.atomicReplace(tmp, dst)
        }

        override fun close() {
            try { raf.close() } catch (_: Exception) {}
            deflater.end()
        }
    }
}

internal object CutoutImpl {
    /** Analysis rate for video. */
    const val FPS = 15.0
    const val VIDEO_LONG_SIDE = 256
    const val IMAGE_LONG_SIDE = 512
    /** Bump when the analysis changes, so old caches are redone. */
    const val VERSION = 1

    /** Pins the model (tests): an asset path or an absolute file path; null = the best one available. */
    @Volatile var model: String? = null

    /** The key of masks made with the better (multiclass) model. */
    fun key(media: MediaItem) = VisionUtil.mediaKey("cut", VERSION, media)
    /** The key of masks made with the bundled fallback model: a different key, so the editor swaps to the better masks when they are made. */
    fun lowKey(media: MediaItem) = VisionUtil.mediaKey(LOW_PREFIX, VERSION, media)
    const val LOW_PREFIX = "cutl"

    fun isLowQuality(key: String) = key.startsWith(LOW_PREFIX + "_")

    /**
     * The model to segment with and whether it is the fallback: the downloaded multiclass model, else the
     * bundled selfie model (and the multiclass download starts in the background when online).
     */
    fun chooseModel(context: Context): Pair<String, Boolean> {
        model?.let { return it to !it.endsWith(PersonSegmenter.MULTICLASS_FILE) }
        val better = ModelStore.SEGMENTER_MULTICLASS
        if (ModelStore.isDownloaded(context, better)) return ModelStore.file(context, better).path to false
        ModelStore.downloadInBackground(context, better)
        return PersonSegmenter.MODEL_SELFIE to true
    }

    /**
     * Masks from the better model when it is downloaded (or they are cached already), else from the bundled
     * model under [lowKey]; analysing again once the better model is there returns the better masks' key.
     */
    suspend fun analyze(context: Context, media: MediaItem, onProgress: (Float) -> Boolean): String = withContext(Dispatchers.Default) {
        val best = key(media)
        if (model == null && MaskFile.file(context, best).exists()) return@withContext best
        val (modelPath, fallback) = chooseModel(context)
        val key = if (fallback) lowKey(media) else best
        val dst = MaskFile.file(context, key)
        if (dst.exists()) return@withContext key
        VisionUtil.lockFor(dst.path).withLock {
            if (dst.exists()) return@withLock
            dst.parentFile!!.mkdirs()
            val progress = Progress(coroutineContext, onProgress)
            progress.report(0f, true)
            val tmp = File(dst.path + ".tmp")
            val t0 = System.nanoTime()
            PersonSegmenter(context, modelPath).use { seg ->
                Log.i(PersonSegmenter.TAG, "segmenting ${media.uri} with ${modelPath.substringAfterLast('/')} on ${if (seg.gpu) "GPU" else "CPU"} (setup ${(System.nanoTime() - t0) / 1_000_000} ms)")
                if (media.kind == MediaKind.IMAGE) analyzeImage(context, media, seg, tmp, dst)
                else analyzeVideo(context, media, seg, tmp, dst, progress)
            }
            progress.report(1f, true)
        }
        key
    }

    private fun analyzeImage(context: Context, media: MediaItem, seg: PersonSegmenter, tmp: File, dst: File) {
        val bmp = MediaSource.loadImageUpright(context, media.uri, media.rotation) { w, h -> MediaSource.fitLong(w, h, IMAGE_LONG_SIDE) }
        val prob = FloatArray(bmp.width * bmp.height)
        seg.segment(bmp, prob)
        val alpha = ByteArray(prob.size) { (prob[it].coerceIn(0f, 1f) * 255f).roundToInt().toByte() }
        MaskFile.Writer(tmp, bmp.width, bmp.height).use { w ->
            w.add(0, alpha)
            w.finish(dst)
        }
        bmp.recycle()
    }

    private fun analyzeVideo(context: Context, media: MediaItem, seg: PersonSegmenter, tmp: File, dst: File, progress: Progress) {
        VideoFrames(context, media.uri, media.rotation).use { vf ->
            val duration = maxOf(vf.durationUs, media.durationUs, 1L)
            val (uw, uh) = vf.uprightSize
            val (mw, mh) = MediaSource.fitLong(uw, uh, VIDEO_LONG_SIDE)
            val interval = (1_000_000 / FPS).toLong()
            val tol = (500_000 / maxOf(vf.frameRate, 1f)).toLong() + 1
            var next = 0L
            var writer: MaskFile.Writer? = null
            var bitmap: Bitmap? = null
            var prob = FloatArray(0)
            var smooth = FloatArray(0)
            var alpha = ByteArray(0)
            var first = true
            try {
                var segNs = 0L
                var postNs = 0L
                val start = System.nanoTime()
                vf.decodeAsync(0, Long.MAX_VALUE / 2, argb = true, grey = false, size = { _, _ -> mw to mh }, progress = progress,
                    want = { pts ->
                        val take = pts + tol >= next
                        if (take) while (next <= pts + tol) next += interval
                        take
                    },
                    onFrame = { pts, fb ->
                        val bmp = bitmap?.takeIf { it.width == fb.width && it.height == fb.height }
                            ?: Bitmap.createBitmap(fb.width, fb.height, Bitmap.Config.ARGB_8888).also { bitmap = it }
                        bmp.setPixels(fb.argb!!, 0, fb.width, 0, 0, fb.width, fb.height)
                        val n = fb.width * fb.height
                        val w = writer ?: MaskFile.Writer(tmp, fb.width, fb.height).also {
                            writer = it
                            prob = FloatArray(n); smooth = FloatArray(n); alpha = ByteArray(n)
                        }
                        val t0 = System.nanoTime()
                        seg.segment(bmp, prob)
                        val t1 = System.nanoTime()
                        segNs += t1 - t0
                        // Temporal smoothing against flicker: an exponential average whose weight follows the change,
                        // so real motion passes through and small wobbles are damped.
                        for (i in 0 until n) {
                            val p = prob[i]
                            val s = if (first) p else {
                                val d = abs(p - smooth[i])
                                val a = 0.35f + 0.65f * minOf(1f, d * 2.5f)
                                smooth[i] + a * (p - smooth[i])
                            }
                            smooth[i] = s
                            alpha[i] = (s.coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
                        }
                        first = false
                        w.add(pts, alpha)
                        postNs += System.nanoTime() - t1
                        progress.report(pts.toFloat() / duration)
                        true
                    })
                val w = writer ?: error("no frames decoded from ${media.uri}")
                Log.i(PersonSegmenter.TAG, "cutout: ${w.count} masks in %d ms (convert %d ms, segment %d ms, smooth+write %d ms)".format(
                    (System.nanoTime() - start) / 1_000_000, vf.convertNs / 1_000_000, segNs / 1_000_000, postNs / 1_000_000))
                w.finish(dst)
                writer = null
            } finally {
                writer?.close()
                tmp.delete()
                bitmap?.recycle()
            }
        }
    }
}

/** Memory-mapped mask cache: inflates one frame per call (cached while the frame does not change). */
internal class MaskReader(file: File) : AutoCloseable {
    private val raf = RandomAccessFile(file, "r")
    private val map: MappedByteBuffer = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
    val width: Int
    val height: Int
    val pts: LongArray
    private val offsets: LongArray
    private val inflater = Inflater()
    private val out: ByteBuffer
    private val outArray: ByteArray
    private var scratch = ByteArray(0)
    private var current = -1

    init {
        map.order(ByteOrder.LITTLE_ENDIAN)
        require(map.getInt(0) == MaskFile.MAGIC && map.getInt(4) == MaskFile.VERSION) { "not a mask cache: $file" }
        width = map.getInt(8)
        height = map.getInt(12)
        val count = map.getInt(16)
        val indexOffset = map.getLong(20)
        pts = LongArray(count) { map.getLong((indexOffset + 8L * it).toInt()) }
        offsets = LongArray(count + 1) { map.getLong((indexOffset + 8L * count + 8L * it).toInt()) }
        outArray = ByteArray(width * height)
        out = ByteBuffer.allocateDirect(width * height)
    }

    fun indexAt(sourceUs: Long): Int {
        if (pts.size <= 1) return 0
        var lo = 0
        var hi = pts.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (pts[mid] < sourceUs) lo = mid + 1 else hi = mid
        }
        // lo is the first frame at or after the time: take the nearer of it and the one before.
        return if (lo > 0 && sourceUs - pts[lo - 1] <= pts[lo] - sourceUs) lo - 1 else lo
    }

    @Synchronized
    fun maskAt(sourceUs: Long): ByteBuffer? {
        if (pts.isEmpty()) return null
        val i = indexAt(sourceUs)
        if (i != current) {
            val start = offsets[i].toInt()
            val len = (offsets[i + 1] - offsets[i]).toInt()
            if (scratch.size < len) scratch = ByteArray(len)
            val src = map.duplicate()
            src.position(start)
            src.get(scratch, 0, len)
            inflater.reset()
            inflater.setInput(scratch, 0, len)
            var n = 0
            while (n < outArray.size && !inflater.finished()) {
                val r = inflater.inflate(outArray, n, outArray.size - n)
                if (r == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                n += r
            }
            out.clear()
            out.put(outArray)
            current = i
        }
        out.position(0)
        out.limit(width * height)
        return out
    }

    override fun close() {
        inflater.end()
        raf.close()
    }
}
