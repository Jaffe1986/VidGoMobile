package com.videotbd.engine.gl

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.videotbd.core.AnimFloat
import com.videotbd.core.BlendMode
import com.videotbd.core.Canvas
import com.videotbd.core.CanvasFill
import com.videotbd.core.ChromaKey
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.Filter
import com.videotbd.core.MediaItem
import com.videotbd.core.MediaKind
import com.videotbd.core.Project
import com.videotbd.core.TextStyle
import com.videotbd.core.TimelineEdit
import com.videotbd.core.Track
import com.videotbd.core.TrackKind
import com.videotbd.core.Transform
import com.videotbd.core.Transition
import com.videotbd.engine.ExportSettings
import com.videotbd.engine.Exporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** On-device checks of the compositor and exporter: `gradlew :engine:connectedDebugAndroidTest -P...package=com.videotbd.engine.gl`. */
@RunWith(AndroidJUnit4::class)
class CompositorTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val sec = 1_000_000L
    private val red = 0xFFFF0000.toInt()
    private val blue = 0xFF0000FF.toInt()
    private val green = 0xFF00B140.toInt()

    private fun color(c: Int, start: Long, dur: Long, tr: Transition? = null) = Clip(kind = ClipKind.COLOR, color = c, startUs = start, durationUs = dur, transitionIn = tr)

    private fun project(vararg main: Clip, overlays: List<Clip> = emptyList(), canvas: Canvas = Canvas(360, 640, fill = CanvasFill.BLACK)): Project {
        var p = Project(canvas = canvas, tracks = listOf(Track(kind = TrackKind.MAIN, clips = main.toList())) +
            (if (overlays.isEmpty()) emptyList() else listOf(Track(kind = TrackKind.OVERLAY, clips = overlays))))
        p = TimelineEdit.layoutMain(p)
        return p
    }

    private fun <T> withGl(block: (Compositor) -> T): T {
        val egl = EglCore()
        val pb = egl.pbuffer(1, 1)
        egl.makeCurrent(pb)
        val c = Compositor(ctx)
        try {
            return block(c)
        } finally {
            c.release()
            egl.releaseSurface(pb)
            egl.release()
        }
    }

    /** RGB of the pixel at fractions (fx, fy) of the canvas (y from the top). */
    private fun pixel(c: Compositor, fx: Float, fy: Float): IntArray {
        val buf = c.output.read()
        val x = (fx * (c.width - 1)).toInt()
        val y = c.height - 1 - (fy * (c.height - 1)).toInt()
        val i = (y * c.width + x) * 4
        return intArrayOf(buf.get(i).toInt() and 255, buf.get(i + 1).toInt() and 255, buf.get(i + 2).toInt() and 255)
    }

    private fun assertRgb(expected: IntArray, actual: IntArray, tol: Int = 12) {
        for (k in 0..2) assertTrue("expected ${expected.toList()} got ${actual.toList()}", abs(expected[k] - actual[k]) <= tol)
    }

    @Test
    fun colorsTransitionsKeysBlendsAndLuts() = withGl { c ->
        c.setSize(360, 640)
        c.project = project(color(red, 0, sec), color(blue, 0, sec, Transition("dissolve", 500_000)))
        c.render(200_000); assertRgb(intArrayOf(255, 0, 0), pixel(c, 0.5f, 0.5f))
        c.render(1_300_000); assertRgb(intArrayOf(0, 0, 255), pixel(c, 0.5f, 0.5f))
        c.render(750_000); assertRgb(intArrayOf(128, 0, 128), pixel(c, 0.5f, 0.5f), 20) // halfway through the dissolve
        // Wipe left: at 30 % (smoothstep 0.216) the left edge is already B, the right still A.
        c.project = project(color(red, 0, sec), color(blue, 0, sec, Transition("wipe_left", 500_000)))
        c.render(650_000)
        assertRgb(intArrayOf(0, 0, 255), pixel(c, 0.05f, 0.5f)); assertRgb(intArrayOf(255, 0, 0), pixel(c, 0.95f, 0.5f))
        // Chroma key: a green overlay keyed out shows the red below; unkeyed it covers it.
        val g = color(green, 0, sec)
        c.project = project(color(red, 0, sec), overlays = listOf(g))
        c.render(100_000); assertRgb(intArrayOf(0, 177, 64), pixel(c, 0.5f, 0.5f))
        c.project = project(color(red, 0, sec), overlays = listOf(g.copy(chromaKey = ChromaKey(color = green))))
        c.render(100_000); assertRgb(intArrayOf(255, 0, 0), pixel(c, 0.5f, 0.5f))
        // Multiply: 50 % grey over red -> dark red. Opacity 50 % normal: half way.
        c.project = project(color(red, 0, sec), overlays = listOf(color(0xFF808080.toInt(), 0, sec).copy(blend = BlendMode.MULTIPLY)))
        c.render(100_000); assertRgb(intArrayOf(128, 0, 0), pixel(c, 0.5f, 0.5f))
        c.project = project(color(red, 0, sec), overlays = listOf(color(blue, 0, sec).copy(transform = Transform(opacity = AnimFloat(0.5f)))))
        c.render(100_000); assertRgb(intArrayOf(128, 0, 128), pixel(c, 0.5f, 0.5f))
        // A half-size overlay in the top-left quarter: centred at (0.25, 0.25).
        c.project = project(color(red, 0, sec), overlays = listOf(color(blue, 0, sec).copy(transform = Transform(x = AnimFloat(0.25f), y = AnimFloat(0.25f), scale = AnimFloat(0.5f)))))
        c.render(100_000)
        assertRgb(intArrayOf(0, 0, 255), pixel(c, 0.25f, 0.25f)); assertRgb(intArrayOf(255, 0, 0), pixel(c, 0.75f, 0.75f)); assertRgb(intArrayOf(255, 0, 0), pixel(c, 0.25f, 0.75f))
        // The black & white look makes red grey.
        c.project = project(color(red, 0, sec).copy(filter = Filter("bw")))
        c.render(100_000)
        val bw = pixel(c, 0.5f, 0.5f)
        assertTrue(bw.toList().toString(), abs(bw[0] - bw[1]) < 6 && abs(bw[1] - bw[2]) < 6)
        // Text draws something white-ish in the middle (default style: white, bold, centred).
        c.project = project(color(blue, 0, sec), overlays = listOf(Clip(kind = ClipKind.TEXT, startUs = 0, durationUs = sec, text = TextStyle(text = "████", shadow = false))))
        c.render(500_000)
        assertRgb(intArrayOf(255, 255, 255), pixel(c, 0.5f, 0.5f), 20)
        // With the (default) shadow and a stroke the fill must stay crisp: solid white inside the glyph.
        c.project = project(color(blue, 0, sec), overlays = listOf(Clip(kind = ClipKind.TEXT, startUs = 0, durationUs = sec, text = TextStyle(text = "████", shadow = true, stroke = true, glow = true))))
        c.render(500_000)
        assertRgb(intArrayOf(255, 255, 255), pixel(c, 0.5f, 0.5f), 6)
    }

    @Test
    fun reversedClipPlaysBackwardsFromTheCache() {
        // Source: red 1 s, dissolve 0.5 s, blue 1 s (1.5 s at 30 fps, a sync frame every second).
        val p = project(color(red, 0, sec), color(blue, 0, sec, Transition("dissolve", 500_000)), canvas = Canvas(720, 1280, fill = CanvasFill.BLACK))
        val out = File(ctx.cacheDir, "reverse-src.mp4")
        assertTrue(Exporter(ctx).export(p, ExportSettings(resolution = 720, fps = 30), out) { true }.ok)
        val media = MediaItem(id = "m", uri = Uri.fromFile(out).toString(), kind = MediaKind.VIDEO, durationUs = 1_500_000, width = 720, height = 1280, frameRate = 30.0)
        var back = TimelineEdit.addToMain(Project(canvas = Canvas(360, 640, fill = CanvasFill.BLACK)), listOf(media))
        back = TimelineEdit.setReversed(back, back.main.clips[0].id, true)
        withGl { c ->
            c.setSize(360, 640)
            c.project = back
            // Reversed: the start of the clip shows the end of the source (blue), the end shows red.
            c.render(100_000); assertRgb(intArrayOf(0, 0, 255), pixel(c, 0.5f, 0.5f), 24)
            c.render(1_400_000); assertRgb(intArrayOf(255, 0, 0), pixel(c, 0.5f, 0.5f), 24)
            // Playing it through frame by frame must be faster than real time (no seek per frame).
            c.render(0)
            val s = System.nanoTime()
            var t = 0L
            while (t < 1_500_000) { c.render(t); t += 33_333 }
            android.opengl.GLES30.glFinish()
            val seconds = (System.nanoTime() - s) / 1e9
            Log.i("CompositorTest", "reversed 1.5 s clip rendered in ${"%.2f".format(seconds)} s")
            assertTrue("reverse playback too slow: $seconds s", seconds < 1.5)
            // Midway through the dissolve (source 0.75 s) shows the mix.
            c.render(750_000); assertRgb(intArrayOf(128, 0, 128), pixel(c, 0.5f, 0.5f), 30)
        }
    }

    @Test
    fun imagesProbeAndFillTheCanvas() {
        // A 200x100 picture: left half red, right half blue.
        val bmp = android.graphics.Bitmap.createBitmap(200, 100, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bmp).apply {
            drawColor(red)
            drawRect(100f, 0f, 200f, 100f, android.graphics.Paint().apply { color = blue })
        }
        val f = File(ctx.cacheDir, "fill.png")
        f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val m = com.videotbd.engine.MediaProbe.probe(ctx, Uri.fromFile(f))
        assertTrue("probe failed", m != null)
        assertEquals(MediaKind.IMAGE, m!!.kind)
        assertEquals(200, m.width); assertEquals(100, m.height)
        // As the canvas background (cover): a 9:16 canvas shows the middle of the picture, red left of centre, blue right.
        withGl { c ->
            c.setSize(360, 640)
            c.project = Project(canvas = Canvas(360, 640, fill = CanvasFill.IMAGE, fillImageUri = Uri.fromFile(f).toString()),
                tracks = listOf(Track(kind = TrackKind.MAIN, clips = listOf(color(0x00000000, 0, sec)))))
            c.render(100_000)
            assertRgb(intArrayOf(255, 0, 0), pixel(c, 0.3f, 0.5f)); assertRgb(intArrayOf(0, 0, 255), pixel(c, 0.7f, 0.5f))
            assertRgb(intArrayOf(255, 0, 0), pixel(c, 0.3f, 0.02f)); assertRgb(intArrayOf(0, 0, 255), pixel(c, 0.7f, 0.98f))
        }
    }

    @Test
    fun rotatedPhoneVideoIsShownUpright() {
        // Stored 320x180 (left half red, right half blue) with a 90° display rotation, as phones store portrait
        // video. Upright it is 180x320 with red on top and blue at the bottom.
        val f = File(ctx.cacheDir, "rotated90.mp4")
        InstrumentationRegistry.getInstrumentation().context.assets.open("rotated90.mp4").use { input -> f.outputStream().use { input.copyTo(it) } }
        val m = com.videotbd.engine.MediaProbe.probe(ctx, Uri.fromFile(f))!!
        assertEquals(90, m.rotation)
        for (reversed in listOf(false, true)) {
            var p = TimelineEdit.addToMain(Project(canvas = Canvas(180, 320, fill = CanvasFill.BLACK)), listOf(m))
            if (reversed) p = TimelineEdit.setReversed(p, p.main.clips[0].id, true)
            withGl { c ->
                c.setSize(180, 320)
                c.project = p
                c.render(500_000)
                Log.i("CompositorTest", "rotated (reversed=$reversed): top ${pixel(c, 0.5f, 0.2f).toList()} bottom ${pixel(c, 0.5f, 0.8f).toList()}")
                assertRgb(intArrayOf(255, 0, 0), pixel(c, 0.5f, 0.2f), 40)
                assertRgb(intArrayOf(0, 0, 255), pixel(c, 0.5f, 0.8f), 40)
            }
        }
    }

    @Test
    fun stabilizationRotatesRigidlyInPixels() = withGl { c ->
        // A rotation-only correction on a 16:9 frame: sampling must keep pixel distances (no shear).
        val aspect = 16f / 9f
        val m = c.texMatrix(Clip(kind = ClipKind.IMAGE, durationUs = sec), 0, null, floatArrayOf(0f, 0f, 0.3f, 1f), aspect)
        fun map(u: Float, v: Float): FloatArray { val o = FloatArray(4); android.opengl.Matrix.multiplyMV(o, 0, m, 0, floatArrayOf(u, v, 0f, 1f), 0); return o }
        fun pxDist(a: FloatArray, b: FloatArray) = Math.hypot(((a[0] - b[0]) * aspect).toDouble(), (a[1] - b[1]).toDouble())
        val centre = map(0.5f, 0.5f)
        assertEquals(0.5f, centre[0], 1e-5f); assertEquals(0.5f, centre[1], 1e-5f)
        for ((u, v) in listOf(0.9f to 0.5f, 0.5f to 0.9f, 0.8f to 0.2f)) {
            val before = Math.hypot(((u - 0.5f) * aspect).toDouble(), (v - 0.5f).toDouble())
            assertEquals(before, pxDist(map(u, v), centre), 1e-4)
        }
        // A shift moves sampling the other way (content moves right by dx).
        val s = c.texMatrix(Clip(kind = ClipKind.IMAGE, durationUs = sec), 0, null, floatArrayOf(0.1f, 0f, 0f, 1f), aspect)
        val o = FloatArray(4); android.opengl.Matrix.multiplyMV(o, 0, s, 0, floatArrayOf(0.5f, 0.5f, 0f, 1f), 0)
        assertEquals(0.4f, o[0], 1e-5f)
    }

    @Test
    fun exportsAndDecodesBack() {
        // Export: red 1 s -> dissolve 0.5 s -> blue 1 s = 1.5 s, at 720p 30 fps.
        val p = project(color(red, 0, sec), color(blue, 0, sec, Transition("dissolve", 500_000)), canvas = Canvas(1080, 1920, fill = CanvasFill.BLACK))
        val out = File(ctx.cacheDir, "export-test.mp4")
        val t0 = System.nanoTime()
        val r = Exporter(ctx).export(p, ExportSettings(resolution = 720, fps = 30), out) { true }
        val seconds = (System.nanoTime() - t0) / 1e9
        Log.i("CompositorTest", "export 1.5 s at 720p: ${"%.2f".format(seconds)} s, ${out.length()} bytes, $r")
        assertTrue(r.toString(), r.ok)
        val ex = MediaExtractor()
        ex.setDataSource(out.path)
        val formats = (0 until ex.trackCount).map { ex.getTrackFormat(it) }
        ex.release()
        val v = formats.first { it.getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
        assertEquals(720, v.getInteger(MediaFormat.KEY_WIDTH))
        assertEquals(1280, v.getInteger(MediaFormat.KEY_HEIGHT))
        assertEquals(1_500_000.0, v.getLong(MediaFormat.KEY_DURATION).toDouble(), 70_000.0)
        assertTrue(formats.any { it.getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") })

        // Decode it back through a VIDEO clip.
        val media = MediaItem(id = "m", uri = Uri.fromFile(out).toString(), kind = MediaKind.VIDEO, durationUs = 1_500_000, width = 720, height = 1280, frameRate = 30.0, hasAudio = true)
        val back = TimelineEdit.addToMain(Project(canvas = Canvas(360, 640, fill = CanvasFill.BLACK)), listOf(media))
        withGl { c ->
            c.setSize(360, 640)
            c.project = back
            c.render(200_000); assertRgb(intArrayOf(255, 0, 0), pixel(c, 0.5f, 0.5f), 24)
            c.render(1_300_000); assertRgb(intArrayOf(0, 0, 255), pixel(c, 0.5f, 0.5f), 24)
            // Backwards seek.
            c.render(100_000); assertRgb(intArrayOf(255, 0, 0), pixel(c, 0.5f, 0.5f), 24)
            // Render speed: 1080x1920 with the video and two layers.
            c.setSize(1080, 1920)
            c.project = back.copy(tracks = back.tracks + Track(kind = TrackKind.OVERLAY, clips = listOf(
                color(green, 0, 1_500_000).copy(transform = Transform(scale = AnimFloat(0.4f)), blend = BlendMode.SCREEN),
                )) + Track(kind = TrackKind.TEXT, clips = listOf(Clip(kind = ClipKind.TEXT, startUs = 0, durationUs = 1_500_000, text = TextStyle("Hello", stroke = true)))))
            c.render(0)
            val n = 40
            val s = System.nanoTime()
            for (i in 0 until n) c.render(i * 33_333L)
            android.opengl.GLES30.glFinish()
            val ms = (System.nanoTime() - s) / 1e6 / n
            Log.i("CompositorTest", "render 1080x1920 video + 2 layers: ${"%.1f".format(ms)} ms/frame")
            assertTrue("too slow: $ms ms", ms < 33)
        }
    }
}
