package com.videotbd.engine.gl

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.Matrix
import android.os.HandlerThread
import android.os.Handler
import com.videotbd.core.CanvasFill
import com.videotbd.core.Caption
import com.videotbd.core.Captions
import com.videotbd.core.Clip
import com.videotbd.core.ClipKind
import com.videotbd.core.MaskShape
import com.videotbd.core.Project
import com.videotbd.core.Speed
import com.videotbd.core.TrackKind
import com.videotbd.engine.EffectCatalog
import com.videotbd.engine.Luts
import com.videotbd.engine.TransitionCatalog
import com.videotbd.engine.overlay.CaptionRenderer
import com.videotbd.engine.overlay.TextRenderer
import com.videotbd.engine.video.ImageSource
import com.videotbd.engine.video.ReverseVideoSource
import com.videotbd.engine.video.VideoFrames
import com.videotbd.engine.video.VideoSource
import com.videotbd.vision.CutoutReader
import com.videotbd.vision.StabilizeReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Renders a project at a time into a canvas-sized framebuffer. The same code serves the preview and the
 * export, so what you see is what you get. Create, use and release it on one thread with a current GLES 3
 * context.
 *
 * Per frame:
 * 1. The canvas fill: black, a colour, or the blurred main clip.
 * 2. The main track: one clip, or two inside a transition, mixed by the transition shader.
 * 3. Every visual track above it, in order. Each clip goes through the layer pass (tone-map, key, adjust,
 *    LUT, mask), then its effect passes, then it is blended onto the base. Adjustment layers re-grade the
 *    base itself.
 * 4. Captions, burned in.
 */
class Compositor(private val context: Context) {
    var project: Project = Project()
    var width = 0
        private set
    var height = 0
        private set

    private val frameThread = HandlerThread("vtbd-frames").apply { start() }
    private val frameHandler = Handler(frameThread.looper)

    private val progLayerOes = Prog(Gl.program(Shaders.LAYER_VS, Shaders.LAYER_FS_OES))
    private val progLayer2d = Prog(Gl.program(Shaders.LAYER_VS, Shaders.LAYER_FS_2D))
    /** Raw 10-bit YUV sampling for HDR video in HDR export (needs GL_EXT_YUV_target); made on first use. */
    private var progLayerY2Y: Prog? = null
    private var y2yTried = false

    /**
     * HDR output: the working space is BT.2020 HLG signal in 16-bit float framebuffers, HDR video keeps its
     * signal (no tone-mapping) and SDR material is mapped in at SDR white = 75 % HLG. Set before [setSize].
     */
    var hdrOutput = false
        set(v) {
            if (field == v) return
            field = v
            val (w, h) = width to height
            width = 0; height = 0
            if (w > 0) setSize(w, h)
        }

    private fun y2yProgram(): Prog? {
        if (!y2yTried) {
            y2yTried = true
            val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
            if (ext.contains("GL_EXT_YUV_target")) progLayerY2Y = try {
                Prog(Gl.program(Shaders.LAYER_VS, Shaders.LAYER_FS_Y2Y))
            } catch (e: Exception) {
                android.util.Log.w("Compositor", "YUV sampling unavailable: $e")
                null
            }
        }
        return progLayerY2Y
    }
    private val progEffect = Prog(Gl.program(Shaders.FULLSCREEN_VS, Shaders.EFFECT_FS))
    private val progBlend = Prog(Gl.program(Shaders.FULLSCREEN_VS, Shaders.BLEND_FS))
    private val progTransition = Prog(Gl.program(Shaders.FULLSCREEN_VS, Shaders.TRANSITION_FS))
    private val progCopy = Prog(Gl.program(Shaders.FULLSCREEN_VS, Shaders.COPY_FS))
    private val progOutput = Prog(Gl.program(Shaders.FULLSCREEN_VS, Shaders.OUTPUT_FS))

    private val quad: Int
    private var baseA: Fbo? = null
    private var baseB: Fbo? = null
    private var layerA: Fbo? = null
    private var layerB: Fbo? = null
    private var layerC: Fbo? = null
    private var smallA: Fbo? = null
    private var smallB: Fbo? = null

    private val dummyLut: Int
    private val dummyAlpha: Int
    private val videos = HashMap<String, VideoFrames>()
    private val videoKeys = HashMap<String, String>()
    private val primed = HashSet<String>()
    private val images = HashMap<String, ImageSource>()
    /** The canvas background picture (CanvasFill.IMAGE), by uri. */
    private var fillImage: Pair<String, ImageSource?>? = null
    private val luts = HashMap<String, Int>()
    private val textures = LinkedHashMap<String, Tex>(16, 0.75f, true)
    private val cutouts = HashMap<String, CutoutReader?>()
    private val stabilizers = HashMap<String, StabilizeReader?>()
    private val maskTextures = HashMap<String, Tex>()
    private val textRenderer = TextRenderer(context)
    private val captionRenderer = CaptionRenderer()
    private val startNs = System.nanoTime()

    /** Most decoders open at once (device limit; the nearest clips win). */
    var maxDecoders = 6

    private class Tex(val id: Int, val w: Int, val h: Int)


    private class Prog(val id: Int) {
        private val locs = HashMap<String, Int>()
        fun loc(name: String) = locs.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
        fun use() = GLES30.glUseProgram(id)
        fun i(name: String, v: Int) = GLES30.glUniform1i(loc(name), v)
        fun f(name: String, v: Float) = GLES30.glUniform1f(loc(name), v)
        fun f2(name: String, a: Float, b: Float) = GLES30.glUniform2f(loc(name), a, b)
        fun f4(name: String, a: Float, b: Float, c: Float, d: Float) = GLES30.glUniform4f(loc(name), a, b, c, d)
        fun m4(name: String, m: FloatArray) = GLES30.glUniformMatrix4fv(loc(name), 1, false, m, 0)
    }

