package com.videotbd.nativelib

/** RNNoise + desktop denoiser + repair + voice EQ on interleaved 48 kHz float ([LATENCY_FRAMES] of delay, wet and dry alike). */
class AudioCleaner(val channels: Int) : AutoCloseable {
    private var handle = NativeAudio.cleanerCreate(channels)

    fun configure(strength: Float, enhanceVoice: Boolean, repair: Boolean = true) = NativeAudio.cleanerConfigure(handle, strength, enhanceVoice, repair)

    /** Cleans [frames] interleaved frames of [data] in place; returns the mean voice probability. */
    fun process(data: FloatArray, frames: Int = data.size / channels): Float = NativeAudio.cleanerProcess(handle, data, frames)

    fun reset() = NativeAudio.cleanerReset(handle)

    override fun close() {
        if (handle != 0L) NativeAudio.cleanerDestroy(handle)
        handle = 0
    }

    companion object {
        const val RATE = 48_000
        /** The output lags the input by this many frames (30 ms at 48 kHz), cleaned and dry alike. */
        const val LATENCY_FRAMES = 1440

        /** Voice probability per 10 ms of mono 48 kHz audio. */
        fun voiceActivity(mono48k: FloatArray): FloatArray = NativeAudio.voiceActivity(mono48k, mono48k.size)
    }
}

/** EBU R128 / BS.1770 loudness (the desktop meter). */
class LoudnessMeter(val channels: Int, rate: Int) : AutoCloseable {
    private var handle = NativeAudio.loudnessCreate(channels, rate)
    fun add(data: FloatArray, frames: Int = data.size / channels) = NativeAudio.loudnessAdd(handle, data, frames)
    /** Integrated loudness in LUFS (-inf / very low for silence). */
    val integrated: Double get() = NativeAudio.loudnessIntegrated(handle)
    val momentary: Double get() = NativeAudio.loudnessMomentary(handle)
    override fun close() {
        if (handle != 0L) NativeAudio.loudnessDestroy(handle)
        handle = 0
    }
}

/** Band-limited streaming resampler for interleaved float. */
class Resampler(val channels: Int, val inRate: Int, val outRate: Int) : AutoCloseable {
    private var handle = NativeAudio.resamplerCreate(channels, inRate, outRate)
    fun process(data: FloatArray, frames: Int = data.size / channels): FloatArray = NativeAudio.resamplerProcess(handle, data, frames)
    fun flush(): FloatArray = NativeAudio.resamplerFlush(handle)
    override fun close() {
        if (handle != 0L) NativeAudio.resamplerDestroy(handle)
        handle = 0
    }
}

class VoiceFx(val channels: Int, rate: Int, val type: String) : AutoCloseable {
    private var handle = NativeAudio.voiceFxCreate(channels, rate, type)
    fun process(data: FloatArray, frames: Int = data.size / channels) = NativeAudio.voiceFxProcess(handle, data, frames)
    override fun close() {
        if (handle != 0L) NativeAudio.voiceFxDestroy(handle)
        handle = 0
    }

    companion object {
        val types = listOf("chipmunk", "deep", "robot", "echo", "reverb", "telephone", "megaphone")
    }
}

data class Beats(val bpm: Double, val beatsSeconds: List<Double>)

object BeatDetector {
    fun detect(mono: FloatArray, rate: Int): Beats {
        val r = NativeAudio.detectBeats(mono, mono.size, rate)
        return Beats(r.firstOrNull() ?: 0.0, r.drop(1))
    }
}
