package com.videotbd.engine

/** A parameter of an effect: id, label, range and default. */
data class ParamInfo(val id: String, val label: String, val min: Float, val max: Float, val default: Float)

/** An effect the compositor knows. [code] is the shader id (0 = the layer pass "adjust"). */
data class EffectInfo(val id: String, val name: String, val code: Int, val category: String, val params: List<ParamInfo>)

object EffectCatalog {
    private fun k(d: Float = 0.6f) = ParamInfo("intensity", "Intensity", 0f, 1f, d)
    private fun s(d: Float = 1f) = ParamInfo("speed", "Speed", 0.1f, 4f, d)

    /** Colour adjustments, applied in the layer pass (one per clip). */
    val adjust = EffectInfo("adjust", "Adjust", 0, "Adjust", listOf(
        ParamInfo("brightness", "Brightness", -1f, 1f, 0f),
        ParamInfo("contrast", "Contrast", -1f, 1f, 0f),
        ParamInfo("saturation", "Saturation", -1f, 1f, 0f),
        ParamInfo("exposure", "Exposure", -2f, 2f, 0f),
        ParamInfo("temperature", "Warmth", -1f, 1f, 0f),
        ParamInfo("tint", "Tint", -1f, 1f, 0f),
        ParamInfo("highlights", "Highlights", -1f, 1f, 0f),
        ParamInfo("shadows", "Shadows", -1f, 1f, 0f),
        ParamInfo("vibrance", "Vibrance", -1f, 1f, 0f),
        ParamInfo("vignette", "Vignette", 0f, 1f, 0f),
        ParamInfo("grain", "Grain", 0f, 1f, 0f),
        ParamInfo("fade", "Fade", 0f, 1f, 0f),
        ParamInfo("sharpen", "Sharpen", 0f, 1f, 0f),
    ))

    val effects: List<EffectInfo> = listOf(
        EffectInfo("blur", "Blur", 1, "Basic", listOf(k(0.4f))),
        EffectInfo("glitch", "Glitch", 2, "Retro", listOf(k(), s())),
        EffectInfo("rgb_split", "RGB split", 3, "Retro", listOf(k())),
        EffectInfo("pixelate", "Pixelate", 4, "Basic", listOf(k(0.3f))),
        EffectInfo("vhs", "VHS", 5, "Retro", listOf(k(), s())),
        EffectInfo("shake", "Shake", 6, "Motion", listOf(k(0.5f), s())),
        EffectInfo("zoom_pulse", "Zoom pulse", 7, "Motion", listOf(k(0.5f), s())),
        EffectInfo("invert", "Invert", 8, "Basic", listOf(k(1f))),
        EffectInfo("bw", "Black & white", 9, "Basic", listOf(k(1f))),
        EffectInfo("sepia", "Sepia", 10, "Retro", listOf(k(1f))),
        EffectInfo("mirror_h", "Mirror", 11, "Basic", listOf(k(1f))),
        EffectInfo("mirror_v", "Mirror vertical", 12, "Basic", listOf(k(1f))),
        EffectInfo("kaleidoscope", "Kaleidoscope", 13, "Party", listOf(k(1f), s(0.5f))),
        EffectInfo("fisheye", "Fisheye", 14, "Lens", listOf(k(0.5f))),
        EffectInfo("swirl", "Swirl", 15, "Lens", listOf(k(0.5f))),
        EffectInfo("posterize", "Posterize", 16, "Art", listOf(k(0.5f))),
        EffectInfo("edges", "Sketch", 17, "Art", listOf(k(1f))),
        EffectInfo("neon", "Neon", 18, "Party", listOf(k(1f), s())),
        EffectInfo("halftone", "Halftone", 19, "Art", listOf(k(0.4f))),
        EffectInfo("old_film", "Old film", 20, "Retro", listOf(k(0.8f), s())),
        EffectInfo("flash", "Flash", 21, "Party", listOf(k(0.8f), s(2f))),
        EffectInfo("strobe", "Strobe", 22, "Party", listOf(k(0.8f), s())),
        EffectInfo("rainbow", "Rainbow", 23, "Party", listOf(k(0.7f), s())),
        EffectInfo("duotone", "Duotone", 24, "Art", listOf(k(1f))),
        EffectInfo("chromatic", "Chromatic aberration", 25, "Lens", listOf(k(0.5f))),
        EffectInfo("light_leak", "Light leak", 26, "Lens", listOf(k(0.7f), s(0.5f))),
        EffectInfo("sharpen", "Sharpen", 27, "Basic", listOf(k(0.4f))),
        EffectInfo("dreamy", "Dreamy glow", 28, "Lens", listOf(k(0.6f))),
        EffectInfo("cinema_bars", "Cinematic bars", 29, "Basic", listOf(k(1f))),
        EffectInfo("scanlines", "Scanlines", 30, "Retro", listOf(k(0.5f))),
        EffectInfo("threshold", "Threshold", 31, "Art", listOf(k(1f), s(0.5f))),
    )

    private val byId = (effects + adjust).associateBy { it.id }
    fun get(id: String): EffectInfo? = byId[id]
}

data class TransitionInfo(val id: String, val name: String, val code: Int)

object TransitionCatalog {
    val all = listOf(
        TransitionInfo("dissolve", "Dissolve", 0), TransitionInfo("dip_black", "Dip to black", 1), TransitionInfo("dip_white", "Dip to white", 2),
        TransitionInfo("wipe_left", "Wipe left", 3), TransitionInfo("wipe_right", "Wipe right", 4), TransitionInfo("wipe_down", "Wipe down", 5),
        TransitionInfo("wipe_up", "Wipe up", 6), TransitionInfo("slide_left", "Slide left", 7), TransitionInfo("slide_right", "Slide right", 8),
        TransitionInfo("push_left", "Push left", 9), TransitionInfo("push_right", "Push right", 10), TransitionInfo("push_up", "Push up", 11),
        TransitionInfo("push_down", "Push down", 12), TransitionInfo("zoom_in", "Zoom in", 13), TransitionInfo("zoom_out", "Zoom out", 14),
        TransitionInfo("spin", "Spin", 15), TransitionInfo("circle_open", "Circle open", 16), TransitionInfo("circle_close", "Circle close", 17),
        TransitionInfo("blur", "Blur", 18), TransitionInfo("glitch", "Glitch", 19), TransitionInfo("pixelize", "Pixelize", 20),
        TransitionInfo("flash", "Flash", 21), TransitionInfo("clock", "Clock", 22), TransitionInfo("blinds", "Blinds", 23),
        TransitionInfo("blocks", "Random blocks", 24), TransitionInfo("wave", "Wave", 25),
    )
    private val byId = all.associateBy { it.id }
    fun code(id: String) = byId[id]?.code ?: 0
}

/** Text animations (in, out and loop). */
object TextAnimations {
    val ins = listOf("fade", "slide_up", "slide_down", "slide_left", "slide_right", "pop", "zoom", "typewriter", "blur_in", "spin_in")
    val outs = listOf("fade", "slide_up", "slide_down", "slide_left", "slide_right", "pop", "zoom", "typewriter", "spin_out")
    val loops = listOf("bounce", "pulse", "wiggle", "float", "flicker")
}

/** Caption animations: id to label. "" is none. */
object CaptionAnimations {
    val all = listOf("pop" to "Pop", "fade" to "Fade", "bounce" to "Bounce", "typewriter" to "Typewriter")
}
