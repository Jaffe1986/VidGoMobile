package com.videotbd.vision

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class CutoutTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "vt").also { it.mkdirs() }

    private fun circleVideo(name: String, w: Int, h: Int, frames: Int, rotation: Int = 0): MediaItem {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(230, 180, 140) }
        return TestMedia.makeVideo(File(dir, name), w, h, 30, frames, rotation) { c, i ->
            c.drawColor(Color.rgb(40, 90, 160))
            c.drawCircle(w * (0.2f + 0.6f * i / frames), h * 0.5f, h * 0.25f, paint)
        }
    }

    private fun clearCache(media: MediaItem) {
        File(context.filesDir, "cutout/" + Cutout.keyFor(media)).delete()
        File(context.filesDir, "cutout/" + CutoutImpl.lowKey(media)).delete()
    }

    /** The quality checks below are for the multiclass model, downloaded on first use. */
    @Before
    fun betterModel(): Unit = runBlocking {
        CutoutImpl.model = null
        ModelStore.autoDownload = true
        VisionModels.download(context, VisionModels.SEGMENTER_MULTICLASS)
    }

    @Test
    fun videoMasksHaveSizeAndReadFast(): Unit = runBlocking {
        val media = circleVideo("circle.mp4", 1280, 720, 90)
        clearCache(media)
        var last = 0f
        val key = Cutout.analyze(context, media) { last = it; true }
        assertEquals(1f, last)
        assertTrue(Cutout.isReady(context, key))
        val t0 = System.nanoTime()
        assertEquals(key, Cutout.analyze(context, media) { true })
        assertTrue("cached analyze is instant", System.nanoTime() - t0 < 50_000_000)

        CutoutReader(context, key).use { r ->
            assertEquals(256, r.width)
            assertEquals(144, r.height)
            assertTrue("about 15 fps: ${r.frameCount}", r.frameCount in 40..50)
            val m = r.maskAt(1_500_000)!!
            assertEquals(256 * 144, m.remaining())
            val rnd = Random(1)
            val n = 2000
            val s = System.nanoTime()
            for (i in 0 until n) r.maskAt(rnd.nextLong(0, 3_000_000))
            val us = (System.nanoTime() - s) / 1000.0 / n
            Log.i(TAG, "cutout: ${r.frameCount} masks ${r.width}x${r.height}, random maskAt %.1f us".format(us))
            assertTrue("maskAt too slow: $us us", us < 2000)
            val s2 = System.nanoTime()
            for (i in 0 until n) r.maskAt(1_000_000)
            val us2 = (System.nanoTime() - s2) / 1000.0 / n
            Log.i(TAG, "cutout: repeated maskAt %.2f us".format(us2))
        }
        File(context.filesDir, "cutout").listFiles()!!.forEach { assertTrue("temp left: $it", !it.name.endsWith(".tmp")) }
    }

    @Test
    fun rotatedVideoMasksAreUpright(): Unit = runBlocking {
        val media = circleVideo("rot.mp4", 640, 360, 30, rotation = 90)
        clearCache(media)
        val key = Cutout.analyze(context, media) { true }
        CutoutReader(context, key).use { r ->
            assertEquals(144, r.width)
            assertEquals(256, r.height)
        }
    }

    @Test
    fun speedAtLeastTwiceRealTime1080p(): Unit = runBlocking {
        val media = circleVideo("speed.mp4", 1920, 1080, 150)
        val seconds = media.durationUs / 1e6
        val ratios = HashMap<String, Double>()
        val multi = VisionModels.file(context, VisionModels.SEGMENTER_MULTICLASS).path
        for (model in listOf(multi, PersonSegmenter.MODEL_SELFIE)) {
            CutoutImpl.model = model
            clearCache(media)
            val t = System.nanoTime()
            Cutout.analyze(context, media) { true }
            val el = (System.nanoTime() - t) / 1e9
            Log.i(TAG, "cutout speed ${model.substringAfterLast('/')}: %.2f s for %.1f s of 1080p30 = %.1fx real time".format(el, seconds, seconds / el))
            ratios[model] = seconds / el
        }
        CutoutImpl.model = null
        clearCache(media)
        val r = ratios[multi]!!
        assertTrue("slower than 2x real time: $r", r >= 2.0)
    }

    @Test
    fun portraitImageMask(): Unit = runBlocking {
        val bmp = TestMedia.portrait(dir)
        assumeTrue("portrait download failed", bmp != null)
        val f = File(dir, "portrait.png")
        f.outputStream().use { bmp!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val media = MediaItem(uri = "file://" + f.path, kind = MediaKind.IMAGE, width = bmp!!.width, height = bmp.height)
        clearCache(media)
        val key = Cutout.analyze(context, media) { true }
        CutoutReader(context, key).use { r ->
            assertEquals(1, r.frameCount)
            assertEquals(512, r.height)
            val m = r.maskAt(123_456)!!
            fun a(u: Float, v: Float) = m.get((v * r.height).toInt() * r.width + (u * r.width).toInt()).toInt() and 0xFF
            val face = a(0.5f, 0.3f)
            val suit = a(0.5f, 0.6f)
            val bg = a(0.85f, 0.12f)
            Log.i(TAG, "portrait mask ${r.width}x${r.height}: face $face suit $suit background $bg")
            assertTrue("face not kept: $face", face > 200)
            assertTrue("suit not kept: $suit", suit > 200)
            assertTrue("background kept: $bg", bg < 60)
        }
    }

    companion object { const val TAG = "VisionTest" }
}
