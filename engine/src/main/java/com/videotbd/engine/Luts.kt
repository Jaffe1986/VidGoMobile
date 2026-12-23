package com.videotbd.engine

import android.content.Context
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow

/**
 * Filter looks as 33^3 3D LUTs. The built-in looks are generated from colour recipes (our own content),
 * and .cube files can be imported (the parser of the desktop ColorGrade.cpp, in Kotlin).
 */
object Luts {
    const val SIZE = 33

    data class Look(val id: String, val name: String, val fn: (FloatArray) -> Unit)

    private fun luma(c: FloatArray) = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
    private fun sat(c: FloatArray, s: Float) { val g = luma(c); for (i in 0..2) c[i] = g + (c[i] - g) * s }
    private fun contrast(c: FloatArray, k: Float, pivot: Float = 0.5f) { for (i in 0..2) c[i] = (c[i] - pivot) * k + pivot }
    private fun curve(c: FloatArray, gamma: Float) { for (i in 0..2) c[i] = c[i].coerceIn(0f, 1f).pow(gamma) }
    private fun tint(c: FloatArray, r: Float, g: Float, b: Float) { c[0] += r; c[1] += g; c[2] += b }
    private fun lift(c: FloatArray, l: Float) { for (i in 0..2) c[i] = l + c[i] * (1 - l) }
    private fun sCurve(c: FloatArray, k: Float) { for (i in 0..2) { val x = c[i].coerceIn(0f, 1f); c[i] = x + k * (x - 0.5f) * (1 - abs(2 * x - 1)) } }
    private fun splitTone(c: FloatArray, sh: FloatArray, hi: FloatArray, k: Float) {
        val l = luma(c)
        val ws = (1 - l) * (1 - l)
        val wh = l * l
        for (i in 0..2) c[i] += (sh[i] * ws + hi[i] * wh) * k
    }
    private fun mono(c: FloatArray, r: Float, g: Float, b: Float) { val v = c[0] * r + c[1] * g + c[2] * b; c[0] = v; c[1] = v; c[2] = v }

    val looks: List<Look> = listOf(
        Look("vivid", "Vivid") { sat(it, 1.35f); sCurve(it, 0.25f) },
        Look("warm", "Warm") { tint(it, 0.06f, 0.02f, -0.06f); sat(it, 1.1f) },
        Look("cool", "Cool") { tint(it, -0.05f, 0.0f, 0.07f) },
        Look("teal_orange", "Teal & orange") { splitTone(it, floatArrayOf(-0.08f, 0.04f, 0.10f), floatArrayOf(0.10f, 0.03f, -0.08f), 1f); sCurve(it, 0.2f) },
        Look("cinematic", "Cinematic") { splitTone(it, floatArrayOf(-0.05f, 0.03f, 0.08f), floatArrayOf(0.06f, 0.02f, -0.04f), 1f); sat(it, 0.85f); sCurve(it, 0.3f); lift(it, 0.03f) },
        Look("vintage", "Vintage") { lift(it, 0.08f); tint(it, 0.05f, 0.02f, -0.05f); sat(it, 0.75f); contrast(it, 0.9f) },
        Look("fade", "Faded") { lift(it, 0.12f); sat(it, 0.8f); contrast(it, 0.9f) },
        Look("moody", "Moody") { sat(it, 0.7f); curve(it, 1.2f); splitTone(it, floatArrayOf(0f, 0.02f, 0.06f), floatArrayOf(0f, 0f, 0f), 1f) },
        Look("bright", "Bright") { curve(it, 0.8f); sat(it, 1.1f) },
        Look("bw", "Black & white") { mono(it, 0.2126f, 0.7152f, 0.0722f); sCurve(it, 0.2f) },
        Look("bw_contrast", "Noir") { mono(it, 0.3f, 0.6f, 0.1f); sCurve(it, 0.6f) },
        Look("bw_soft", "Silver") { mono(it, 0.25f, 0.65f, 0.1f); lift(it, 0.08f); tint(it, 0f, 0f, 0.02f) },
        Look("sepia", "Sepia") { mono(it, 0.3f, 0.59f, 0.11f); tint(it, 0.08f, 0.02f, -0.08f) },
        Look("golden", "Golden hour") { tint(it, 0.08f, 0.04f, -0.07f); splitTone(it, floatArrayOf(0.02f, 0f, -0.02f), floatArrayOf(0.06f, 0.03f, -0.04f), 1f); sat(it, 1.15f) },
        Look("film", "Film") { sCurve(it, 0.3f); lift(it, 0.04f); splitTone(it, floatArrayOf(0f, 0.03f, 0.03f), floatArrayOf(0.04f, 0.02f, -0.02f), 1f); sat(it, 0.9f) },
        Look("pastel", "Pastel") { lift(it, 0.15f); sat(it, 0.7f); tint(it, 0.03f, 0.01f, 0.04f) },
        Look("cyberpunk", "Neon city") { splitTone(it, floatArrayOf(0.05f, -0.05f, 0.15f), floatArrayOf(0.12f, -0.04f, 0.08f), 1f); sat(it, 1.3f); sCurve(it, 0.3f) },
        Look("forest", "Forest") { tint(it, -0.03f, 0.05f, -0.02f); sat(it, 1.1f); sCurve(it, 0.15f) },
        Look("sunset", "Sunset") { tint(it, 0.1f, 0.0f, -0.02f); splitTone(it, floatArrayOf(0.04f, -0.02f, 0.06f), floatArrayOf(0.08f, 0.04f, -0.06f), 1f) },
        Look("arctic", "Arctic") { tint(it, -0.06f, 0.01f, 0.09f); lift(it, 0.04f); sat(it, 0.8f) },
        Look("cross", "Cross process") { it[0] = it[0].coerceIn(0f, 1f).pow(0.85f); it[1] = it[1].coerceIn(0f, 1f).pow(1.05f); it[2] = 0.15f + it[2] * 0.7f; sat(it, 1.2f) },
        Look("bleach", "Bleach bypass") { val g = luma(it); for (i in 0..2) it[i] = it[i] * 0.5f + g * 0.5f; sCurve(it, 0.5f) },
        Look("matte", "Matte") { lift(it, 0.1f); for (i in 0..2) it[i] = min(it[i], 0.92f); sCurve(it, 0.15f) },
        Look("portrait", "Portrait") { tint(it, 0.03f, 0.01f, -0.01f); sat(it, 0.95f); curve(it, 0.92f) },
        Look("food", "Delicious") { sat(it, 1.25f); tint(it, 0.04f, 0.02f, -0.03f); curve(it, 0.9f) },
        Look("retro", "Retro 70s") { splitTone(it, floatArrayOf(0.05f, 0.03f, -0.05f), floatArrayOf(0.06f, 0.03f, -0.08f), 1f); lift(it, 0.07f); sat(it, 0.8f) },
        Look("chrome", "Chrome") { sat(it, 1.2f); sCurve(it, 0.35f); tint(it, 0f, 0.01f, 0.02f) },
        Look("dramatic", "Dramatic") { sat(it, 0.6f); sCurve(it, 0.6f); curve(it, 1.1f) },
        Look("summer", "Summer") { curve(it, 0.85f); sat(it, 1.2f); tint(it, 0.04f, 0.03f, -0.02f) },
        Look("night", "Night") { tint(it, -0.08f, -0.02f, 0.06f); curve(it, 1.3f); sat(it, 0.7f) },
    )

