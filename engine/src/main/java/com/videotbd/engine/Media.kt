package com.videotbd.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.engine.audio.PcmDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max

private const val TAG = "Media"

private fun sha1(s: String): String =
    MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

private fun writeAtomically(file: File, bytes: (File) -> Unit) {
    try {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp" + Thread.currentThread().id)
        bytes(tmp)
        if (!tmp.renameTo(file)) tmp.delete()
    } catch (e: Exception) {
        Log.w(TAG, "cache write failed: ${file.name}", e)
    }
}

/** API CONTRACT (owned by the audio-engine agent). Cached timeline thumbnails and waveforms. */
object Thumbnails {
    /** Frames of one thumbnail key are 0.5 s of source time. */
    const val BUCKET_US = 500_000L
    private const val MAX_RETRIEVERS = 4

    private val memory = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 16).coerceAtMost(64L shl 20).toInt(),
    ) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /** At most two thumbnails decode at once (the decoders are shared with playback). */
    private val gate = Semaphore(2)

    private class Holder(val uri: String) {
        val mutex = Mutex()
        var retriever: MediaMetadataRetriever? = null
        var released = false
    }

    private val mapLock = Mutex()
    private val holders = LinkedHashMap<String, Holder>(8, 0.75f, true)

    /** The memory-cache key: uri + 0.5 s bucket + height. */
    fun key(media: MediaItem, sourceUs: Long, heightPx: Int): String {
        val bucket = if (media.kind == MediaKind.IMAGE) 0 else max(0L, sourceUs) / BUCKET_US
        return "${media.uri}|$bucket|$heightPx"
    }

    /** A frame of [media] near [sourceUs], [heightPx] tall (cached in memory and on disk). Images return the picture. */
    suspend fun frame(context: Context, media: MediaItem, sourceUs: Long, heightPx: Int): Bitmap? {
        if (heightPx <= 0 || media.kind == MediaKind.AUDIO) return null
        val key = key(media, sourceUs, heightPx)
        memory.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                memory.get(key)?.let { return@withPermit it }
                val file = File(context.cacheDir, "thumbs/${sha1(key)}.jpg")
                try {
                    val cached = if (file.exists()) BitmapFactory.decodeFile(file.path) else null
                    val bmp = cached ?: when (media.kind) {
                        MediaKind.IMAGE -> image(context, media, heightPx)
                        else -> video(context, media, (max(0L, sourceUs) / BUCKET_US) * BUCKET_US, heightPx)
                    }?.also { b -> writeAtomically(file) { f -> f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) } } }
                    bmp?.also { memory.put(key, it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "thumbnail failed for ${media.uri}", e)
                    null
                }
            }
        }
    }

    private suspend fun <T> withRetriever(context: Context, uri: String, block: (MediaMetadataRetriever) -> T): T? {
        repeat(2) {
            var evicted: Holder? = null
            val h = mapLock.withLock {
                val h = holders.getOrPut(uri) { Holder(uri) }
                if (holders.size > MAX_RETRIEVERS) {
                    val eldest = holders.entries.first()
                    holders.remove(eldest.key)
                    evicted = eldest.value
                }
                h
            }
            evicted?.let { e ->
                e.mutex.withLock {
                    e.released = true
                    e.retriever?.release()
                    e.retriever = null
                }
            }
            val done = h.mutex.withLock {
                if (h.released) return@withLock null
                val r = h.retriever ?: MediaMetadataRetriever().also { r ->
                    try {
                        val u = Uri.parse(uri)
                        if (u.scheme == null || u.scheme == "file") r.setDataSource(u.path ?: uri) else r.setDataSource(context, u)
                    } catch (e: Exception) {
                        r.release()
                        throw e
                    }
                    h.retriever = r
                }
                Result.success(block(r))
            }
            if (done != null) return done.getOrNull()
        }
        return null
    }

    private suspend fun video(context: Context, media: MediaItem, timeUs: Long, heightPx: Int): Bitmap? = withRetriever(context, media.uri) { r ->
        val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: media.width
        val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: media.height
        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: media.rotation
        val durUs = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000
        val sideways = (rot % 180 + 180) % 180 == 90
        val dw = if (sideways) h else w
        val dh = if (sideways) w else h
        val t = if (durUs > 0) timeUs.coerceIn(0, max(0L, durUs - 1)) else timeUs
        val outW = if (dw > 0 && dh > 0) max(1, (heightPx.toLong() * dw / dh).toInt()) else heightPx
        var bmp = (if (dw > 0 && dh > 0) r.getScaledFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, outW, heightPx) else null)
            ?: r.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: return@withRetriever null
        // The platform rotates the frame; if this one didn't, do it here.
        if (sideways && dw != dh && (bmp.width > bmp.height) != (dw > dh)) bmp = transform(bmp, rot, bmp.width, bmp.height)
        if (bmp.height != heightPx) bmp = Bitmap.createScaledBitmap(bmp, max(1, (bmp.width.toLong() * heightPx / bmp.height).toInt()), heightPx, true)
        bmp
    }

    private fun image(context: Context, media: MediaItem, heightPx: Int): Bitmap? {
        val uri = Uri.parse(media.uri)
        val cr = context.contentResolver
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        (cr.openInputStream(uri) ?: return null).use { BitmapFactory.decodeStream(it, null, o) } // bounds only: returns null
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        val rot = try {
            cr.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: media.rotation
        } catch (_: Exception) {
            media.rotation
        }
        val sideways = rot % 180 != 0
        val srcH = if (sideways) o.outWidth else o.outHeight
        var sample = 1
        while (srcH / (sample * 2) >= heightPx) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        return transform(bmp, rot, bmp.width, bmp.height, heightPx)
    }

    /** Rotates by [rot] degrees and scales to [heightPx] tall (after rotation) in one pass. */
    private fun transform(bmp: Bitmap, rot: Int, w: Int, h: Int, heightPx: Int = 0): Bitmap {
        val sideways = rot % 180 != 0
        val outH = if (sideways) w else h
        val s = if (heightPx > 0) heightPx.toFloat() / outH else 1f
        if (rot % 360 == 0 && abs(s - 1f) < 1e-3f) return bmp
        val m = Matrix().apply {
            postRotate(rot.toFloat())
            postScale(s, s)
        }
        return Bitmap.createBitmap(bmp, 0, 0, w, h, m, true)
    }
}

