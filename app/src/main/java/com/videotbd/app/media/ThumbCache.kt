package com.videotbd.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.engine.Thumbnails
import com.videotbd.engine.Waveforms
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.TreeMap
import kotlin.math.max

/**
 * Frame thumbnails for the timeline, home grid and pickers. Frames come from the engine's [Thumbnails]
 * (cached on disk); while that is not available, from MediaMetadataRetriever. In memory, frames are kept per
 * media in time order so a nearby frame can stand in while the exact one loads (no blank tiles on zoom).
 */
class ThumbCache(private val context: Context, private val scope: CoroutineScope) {
    /** Bumped whenever a frame arrives: draw code reads it to redraw. */
    val version = mutableIntStateOf(0)

    private val lock = Any()
    private val frames = HashMap<String, TreeMap<Long, ImageBitmap>>()
    private val order = LinkedHashMap<String, Unit>(256, 0.75f, true)
    private val pending = HashSet<String>()
    private val queue = ArrayDeque<Triple<MediaItem, Long, String>>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var engineMissing = false

    init {
        repeat(3) {
            scope.launch(Dispatchers.IO) {
                while (true) {
                    wake.receive()
                    while (true) {
                        val job = synchronized(lock) { queue.removeFirstOrNull() } ?: break
                        wake.trySend(Unit) // let another worker take the next one
                        val (media, us, key) = job
                        val bmp = load(media, us, HEIGHT)
                        synchronized(lock) {
                            pending.remove(key)
                            if (bmp != null) {
                                frames.getOrPut(media.uri) { TreeMap() }[us] = bmp.asImageBitmap()
                                order[key] = Unit
                                evict()
                            }
                        }
                        if (bmp != null) withContext(Dispatchers.Main) { version.intValue++ }
                    }
                }
            }
        }
    }

    private fun evict() {
        while (order.size > MAX_FRAMES) {
            val k = order.keys.first()
            order.remove(k)
            val uri = k.substringBeforeLast('@')
            val us = k.substringAfterLast('@').toLongOrNull() ?: continue
            frames[uri]?.remove(us)
        }
    }

    /**
     * The frame for [sourceUs] rounded to [quantUs]; a nearby cached frame (or null) while it loads.
     * Call from the draw phase; reading [version] there redraws when frames arrive.
     */
    fun get(media: MediaItem, sourceUs: Long, quantUs: Long): ImageBitmap? {
        val q = max(1L, quantUs)
        val us = if (media.kind == MediaKind.IMAGE) 0L else ((sourceUs + q / 2) / q) * q
        val key = "${media.uri}@$us"
        synchronized(lock) {
            val map = frames[media.uri]
            val exact = map?.get(us)
            if (exact != null) {
                order[key] = Unit
                return exact
            }
            if (pending.add(key)) {
                queue.addFirst(Triple(media, us, key))
                while (queue.size > MAX_QUEUE) pending.remove(queue.removeLast().third)
                wake.trySend(Unit)
            }
            if (map == null || map.isEmpty()) return null
            val lo = map.floorEntry(us)
            val hi = map.ceilingEntry(us)
            return when {
                lo == null -> hi?.value
                hi == null -> lo.value
                us - lo.key <= hi.key - us -> lo.value
                else -> hi.value
            }
        }
    }

    /** A frame at any size (home covers, filter previews). */
    suspend fun load(media: MediaItem, sourceUs: Long, heightPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        if (!engineMissing) {
            try {
                val b = Thumbnails.frame(context, media, sourceUs, heightPx)
                if (b != null) return@withContext b
            } catch (e: CancellationException) {
                throw e
            } catch (_: NotImplementedError) {
                engineMissing = true
            } catch (t: Throwable) {
                Log.w("ThumbCache", "Thumbnails.frame failed", t)
            }
        }
        try {
            if (media.kind == MediaKind.IMAGE) decodeImage(media, heightPx) else Retrievers.frame(context, media, sourceUs, heightPx)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w("ThumbCache", "fallback frame failed", t)
            null
        }
    }

    private fun decodeImage(media: MediaItem, heightPx: Int): Bitmap? {
        val uri = Uri.parse(media.uri)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        val h = if (media.rotation % 180 != 0) o.outWidth else o.outHeight
        var sample = 1
        while (h / (sample * 2) >= heightPx) sample *= 2
        val bmp = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        if (media.rotation == 0) return bmp
        val m = Matrix().apply { postRotate(media.rotation.toFloat()) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    companion object {
        const val HEIGHT = 160
        private const val MAX_FRAMES = 600
        private const val MAX_QUEUE = 80
    }
}

/** A few open retrievers (opening one per frame is slow). */
private object Retrievers {
    private val open = LinkedHashMap<String, MediaMetadataRetriever>(8, 0.75f, true)

    fun frame(context: Context, media: MediaItem, us: Long, heightPx: Int): Bitmap? {
        val r = synchronized(open) {
            open.remove(media.uri) ?: MediaMetadataRetriever().apply { setDataSource(context, Uri.parse(media.uri)) }
        }
        try {
            val sideways = media.rotation % 180 != 0
            val w0 = if (sideways) media.height else media.width
            val h0 = if (sideways) media.width else media.height
            val h = heightPx
            val w = if (w0 > 0 && h0 > 0) max(1, h * w0 / h0) else h
            return r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
        } finally {
            synchronized(open) {
                val old = open.put(media.uri, r)
                if (old != null && old !== r) old.release()
                while (open.size > 4) open.remove(open.keys.first())?.release()
            }
        }
    }
}

/** Audio peaks per media (10 ms each), from the engine's [Waveforms]. */
class WaveCache(private val context: Context, private val scope: CoroutineScope) {
    val version = mutableIntStateOf(0)
    private val peaks = HashMap<String, FloatArray>()
    private val pending = HashSet<String>()
    private var engineMissing = false

    fun get(media: MediaItem): FloatArray? {
        synchronized(peaks) {
            peaks[media.uri]?.let { return it }
            if (engineMissing || !pending.add(media.uri)) return null
        }
        scope.launch(Dispatchers.IO) {
            val p = try {
                Waveforms.peaks(context, media)
            } catch (e: CancellationException) {
                throw e
            } catch (_: NotImplementedError) {
                engineMissing = true
                null
            } catch (t: Throwable) {
                Log.w("WaveCache", "peaks failed", t)
                null
            }
            synchronized(peaks) {
                if (p != null) peaks[media.uri] = p
            }
            if (p != null) withContext(Dispatchers.Main) { version.intValue++ }
        }
        return null
    }
}
