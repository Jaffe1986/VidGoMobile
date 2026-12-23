package com.videotbd.engine.gl

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.videotbd.core.AnimFloat
import com.videotbd.core.Canvas
import com.videotbd.core.CanvasFill
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.Project
import com.videotbd.core.TimelineEdit
import com.videotbd.core.Track
import com.videotbd.core.TrackKind
import com.videotbd.core.Transform
import com.videotbd.engine.ExportSettings
import com.videotbd.engine.Exporter
import com.videotbd.engine.MediaProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 10-bit HDR: an HLG clip with known signal levels (left half 50 %, right half 75 %) must keep them through the
 * HDR working space and through an HDR export, and SDR material must land at SDR white = 75 % HLG.
 */
@RunWith(AndroidJUnit4::class)
class HdrTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val testCtx = InstrumentationRegistry.getInstrumentation().context

    private fun hlgFile(): File {
        val f = File(ctx.cacheDir, "hlg_test.mp4")
        testCtx.assets.open("hlg_test.mp4").use { input -> f.outputStream().use { input.copyTo(it) } }
        return f
    }

    private fun <T> withGl(block: (Compositor) -> T): T {
        val egl = EglCore()
        val pb = egl.pbuffer(1, 1)
        egl.makeCurrent(pb)
        val c = Compositor(ctx)
        try { return block(c) } finally { c.release(); egl.releaseSurface(pb); egl.release() }
    }

    private fun floatPixel(c: Compositor, fx: Float, fy: Float): FloatArray {
        val buf = c.output.readFloat()
        val x = (fx * (c.width - 1)).toInt()
        val y = c.height - 1 - (fy * (c.height - 1)).toInt()
        val i = (y * c.width + x) * 4
        return floatArrayOf(buf.get(i), buf.get(i + 1), buf.get(i + 2))
    }

    private fun assertGrey(expected: Float, px: FloatArray, tol: Float) {
        for (k in 0..2) assertEquals("pixel ${px.toList()}", expected, px[k], tol)
    }

    private fun project(file: File, overlay: Clip? = null): Project {
        val m = MediaProbe.probe(ctx, Uri.fromFile(file))!!
        var p = TimelineEdit.addToMain(Project(canvas = Canvas(360, 640, fill = CanvasFill.BLACK)), listOf(m))
        if (overlay != null) p = p.copy(tracks = p.tracks + Track(kind = TrackKind.OVERLAY, clips = listOf(overlay)))
        return p
    }

    @Test
    fun hlgClipKeepsItsSignalInTheHdrWorkingSpace() {
        val f = hlgFile()
        val m = MediaProbe.probe(ctx, Uri.fromFile(f))!!
        assertEquals("hlg", m.hdr)
        // An SDR white square in the top-left corner: must read 75 % HLG.
        val white = Clip(kind = ClipKind.COLOR, color = 0xFFFFFFFF.toInt(), startUs = 0, durationUs = 1_000_000,
            transform = Transform(x = AnimFloat(0.15f), y = AnimFloat(0.1f), scale = AnimFloat(0.2f)))
        withGl { c ->
            c.hdrOutput = true
            c.setSize(360, 640)
            c.project = project(f, white)
            c.render(500_000)
            val left = floatPixel(c, 0.25f, 0.6f)
            val right = floatPixel(c, 0.75f, 0.6f)
            val sdrWhite = floatPixel(c, 0.15f, 0.1f)
            Log.i("HdrTest", "HDR working space: left ${left.toList()} right ${right.toList()} sdr white ${sdrWhite.toList()}")
            assertGrey(0.5f, left, 0.03f)
            assertGrey(0.75f, right, 0.03f)
            assertGrey(0.75f, sdrWhite, 0.02f)
        }
        // SDR preview of the same clip still works (tone-mapped), and HLG 75 % is brighter than 50 %.
        withGl { c ->
            c.setSize(360, 640)
            c.project = project(f)
            c.render(500_000)
            val buf = c.output.read()
            fun lum(fx: Float): Int { val x = (fx * 359).toInt(); val y = 639 - (0.6f * 639).toInt(); return buf.get((y * 360 + x) * 4).toInt() and 255 }
            Log.i("HdrTest", "SDR preview: left ${lum(0.25f)} right ${lum(0.75f)}")
            assertTrue(lum(0.75f) > lum(0.25f) + 20)
        }
    }

    @Test
    fun hdrExportIsTenBitHlgAndRoundTrips() {
        assumeTrue("device can't encode HDR", Exporter.supportsHdr())
        val f = hlgFile()
        val p = project(f)
        assertTrue(Exporter.projectHasHdr(p))
        val out = File(ctx.cacheDir, "hdr-export.mp4")
        val r = Exporter(ctx).export(p, ExportSettings(resolution = 360, fps = 30, hdr = true), out) { true }
        assertTrue(r.toString(), r.ok)
        val ex = MediaExtractor()
        ex.setDataSource(out.path)
        val v = (0 until ex.trackCount).map { ex.getTrackFormat(it) }.first { it.getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
        ex.release()
        Log.i("HdrTest", "exported format: $v")
        assertEquals(MediaFormat.MIMETYPE_VIDEO_HEVC, v.getString(MediaFormat.KEY_MIME))
        assertEquals(MediaFormat.COLOR_TRANSFER_HLG, v.getInteger(MediaFormat.KEY_COLOR_TRANSFER))
        assertEquals(MediaFormat.COLOR_STANDARD_BT2020, v.getInteger(MediaFormat.KEY_COLOR_STANDARD))
        // Decoding the export in the HDR working space gives back the same signal levels.
        val m = MediaProbe.probe(ctx, Uri.fromFile(out))!!
        assertEquals("hlg", m.hdr)
        withGl { c ->
            c.hdrOutput = true
            c.setSize(360, 640)
            c.project = project(out)
            c.render(500_000)
            val left = floatPixel(c, 0.25f, 0.6f)
            val right = floatPixel(c, 0.75f, 0.6f)
            Log.i("HdrTest", "round trip: left ${left.toList()} right ${right.toList()}")
            assertGrey(0.5f, left, 0.04f)
            assertGrey(0.75f, right, 0.04f)
        }
    }
}
