package com.videotbd.engine

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log

/**
 * How capable the phone is, so the editor scales its work to it: the app is tuned on a flagship and must still
 * behave on a 4 GB mid-ranger. The tier is worked out once per process from the RAM, the CPU cores, the SoC and
 * whether a hardware decoder plays 4K; [override] (or [classify] on made-up [Facts]) pins it in tests.
 */
object DeviceTier {
    enum class Tier { LOW, MID, HIGH }

    /** What each tier allows. */
    data class Profile(
        val tier: Tier,
        /** The preview renders at most this many pixels along its long side (the view scales it up). */
        val previewLongSide: Int,
        /** Video decoders the compositor keeps open at once. */
        val maxDecoders: Int,
        /** Whisper size for captions: "tiny", "base" or "small". */
        val whisperModel: String,
        /** The export screen's default resolution (short side in px: 720, 1080, ...). */
        val exportShortSide: Int,
        /** 4K export is offered without a warning. */
        val allow4kExport: Boolean,
    )

    /** The inputs of the classification. */
    data class Facts(
        val totalRamBytes: Long,
        val lowRamDevice: Boolean,
        val cores: Int,
        /** Build.SOC_MODEL (API 31+), else "". */
        val socModel: String,
        /** A hardware decoder (H.264 or HEVC) claims 3840x2160 at 30 fps. */
        val hwDecode4k: Boolean,
    )

    private const val GIB = 1L shl 30

    fun profileFor(tier: Tier): Profile = when (tier) {
        Tier.LOW -> Profile(tier, previewLongSide = 960, maxDecoders = 3, whisperModel = "tiny", exportShortSide = 720, allow4kExport = false)
        Tier.MID -> Profile(tier, previewLongSide = 1280, maxDecoders = 4, whisperModel = "base", exportShortSide = 1080, allow4kExport = false)
        // "small" on fast phones: it hears quiet and distant voices that "base" misses (a second speaker in the
        // user's test video), at about 2-3x real time on a flagship.
        Tier.HIGH -> Profile(tier, previewLongSide = 1920, maxDecoders = 6, whisperModel = "small", exportShortSide = 1080, allow4kExport = true)
    }

    /** Pins the tier (tests, or a debug setting); null = detect. */
    @Volatile var override: Tier? = null

    @Volatile private var detected: Tier? = null
    @Volatile private var detectedFacts: Facts? = null

    fun tier(context: Context): Tier {
        override?.let { return it }
        detected?.let { return it }
        val f = facts(context)
        return classify(f).also {
            detected = it
            Log.i("DeviceTier", "tier $it from $f")
        }
    }

    fun profile(context: Context): Profile = profileFor(tier(context))

    /**
     * Pure classification:
     *  - LOW: a low-RAM device, under 4.5 GiB reported (a "4 GB" phone reports about 3.6) or at most 4 cores;
     *  - HIGH: at least 7 GiB (an "8 GB" phone reports about 7.3), 8 cores and 4K hardware decoding, or the same
     *    RAM with a known flagship SoC;
     *  - MID otherwise.
     */
    fun classify(f: Facts): Tier {
        val ramGiB = f.totalRamBytes.toDouble() / GIB
        if (f.lowRamDevice || ramGiB < 4.5 || f.cores in 1..4) return Tier.LOW
        if (ramGiB >= 7.0 && ((f.cores >= 8 && f.hwDecode4k) || isFlagshipSoc(f.socModel))) return Tier.HIGH
        return Tier.MID
    }

    /** Recent flagship SoCs (Snapdragon 8 Gen 2 and later, Tensor G3+, Dimensity 9200+, Exynos 2400+). */
    fun isFlagshipSoc(soc: String): Boolean {
        val s = soc.uppercase()
        val sm = Regex("^SM(\\d{4})").find(s)?.groupValues?.get(1)?.toIntOrNull()
        if (sm != null && sm in 8550..8999) return true
        if (Regex("^MT69(8[5-9]|9\\d)").containsMatchIn(s)) return true // Dimensity 9200 and later
        if (Regex("^S5E99[4-9]\\d").containsMatchIn(s)) return true // Exynos 2400 and later
        if (Regex("TENSOR G([3-9])").containsMatchIn(s)) return true
        return false
    }

    /** The facts for this phone (cached). */
    fun facts(context: Context): Facts {
        detectedFacts?.let { return it }
        val am = context.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        val soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.orEmpty() else ""
        return Facts(
            totalRamBytes = mi.totalMem,
            lowRamDevice = am?.isLowRamDevice == true,
            cores = Runtime.getRuntime().availableProcessors(),
            socModel = soc,
            hwDecode4k = hwDecode4k(),
        ).also { detectedFacts = it }
    }

    private fun hwDecode4k(): Boolean = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            !info.isEncoder && info.isHardwareAccelerated &&
                info.supportedTypes.any { t -> (t == MediaFormat.MIMETYPE_VIDEO_AVC || t == MediaFormat.MIMETYPE_VIDEO_HEVC) && decodes4k(info, t) }
        }
    } catch (t: Throwable) {
        Log.w("DeviceTier", "codec query failed: $t")
        false
    }

    private fun decodes4k(info: MediaCodecInfo, type: String): Boolean {
        val vc = info.getCapabilitiesForType(type).videoCapabilities ?: return false
        // Performance points (API 29) are the vendor's measured rates; fall back to the declared limits.
        val points = vc.supportedPerformancePoints
        if (!points.isNullOrEmpty()) {
            val uhd = MediaCodecInfo.VideoCapabilities.PerformancePoint(3840, 2160, 30)
            return points.any { it.covers(uhd) }
        }
        return vc.areSizeAndRateSupported(3840, 2160, 30.0)
    }
}
