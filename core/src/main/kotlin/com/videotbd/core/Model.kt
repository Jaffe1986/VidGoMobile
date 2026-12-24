package com.videotbd.core

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * The project model. It follows the desktop editor's Model.h, with these differences:
 * - All times are microseconds (Long), not sequence frames, so clips keep their timing whatever the export rate.
 * - The timeline has one magnetic main track (gapless, ripples on every edit), as phone editors do, plus free
 *   overlay tracks for video/PiP, images, stickers, text, effects and audio.
 * - A video clip carries its own sound. "Detach audio" mutes it and places an audio clip instead, so there
 *   are no linked clip pairs.
 * - Values that can animate are [AnimFloat]s: a constant or keyframes.
 */

fun newId(): String = UUID.randomUUID().toString()

@Serializable
enum class MediaKind { VIDEO, IMAGE, AUDIO }

@Serializable
data class MediaItem(
    val id: String = newId(),
    /** A content:// (Photo Picker / SAF, persisted) or file:// URI. */
    val uri: String,
    val name: String = "",
    val kind: MediaKind,
    val durationUs: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    /** Clockwise degrees the picture is stored rotated by (phone video is often stored sideways). */
    val rotation: Int = 0,
    val frameRate: Double = 0.0,
    val hasAudio: Boolean = false,
    /** "hlg", "pq" or empty: HDR video is tone-mapped to SDR when shown and exported. */
    val hdr: String = "",
)

@Serializable
enum class Ease { LINEAR, HOLD, SMOOTH, EASE_IN, EASE_OUT, EASE_IN_OUT }

@Serializable
data class Key(val timeUs: Long, val value: Float, val ease: Ease = Ease.LINEAR)

/** A value that is either constant or keyframed. Keyframe times are relative to the clip start. */
@Serializable
data class AnimFloat(val value: Float, val keys: List<Key> = emptyList()) {
    val animated: Boolean get() = keys.isNotEmpty()
    fun at(clipTimeUs: Long): Float = Keyframes.valueAt(this, clipTimeUs)
}

fun anim(value: Float) = AnimFloat(value)

@Serializable
data class Transform(
    /** Centre of the layer, in canvas fractions: 0.5, 0.5 is the middle. */
    val x: AnimFloat = anim(0.5f),
    val y: AnimFloat = anim(0.5f),
    /** 1 = fitted to the canvas (main track) or the default layer size (overlays). */
    val scale: AnimFloat = anim(1f),
    val rotation: AnimFloat = anim(0f),
    /** 0..1 */
    val opacity: AnimFloat = anim(1f),
)

@Serializable
data class Crop(val left: Float = 0f, val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f) {
    val isNone: Boolean get() = left == 0f && top == 0f && right == 0f && bottom == 0f
}

@Serializable
enum class BlendMode { NORMAL, MULTIPLY, SCREEN, OVERLAY, ADD, DARKEN, LIGHTEN, SOFT_LIGHT, DIFFERENCE }

/** A GPU effect or adjustment. [params] are named by the effect catalog in the engine. */
@Serializable
data class Effect(val id: String = newId(), val type: String, val params: Map<String, AnimFloat> = emptyMap(), val enabled: Boolean = true)

@Serializable
data class Filter(val lutId: String, val intensity: Float = 1f)

@Serializable
enum class MaskShape { NONE, LINEAR, MIRROR, CIRCLE, RECTANGLE, HEART, STAR }

@Serializable
data class Mask(
    val shape: MaskShape = MaskShape.NONE,
    val x: AnimFloat = anim(0.5f),
    val y: AnimFloat = anim(0.5f),
    val width: AnimFloat = anim(0.5f),
    val height: AnimFloat = anim(0.5f),
    val rotation: AnimFloat = anim(0f),
    val feather: AnimFloat = anim(0.05f),
    val invert: Boolean = false,
)

/** The desktop keyer's controls (Keyer.cpp). */
@Serializable
data class ChromaKey(
    val color: Int = 0xFF00B140.toInt(),
    val tolerance: Float = 0.35f,
    val softness: Float = 0.15f,
    val spill: Float = 0.5f,
    /** Shows the matte (white = kept) instead of the keyed picture, for tuning. */
    val showMatte: Boolean = false,
)

/** Background removal from a cached segmentation mask (made in the background by the AI module). */
@Serializable
data class Cutout(val enabled: Boolean = true, val maskCacheKey: String = "")

@Serializable
data class Transition(
    /** Engine shader id: "dissolve", "dip_black", "wipe_left", "slide_left", "zoom_in", ... */
    val type: String = "dissolve",
    val durationUs: Long = 1_000_000,
)

