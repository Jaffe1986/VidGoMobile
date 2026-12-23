package com.videotbd.vision

import com.videotbd.core.MediaItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

internal object VisionUtil {
    fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** A cache key for an analysis of [media]: uri + duration + size (+ the analysis kind and format version). */
    fun mediaKey(prefix: String, version: Int, media: MediaItem): String =
        prefix + "_" + sha1("${media.uri}|${media.durationUs}|${media.width}x${media.height}|v$version").take(20)

    /** Rejects keys that could escape the cache directory. */
    fun checkKey(key: String): String {
        require(key.isNotEmpty() && key.all { it.isLetterOrDigit() || it == '_' || it == '-' }) { "bad cache key: $key" }
        return key
    }

    private val locks = HashMap<String, Mutex>()
    fun lockFor(name: String): Mutex = synchronized(locks) { locks.getOrPut(name) { Mutex() } }

    fun atomicReplace(tmp: File, dst: File) {
        if (!tmp.renameTo(dst)) {
            dst.delete()
            if (!tmp.renameTo(dst)) throw java.io.IOException("cannot move $tmp to $dst")
        }
    }
}

/** Progress reporting + cancellation for a blocking loop: throws CancellationException when the caller says stop. */
internal class Progress(private val context: CoroutineContext, private val onProgress: (Float) -> Boolean) {
    private var last = -1f
    private var lastMs = 0L

    fun check() = context[Job]?.ensureActive() ?: Unit

    fun report(f: Float, force: Boolean = false) {
        check()
        val v = f.coerceIn(0f, 1f)
        val now = System.currentTimeMillis()
        if (!force && v - last < 0.005f && now - lastMs < 250) return
        last = v
        lastMs = now
        if (!onProgress(v)) throw CancellationException("cancelled")
    }
}
