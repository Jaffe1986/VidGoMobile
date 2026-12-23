// JNI bindings for com.videotbd.nativelib.NativeAudio. Handles are C++ objects owned by Kotlin wrappers
// (AutoCloseable), passed as jlong.
#include "AudioCleaner.h"
#include "Beats.h"
#include "Resampler.h"
#include "VoiceFx.h"
#include "SpeechToText.h"
#include "ported/Loudness.h"

#include <jni.h>

#include <cstdio>
#include <string>
#include <vector>

using namespace vtbd;

namespace {

struct FloatArray {
    JNIEnv *env;
    jfloatArray array;
    float *data;
    FloatArray(JNIEnv *e, jfloatArray a) : env(e), array(a), data(static_cast<float *>(e->GetPrimitiveArrayCritical(a, nullptr))) {}
    ~FloatArray() { env->ReleasePrimitiveArrayCritical(array, data, 0); }
};

jfloatArray toJava(JNIEnv *env, const std::vector<float> &v) {
    jfloatArray out = env->NewFloatArray(jsize(v.size()));
    if (!v.empty()) env->SetFloatArrayRegion(out, 0, jsize(v.size()), v.data());
    return out;
}

std::string str(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

void jsonString(std::string &out, const std::string &s) {
    out += '"';
    for (unsigned char c : s) {
        switch (c) {
        case '"': out += "\\\""; break;
        case '\\': out += "\\\\"; break;
        case '\n': out += "\\n"; break;
        case '\r': out += "\\r"; break;
        case '\t': out += "\\t"; break;
        default:
            if (c < 0x20) {
                char buf[8];
                std::snprintf(buf, sizeof buf, "\\u%04x", c);
                out += buf;
            } else out += char(c);
        }
    }
    out += '"';
}

/// Whisper can split a multi-byte UTF-8 character across tokens; Java's modified UTF-8 must not see
/// broken sequences, so invalid bytes are dropped.
std::string validUtf8(const std::string &s) {
    std::string out;
    size_t i = 0;
    while (i < s.size()) {
        const unsigned char c = s[i];
        size_t len = c < 0x80 ? 1 : (c >> 5) == 6 ? 2 : (c >> 4) == 14 ? 3 : (c >> 3) == 30 ? 4 : 0;
        bool ok = len > 0 && i + len <= s.size();
        for (size_t k = 1; ok && k < len; ++k) ok = (static_cast<unsigned char>(s[i + k]) >> 6) == 2;
        if (ok) { out.append(s, i, len); i += len; } else ++i;
    }
    return out;
}

jstring newString(JNIEnv *env, const std::string &utf8) {
    // Build from UTF-16 to be safe with characters outside the BMP.
    std::u16string u16;
    const std::string s = validUtf8(utf8);
    for (size_t i = 0; i < s.size();) {
        const unsigned char c = s[i];
        char32_t cp;
        size_t len;
        if (c < 0x80) { cp = c; len = 1; }
        else if ((c >> 5) == 6) { cp = c & 0x1F; len = 2; }
        else if ((c >> 4) == 14) { cp = c & 0x0F; len = 3; }
        else { cp = c & 0x07; len = 4; }
        for (size_t k = 1; k < len; ++k) cp = (cp << 6) | (static_cast<unsigned char>(s[i + k]) & 0x3F);
        i += len;
        if (cp >= 0x10000) {
            cp -= 0x10000;
            u16 += char16_t(0xD800 + (cp >> 10));
            u16 += char16_t(0xDC00 + (cp & 0x3FF));
        } else u16 += char16_t(cp);
    }
    return env->NewString(reinterpret_cast<const jchar *>(u16.data()), jsize(u16.size()));
}

} // namespace

extern "C" {

// ---- AudioCleaner ----------------------------------------------------------------------------------

JNIEXPORT jlong JNICALL Java_com_videotbd_nativelib_NativeAudio_cleanerCreate(JNIEnv *, jobject, jint channels) {
    return reinterpret_cast<jlong>(new AudioCleaner(channels));
}
JNIEXPORT void JNICALL Java_com_videotbd_nativelib_NativeAudio_cleanerConfigure(JNIEnv *, jobject, jlong h, jfloat strength, jboolean enhance, jboolean repair) {
    reinterpret_cast<AudioCleaner *>(h)->configure(strength, enhance, repair);
}
JNIEXPORT jfloat JNICALL Java_com_videotbd_nativelib_NativeAudio_cleanerProcess(JNIEnv *env, jobject, jlong h, jfloatArray data, jint frames) {
    FloatArray a(env, data);
    return reinterpret_cast<AudioCleaner *>(h)->process(a.data, frames);
}
JNIEXPORT void JNICALL Java_com_videotbd_nativelib_NativeAudio_cleanerReset(JNIEnv *, jobject, jlong h) {
    reinterpret_cast<AudioCleaner *>(h)->reset();
}
JNIEXPORT void JNICALL Java_com_videotbd_nativelib_NativeAudio_cleanerDestroy(JNIEnv *, jobject, jlong h) {
    delete reinterpret_cast<AudioCleaner *>(h);
}
JNIEXPORT jfloatArray JNICALL Java_com_videotbd_nativelib_NativeAudio_voiceActivity(JNIEnv *env, jobject, jfloatArray mono, jint frames) {
    std::vector<float> vad;
    {
        FloatArray a(env, mono);
        vad = voiceActivity(a.data, frames);
    }
    return toJava(env, vad);
}

// ---- Loudness --------------------------------------------------------------------------------------

JNIEXPORT jlong JNICALL Java_com_videotbd_nativelib_NativeAudio_loudnessCreate(JNIEnv *, jobject, jint channels, jint rate) {
    return reinterpret_cast<jlong>(new LoudnessMeter(channels, rate));
}
JNIEXPORT void JNICALL Java_com_videotbd_nativelib_NativeAudio_loudnessAdd(JNIEnv *env, jobject, jlong h, jfloatArray data, jint frames) {
    FloatArray a(env, data);
    reinterpret_cast<LoudnessMeter *>(h)->add(a.data, frames);
}
JNIEXPORT jdouble JNICALL Java_com_videotbd_nativelib_NativeAudio_loudnessIntegrated(JNIEnv *, jobject, jlong h) {
    return reinterpret_cast<LoudnessMeter *>(h)->integrated();
}
JNIEXPORT jdouble JNICALL Java_com_videotbd_nativelib_NativeAudio_loudnessMomentary(JNIEnv *, jobject, jlong h) {
    return reinterpret_cast<LoudnessMeter *>(h)->momentary();
}
JNIEXPORT void JNICALL Java_com_videotbd_nativelib_NativeAudio_loudnessDestroy(JNIEnv *, jobject, jlong h) {
    delete reinterpret_cast<LoudnessMeter *>(h);
}

// ---- Resampler -------------------------------------------------------------------------------------

JNIEXPORT jlong JNICALL Java_com_videotbd_nativelib_NativeAudio_resamplerCreate(JNIEnv *, jobject, jint channels, jint inRate, jint outRate) {
    return reinterpret_cast<jlong>(new Resampler(channels, inRate, outRate));
}
JNIEXPORT jfloatArray JNICALL Java_com_videotbd_nativelib_NativeAudio_resamplerProcess(JNIEnv *env, jobject, jlong h, jfloatArray data, jint frames) {
    auto *r = reinterpret_cast<Resampler *>(h);
    std::vector<float> out;
    {
        FloatArray a(env, data);
        r->process(a.data, frames, out);
    }
    return toJava(env, out);
}
JNIEXPORT jfloatArray JNICALL Java_com_videotbd_nativelib_NativeAudio_resamplerFlush(JNIEnv *env, jobject, jlong h) {
    std::vector<float> out;
    reinterpret_cast<Resampler *>(h)->flush(out);
    return toJava(env, out);
}
JNIEXPORT void JNICALL Java_com_videotbd_nativelib_NativeAudio_resamplerDestroy(JNIEnv *, jobject, jlong h) {
    delete reinterpret_cast<Resampler *>(h);
}

// ---- Voice effects ---------------------------------------------------------------------------------

JNIEXPORT jlong JNICALL Java_com_videotbd_nativelib_NativeAudio_voiceFxCreate(JNIEnv *env, jobject, jint channels, jint rate, jstring type) {
    return reinterpret_cast<jlong>(new VoiceFx(channels, rate, str(env, type)));
}
JNIEXPORT void JNICALL Java_com_videotbd_nativelib_NativeAudio_voiceFxProcess(JNIEnv *env, jobject, jlong h, jfloatArray data, jint frames) {
    FloatArray a(env, data);
    reinterpret_cast<VoiceFx *>(h)->process(a.data, frames);
}
JNIEXPORT void JNICALL Java_com_videotbd_nativelib_NativeAudio_voiceFxDestroy(JNIEnv *, jobject, jlong h) {
    delete reinterpret_cast<VoiceFx *>(h);
}

// ---- Beats -----------------------------------------------------------------------------------------

JNIEXPORT jdoubleArray JNICALL Java_com_videotbd_nativelib_NativeAudio_detectBeats(JNIEnv *env, jobject, jfloatArray mono, jint frames, jint rate) {
    BeatResult r;
    {
        FloatArray a(env, mono);
        r = detectBeats(a.data, frames, rate);
    }
    std::vector<double> out;
    out.push_back(r.bpm);
    out.insert(out.end(), r.beats.begin(), r.beats.end());
    jdoubleArray arr = env->NewDoubleArray(jsize(out.size()));
    env->SetDoubleArrayRegion(arr, 0, jsize(out.size()), out.data());
    return arr;
}

// ---- Whisper ---------------------------------------------------------------------------------------

/// Returns JSON: {"ok":true,"language":"en","segments":[{"start":0.0,"end":1.2,"text":"..","words":[{"text":"..","start":..,"end":..,"p":..}]}]}
JNIEXPORT jstring JNICALL Java_com_videotbd_nativelib_NativeAudio_whisperTranscribe(JNIEnv *env, jobject, jfloatArray audio, jstring model,
                                                                                  jstring language, jint maxChars, jint threads, jobject listener,
                                                                                  jstring prompt) {
    const jsize n = env->GetArrayLength(audio);
    std::vector<float> samples(static_cast<size_t>(n));
    env->GetFloatArrayRegion(audio, 0, n, samples.data());
    jmethodID onProgress = nullptr;
    if (listener) onProgress = env->GetMethodID(env->GetObjectClass(listener), "onProgress", "(D)Z");
    std::function<bool(double)> progress = [&](double f) -> bool {
        if (!listener || !onProgress) return true;
        const jboolean keep = env->CallBooleanMethod(listener, onProgress, jdouble(f));
        if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
        return keep;
    };
    const TranscribeResult r = transcribe(samples, str(env, model), str(env, language), maxChars, threads, progress, str(env, prompt));
    std::string out = "{\"ok\":";
    out += r.ok ? "true" : "false";
    out += ",\"cancelled\":";
    out += r.cancelled ? "true" : "false";
    out += ",\"error\":";
    jsonString(out, r.error);
    out += ",\"language\":";
    jsonString(out, r.language);
    out += ",\"segments\":[";
    char num[64];
    for (size_t i = 0; i < r.segments.size(); ++i) {
        const Segment &s = r.segments[i];
        if (i) out += ',';
        std::snprintf(num, sizeof num, "{\"start\":%.3f,\"end\":%.3f,\"text\":", s.start, s.end);
        out += num;
        jsonString(out, validUtf8(s.text));
        out += ",\"words\":[";
        for (size_t w = 0; w < s.words.size(); ++w) {
            if (w) out += ',';
            out += "{\"text\":";
            jsonString(out, validUtf8(s.words[w].text));
            const WordTime &wt = s.words[w];
            char extra[96];
            std::snprintf(num, sizeof num, ",\"start\":%.3f,\"end\":%.3f,\"p\":%.3f", wt.start, wt.end, wt.p);
            std::snprintf(extra, sizeof extra, ",\"t0\":%.3f,\"t1\":%.3f,\"dtw\":%.3f}", wt.t0, wt.t1, wt.dtw);
            out += num;
            out += extra;
        }
        out += "]}";
    }
    out += "]}";
    return newString(env, out);
}

} // extern "C"