object Waveforms {
    /** One peak per this much source time. */
    const val STEP_US = 10_000L
    private const val MAGIC = 0x57564631 // "WVF1"

    private val memory = LruCache<String, FloatArray>(32)
    private val locks = HashMap<String, Mutex>()
    private val gate = Semaphore(2)

    /** Peak level (0..1) per 10 ms of the media's sound, cached on disk by uri. Empty when it has no sound. */
    suspend fun peaks(context: Context, media: MediaItem): FloatArray {
        if (media.kind == MediaKind.IMAGE) return FloatArray(0)
        val key = sha1(media.uri)
        memory.get(key)?.let { return it }
        val lock = synchronized(locks) { locks.getOrPut(key) { Mutex() } }
        return withContext(Dispatchers.IO) {
            lock.withLock {
                memory.get(key)?.let { return@withLock it }
                val file = File(context.cacheDir, "waves/$key.bin")
                val peaks = load(file) ?: gate.withPermit { compute(context, media.uri) }?.also { save(file, it) }
                peaks?.also { memory.put(key, it) } ?: FloatArray(0)
            }
        }
    }

    /** Decodes the whole file at its own rate (no resampling). Null when it can't be read now (not cached). */
    private suspend fun compute(context: Context, uri: String): FloatArray? {
        val dec = try {
            PcmDecoder(context, uri)
        } catch (e: IllegalArgumentException) {
            return FloatArray(0) // no audio track: cache that
        } catch (e: Exception) {
            Log.w(TAG, "waveform: can't read $uri: ${e.message}")
            return null
        }
        dec.use { d ->
            val window = max(1, (d.sampleRate * STEP_US / 1_000_000L).toInt())
            var out = FloatArray(max(16, (d.durationUs / STEP_US + 2).toInt()))
            var n = 0
            var count = 0
            var peak = 0f
            var chunks = 0
            while (true) {
                val c = d.read() ?: break
                if (++chunks % 64 == 0) coroutineContext.ensureActive()
                var i = 0
                val frames = c.size / 2
                while (i < frames) {
                    val run = minOf(window - count, frames - i)
                    var p = peak
                    var j = i * 2
                    val e = (i + run) * 2
                    while (j < e) {
                        val v = abs(c[j])
                        if (v > p) p = v
                        j++
                    }
                    peak = p
                    count += run
                    i += run
                    if (count == window) {
                        if (n == out.size) out = out.copyOf(out.size * 2)
                        out[n++] = peak.coerceAtMost(1f)
                        peak = 0f
                        count = 0
                    }
                }
            }
            if (count > 0) {
                if (n == out.size) out = out.copyOf(n + 1)
                out[n++] = peak.coerceAtMost(1f)
            }
            return out.copyOf(n)
        }
    }

    private fun load(file: File): FloatArray? = try {
        if (!file.exists()) null else {
            val b = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            if (b.getInt() != MAGIC) null else {
                val n = b.getInt()
                FloatArray(n).also { b.asFloatBuffer().get(it) }
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun save(file: File, peaks: FloatArray) = writeAtomically(file) { f ->
        val b = ByteBuffer.allocate(8 + peaks.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(MAGIC).putInt(peaks.size)
        b.asFloatBuffer().put(peaks)
        f.writeBytes(b.array())
    }
}
