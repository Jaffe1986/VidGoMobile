package com.videotbd.nativelib

/** Raw JNI entry points. Use the wrappers ([AudioCleaner], [LoudnessMeter], ...) which own the handles. */
object NativeAudio {
    init {
        System.loadLibrary("videotbd_native")
    }

    fun interface ProgressListener {
        /** [fraction] 0..1. Return false to stop. */
        fun onProgress(fraction: Double): Boolean
    }

    external fun cleanerCreate(channels: Int): Long
    external fun cleanerConfigure(handle: Long, strength: Float, enhanceVoice: Boolean, repair: Boolean)
    external fun cleanerProcess(handle: Long, data: FloatArray, frames: Int): Float
    external fun cleanerReset(handle: Long)
    external fun cleanerDestroy(handle: Long)
    external fun voiceActivity(mono48k: FloatArray, frames: Int): FloatArray

    external fun loudnessCreate(channels: Int, rate: Int): Long
    external fun loudnessAdd(handle: Long, data: FloatArray, frames: Int)
    external fun loudnessIntegrated(handle: Long): Double
    external fun loudnessMomentary(handle: Long): Double
    external fun loudnessDestroy(handle: Long)

    external fun resamplerCreate(channels: Int, inRate: Int, outRate: Int): Long
    external fun resamplerProcess(handle: Long, data: FloatArray, frames: Int): FloatArray
    external fun resamplerFlush(handle: Long): FloatArray
    external fun resamplerDestroy(handle: Long)

    external fun voiceFxCreate(channels: Int, rate: Int, type: String): Long
    external fun voiceFxProcess(handle: Long, data: FloatArray, frames: Int)
    external fun voiceFxDestroy(handle: Long)

    external fun detectBeats(mono: FloatArray, frames: Int, rate: Int): DoubleArray

    /** [prompt]: text whisper continues from; a verbatim-style prompt makes it keep filler words ("um", "uh"). */
    external fun whisperTranscribe(audio16k: FloatArray, modelPath: String, language: String, maxChars: Int, threads: Int, listener: ProgressListener?, prompt: String?): String

    fun whisperTranscribe(audio16k: FloatArray, modelPath: String, language: String, maxChars: Int, threads: Int, listener: ProgressListener?): String =
        whisperTranscribe(audio16k, modelPath, language, maxChars, threads, listener, null)
}