@Serializable
data class SpeedPoint(
    /** 0..1 along the clip's timeline duration. */
    val t: Float,
    val speed: Float,
)

@Serializable
data class Denoise(
    val enabled: Boolean = true,
    /** 0..1 wet/dry mix of the cleaner (RNNoise + expander + repair). */
    val strength: Float = 0.8f,
    val enhanceVoice: Boolean = false,
)

@Serializable
data class AudioSettings(
    /** Clip volume in dB (-60..+15, as desktop), animatable for ducking. */
    val volumeDb: AnimFloat = anim(0f),
    val muted: Boolean = false,
    val fadeInUs: Long = 0,
    val fadeOutUs: Long = 0,
    val denoise: Denoise? = null,
    /** "", "chipmunk", "deep", "robot", "echo", "reverb", "telephone", "megaphone". */
    val voiceFx: String = "",
    /** Gain from loudness normalization, applied before volume. */
    val normalizeDb: Float = 0f,
    val pitchKeep: Boolean = true,
)

@Serializable
enum class TextAlign { LEFT, CENTER, RIGHT }

/** A text overlay: the desktop TitleLayer (Title.h) plus phone-editor animations. */
@Serializable
data class TextStyle(
    val text: String = "Text",
    val fontFamily: String = "",
    /** A file:// or content:// URI of an imported font, overriding [fontFamily]. */
    val fontUri: String = "",
    /** Fraction of canvas height (the desktop default title is 9 %). */
    val size: Float = 0.09f,
    val bold: Boolean = true,
    val italic: Boolean = false,
    val align: TextAlign = TextAlign.CENTER,
    val lineSpacing: Float = 1f,
    val letterSpacing: Float = 0f,
    val fill: Int = 0xFFFFFFFF.toInt(),
    val stroke: Boolean = false,
    val strokeColor: Int = 0xFF000000.toInt(),
    /** Fraction of the font size. */
    val strokeWidth: Float = 0.06f,
    val shadow: Boolean = true,
    val shadowColor: Int = 0xB4000000.toInt(),
    val shadowDistance: Float = 0.08f,
    val shadowAngle: Float = 135f,
    val shadowSoftness: Float = 0.08f,
    val glow: Boolean = false,
    val glowColor: Int = 0xFFFFE066.toInt(),
    val background: Boolean = false,
    val backgroundColor: Int = 0xA0000000.toInt(),
    val backgroundPadding: Float = 0.25f,
    val curve: Float = 0f,
    /** Animation ids: "fade", "slide_up", "pop", "typewriter", "wave", ... */
    val animIn: String = "",
    val animOut: String = "",
    val animLoop: String = "",
    val animInUs: Long = 500_000,
    val animOutUs: Long = 500_000,
)

@Serializable
enum class ClipKind { VIDEO, IMAGE, AUDIO, TEXT, STICKER, COLOR, ADJUSTMENT }

@Serializable
data class Clip(
    val id: String = newId(),
    val kind: ClipKind,
    val mediaId: String? = null,
    /** Timeline position and length. */
    val startUs: Long = 0,
    val durationUs: Long,
    /** Where in the source the clip begins (source time, before speed). */
    val sourceInUs: Long = 0,
    val speed: Float = 1f,
    /** A speed curve replaces [speed] when not empty. */
    val speedCurve: List<SpeedPoint> = emptyList(),
    val reversed: Boolean = false,
    /** A frame hold: shows the source frame at [sourceInUs] for the whole clip. */
    val freeze: Boolean = false,
    val transform: Transform = Transform(),
    val crop: Crop = Crop(),
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val blend: BlendMode = BlendMode.NORMAL,
    val effects: List<Effect> = emptyList(),
    val filter: Filter? = null,
    val mask: Mask? = null,
    val chromaKey: ChromaKey? = null,
    val cutout: Cutout? = null,
    /** Stabilization analysis result (a cache key the engine loads). */
    val stabilizeKey: String = "",
    val stabilizeStrength: Float = 0f,
    /** Main track only: the transition into this clip from the previous one. */
    val transitionIn: Transition? = null,
    val audio: AudioSettings = AudioSettings(),
    val text: TextStyle? = null,
    val color: Int = 0xFF000000.toInt(),
    /** Beat times (source time) found by beat detection, for audio clips. */
    val beatsUs: List<Long> = emptyList(),
) {
    val endUs: Long get() = startUs + durationUs
    val hasPicture: Boolean get() = kind != ClipKind.AUDIO
    val hasSound: Boolean get() = kind == ClipKind.VIDEO || kind == ClipKind.AUDIO
}

