package com.videotbd.vision

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.videotbd.core.Canvas
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.Speed
import com.videotbd.core.Track
import com.videotbd.core.TrackKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class ReframeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "vt").also { it.mkdirs() }

    private fun project(media: MediaItem, clip: Clip, canvas: Canvas) =
        Project(canvas = canvas, media = listOf(media), tracks = listOf(Track(kind = TrackKind.MAIN, clips = listOf(clip))))

    /** Finds the red disc: the centroid of red pixels. */
    private val redFinder = SubjectDetector { bmp ->
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        var n = 0; var sx = 0.0; var sy = 0.0
        for (i in px.indices) {
            val c = px[i]
            if (Color.red(c) > 170 && Color.green(c) < 90 && Color.blue(c) < 90) { n++; sx += i % bmp.width; sy += i / bmp.width }
        }
        if (n < 20) null else floatArrayOf(((sx / n + 0.5) / bmp.width).toFloat(), ((sy / n + 0.5) / bmp.height).toFloat())
    }

    @Test
    fun keyframesKeepMovingSubjectCentred(): Unit = runBlocking {
        val w = 1280; val h = 720; val fps = 30; val frames = 180
        fun u(sourceUs: Long) = 0.5 + 0.25 * sin(2 * PI * sourceUs / 4e6)
        fun v(sourceUs: Long) = 0.5 + 0.1 * cos(2 * PI * sourceUs / 4e6)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(230, 20, 20) }
        val media = TestMedia.makeVideo(File(dir, "subject.mp4"), w, h, fps, frames) { c, i ->
            val t = i * 1_000_000L / fps
            c.drawColor(Color.rgb(30, 120, 60))
            c.drawCircle((u(t) * w).toFloat(), (v(t) * h).toFloat(), 50f, paint)
        }
        val canvas = Canvas(1080, 1920)
        // A plain clip, and a 2x clip that starts 0.5 s into the source (checks the speed mapping).
        for (clip in listOf(
            Clip(kind = ClipKind.VIDEO, mediaId = media.id, durationUs = media.durationUs),
            Clip(kind = ClipKind.VIDEO, mediaId = media.id, durationUs = 2_500_000, sourceInUs = 500_000, speed = 2f),
        )) {
            val out = ReframeImpl.reframeWith(context, project(media, clip, canvas), clip.id, redFinder) { true }
            val c = out.clipById(clip.id)!!
            val cover = max(1080f / w, 1920f / h)
            val contain = minOf(1080f / w, 1920f / h)
            assertEquals(cover / contain, c.transform.scale.at(0), 1e-3f)
            val dispW = w * cover / 1080f
            var worst = 0.0
            var worstT = 0L
            var t = 0L
            while (t < clip.durationUs - 50_000) {
                val src = Speed.sourceTimeUs(clip, t)
                val sx = c.transform.x.at(t) + (u(src) - 0.5) * dispW
                if (abs(sx - 0.5) > worst) { worst = abs(sx - 0.5); worstT = t }
                assertEquals("16:9 in 9:16 has no vertical room", 0.5f, c.transform.y.at(t), 1e-3f)
                t += 100_000
            }
            val keys = c.transform.x.keys
            Log.i(TAG, "reframe speed ${clip.speed}: ${keys.size} keys over ${clip.durationUs / 1e6} s, scale %.3f, worst subject offset %.4f canvas widths at %d ms; keys %s"
                .format(c.transform.scale.value, worst, worstT / 1000, keys.joinToString { "%.1f:%.3f".format(it.timeUs / 1e6, it.value) }))
            // At 2x the subject swings 2.5 canvas widths a second; the anti-jitter smoothing damps that a little.
            assertTrue("subject drifts ${worst} from centre", worst < if (clip.speed > 1f) 0.1 else 0.05)
            // Fast motion (up to 1.2 canvas widths a second here) needs dense keys; they must still be reduced.
            val samples = clip.durationUs / ReframeImpl.SAMPLE_US + 1
            assertTrue("keys ${keys.size} of $samples samples", keys.size >= 3 && keys.size <= if (clip.speed > 1f) samples else samples * 3 / 4)
            assertTrue(keys.all { it.ease == com.videotbd.core.Ease.SMOOTH })
            assertEquals(0L, keys.first().timeUs)
        }
    }

    @Test
    fun gentleMotionNeedsFewKeys() {
        val n = 51 // 10 s at 5 fps
        val times = LongArray(n) { it * ReframeImpl.SAMPLE_US }
        val xs = FloatArray(n) { (0.5 + 0.2 * sin(2 * PI * times[it] / 12e6)).toFloat() }
        val ys = FloatArray(n) { 0.5f }
        val keys = ReframeImpl.reduceKeys(times, xs, ys)
        Log.i(TAG, "gentle motion: ${keys.size} keys over 10 s")
        assertTrue("keys ${keys.size}", keys.size in 6..21)
        assertEquals(1, ReframeImpl.reduceKeys(times, FloatArray(n) { 0.3f }, ys).size)
    }

    @Test
    fun realDetectorFollowsFaceInPanningPortrait(): Unit = runBlocking {
        val portrait = TestMedia.portrait(dir)
        assumeTrue("portrait download failed", portrait != null)
        val w = 1280; val h = 720; val fps = 30; val frames = 120
        val pw = portrait!!.width * h / portrait.height
        fun left(i: Int) = 100 + 500 * i / frames
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val media = TestMedia.makeVideo(File(dir, "pan.mp4"), w, h, fps, frames) { c, i ->
            c.drawColor(Color.rgb(20, 40, 90))
            c.drawBitmap(portrait, null, Rect(left(i), 0, left(i) + pw, h), paint)
        }
        val clip = Clip(kind = ClipKind.VIDEO, mediaId = media.id, durationUs = media.durationUs)
        val t0 = System.nanoTime()
        val out = AutoReframe.reframe(context, project(media, clip, Canvas(1080, 1920)), clip.id) { true }
        val el = (System.nanoTime() - t0) / 1e9
        val c = out.clipById(clip.id)!!
        val cover = 1920f / h
        val dispW = w * cover / 1080f
        var worst = 0.0
        for (i in 0 until frames step 6) {
            val t = i * 1_000_000L / fps
            val faceU = (left(i) + 0.5 * pw) / w
            worst = max(worst, abs(c.transform.x.at(t) + (faceU - 0.5) * dispW - 0.5))
        }
        Log.i(TAG, "reframe real detector: %.2f s for 4 s, ${c.transform.x.keys.size} keys, worst face offset %.3f canvas widths".format(el, worst))
        assertTrue("face drifts $worst from centre", worst < 0.15)
    }

    @Test
    fun imageClipGetsStaticFraming(): Unit = runBlocking {
        val portrait = TestMedia.portrait(dir)
        assumeTrue("portrait download failed", portrait != null)
        val f = File(dir, "portrait_r.png")
        f.outputStream().use { portrait!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val media = MediaItem(uri = "file://" + f.path, kind = MediaKind.IMAGE, width = portrait!!.width, height = portrait.height)
        val clip = Clip(kind = ClipKind.IMAGE, mediaId = media.id, durationUs = 3_000_000)
        val out = AutoReframe.reframe(context, project(media, clip, Canvas(1920, 1080)), clip.id) { true }
        val t = out.clipById(clip.id)!!.transform
        assertTrue(!t.x.animated && !t.y.animated)
        val cover = 1920f / portrait.width
        val dispH = portrait.height * cover / 1080f
        val faceY = t.y.value + (0.28f - 0.5f) * dispH
        Log.i(TAG, "reframe image: x ${t.x.value} y ${t.y.value} scale ${t.scale.value}, face at %.3f".format(faceY))
        assertEquals(0.5f, t.x.value, 1e-3f)
        assertEquals(0.5f, faceY, 0.1f)
    }

    companion object { const val TAG = "VisionTest" }
}
