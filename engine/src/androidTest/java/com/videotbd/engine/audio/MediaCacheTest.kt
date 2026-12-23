package com.videotbd.engine.audio

import android.graphics.Color
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.engine.Thumbnails
import com.videotbd.engine.Waveforms
import com.videotbd.engine.audio.TestMedia.context
import com.videotbd.engine.audio.TestMedia.file
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MediaCacheTest {
    private val tag = "MediaCacheTest"

    private fun isRed(c: Int) = Color.red(c) > 150 && Color.green(c) < 100 && Color.blue(c) < 100
    private fun isBlue(c: Int) = Color.blue(c) > 150 && Color.red(c) < 100 && Color.green(c) < 100
    private fun isGreen(c: Int) = Color.green(c) > 150 && Color.red(c) < 100 && Color.blue(c) < 100

    @Test
    fun videoThumbnailsAreRotatedSizedAndCached() = runBlocking {
        // 320x240 stored, rotated 90: shown 240x320. Red for the first second, blue after (a sync frame each second).
        val f = TestMedia.writeH264(file("thumb.mp4"), 320, 240, 20, 10, 90) { i -> if (i < 10) Color.RED else Color.BLUE }
        val m = MediaItem(uri = "file://${f.path}", kind = MediaKind.VIDEO, durationUs = 2_000_000, width = 320, height = 240, rotation = 90)
        File(context.cacheDir, "thumbs").deleteRecursively()
        val t0 = System.nanoTime()
        val a = Thumbnails.frame(context, m, 100_000, 160)
        val ms = (System.nanoTime() - t0) / 1e6
        assertNotNull(a)
        a!!
        Log.i(tag, "video thumbnail ${a.width}x${a.height} in $ms ms")
        assertEquals(160, a.height)
        assertEquals(120.0, a.width.toDouble(), 2.0)
        assertTrue("red ${Integer.toHexString(a.getPixel(60, 80))}", isRed(a.getPixel(a.width / 2, a.height / 2)))
        val b = Thumbnails.frame(context, m, 1_200_000, 160)!!
        assertTrue("blue ${Integer.toHexString(b.getPixel(60, 80))}", isBlue(b.getPixel(b.width / 2, b.height / 2)))
        // Same 0.5 s bucket: the cached bitmap.
        assertSame(a, Thumbnails.frame(context, m, 300_000, 160))
        // On disk too.
        assertTrue(File(context.cacheDir, "thumbs").listFiles()!!.count { it.name.endsWith(".jpg") } >= 2)
        // Many at once (shared retriever, limited concurrency) all succeed.
        val many = (0 until 12).map { i -> async { Thumbnails.frame(context, m, i * 150_000L, 96) } }.awaitAll()
        assertTrue(many.all { it != null && it.height == 96 })
        // Missing file: null, not a crash.
        assertNull(Thumbnails.frame(context, m.copy(uri = "file://${file("nope.mp4").path}"), 0, 100))
    }

    @Test
    fun imageThumbnailsHonourExif() = runBlocking {
        // 300x200 landscape, left red / right green, EXIF "rotate 90": shown portrait with red on top.
        val f = TestMedia.writeJpeg(file("exif.jpg"), 300, 200, ExifInterface.ORIENTATION_ROTATE_90)
        val m = MediaItem(uri = "file://${f.path}", kind = MediaKind.IMAGE, width = 300, height = 200)
        val b = Thumbnails.frame(context, m, 0, 150)!!
        Log.i(tag, "image thumbnail ${b.width}x${b.height}")
        assertEquals(150, b.height)
        assertEquals(100.0, b.width.toDouble(), 2.0)
        assertTrue("top red", isRed(b.getPixel(b.width / 2, b.height / 5)))
        assertTrue("bottom green", isGreen(b.getPixel(b.width / 2, b.height * 4 / 5)))
    }

    @Test
    fun waveformPeaksPer10ms() = runBlocking {
        // 1 s silence, 1 s of a 0.5 tone, 0.5 s of silence; 44.1 kHz stereo AAC and a 48 kHz WAV.
        for ((name, rate) in listOf("wave.m4a" to 44_100, "wave.wav" to 48_000)) {
            val x = FloatArray((rate * 2.5).toInt() * 2)
            for (i in rate until 2 * rate) {
                val v = (0.5 * Math.sin(2 * Math.PI * 300 * i / rate)).toFloat()
                x[2 * i] = v
                x[2 * i + 1] = v
            }
            val f = if (name.endsWith("m4a")) TestMedia.writeAac(file(name), x, rate, 2) else TestMedia.writeWav(file(name), x, rate, 2)
            val m = MediaItem(uri = "file://${f.path}", kind = MediaKind.AUDIO, durationUs = 2_500_000)
            File(context.cacheDir, "waves").deleteRecursively()
            val t0 = System.nanoTime()
            val p = Waveforms.peaks(context, m)
            Log.i(tag, "$name: ${p.size} peaks in ${(System.nanoTime() - t0) / 1e6} ms")
            assertEquals(250.0, p.size.toDouble(), 3.0)
            assertTrue("silence ${p[50]}", p.slice(5..90).all { it < 0.02f })
            assertTrue("tone", p.slice(110..190).all { it in 0.4f..0.6f })
            assertTrue("silence after", p.slice(215..245).all { it < 0.02f })
            assertTrue(File(context.cacheDir, "waves").listFiles()!!.any { it.name.endsWith(".bin") })
            // Second call comes from the cache.
            assertTrue(Waveforms.peaks(context, m).contentEquals(p))
        }
        // No sound / unreadable: empty.
        val img = MediaItem(uri = "file://x.jpg", kind = MediaKind.IMAGE)
        assertEquals(0, Waveforms.peaks(context, img).size)
        assertEquals(0, Waveforms.peaks(context, MediaItem(uri = "file://${file("missing.wav").path}", kind = MediaKind.AUDIO)).size)
        val silentVideo = TestMedia.writeH264(file("silent.mp4"), 320, 240, 5, 10, 0) { Color.GRAY }
        assertEquals(0, Waveforms.peaks(context, MediaItem(uri = "file://${silentVideo.path}", kind = MediaKind.VIDEO)).size)
    }

    @Test
    fun longWaveformIsFast() = runBlocking {
        val secs = 120.0
        val f = TestMedia.writeAac(file("long.m4a"), TestMedia.sine(200.0, 44_100, secs, 0.3, ch = 2), 44_100, 2)
        val m = MediaItem(uri = "file://${f.path}", kind = MediaKind.AUDIO, durationUs = (secs * 1e6).toLong())
        File(context.cacheDir, "waves").deleteRecursively()
        val t0 = System.nanoTime()
        val p = Waveforms.peaks(context, m)
        val el = (System.nanoTime() - t0) / 1e9
        Log.i(tag, "waveform of ${secs}s AAC: ${p.size} peaks in ${"%.2f".format(el)} s (${"%.0f".format(secs / el)}x real time)")
        assertEquals(12_000.0, p.size.toDouble(), 5.0)
        assertTrue(el < 6.0)
    }
}
