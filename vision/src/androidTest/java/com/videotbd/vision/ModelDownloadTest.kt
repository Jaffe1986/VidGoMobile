package com.videotbd.vision

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.videotbd.core.Canvas
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.Project
import com.videotbd.core.Track
import com.videotbd.core.TrackKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.max

@RunWith(AndroidJUnit4::class)
class ModelDownloadTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "vt").also { it.mkdirs() }

    @After
    fun restore() {
        ModelStore.autoDownload = true
        MediaPipeSubjectDetector.objectsDisabled = false
        CutoutImpl.model = null
    }

    private fun sha256(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val b = ByteArray(1 shl 16)
            while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun downloadsAndVerifiesObjectModel(): Unit = runBlocking {
        val m = VisionModels.OBJECT_DETECTOR
        VisionModels.delete(context, m)
        assertFalse(VisionModels.isDownloaded(context, m))
        assertEquals(VisionModels.State.Missing, VisionModels.state(context, m).value)
        var last = 0f
        val t0 = System.nanoTime()
        val f = VisionModels.download(context, m) { last = it; true }
        Log.i(TAG, "downloaded ${m.file} (${f.length()} bytes) in %d ms".format((System.nanoTime() - t0) / 1_000_000))
        assertEquals(1f, last)
        assertEquals(m.sizeBytes, f.length())
        assertEquals(m.sha256, sha256(f))
        assertTrue(VisionModels.isDownloaded(context, m))
        assertEquals(VisionModels.State.Ready, VisionModels.state(context, m).value)
        assertFalse(File(f.path + ".part").exists())
        // A second call returns at once.
        val t1 = System.nanoTime()
        VisionModels.download(context, m)
        assertTrue((System.nanoTime() - t1) < 200_000_000)
    }

    @Test
    fun wrongHashIsRejectedAndPartDeleted() {
        val m = VisionModels.OBJECT_DETECTOR
        val dst = File(dir, "bad_hash.tflite")
        dst.delete()
        try {
            ModelStore.fetch(m.url, dst, m.sizeBytes, "0".repeat(64), Progress(kotlin.coroutines.EmptyCoroutineContext) { true })
            fail("a wrong SHA-256 must throw")
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.contains("SHA-256"))
        }
        assertFalse(dst.exists())
        assertFalse(File(dst.path + ".part").exists())
    }

    @Test
    fun cancelKeepsPartAndResumes(): Unit = runBlocking {
        val m = VisionModels.SEGMENTER_MULTICLASS
        VisionModels.delete(context, m)
        val part = File(VisionModels.file(context, m).path + ".part")
        try {
            VisionModels.download(context, m) { it < 0.3f }
            fail("cancel must throw")
        } catch (_: CancellationException) {
        }
        assertTrue("partial file kept", part.length() in 1 until m.sizeBytes)
        assertFalse(VisionModels.isDownloaded(context, m))
        assertEquals(VisionModels.State.Missing, VisionModels.state(context, m).value)
        val had = part.length()
        var first = -1f
        VisionModels.download(context, m) { if (first < 0) first = it; true }
        Log.i(TAG, "resumed ${m.file} from $had bytes (first progress $first)")
        assertTrue("resumed, not restarted: $first", first > 0.2f)
        assertEquals(m.sha256, sha256(VisionModels.file(context, m)))
        assertFalse(part.exists())
    }

    /** Offline before the first download: cutout uses the bundled selfie model, and redoes the masks once the better model is there. */
    @Test
    fun cutoutFallsBackWithoutMulticlassModel(): Unit = runBlocking {
        ModelStore.autoDownload = false // as if offline
        val m = VisionModels.SEGMENTER_MULTICLASS
        val file = VisionModels.file(context, m)
        val aside = File(file.path + ".aside")
        if (file.exists()) assertTrue(file.renameTo(aside))
        try {
            assertFalse(VisionModels.isDownloaded(context, m))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(230, 180, 140) }
            val media = TestMedia.makeVideo(File(dir, "fallback.mp4"), 640, 360, 30, 30) { c, i ->
                c.drawColor(Color.rgb(40, 90, 160))
                c.drawCircle(640 * (0.3f + 0.4f * i / 30), 180f, 90f, paint)
            }
            File(context.filesDir, "cutout/" + Cutout.keyFor(media)).delete()
            File(context.filesDir, "cutout/" + CutoutImpl.lowKey(media)).delete()
            val key = Cutout.analyze(context, media) { true }
            assertTrue(Cutout.isReady(context, key))
            assertTrue("fallback masks are marked: $key", Cutout.isLowQuality(context, key))
            assertTrue(key != Cutout.keyFor(media))
            CutoutReader(context, key).use { r ->
                assertEquals(256, r.width)
                assertNotNull(r.maskAt(500_000))
            }
            // Still offline: the cached fallback masks come back at once.
            val t0 = System.nanoTime()
            assertEquals(key, Cutout.analyze(context, media) { true })
            assertTrue(System.nanoTime() - t0 < 100_000_000)

            // The better model arrives: analysing again makes the better masks, under the main key.
            if (aside.exists()) assertTrue(aside.renameTo(file)) else VisionModels.download(context, m)
            val better = Cutout.analyze(context, media) { true }
            assertEquals(Cutout.keyFor(media), better)
            assertFalse(Cutout.isLowQuality(context, better))
            assertTrue(Cutout.isReady(context, better))
        } finally {
            if (aside.exists() && !file.exists()) aside.renameTo(file)
        }
    }

    /** Without EfficientDet (not downloaded yet), auto-reframe still follows a face through faces + segmentation. */
    @Test
    fun reframeWorksWithoutObjectModel(): Unit = runBlocking {
        MediaPipeSubjectDetector.objectsDisabled = true
        MediaPipeSubjectDetector(context).use { assertFalse(it.hasObjects) }
        val portrait = TestMedia.portrait(dir)
        assumeTrue("portrait download failed", portrait != null)
        val w = 1280; val h = 720; val fps = 30; val frames = 90
        val pw = portrait!!.width * h / portrait.height
        fun left(i: Int) = 100 + 500 * i / frames
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val media = TestMedia.makeVideo(File(dir, "pan_noobj.mp4"), w, h, fps, frames) { c, i ->
            c.drawColor(Color.rgb(20, 40, 90))
            c.drawBitmap(portrait, null, Rect(left(i), 0, left(i) + pw, h), paint)
        }
        val clip = Clip(kind = ClipKind.VIDEO, mediaId = media.id, durationUs = media.durationUs)
        val project = Project(canvas = Canvas(1080, 1920), media = listOf(media), tracks = listOf(Track(kind = TrackKind.MAIN, clips = listOf(clip))))
        val out = AutoReframe.reframe(context, project, clip.id) { true }
        val c = out.clipById(clip.id)!!
        val dispW = w * (1920f / h) / 1080f
        var worst = 0.0
        for (i in 0 until frames step 6) {
            val faceU = (left(i) + 0.5 * pw) / w
            worst = max(worst, abs(c.transform.x.at(i * 1_000_000L / fps) + (faceU - 0.5) * dispW - 0.5))
        }
        Log.i(TAG, "reframe without object model: worst face offset %.3f".format(worst))
        assertTrue("face drifts $worst from centre", worst < 0.15)
    }

    companion object { const val TAG = "VisionTest" }
}