    init {
        val b = IntArray(1)
        GLES30.glGenBuffers(1, b, 0)
        quad = b[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quad)
        val data = Gl.floats(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 8 * 4, data, GLES30.GL_STATIC_DRAW)
        dummyLut = lut3d(ByteBuffer.allocateDirect(3).order(ByteOrder.nativeOrder()).put(byteArrayOf(0, 0, 0)).position(0) as ByteBuffer, 1)
        dummyAlpha = Gl.texture2d().also {
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(4).put(byteArrayOf(-1, -1, -1, -1)).position(0))
        }
    }

    /** Sets the render size (the canvas scaled to the preview or the export resolution). */
    fun setSize(w: Int, h: Int) {
        if (w == width && h == height) return
        width = max(2, w)
        height = max(2, h)
        listOf(baseA, baseB, layerA, layerB, layerC, smallA, smallB).forEach { it?.release() }
        val f = hdrOutput
        baseA = Fbo(width, height, f); baseB = Fbo(width, height, f)
        layerA = Fbo(width, height, f); layerB = Fbo(width, height, f); layerC = Fbo(width, height, f)
        smallA = Fbo(max(2, width / 8), max(2, height / 8), f); smallB = Fbo(max(2, width / 8), max(2, height / 8), f)
        clearTextures() // text and captions are drawn at the render size
    }

    private fun lut3d(data: ByteBuffer, size: Int): Int {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, t[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage3D(GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB8, size, size, size, 0, GLES30.GL_RGB, GLES30.GL_UNSIGNED_BYTE, data)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        return t[0]
    }

    private fun lutTexture(id: String): Int? = luts[id] ?: Luts.load(context, id)?.let { lut3d(it, Luts.SIZE) }?.also { luts[id] = it }

    // ---- drawing helpers ------------------------------------------------------------------------

    private fun drawQuad() {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quad)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun bindTex(unit: Int, target: Int, tex: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(target, tex)
    }

    private fun fullscreen(prog: Prog, target: Fbo, blend: Boolean = false, setup: () -> Unit) {
        target.bind()
        if (blend) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        } else GLES30.glDisable(GLES30.GL_BLEND)
        prog.use()
        setup()
        drawQuad()
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun swapBase() {
        val t = baseA
        baseA = baseB
        baseB = t
    }

    /** Pixel-space MVP: maps the unit quad to a rectangle centred at (cx, cy) of size (w, h), rotated (degrees). */
    private fun mvp(cx: Float, cy: Float, w: Float, h: Float, rotation: Float): FloatArray {
        val m = FloatArray(16)
        val ortho = FloatArray(16)
        // Pixel y down -> clip y up.
        Matrix.orthoM(ortho, 0, 0f, width.toFloat(), height.toFloat(), 0f, -1f, 1f)
        val model = FloatArray(16)
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, cx, cy, 0f)
        Matrix.rotateM(model, 0, rotation, 0f, 0f, 1f)
        Matrix.scaleM(model, 0, w, h, 1f)
        Matrix.translateM(model, 0, -0.5f, -0.5f, 0f)
        Matrix.multiplyMM(m, 0, ortho, 0, model, 0)
        return m
    }

    /** Texture matrix: layer image space -> source texture coordinates (flip, crop, rotation, ST matrix). */
    internal fun texMatrix(c: Clip, rotation: Int, oesMatrix: FloatArray?, stab: FloatArray? = null, aspect: Float = 1f): FloatArray {
        val m = FloatArray(16)
        Matrix.setIdentityM(m, 0)
        val tmp = FloatArray(16)
        fun pre(other: FloatArray) { Matrix.multiplyMM(tmp, 0, m, 0, other, 0); System.arraycopy(tmp, 0, m, 0, 16) }
        fun mat(block: (FloatArray) -> Unit) = FloatArray(16).also { Matrix.setIdentityM(it, 0); block(it) }
        // Built right to left: uv = ST * flipY * rot * crop * flip * a_pos.
        if (oesMatrix != null) {
            pre(oesMatrix)
            pre(mat { Matrix.translateM(it, 0, 0f, 1f, 0f); Matrix.scaleM(it, 0, 1f, -1f, 1f) }) // image y-down -> GL y-up
            val r = ((rotation % 360) + 360) % 360
            if (r != 0) {
                // Displayed (u, v) -> stored: 90 -> (v, 1-u), 180 -> (1-u, 1-v), 270 -> (1-v, u).
                pre(mat {
                    Matrix.translateM(it, 0, 0.5f, 0.5f, 0f)
                    Matrix.rotateM(it, 0, -r.toFloat(), 0f, 0f, 1f)
                    Matrix.translateM(it, 0, -0.5f, -0.5f, 0f)
                })
            }
        }
        if (stab != null) {
            // Inverse of the correction, rigid in pixels: q = 0.5 + S^-1 R(-rot) S (p - 0.5 - d) / zoom, with
            // S = diag(aspect, 1) so the rotation doesn't shear a non-square frame.
            val z = 1f / max(1f, stab[3])
            pre(mat {
                Matrix.translateM(it, 0, 0.5f, 0.5f, 0f)
                Matrix.scaleM(it, 0, 1f / aspect, 1f, 1f)
                Matrix.rotateM(it, 0, -Math.toDegrees(stab[2].toDouble()).toFloat(), 0f, 0f, 1f)
                Matrix.scaleM(it, 0, aspect * z, z, 1f)
                Matrix.translateM(it, 0, -0.5f - stab[0], -0.5f - stab[1], 0f)
            })
        }
        val cr = c.crop
        if (!cr.isNone) pre(mat { Matrix.translateM(it, 0, cr.left, cr.top, 0f); Matrix.scaleM(it, 0, 1f - cr.left - cr.right, 1f - cr.top - cr.bottom, 1f) })
        if (c.flipH || c.flipV) pre(mat {
            Matrix.translateM(it, 0, if (c.flipH) 1f else 0f, if (c.flipV) 1f else 0f, 0f)
            Matrix.scaleM(it, 0, if (c.flipH) -1f else 1f, if (c.flipV) -1f else 1f, 1f)
        })
        return m
    }

    // ---- sources ---------------------------------------------------------------------------------

    private fun manageSources(t: Long) {
        val wanted = HashMap<String, Clip>()
        for (track in project.tracks) {
            if (track.kind == TrackKind.AUDIO || track.hidden) continue
            for (c in track.clips) {
                if (c.kind != ClipKind.VIDEO) continue
                if (t >= c.startUs - 700_000 && t < c.endUs + 300_000) wanted[c.id] = c
            }
        }
        if (project.canvas.fill == CanvasFill.BLUR && !project.main.hidden) project.main.clips.filter { t >= it.startUs - 700_000 && t < it.endUs + 300_000 && it.kind == ClipKind.VIDEO }.forEach { wanted[it.id] = it }
        // Keep the nearest ones within the decoder budget.
        val keep = wanted.values.sortedBy { if (t in it.startUs until it.endUs) 0L else abs(it.startUs - t) }.take(maxDecoders).associateBy { it.id }
        val iter = videos.entries.iterator()
        while (iter.hasNext()) {
            val (id, src) = iter.next()
            val c = keep[id]
            if (c == null || videoKeys[id] != sourceKey(c)) {
                src.release()
                iter.remove()
                videoKeys.remove(id)
                primed.remove(id)
            }
        }
        for (c in keep.values) {
            if (videos.containsKey(c.id)) continue
            val m = project.mediaById(c.mediaId) ?: continue
            try {
                // Reversed clips play from a cache of decoded frames instead of seeking for every frame.
                videos[c.id] = if (c.reversed && !c.freeze) ReverseVideoSource(context, m, frameHandler, max(width, height))
                else VideoSource(context, m, frameHandler, toneMapHdr = !hdrOutput)
                videoKeys[c.id] = sourceKey(c)
            } catch (e: Exception) {
                android.util.Log.w("Compositor", "can't open ${m.uri}: $e")
            }
        }
        // Prime the decoders of clips about to start, so the cut doesn't stall.
        for (c in keep.values) {
            if (t < c.startUs && c.id !in primed) {
                videos[c.id]?.frameAt(Speed.sourceTimeUs(c, 0))
                primed.add(c.id)
            }
        }
    }

    private fun fillImageSource(uri: String): ImageSource? {
        if (uri.isEmpty()) return null
        fillImage?.let { (u, src) -> if (u == uri) return src; src?.release() }
        val src = try {
            val probed = com.videotbd.engine.MediaProbe.probe(context, android.net.Uri.parse(uri))
            probed?.let { ImageSource(context, it, max(width, height)) }
        } catch (e: Exception) {
            android.util.Log.w("Compositor", "can't open background image $uri: $e")
            null
        }
        fillImage = uri to src
        return src
    }

    private fun sourceKey(c: Clip) = "${c.mediaId}|${c.reversed && !c.freeze}"

    private fun image(mediaId: String): ImageSource? {
        images[mediaId]?.let { return it }
        val m = project.mediaById(mediaId) ?: return null
        return try {
            ImageSource(context, m, max(width, height)).also { images[mediaId] = it }
        } catch (e: Exception) {
            android.util.Log.w("Compositor", "can't open image ${m.uri}: $e")
            null
        }
    }

    private fun bitmapTexture(key: String, make: () -> Bitmap): Tex {
        textures[key]?.let { return it }
        val bmp = make()
        val tex = Tex(Gl.textureFrom(bmp), bmp.width, bmp.height)
        bmp.recycle()
        textures[key] = tex
        // Keep the cache small: text changes create new keys.
        while (textures.size > 48) {
            val first = textures.entries.iterator().next()
            Gl.deleteTexture(first.value.id)
            textures.remove(first.key)
        }
        return tex
    }

    private fun clearTextures() {
        textures.values.forEach { Gl.deleteTexture(it.id) }
        textures.clear()
    }

    // ---- per clip ----------------------------------------------------------------------------------

    /** What a clip draws with: texture, whether OES, natural size in render pixels, texture matrix input. */
    private class Source(val tex: Int, val oes: Boolean, val w: Float, val h: Float, val rotation: Int, val oesMatrix: FloatArray?, val hdr: Int, val y2y: Boolean = false)

    private class TextAnim(var dx: Float = 0f, var dy: Float = 0f, var scale: Float = 1f, var opacity: Float = 1f, var rotation: Float = 0f, var chars: Int = Int.MAX_VALUE)

    private fun textAnim(c: Clip, local: Long): TextAnim {
        val a = TextAnim()
        val s = c.text ?: return a
        fun ease(p: Float) = 1f - (1f - p) * (1f - p) * (1f - p)
        fun back(p: Float): Float { val k = 1.70158f; val q = p - 1; return 1 + (k + 1) * q * q * q + k * q * q }
        fun apply(kind: String, p: Float, entering: Boolean) {
            val e = ease(p)
            when (kind) {
                "fade" -> a.opacity *= p
                "slide_up" -> { a.dy += (1 - e) * 0.12f * height * (if (entering) 1 else -1); a.opacity *= p }
                "slide_down" -> { a.dy -= (1 - e) * 0.12f * height * (if (entering) 1 else -1); a.opacity *= p }
                "slide_left" -> { a.dx += (1 - e) * 0.3f * width * (if (entering) 1 else -1); a.opacity *= p }
                "slide_right" -> { a.dx -= (1 - e) * 0.3f * width * (if (entering) 1 else -1); a.opacity *= p }
                "pop" -> { a.scale *= max(0f, back(p)); a.opacity *= min(1f, p * 3) }
                "zoom" -> { a.scale *= 0.3f + 0.7f * e; a.opacity *= p }
                "typewriter" -> a.chars = min(a.chars, (s.text.length * p).roundToInt())
                "blur_in" -> { a.scale *= 1.15f - 0.15f * e; a.opacity *= p }
                "spin_in", "spin_out" -> { a.rotation += (1 - e) * 180f * (if (entering) -1 else 1); a.scale *= e }
            }
        }
        if (s.animIn.isNotEmpty() && s.animInUs > 0 && local < s.animInUs) apply(s.animIn, local.toFloat() / s.animInUs, true)
        val left = c.durationUs - local
        if (s.animOut.isNotEmpty() && s.animOutUs > 0 && left < s.animOutUs) apply(s.animOut, max(0f, left.toFloat() / s.animOutUs), false)
        val sec = local / 1e6f
        when (s.animLoop) {
            "bounce" -> a.dy -= abs(sin(sec * PI.toFloat() * 2f)) * 0.03f * height
            "pulse" -> a.scale *= 1f + 0.06f * sin(sec * PI.toFloat() * 3f)
            "wiggle" -> a.rotation += 5f * sin(sec * PI.toFloat() * 4f)
            "float" -> a.dy += 0.015f * height * sin(sec * PI.toFloat() * 1.6f)
            "flicker" -> a.opacity *= if (((sec * 12).toInt() % 7) == 0) 0.4f else 1f
        }
        return a
    }

    /** The stabilization correction for a video clip at a source time (null when off or not ready). */
    private fun stabilization(c: Clip, sourceUs: Long): FloatArray? {
        if (c.kind != ClipKind.VIDEO || c.stabilizeKey.isEmpty() || c.stabilizeStrength <= 0f) return null
        val r = stabilizers.getOrPut(c.stabilizeKey) {
            try { StabilizeReader(context, c.stabilizeKey) } catch (t: Throwable) { android.util.Log.w("Compositor", "stabilization unavailable: $t"); null }
        } ?: return null
        return try { r.correctionAt(sourceUs, c.stabilizeStrength) } catch (t: Throwable) { null }
    }

    /** Uploads the cutout mask for a clip at a source time; returns its texture or null. */
    private fun cutoutMask(c: Clip, sourceUs: Long): Int? {
        val cut = c.cutout ?: return null
        if (!cut.enabled || cut.maskCacheKey.isEmpty()) return null
        val r = cutouts.getOrPut(cut.maskCacheKey) {
            try { CutoutReader(context, cut.maskCacheKey) } catch (t: Throwable) { android.util.Log.w("Compositor", "cutout unavailable: $t"); null }
        } ?: return null
        val buf = try { r.maskAt(sourceUs) } catch (t: Throwable) { null } ?: return null
        val w = r.width
        val h = r.height
        var tex = maskTextures[c.id]
        if (tex == null || tex.w != w || tex.h != h) {
            tex?.let { Gl.deleteTexture(it.id) }
            tex = Tex(Gl.texture2d(), w, h)
            maskTextures[c.id] = tex
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex.id)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, w, h, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, null)
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex.id)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        buf.position(0)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, w, h, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buf)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        return tex.id
    }

    private fun sourceFor(c: Clip, local: Long, anim: TextAnim?): Source? {
        return when (c.kind) {
            ClipKind.VIDEO -> {
                val v = videos[c.id] ?: return null
                v.frameAt(Speed.sourceTimeUs(c, local))
                if (v.currentPtsUs < 0) return null
                val m = v.media
                val rot = ((m.rotation % 360) + 360) % 360
                val (w, h) = if (rot == 90 || rot == 270) m.height to m.width else m.width to m.height
                val hdr = if (m.hdr.isEmpty() || v.decoderToneMaps) 0 else if (m.hdr == "hlg") 1 else 2
                when (v) {
                    // Cached reverse frames are upright 2D textures already.
                    is ReverseVideoSource -> if (v.texture == 0) null else Source(v.texture, false, w.toFloat(), h.toFloat(), 0, null, hdr)
                    is VideoSource -> {
                        val kind = if (m.hdr == "hlg") 1 else if (m.hdr.isNotEmpty()) 2 else 0
                        if (hdrOutput && kind > 0 && !v.decoderToneMaps && y2yProgram() != null)
                            Source(v.texture, true, w.toFloat(), h.toFloat(), rot, v.texMatrix, kind, y2y = true)
                        else Source(v.texture, true, w.toFloat(), h.toFloat(), rot, v.texMatrix, hdr)
                    }
                    else -> null
                }
            }
            ClipKind.IMAGE, ClipKind.STICKER -> {
                val img = image(c.mediaId ?: return null) ?: return null
                Source(img.texture, false, img.width.toFloat(), img.height.toFloat(), 0, null, 0)
            }
            ClipKind.TEXT -> {
                val s = c.text ?: return null
                val text = if (anim != null && anim.chars < s.text.length) s.text.take(anim.chars) else s.text
                val key = "text|${s.hashCode()}|$text|$width x $height"
                val tex = bitmapTexture(key) { textRenderer.render(s, width, height, text) }
                Source(tex.id, false, tex.w.toFloat(), tex.h.toFloat(), 0, null, 0)
            }
            ClipKind.COLOR -> {
                val tex = bitmapTexture("color|${c.color}") { Bitmap.createBitmap(intArrayOf(c.color), 1, 1, Bitmap.Config.ARGB_8888) }
                Source(tex.id, false, width.toFloat(), height.toFloat(), 0, null, 0)
            }
            else -> null
        }
    }

    /** The clip's rectangle size before its own scale: fitted inside the canvas (text: its rendered size). */
    private fun baseSize(c: Clip, s: Source): Pair<Float, Float> {
        if (c.kind == ClipKind.TEXT || c.kind == ClipKind.COLOR) return s.w to s.h
        val cw = s.w * (1f - c.crop.left - c.crop.right)
        val ch = s.h * (1f - c.crop.top - c.crop.bottom)
        val k = min(width / cw, height / ch)
        return cw * k to ch * k
    }

    private fun adjustOf(c: Clip, local: Long): FloatArray {
        val v = FloatArray(13)
        val e = c.effects.firstOrNull { it.type == "adjust" && it.enabled } ?: return v
        EffectCatalog.adjust.params.forEachIndexed { i, p -> v[i] = e.params[p.id]?.at(local) ?: p.default }
        return v
    }

    /** The layer pass for a clip into the bound target. Returns false if the clip has nothing to draw yet. */
    private fun layerPass(c: Clip, local: Long, target: Fbo, opacity: Float, blend: Boolean, cover: Boolean = false, forceCenter: Boolean = false): Boolean {
        val anim = if (c.kind == ClipKind.TEXT) textAnim(c, local) else null
        val s = sourceFor(c, local, anim) ?: return false
        var (bw, bh) = baseSize(c, s)
        if (cover) {
            val k = max(width / bw, height / bh)
            bw *= k; bh *= k
        }
        val tr = c.transform
        val scale = if (forceCenter) 1f else tr.scale.at(local) * (anim?.scale ?: 1f)
        val cx = if (forceCenter) width / 2f else tr.x.at(local) * width + (anim?.dx ?: 0f)
        val cy = if (forceCenter) height / 2f else tr.y.at(local) * height + (anim?.dy ?: 0f)
        val rot = if (forceCenter) 0f else tr.rotation.at(local) + (anim?.rotation ?: 0f)
        val op = opacity * (if (forceCenter) 1f else tr.opacity.at(local)) * (anim?.opacity ?: 1f)
        var cxs = cx
        var cys = cy
        if (c.kind == ClipKind.TEXT && abs(scale - 1f) < 1e-3f && abs(rot % 360f) < 1e-3f) {
            // Upright, unscaled text: land its pixels on the grid so the glyphs are sampled 1:1 (crisp).
            cxs = (cx - bw / 2f).roundToInt() + bw / 2f
            cys = (cy - bh / 2f).roundToInt() + bh / 2f
        }
        val p = when {
            s.y2y -> progLayerY2Y!!
            s.oes -> progLayerOes
            else -> progLayer2d
        }
        target.bind()
        if (blend) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        } else GLES30.glDisable(GLES30.GL_BLEND)
        p.use()
        p.m4("u_mvp", mvp(cxs, cys, bw * scale, bh * scale, rot))
        val sourceUs = if (c.kind == ClipKind.VIDEO || c.kind == ClipKind.IMAGE) Speed.sourceTimeUs(c, local) else 0L
        val stab = if (cover) null else stabilization(c, sourceUs)
        p.m4("u_texMat", texMatrix(c, s.rotation, s.oesMatrix, stab, s.w / max(1f, s.h)))
        bindTex(0, if (s.oes) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D, s.tex)
        p.i("u_tex", 0)
        p.f("u_opacity", op)
        setLook(p, c, local, cover, (bw * scale) / max(1f, bh * scale))
        val mask = if (cover) null else cutoutMask(c, sourceUs)
        if (mask != null) {
            bindTex(1, GLES30.GL_TEXTURE_2D, mask)
            p.i("u_useAlpha", 1)
            p.m4("u_alphaMat", texMatrix(c, 0, null, stab, s.w / max(1f, s.h)))
        }
        p.i("u_hdr", s.hdr)
        p.f("u_time", local / 1e6f)
        drawQuad()
        GLES30.glDisable(GLES30.GL_BLEND)
        return true
    }

    private fun setLook(p: Prog, c: Clip, local: Long, plain: Boolean, aspect: Float) {
        p.i("u_outHdr", if (hdrOutput) 1 else 0)
        val a = if (plain) FloatArray(13) else adjustOf(c, local)
        p.f4("u_adj1", a[0], a[1], a[2], a[3])
        p.f4("u_adj2", a[4], a[5], a[6], a[7])
        p.f4("u_adj3", a[8], a[9], a[10], a[11])
        val lut = if (plain) null else c.filter?.let { f -> lutTexture(f.lutId)?.let { it to f.intensity } }
        bindTex(2, GLES30.GL_TEXTURE_3D, lut?.first ?: dummyLut)
        p.i("u_lut", 2)
        p.f("u_lutMix", lut?.second ?: 0f)
        val k = if (plain) null else c.chromaKey
        if (k != null) {
            p.f4("u_key", ((k.color shr 16) and 255) / 255f, ((k.color shr 8) and 255) / 255f, (k.color and 255) / 255f, 1f)
            p.f4("u_keyP", k.tolerance, k.softness, k.spill, if (k.showMatte) 1f else 0f)
        } else p.f4("u_key", 0f, 0f, 0f, 0f)
        val m = if (plain) null else c.mask
        if (m != null && m.shape != MaskShape.NONE) {
            p.i("u_maskShape", m.shape.ordinal)
            p.f4("u_mask", m.x.at(local), m.y.at(local), m.width.at(local), m.height.at(local))
            p.f4("u_maskP", Math.toRadians(m.rotation.at(local).toDouble()).toFloat(), m.feather.at(local), if (m.invert) 1f else 0f, aspect)
        } else p.i("u_maskShape", 0)
        bindTex(1, GLES30.GL_TEXTURE_2D, dummyAlpha)
        p.i("u_alpha", 1)
        p.i("u_useAlpha", 0)
        p.m4("u_alphaMat", identity)
    }

    private val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    /** Post effects of a clip (and Adjust's sharpen), in canvas space. */
    private fun effectPasses(c: Clip, local: Long): List<Pair<Int, FloatArray>> {
        val out = ArrayList<Pair<Int, FloatArray>>()
        for (e in c.effects) {
            if (!e.enabled) continue
            if (e.type == "adjust") {
                val sharpen = e.params["sharpen"]?.at(local) ?: 0f
                if (sharpen > 0f) out.add(27 to floatArrayOf(sharpen, 1f, 0f, 0f))
                continue
            }
            val info = EffectCatalog.get(e.type) ?: continue
            out.add(info.code to floatArrayOf(e.params["intensity"]?.at(local) ?: info.params.firstOrNull()?.default ?: 0.6f, e.params["speed"]?.at(local) ?: 1f, 0f, 0f))
        }
        return out
    }

    /** Runs effect passes on [src]; returns the FBO holding the result (src or [spare]). */
    private fun runEffects(passes: List<Pair<Int, FloatArray>>, src: Fbo, spare: Fbo, local: Long): Fbo {
        var a = src
        var b = spare
        for ((code, prm) in passes) {
            fullscreen(progEffect, b) {
                bindTex(0, GLES30.GL_TEXTURE_2D, a.texture)
                progEffect.i("u_tex", 0)
                progEffect.i("u_fx", code)
                progEffect.f4("u_p", prm[0], prm[1], prm[2], prm[3])
                progEffect.f("u_time", local / 1e6f)
                progEffect.f2("u_texel", 1f / a.width, 1f / a.height)
            }
            val t = a; a = b; b = t
        }
        return a
    }

    private fun blendOnto(layer: Fbo, mode: Int, opacity: Float) {
        val base = baseA!!
        val out = baseB!!
        fullscreen(progBlend, out) {
            bindTex(0, GLES30.GL_TEXTURE_2D, base.texture)
            bindTex(1, GLES30.GL_TEXTURE_2D, layer.texture)
            progBlend.i("u_base", 0)
            progBlend.i("u_layer", 1)
            progBlend.i("u_mode", mode)
            progBlend.f("u_opacity", opacity)
        }
        swapBase()
    }

    /** Renders a clip alone (with its effects) into a transparent FBO; returns the FBO with the result. */
    private fun renderIsolated(c: Clip, local: Long, into: Fbo, spare: Fbo): Fbo? {
        into.clear()
        if (!layerPass(c, local, into, 1f, blend = false)) return null
        return runEffects(effectPasses(c, local), into, spare, local)
    }

    private fun drawClip(c: Clip, t: Long) {
        val local = t - c.startUs
        val passes = effectPasses(c, local)
        if (c.kind == ClipKind.ADJUSTMENT) {
            // Re-grade what is below: the base through the layer pass (full canvas), then effects, then over the base.
            val l = layerA!!
            l.clear()
            adjustmentPass(c, local, l)
            val result = runEffects(passes, l, layerB!!, local)
            blendOnto(result, c.blend.ordinal, c.transform.opacity.at(local))
            return
        }
        if (c.blend.ordinal == 0 && passes.isEmpty()) {
            layerPass(c, local, baseA!!, 1f, blend = true)
            return
        }
        val result = renderIsolated(c, local, layerA!!, layerB!!) ?: return
        blendOnto(result, c.blend.ordinal, 1f)
    }

    private fun adjustmentPass(c: Clip, local: Long, target: Fbo) {
        val p = progLayer2d
        target.bind()
        GLES30.glDisable(GLES30.GL_BLEND)
        p.use()
        // The base FBO is GL-oriented; image space y-down maps to its v flipped.
        p.m4("u_mvp", mvp(width / 2f, height / 2f, width.toFloat(), height.toFloat(), 0f))
        val tm = FloatArray(16).also { Matrix.setIdentityM(it, 0); Matrix.translateM(it, 0, 0f, 1f, 0f); Matrix.scaleM(it, 0, 1f, -1f, 1f) }
        p.m4("u_texMat", tm)
        bindTex(0, GLES30.GL_TEXTURE_2D, baseA!!.texture)
        p.i("u_tex", 0)
        p.f("u_opacity", 1f)
        setLook(p, c.copy(chromaKey = null), local, false, width.toFloat() / height)
        p.i("u_hdr", 3) // the base is already in the working space
        p.f("u_time", local / 1e6f)
        drawQuad()
    }

    private fun drawFill(t: Long) {
        val canvas = project.canvas
        val base = baseA!!
        when (canvas.fill) {
            CanvasFill.COLOR -> {
                val rgb = floatArrayOf(((canvas.fillColor shr 16) and 255) / 255f, ((canvas.fillColor shr 8) and 255) / 255f, (canvas.fillColor and 255) / 255f)
                val w = if (hdrOutput) sdrToHlg(rgb) else rgb
                base.clear(w[0], w[1], w[2], 1f)
            }
            CanvasFill.BLUR -> {
                base.clear(0f, 0f, 0f, 1f)
                // A hidden Video lane must not show up as its own blurred background either.
                if (project.main.hidden) return
                val c = project.main.clips.lastOrNull { t >= it.startUs && t < it.endUs } ?: return
                if (c.kind != ClipKind.VIDEO && c.kind != ClipKind.IMAGE) return
                // The clip covering a small FBO, blurred twice, stretched over the canvas.
                val sa = smallA!!
                val sb = smallB!!
                sa.clear(0f, 0f, 0f, 1f)
                val savedW = width
                val savedH = height
                width = sa.width; height = sa.height
                layerPass(c, t - c.startUs, sa, 1f, blend = false, cover = true, forceCenter = true)
                width = savedW; height = savedH
                var a = sa
                var b = sb
                repeat(2) {
                    fullscreen(progEffect, b) {
                        bindTex(0, GLES30.GL_TEXTURE_2D, a.texture)
                        progEffect.i("u_tex", 0)
                        progEffect.i("u_fx", 1)
                        progEffect.f4("u_p", 0.6f, 1f, 0f, 0f)
                        progEffect.f("u_time", 0f)
                        progEffect.f2("u_texel", 1f / a.width, 1f / a.height)
                    }
                    val x = a; a = b; b = x
                }
                fullscreen(progCopy, base) { bindTex(0, GLES30.GL_TEXTURE_2D, a.texture); progCopy.i("u_tex", 0) }
            }
            CanvasFill.IMAGE -> {
                base.clear(0f, 0f, 0f, 1f)
                val img = fillImageSource(canvas.fillImageUri) ?: return
                // Cover the canvas, centred.
                val k = max(width.toFloat() / img.width, height.toFloat() / img.height)
                drawTexturePx(Tex(img.texture, img.width, img.height), (width - img.width * k) / 2f, (height - img.height * k) / 2f, 1f, k, alignCorner = true)
            }
            CanvasFill.BLACK -> base.clear(0f, 0f, 0f, 1f)
        }
    }

    private fun drawMain(t: Long) {
        val main = project.main
        if (main.hidden) return
        val at = main.clips.filter { t >= it.startUs && t < it.endUs }
        when {
            at.isEmpty() -> return
            at.size == 1 -> drawClip(at[0], t)
            else -> {
                // Inside a transition: A is the earlier clip, B carries transitionIn.
                val a = at[0]
                val b = at[1]
                val tr = b.transitionIn
                if (tr == null) {
                    drawClip(b, t)
                    return
                }
                val ra = renderIsolated(a, t - a.startUs, layerA!!, layerC!!)
                if (ra == null) {
                    drawClip(b, t)
                    return
                }
                val rbTarget = if (ra === layerA) layerB!! else layerA!!
                val rbSpare = listOf(layerA!!, layerB!!, layerC!!).first { it !== ra && it !== rbTarget }
                val rb = renderIsolated(b, t - b.startUs, rbTarget, rbSpare)
                if (rb == null) {
                    fullscreen(progCopy, baseA!!, blend = true) { bindTex(0, GLES30.GL_TEXTURE_2D, ra.texture); progCopy.i("u_tex", 0) }
                    return
                }
                val out = listOf(layerA!!, layerB!!, layerC!!).first { it !== ra && it !== rb }
                val progress = ((t - b.startUs).toFloat() / tr.durationUs).coerceIn(0f, 1f)
                fullscreen(progTransition, out) {
                    bindTex(0, GLES30.GL_TEXTURE_2D, ra.texture)
                    bindTex(1, GLES30.GL_TEXTURE_2D, rb.texture)
                    progTransition.i("u_a", 0)
                    progTransition.i("u_b", 1)
                    progTransition.i("u_type", TransitionCatalog.code(tr.type))
                    progTransition.f("u_p", progress)
                    progTransition.f2("u_aspect", width.toFloat() / height, 1f)
                }
                fullscreen(progCopy, baseA!!, blend = true) { bindTex(0, GLES30.GL_TEXTURE_2D, out.texture); progCopy.i("u_tex", 0) }
            }
        }
    }

    private fun drawCaption(t: Long) {
        val raw: Caption = Captions.at(project.captions, t) ?: return
        // Word times made safe for highlighting (every word, the last one included, gets its turn inside the
        // caption); also fixes captions saved before this was enforced.
        val c = raw.copy(words = Captions.normalizeWords(raw.words, raw.startUs, raw.endUs))
        val style = project.captionStyle
        // Highlight a touch early, as karaoke does, so it feels in time with the voice.
        val leadUs = style.highlightLeadMs * 1000L
        val active = if (style.wordHighlight) Captions.activeWord(c.words, t, leadUs) else -1
        val local = t - c.startUs
        val left = c.endUs - t
        val text = if (style.uppercase) c.text.uppercase() else c.text
        // Typewriter: words appear as they are spoken (or evenly over 70 % of the caption without word times).
        val visible = if (style.animation != "typewriter") Int.MAX_VALUE else {
            val spoken = c.words.count { it.startUs - leadUs <= t }
            if (c.words.isNotEmpty()) {
                // Up to the end of the last word spoken so far (by position, like the highlight).
                if (spoken <= 0) 0 else Captions.highlightRange(text, c.words, spoken - 1)?.let { it.last + 1 } ?: text.length
            } else (text.length * (local / (c.durationUs * 0.7)).coerceIn(0.0, 1.0)).roundToInt()
        }
        val key = "cap|${c.id}|${c.text.hashCode()}|${style.hashCode()}|$active|$visible|$width x $height"
        val tex = bitmapTexture(key) { captionRenderer.render(c, style, active, width, height, visible).bitmap }
        val margin = (height * 0.06f).roundToInt()
        var x = ((width - tex.w) / 2).toFloat()
        var y = when (style.position) {
            com.videotbd.core.CaptionPosition.BOTTOM -> height - margin - tex.h
            com.videotbd.core.CaptionPosition.TOP -> margin
            com.videotbd.core.CaptionPosition.MIDDLE -> (height - tex.h) / 2
        }.toFloat()
        var opacity = 1f
        var scale = 1f
        when (style.animation) {
            "fade" -> opacity = min(1f, local / 200_000f) * min(1f, left / 150_000f)
            "pop" -> {
                val p = (local / 250_000f).coerceIn(0f, 1f)
                val k = 1.70158f
                val q = p - 1
                scale = 0.6f + 0.4f * (1 + (k + 1) * q * q * q + k * q * q)
                opacity = min(1f, p * 3f)
            }
            "bounce" -> {
                val p = (local / 450_000f).coerceIn(0f, 1f)
                y -= abs(sin(p * PI.toFloat() * 2.5f)) * (1 - p) * 0.035f * height
                opacity = min(1f, p * 4f)
            }
        }
        if (opacity <= 0f) return
        drawTexturePx(tex, x, y, opacity, scale)
    }

    private fun drawTexturePx(tex: Tex, x: Float, y: Float, opacity: Float = 1f, scale: Float = 1f, alignCorner: Boolean = false) {
        val p = progLayer2d
        baseA!!.bind()
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        p.use()
        // (x, y) is the top-left of the unscaled image (scaled about its centre), or of the scaled one with alignCorner.
        val cx = if (alignCorner) x + tex.w * scale / 2f else x + tex.w / 2f
        val cy = if (alignCorner) y + tex.h * scale / 2f else y + tex.h / 2f
        p.m4("u_mvp", mvp(cx, cy, tex.w * scale, tex.h * scale, 0f))
        p.m4("u_texMat", FloatArray(16).also { Matrix.setIdentityM(it, 0) })
        bindTex(0, GLES30.GL_TEXTURE_2D, tex.id)
        p.i("u_tex", 0)
        p.f("u_opacity", opacity)
        p.f4("u_adj1", 0f, 0f, 0f, 0f); p.f4("u_adj2", 0f, 0f, 0f, 0f); p.f4("u_adj3", 0f, 0f, 0f, 0f)
        bindTex(2, GLES30.GL_TEXTURE_3D, dummyLut); p.i("u_lut", 2); p.f("u_lutMix", 0f)
        p.f4("u_key", 0f, 0f, 0f, 0f)
        p.i("u_maskShape", 0)
        bindTex(1, GLES30.GL_TEXTURE_2D, dummyAlpha); p.i("u_alpha", 1); p.i("u_useAlpha", 0); p.m4("u_alphaMat", identity)
        p.i("u_hdr", 0)
        p.i("u_outHdr", if (hdrOutput) 1 else 0)
        drawQuad()
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /** Renders the project at [timeUs]; the result is [output]. */
    fun render(timeUs: Long, captions: Boolean = project.captionsVisible) {
        check(width > 0) { "setSize first" }
        manageSources(timeUs)
        drawFill(timeUs)
        drawMain(timeUs)
        for (track in project.tracks) {
            if (track.kind == TrackKind.MAIN || track.kind == TrackKind.AUDIO || track.hidden) continue
            for (c in track.clips) if (timeUs >= c.startUs && timeUs < c.endUs) drawClip(c, timeUs)
        }
        if (captions) drawCaption(timeUs)
        Gl.check("render")
    }

    /** The last rendered frame. */
    val output: Fbo get() = baseA!!

    /** Draws the last frame into the current default framebuffer area (x, y, w, h), opaque. */
    fun present(x: Int, y: Int, w: Int, h: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(x, y, w, h)
        GLES30.glDisable(GLES30.GL_BLEND)
        progOutput.use()
        bindTex(0, GLES30.GL_TEXTURE_2D, baseA!!.texture)
        progOutput.i("u_tex", 0)
        drawQuad()
    }

    /** The last frame as a bitmap (top row first). */
    fun readBitmap(): Bitmap {
        val buf = baseA!!.read()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buf)
        val m = android.graphics.Matrix().apply { postScale(1f, -1f) }
        return Bitmap.createBitmap(bmp, 0, 0, width, height, m, false).also { bmp.recycle() }
    }

    /** CPU version of the shader's sdrToHlg, for clear colours. */
    private fun sdrToHlg(c: FloatArray): FloatArray {
        val lin = c.map { Math.pow(it.toDouble().coerceIn(0.0, 1.0), 2.4) }
        val m = arrayOf(doubleArrayOf(0.6274, 0.3293, 0.0433), doubleArrayOf(0.0691, 0.9195, 0.0114), doubleArrayOf(0.0164, 0.0880, 0.8956))
        fun oetf(e: Double) = if (e <= 1.0 / 12) Math.sqrt(3 * e) else 0.17883277 * Math.log(12 * e - 0.28466892) + 0.55991073
        return FloatArray(3) { i -> oetf(max(0.0, m[i][0] * lin[0] + m[i][1] * lin[1] + m[i][2] * lin[2]) * 0.2647).toFloat() }
    }

    /** Frees decoders of clips that are no longer in the project (call after edits). */
    fun prune() {
        val ids = project.tracks.flatMap { t -> t.clips.map { it.id } }.toHashSet()
        val gone = videos.keys.filter { it !in ids }
        gone.forEach { videos.remove(it)?.release(); videoKeys.remove(it); primed.remove(it) }
        maskTextures.keys.filter { it !in ids }.forEach { maskTextures.remove(it)?.let { t -> Gl.deleteTexture(t.id) } }
        val cutKeys = project.tracks.flatMap { t -> t.clips.mapNotNull { it.cutout?.maskCacheKey } }.toHashSet()
        cutouts.keys.filter { it !in cutKeys }.forEach { k -> try { cutouts.remove(k)?.close() } catch (_: Throwable) {} }
        val stabKeys = project.tracks.flatMap { t -> t.clips.map { it.stabilizeKey } }.toHashSet()
        stabilizers.keys.filter { it !in stabKeys }.forEach { k -> try { stabilizers.remove(k)?.close() } catch (_: Throwable) {} }
        val media = project.media.map { it.id }.toHashSet()
        images.keys.filter { it !in media }.forEach { images.remove(it)?.release() }
    }

    fun release() {
        videos.values.forEach { it.release() }
        videos.clear()
        images.values.forEach { it.release() }
        images.clear()
        fillImage?.second?.release()
        fillImage = null
        clearTextures()
        maskTextures.values.forEach { Gl.deleteTexture(it.id) }
        maskTextures.clear()
        (cutouts.values + stabilizers.values).forEach { try { it?.close() } catch (_: Throwable) {} }
        cutouts.clear()
        stabilizers.clear()
        luts.values.forEach { GLES30.glDeleteTextures(1, intArrayOf(it), 0) }
        luts.clear()
        listOf(baseA, baseB, layerA, layerB, layerC, smallA, smallB).forEach { it?.release() }
        listOfNotNull(progLayerOes, progLayer2d, progLayerY2Y, progEffect, progBlend, progTransition, progCopy, progOutput).forEach { GLES30.glDeleteProgram(it.id) }
        GLES30.glDeleteBuffers(1, intArrayOf(quad), 0)
        frameThread.quitSafely()
    }
}
