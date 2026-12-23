package com.videotbd.vision

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * The big vision models, downloaded on first use from Google's MediaPipe model storage into filesDir/vision_models
 * (they used to be bundled: 21 MB of the APK). A download streams into "<file>.part" (resumed when possible),
 * is checked against the pinned size and SHA-256, then renamed into place.
 */
internal object ModelStore {
    private const val TAG = "VisionModels"
    private const val BASE = "https://storage.googleapis.com/mediapipe-models/"

    /** The pinned models: the same files that were bundled in assets/vision before (same SHA-256). */
    val SEGMENTER_MULTICLASS = VisionModels.Model(
        id = "selfie_multiclass",
        file = "selfie_multiclass_256x256.tflite",
        url = BASE + "image_segmenter/selfie_multiclass_256x256/float32/1/selfie_multiclass_256x256.tflite",
        sizeBytes = 16_371_837,
        sha256 = "c6748b1253a99067ef71f7e26ca71096cd449baefa8f101900ea23016507e0e0",
    )
    val OBJECT_DETECTOR = VisionModels.Model(
        id = "efficientdet_lite0",
        file = "efficientdet_lite0.tflite",
        url = BASE + "object_detector/efficientdet_lite0/int8/1/efficientdet_lite0.tflite",
        sizeBytes = 4_602_795,
        sha256 = "0720bf247bd76e6594ea28fa9c6f7c5242be774818997dbbeffc4da460c723bb",
    )
    val all = listOf(SEGMENTER_MULTICLASS, OBJECT_DETECTOR)

    /** Background downloads may start (tests turn this off to simulate being offline). */
    @Volatile var autoDownload = true

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val states = HashMap<String, MutableStateFlow<VisionModels.State>>()
    private val jobs = HashMap<String, Job>()

    fun dir(context: Context) = File(context.filesDir, "vision_models")
    fun file(context: Context, m: VisionModels.Model) = File(dir(context), m.file)

    /** Present at the pinned size (the hash was checked when it was stored). */
    fun isDownloaded(context: Context, m: VisionModels.Model): Boolean = file(context, m).let { it.isFile && it.length() == m.sizeBytes }

    private fun flow(m: VisionModels.Model) = synchronized(states) { states.getOrPut(m.id) { MutableStateFlow(VisionModels.State.Missing) } }

    fun state(context: Context, m: VisionModels.Model): StateFlow<VisionModels.State> {
        val f = flow(m)
        val v = f.value
        if (v !is VisionModels.State.Downloading) {
            val have = isDownloaded(context, m)
            if (have && v !is VisionModels.State.Ready) f.value = VisionModels.State.Ready
            else if (!have && v is VisionModels.State.Ready) f.value = VisionModels.State.Missing
        }
        return f
    }

    /** Downloads [m] if it is missing (returns at once otherwise) and returns its file. */
    suspend fun download(context: Context, m: VisionModels.Model, onProgress: (Float) -> Boolean): File = withContext(Dispatchers.IO) {
        val dst = file(context, m)
        VisionUtil.lockFor(dst.path).withLock {
            if (isDownloaded(context, m)) {
                flow(m).value = VisionModels.State.Ready
                return@withLock
            }
            val st = flow(m)
            st.value = VisionModels.State.Downloading(0f)
            try {
                fetch(m.url, dst, m.sizeBytes, m.sha256, Progress(coroutineContext) { f ->
                    st.value = VisionModels.State.Downloading(f)
                    onProgress(f)
                })
                st.value = VisionModels.State.Ready
                Log.i(TAG, "downloaded ${m.file}")
            } catch (t: Throwable) {
                st.value = if (t is kotlin.coroutines.cancellation.CancellationException) VisionModels.State.Missing
                else VisionModels.State.Failed(t.message ?: t.javaClass.simpleName)
                throw t
            }
        }
        dst
    }

    /**
     * Starts a background download of [m] when it is missing, none is running and the phone is online.
     * Returns true when a download is running (or was started).
     */
    fun downloadInBackground(context: Context, m: VisionModels.Model): Boolean {
        if (isDownloaded(context, m) || !autoDownload) return false
        val app = context.applicationContext
        synchronized(jobs) {
            if (jobs[m.id]?.isActive == true) return true
            if (!online(app)) return false
            jobs[m.id] = scope.launch {
                try {
                    download(app, m) { true }
                } catch (t: Throwable) {
                    Log.w(TAG, "background download of ${m.file} failed: $t")
                }
            }
        }
        return true
    }

    /** Stops a background download (the .part file stays, to resume later). */
    fun cancel(m: VisionModels.Model) {
        synchronized(jobs) { jobs.remove(m.id) }?.cancel()
    }

    fun delete(context: Context, m: VisionModels.Model) {
        cancel(m)
        val f = file(context, m)
        f.delete()
        File(f.path + ".part").delete()
        flow(m).value = VisionModels.State.Missing
    }

    fun online(context: Context): Boolean = try {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } catch (t: Throwable) {
        false
    }

    /** The model memory-mapped for MediaPipe's BaseOptions.setModelAssetBuffer. */
    fun map(file: File): MappedByteBuffer = RandomAccessFile(file, "r").use { raf ->
        raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
    }

    /** Opens [url], following redirects by hand, asking for bytes from [from]. */
    private fun open(url: String, from: Long): HttpURLConnection {
        var u = URL(url)
        repeat(8) {
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "VidGO")
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            val code = c.responseCode
            if (code in 300..399 && code != 304) {
                val loc = c.getHeaderField("Location") ?: throw IOException("Redirect without a location")
                c.disconnect()
                u = URL(u, loc)
                return@repeat
            }
            return c
        }
        throw IOException("Too many redirects")
    }

    /**
     * Downloads [url] to [dst] through "<dst>.part", resuming a partial file, verifying [size] and [sha256].
     * A wrong size or hash deletes the partial file and throws an IOException; a cancel keeps it.
     */
    fun fetch(url: String, dst: File, size: Long, sha256: String, progress: Progress) {
        dst.parentFile?.mkdirs()
        val part = File(dst.path + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        var have = 0L
        if (part.isFile && part.length() in 1 until size) {
            part.inputStream().use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            have = part.length()
        } else part.delete()

        val c = open(url, have)
        try {
            val code = c.responseCode
            if (code !in 200..299) throw IOException("Download failed: HTTP $code")
            if (have > 0 && code != HttpURLConnection.HTTP_PARTIAL) {
                digest.reset()
                have = 0
            }
            progress.report(have.toFloat() / size, true)
            c.inputStream.use { input ->
                FileOutputStream(part, have > 0).use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        have += n
                        if (have > size) break
                        progress.report(have.toFloat() / size)
                    }
                    out.fd.sync()
                }
            }
        } finally {
            c.disconnect()
        }
        if (have != size) {
            if (have > size) part.delete()
            throw IOException("Download incomplete: $have of $size bytes")
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (!hash.equals(sha256, ignoreCase = true)) {
            part.delete()
            throw IOException("Downloaded ${dst.name} is corrupt (SHA-256 mismatch)")
        }
        VisionUtil.atomicReplace(part, dst)
        progress.report(1f, true)
    }
}