@Serializable
/**
 * Lanes by content: MAIN (the story: videos and photos in order), OVERLAY (picture-in-picture video and effect
 * layers), IMAGE (photo and sticker layers), TEXT, AUDIO. IMAGE is last so older project files still read.
 */
enum class TrackKind { MAIN, OVERLAY, TEXT, AUDIO, IMAGE }

@Serializable
data class Track(
    val id: String = newId(),
    val kind: TrackKind,
    val clips: List<Clip> = emptyList(),
    val muted: Boolean = false,
    val hidden: Boolean = false,
    val locked: Boolean = false,
)

@Serializable
enum class CanvasFill { BLACK, COLOR, BLUR, IMAGE }

@Serializable
data class Canvas(
    val width: Int = 1080,
    val height: Int = 1920,
    val frameRate: Int = 30,
    val fill: CanvasFill = CanvasFill.BLUR,
    val fillColor: Int = 0xFF000000.toInt(),
    val fillImageUri: String = "",
) {
    val aspect: Float get() = width.toFloat() / height

    companion object {
        /** Aspect presets at 1080p: label to (width, height). */
        val presets = listOf(
            "9:16" to (1080 to 1920),
            "16:9" to (1920 to 1080),
            "1:1" to (1080 to 1080),
            "4:5" to (1080 to 1350),
            "4:3" to (1440 to 1080),
            "21:9" to (2520 to 1080),
        )
    }
}

@Serializable
data class Word(
    val text: String,
    val startUs: Long,
    val endUs: Long,
    val probability: Float = 1f,
    /** Set by hand in the word timing editor: kept exactly, never moved by automatic corrections. */
    val manual: Boolean = false,
    /** The automatic timing from before the first hand edit (-1: never edited), restored by Reset timing. */
    val autoStartUs: Long = -1,
    val autoEndUs: Long = -1,
)

@Serializable
data class Caption(
    val id: String = newId(),
    val startUs: Long,
    val endUs: Long,
    /** May contain '\n'. */
    val text: String,
    /** Word timings from transcription, for karaoke highlight (timeline time). */
    val words: List<Word> = emptyList(),
) {
    val durationUs: Long get() = endUs - startUs
}

@Serializable
enum class CaptionPosition { BOTTOM, MIDDLE, TOP }

/** The desktop CaptionStyle (size 5 % of height, bottom, box 60 %) plus phone-editor styling. */
@Serializable
data class CaptionStyle(
    val size: Float = 0.05f,
    val position: CaptionPosition = CaptionPosition.BOTTOM,
    val boxOpacity: Float = 0.6f,
    val fontFamily: String = "",
    val textColor: Int = 0xFFFFFFFF.toInt(),
    val highlightColor: Int = 0xFFFFD400.toInt(),
    val wordHighlight: Boolean = false,
    val outline: Boolean = false,
    val uppercase: Boolean = false,
    val animation: String = "",
    /** Karaoke highlight lead: a word lights up this many milliseconds before its spoken start (and end). */
    val highlightLeadMs: Int = 200,
)

@Serializable
data class Marker(val id: String = newId(), val timeUs: Long, val name: String = "", val color: Int = 0xFF4FC3F7.toInt())

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Project(
    @EncodeDefault val format: String = FORMAT,
    @EncodeDefault val version: Int = VERSION,
    val id: String = newId(),
    val name: String = "Untitled",
    val createdMs: Long = 0,
    val modifiedMs: Long = 0,
    val canvas: Canvas = Canvas(),
    val media: List<MediaItem> = emptyList(),
    val tracks: List<Track> = listOf(Track(kind = TrackKind.MAIN)),
    val captions: List<Caption> = emptyList(),
    val captionStyle: CaptionStyle = CaptionStyle(),
    val captionsVisible: Boolean = true,
    val markers: List<Marker> = emptyList(),
) {
    val main: Track get() = tracks.first { it.kind == TrackKind.MAIN }
    val durationUs: Long get() = tracks.maxOfOrNull { t -> t.clips.maxOfOrNull { it.endUs } ?: 0L } ?: 0L
    fun mediaById(id: String?): MediaItem? = id?.let { m -> media.firstOrNull { it.id == m } }
    fun clipById(id: String): Clip? = tracks.firstNotNullOfOrNull { t -> t.clips.firstOrNull { it.id == id } }
    fun trackOf(clipId: String): Track? = tracks.firstOrNull { t -> t.clips.any { it.id == clipId } }

    companion object {
        const val FORMAT = "videotbd-mobile-project"
        const val VERSION = 1
    }
}
