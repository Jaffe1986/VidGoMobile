package com.videotbd.vision

import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class StabilizeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "vt").also { it.mkdirs() }

    @Test
    fun reducesShakeAtLeastThreeTimes(): Unit = runBlocking {
        val w = 1280
        val h = 720
        val fps = 30
        val frames = 180
        val rnd = Random(7)
        // A textured world: random boxes and discs, larger than the frame.
        class Shape(val x: Float, val y: Float, val s: Float, val color: Int, val disc: Boolean)
        val shapes = List(600) {
            Shape(rnd.nextFloat() * (w + 800) - 400, rnd.nextFloat() * (h + 600) - 300, 10f + rnd.nextFloat() * 50f,
                Color.rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256)), rnd.nextBoolean())
        }
        // Content motion per frame: slow pan + shake (pixels, degrees clockwise).
        val tx = DoubleArray(frames)
        val ty = DoubleArray(frames)
        val th = DoubleArray(frames)
        for (i in 0 until frames) {
            val t = i.toDouble() / fps
            tx[i] = 120.0 * i / frames + 10 * sin(2 * PI * 3.1 * t) + 6 * sin(2 * PI * 5.3 * t + 1) + rnd.nextDouble(-3.0, 3.0)
            ty[i] = 9 * sin(2 * PI * 2.7 * t + 0.5) + 5 * sin(2 * PI * 4.4 * t) + rnd.nextDouble(-3.0, 3.0)
            th[i] = 0.8 * sin(2 * PI * 2.3 * t) + rnd.nextDouble(-0.3, 0.3)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val media = TestMedia.makeVideo(File(dir, "shake.mp4"), w, h, fps, frames) { c, i ->
            c.drawColor(Color.GRAY)
            c.save()
            c.translate(w / 2f + tx[i].toFloat(), h / 2f + ty[i].toFloat())
            c.rotate(th[i].toFloat())
            c.translate(-w / 2f, -h / 2f)
            for (s in shapes) {
                paint.color = s.color
                if (s.disc) c.drawCircle(s.x, s.y, s.s / 2, paint) else c.drawRect(s.x, s.y, s.x + s.s, s.y + s.s * 0.7f, paint)
            }
            c.restore()
        }
        File(context.filesDir, "stabilize/" + Stabilizer.keyFor(media)).delete()
        val t0 = System.nanoTime()
        val key = Stabilizer.analyze(context, media) { true }
        val el = (System.nanoTime() - t0) / 1e9
        Log.i(TAG, "stabilize analysis: %.2f s for %.1f s of 720p30 = %.1fx real time".format(el, frames.toDouble() / fps, frames.toDouble() / fps / el))
        assertTrue(Stabilizer.isReady(context, key))

        StabilizeReader(context, key).use { r ->
            assertArrayEquals(floatArrayOf(0f, 0f, 0f, 1f), r.correctionAt(1_000_000, 0f), 0f)
            // Where three world points land, before and after the correction.
            val pts = listOf(0.0 to 0.0, 0.3 * w to 0.3 * h, -0.3 * w to 0.2 * h)
            fun place(i: Int, wx: Double, wy: Double): DoubleArray {
                val a = Math.toRadians(th[i])
                return doubleArrayOf(w / 2.0 + cos(a) * wx - sin(a) * wy + tx[i], h / 2.0 + sin(a) * wx + cos(a) * wy + ty[i])
            }
            fun jitter(pos: List<DoubleArray>): Double {
                var sum = 0.0
                var n = 0
                for (i in 15 until frames - 15) {
                    var mx = 0.0; var my = 0.0
                    for (k in i - 15..i + 15) { mx += pos[k][0]; my += pos[k][1] }
                    mx /= 31; my /= 31
                    sum += (pos[i][0] - mx).let { it * it } + (pos[i][1] - my).let { it * it }
                    n++
                }
                return sqrt(sum / n)
            }
            for (strength in listOf(1f, 0.5f)) {
                var before = 0.0
                var after = 0.0
                var zoom = 1f
                for ((wx, wy) in pts) {
                    val raw = List(frames) { place(it, wx, wy) }
                    val fixed = List(frames) { i ->
                        val c = r.correctionAt(i * 1_000_000L / fps, strength)
                        zoom = c[3]
                        val px = raw[i][0] - w / 2.0
                        val py = raw[i][1] - h / 2.0
                        val a = c[2].toDouble()
                        doubleArrayOf(
                            w / 2.0 + c[3] * (cos(a) * px - sin(a) * py) + c[0] * w,
                            h / 2.0 + c[3] * (sin(a) * px + cos(a) * py) + c[1] * h,
                        )
                    }
                    before += jitter(raw)
                    after += jitter(fixed)
                }
                val ratio = before / after
                Log.i(TAG, "stabilize strength $strength: jitter %.2f px -> %.2f px (%.1fx less), zoom %.3f".format(before / 3, after / 3, ratio, zoom))
                if (strength == 1f) {
                    assertTrue("jitter only reduced ${ratio}x", ratio >= 3.0)
                    assertTrue("zoom $zoom", zoom in 1.0f..1.3f)
                }
            }
            val n = 100_000
            val s = System.nanoTime()
            for (i in 0 until n) r.correctionAt((i % frames) * 33_333L, 0.8f)
            Log.i(TAG, "correctionAt: %.2f us per call".format((System.nanoTime() - s) / 1000.0 / n))
            val s2 = System.nanoTime()
            r.correctionAt(0, 0.33f)
            Log.i(TAG, "correctionAt new strength: %.2f ms".format((System.nanoTime() - s2) / 1e6))
        }
    }

    companion object { const val TAG = "VisionTest" }
}