    /** RGB8 table, red fastest (as GL_TEXTURE_3D expects with x = red). */
    fun generate(look: Look): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(SIZE * SIZE * SIZE * 3).order(ByteOrder.nativeOrder())
        val c = FloatArray(3)
        for (b in 0 until SIZE) for (g in 0 until SIZE) for (r in 0 until SIZE) {
            c[0] = r / (SIZE - 1f); c[1] = g / (SIZE - 1f); c[2] = b / (SIZE - 1f)
            look.fn(c)
            for (i in 0..2) buf.put((c[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte())
        }
        buf.position(0)
        return buf
    }

    /** Parses a .cube file (any LUT_3D_SIZE, DOMAIN_MIN/MAX) and resamples it to 33^3. */
    fun parseCube(text: String): ByteBuffer {
        var size = 0
        var dmin = floatArrayOf(0f, 0f, 0f)
        var dmax = floatArrayOf(1f, 1f, 1f)
        val values = ArrayList<Float>()
        for (raw in text.lineSequence()) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"))
            when (parts[0].uppercase()) {
                "LUT_3D_SIZE" -> size = parts[1].toInt()
                "DOMAIN_MIN" -> dmin = floatArrayOf(parts[1].toFloat(), parts[2].toFloat(), parts[3].toFloat())
                "DOMAIN_MAX" -> dmax = floatArrayOf(parts[1].toFloat(), parts[2].toFloat(), parts[3].toFloat())
                "TITLE", "LUT_1D_SIZE", "LUT_1D_INPUT_RANGE", "LUT_3D_INPUT_RANGE" -> {}
                else -> if (parts.size >= 3 && parts[0].toFloatOrNull() != null) { values += parts[0].toFloat(); values += parts[1].toFloat(); values += parts[2].toFloat() }
            }
        }
        require(size >= 2 && values.size >= size * size * size * 3) { "Not a 3D .cube LUT" }
        fun at(r: Int, g: Int, b: Int, ch: Int) = values[((b * size + g) * size + r) * 3 + ch]
        val buf = ByteBuffer.allocateDirect(SIZE * SIZE * SIZE * 3).order(ByteOrder.nativeOrder())
        for (b in 0 until SIZE) for (g in 0 until SIZE) for (r in 0 until SIZE) {
            // Trilinear sample of the source table.
            val p = floatArrayOf(r / (SIZE - 1f), g / (SIZE - 1f), b / (SIZE - 1f)).mapIndexed { i, v -> ((v - dmin[i]) / (dmax[i] - dmin[i])).coerceIn(0f, 1f) * (size - 1) }
            val i0 = p.map { min(it.toInt(), size - 2) }
            val f = p.mapIndexed { i, v -> v - i0[i] }
            for (ch in 0..2) {
                var v = 0f
                for (dz in 0..1) for (dy in 0..1) for (dx in 0..1) {
                    val w = (if (dx == 1) f[0] else 1 - f[0]) * (if (dy == 1) f[1] else 1 - f[1]) * (if (dz == 1) f[2] else 1 - f[2])
                    v += w * at(i0[0] + dx, i0[1] + dy, i0[2] + dz, ch)
                }
                buf.put((v.coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte())
            }
        }
        buf.position(0)
        return buf
    }

    fun find(id: String): Look? = looks.firstOrNull { it.id == id }

    /** Imported .cube files live in files/luts/<id>.cube; lut ids "cube:<id>". */
    fun importCube(context: Context, uri: Uri): String {
        val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
        parseCube(text) // validate
        val id = java.util.UUID.randomUUID().toString().take(8)
        val dir = java.io.File(context.filesDir, "luts").apply { mkdirs() }
        java.io.File(dir, "$id.cube").writeText(text)
        return "cube:$id"
    }

    fun load(context: Context, lutId: String): ByteBuffer? = when {
        lutId.startsWith("cube:") -> java.io.File(context.filesDir, "luts/${lutId.removePrefix("cube:")}.cube").takeIf { it.exists() }?.let { parseCube(it.readText()) }
        else -> find(lutId)?.let { generate(it) }
    }
}
