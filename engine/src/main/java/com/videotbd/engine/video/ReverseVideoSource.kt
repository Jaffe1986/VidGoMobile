package com.videotbd.engine.video

import android.content.Context
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.Matrix
import android.os.Handler
import com.videotbd.core.MediaItem
import com.videotbd.engine.gl.Fbo
import com.videotbd.engine.gl.Gl
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reverse playback without a seek per frame. When asked for a frame it doesn't have, it decodes a window of
 * frames ending at that time (from the sync frame before it, forward, as video decodes) and keeps them as
 * upright textures. Playing backwards then serves frames from that cache, with one decode per window instead
 * of one per frame.
 *
 * Output is a 2D texture of the upright picture ([texture], [width] x [height]): rotation and the decoder's
 * texture transform are applied, and row 0 is the top (like a bitmap).
 */
class ReverseVideoSource(
    context: Context,
    override val media: MediaItem,
    frameHandler: Handler,
    /** Long side of the cached frames: the render size is enough. */
    maxSide: Int,
    budgetBytes: Long = 160L * 1024 * 1024,
) : VideoFrames {
    private val decoder = VideoSource(context, media, frameHandler)
    private val frameUs: Long = if (media.frameRate > 1) (1_000_000 / media.frameRate).toLong() else 33_333
    val width: Int
    val height: Int
    private val capacity: Int
    private val frames = ArrayList<Pair<Long, Fbo>>() // ascending pts
    private val pool = ArrayList<Fbo>()
    private var shown = -1
    private val program: Int
    private val quad: Int

    override val decoderToneMaps: Boolean get() = decoder.decoderToneMaps
    override var currentPtsUs = -1L
        private set
    /** The current frame's texture (0 before the first frame). */
    val texture: Int get() = if (shown >= 0) frames[shown].second.texture else 0

    init {
        val rot = ((media.rotation % 360) + 360) % 360
        val (dw, dh) = if (rot == 90 || rot == 270) media.height to media.width else media.width to media.height
        val k = min(1f, maxSide.toFloat() / max(1, max(dw, dh)))
        width = max(2, (dw * k).roundToInt())
        height = max(2, (dh * k).roundToInt())
        capacity = (budgetBytes / (width.toLong() * height * 4)).toInt().coerceIn(4, 120)
        program = Gl.program(VS, FS)
        val b = IntArray(1)
        GLES30.glGenBuffers(1, b, 0)
        quad = b[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quad)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 32, Gl.floats(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f), GLES30.GL_STATIC_DRAW)
    }

    override fun frameAt(targetUs: Long): Boolean {
        val tol = frameUs / 2
        val t = targetUs.coerceIn(0, max(0, media.durationUs - 1))
        if (frames.isEmpty() || t < frames.first().first - tol || t > frames.last().first + tol) fill(t)
        if (frames.isEmpty()) return false
        // The last frame at or before the target (within half a frame).
        var i = frames.indexOfLast { it.first <= t + tol }
        if (i < 0) i = 0
        val changed = i != shown
        shown = i
        currentPtsUs = frames[i].first
        return changed
    }

    /** Decodes the window of frames ending at [t] into the cache. */
    private fun fill(t: Long) {
        pool.addAll(frames.map { it.second })
        frames.clear()
        shown = -1
        val tol = frameUs / 2
        val start = max(0, t - (capacity - 1) * frameUs)
        var target = start
        while (target <= t + tol) {
            if (decoder.frameAt(target) || frames.isEmpty()) {
                val pts = decoder.currentPtsUs
                if (pts >= 0 && (frames.isEmpty() || pts > frames.last().first)) {
                    if (frames.size >= capacity) pool.add(frames.removeAt(0).second)
                    frames.add(pts to copy())
                }
            }
            target += frameUs
        }
    }

    /** Draws the decoder's current OES frame, upright, into a cached texture. */
    private fun copy(): Fbo {
        val fbo = if (pool.isNotEmpty()) pool.removeAt(pool.size - 1) else Fbo(width, height)
        fbo.bind()
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(program)
        // Image space (y down) -> stored frame -> GL texture coordinates -> the SurfaceTexture transform.
        val m = FloatArray(16)
        val tmp = FloatArray(16)
        System.arraycopy(decoder.texMatrix, 0, m, 0, 16)
        fun pre(block: (FloatArray) -> Unit) {
            val o = FloatArray(16).also { Matrix.setIdentityM(it, 0); block(it) }
            Matrix.multiplyMM(tmp, 0, m, 0, o, 0)
            System.arraycopy(tmp, 0, m, 0, 16)
        }
        pre { Matrix.translateM(it, 0, 0f, 1f, 0f); Matrix.scaleM(it, 0, 1f, -1f, 1f) }
        val r = ((media.rotation % 360) + 360) % 360
        if (r != 0) pre { Matrix.translateM(it, 0, 0.5f, 0.5f, 0f); Matrix.rotateM(it, 0, -r.toFloat(), 0f, 0f, 1f); Matrix.translateM(it, 0, -0.5f, -0.5f, 0f) }
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "u_texMat"), 1, false, m, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, decoder.texture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "u_tex"), 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quad)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        return fbo
    }

    override fun release() {
        decoder.release()
        (frames.map { it.second } + pool).forEach { it.release() }
        frames.clear()
        pool.clear()
        GLES30.glDeleteProgram(program)
        GLES30.glDeleteBuffers(1, intArrayOf(quad), 0)
    }

    private companion object {
        // Row 0 of the target (gl y = -1) is the top of the image, as bitmaps are laid out.
        const val VS = """#version 300 es
layout(location = 0) in vec2 a_pos;
uniform mat4 u_texMat;
out vec2 v_uv;
void main() { v_uv = (u_texMat * vec4(a_pos, 0.0, 1.0)).xy; gl_Position = vec4(a_pos * 2.0 - 1.0, 0.0, 1.0); }
"""
        const val FS = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in vec2 v_uv;
uniform samplerExternalOES u_tex;
out vec4 o;
void main() { o = vec4(texture(u_tex, v_uv).rgb, 1.0); }
"""
    }
}
