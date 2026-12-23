#include "SpeechToText.h"

#include <whisper.h>

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <sched.h>
#include <thread>

namespace vtbd {

namespace {
void quietLog(enum ggml_log_level, const char *, void *) {}

struct Callbacks {
    const std::function<bool(double)> *progress = nullptr;
    std::atomic<bool> stop{false};
};

std::string baseName(const std::string &path) {
    const size_t slash = path.find_last_of("/\\");
    return slash == std::string::npos ? path : path.substr(slash + 1);
}

/// DTW alignment heads for the model, by name. Quantized files (ggml-base-q5_1.bin) share the heads of
/// their unquantized model.
bool alignmentHeads(const std::string &file, whisper_alignment_heads_preset &preset) {
    const bool en = file.find(".en") != std::string::npos;
    struct Entry { const char *size; whisper_alignment_heads_preset multi, english; };
    static const Entry entries[] = {
        {"ggml-tiny", WHISPER_AHEADS_TINY, WHISPER_AHEADS_TINY_EN},
        {"ggml-base", WHISPER_AHEADS_BASE, WHISPER_AHEADS_BASE_EN},
        {"ggml-small", WHISPER_AHEADS_SMALL, WHISPER_AHEADS_SMALL_EN},
        {"ggml-medium", WHISPER_AHEADS_MEDIUM, WHISPER_AHEADS_MEDIUM_EN},
    };
    for (const Entry &e : entries) {
        const std::string prefix = e.size;
        if (file.rfind(prefix, 0) == 0 && (file.size() == prefix.size() || file[prefix.size()] == '.' || file[prefix.size()] == '-')) {
            preset = en ? e.english : e.multi;
            return true;
        }
    }
    return false;
}

/// Cores this process may run on. Android often confines apps to a subset (0-5 of 8 on a Snapdragon 8
/// Elite), and ggml's spinning threads on more threads than cores are many times slower.
int usableCores() {
    cpu_set_t set;
    CPU_ZERO(&set);
    if (sched_getaffinity(0, sizeof set, &set) == 0) {
        const int n = CPU_COUNT(&set);
        if (n > 0) return n;
    }
    return std::max(1, int(std::thread::hardware_concurrency()));
}

std::string trim(const std::string &s) {
    const size_t a = s.find_first_not_of(" \t\n\r");
    if (a == std::string::npos) return {};
    const size_t b = s.find_last_not_of(" \t\n\r");
    return s.substr(a, b - a + 1);
}
} // namespace

TranscribeResult transcribe(const std::vector<float> &audio, const std::string &modelPath, const std::string &language,
                            int maxCharacters, int threads, const std::function<bool(double)> &progress,
                            const std::string &initialPrompt) {
    TranscribeResult result;
    if (FILE *f = std::fopen(modelPath.c_str(), "rb")) std::fclose(f);
    else { result.error = "The speech model is missing."; return result; }
    if (audio.empty()) { result.ok = true; return result; }
    whisper_log_set(quietLog, nullptr);
    whisper_context_params contextParams = whisper_context_default_params();
    contextParams.use_gpu = false;
    whisper_alignment_heads_preset preset{};
    if (alignmentHeads(baseName(modelPath), preset)) {
        contextParams.dtw_token_timestamps = true;
        contextParams.dtw_aheads_preset = preset;
        contextParams.flash_attn = false; // (DTW doesn't work with it)
    }
    const bool aligned = contextParams.dtw_token_timestamps;
    whisper_context *context = whisper_init_from_file_with_params(modelPath.c_str(), contextParams);
    if (!context) { result.error = "The speech model could not be loaded."; return result; }

    Callbacks callbacks;
    callbacks.progress = &progress;
    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = std::max(1, threads > 0 ? std::min(threads, usableCores()) : usableCores());
    params.print_progress = false;
    params.print_realtime = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = false;
    params.language = language.empty() ? "auto" : language.c_str();
    if (!initialPrompt.empty()) params.initial_prompt = initialPrompt.c_str();
    params.detect_language = false;
    params.token_timestamps = true;
    params.max_len = std::max(0, maxCharacters);
    params.split_on_word = true;
    params.progress_callback = [](whisper_context *, whisper_state *, int percent, void *user) {
        auto *c = static_cast<Callbacks *>(user);
        if (c->progress && *c->progress && !(*c->progress)(percent / 100.0)) c->stop = true;
    };
    params.progress_callback_user_data = &callbacks;
    params.abort_callback = [](void *user) { return static_cast<Callbacks *>(user)->stop.load(); };
    params.abort_callback_user_data = &callbacks;
    const int status = whisper_full(context, params, audio.data(), int(audio.size()));
    if (callbacks.stop || status != 0) {
        whisper_free(context);
        result.cancelled = callbacks.stop;
        if (!callbacks.stop) result.error = "Transcription failed (" + std::to_string(status) + ").";
        return result;
    }
    const int langId = whisper_full_lang_id(context);
    if (langId >= 0) result.language = whisper_lang_str(langId);
    const whisper_token eot = whisper_token_eot(context);
    const int count = whisper_full_n_segments(context);
    for (int i = 0; i < count; ++i) {
        const std::string text = trim(whisper_full_get_segment_text(context, i));
        if (text.empty()) continue;
        // Times come in hundredths of a second. A segment's own start is often the start of its 30 s
        // window; its words' times are closer (desktop logic, unchanged).
        int64_t t0 = whisper_full_get_segment_t0(context, i);
        int64_t t1 = whisper_full_get_segment_t1(context, i);
        int64_t first = -1, last = -1;
        Segment seg;
        WordTime word;
        bool inWord = false;
        auto flush = [&] {
            if (inWord && !trim(word.text).empty()) {
                word.text = trim(word.text);
                seg.words.push_back(word);
            }
            inWord = false;
            word = WordTime();
        };
        for (int t = 0; t < whisper_full_n_tokens(context, i); ++t) {
            const whisper_token_data token = whisper_full_get_token_data(context, i, t);
            if (token.id >= eot) continue; // timestamps and other special tokens
            const int64_t start = aligned && token.t_dtw >= 0 ? token.t_dtw : token.t0;
            const int64_t end = aligned && token.t_dtw >= 0 ? token.t_dtw : token.t1;
            const std::string piece = whisper_full_get_token_text(context, i, t);
            // A token starting with a space starts a new word.
            if (!piece.empty() && piece[0] == ' ') flush();
            if (!inWord) {
                inWord = true;
                word.start = std::max<int64_t>(0, start) / 100.0;
                word.p = token.p;
                word.t0 = token.t0 / 100.0;
                word.dtw = token.t_dtw / 100.0;
            } else {
                word.p = std::min(word.p, token.p);
            }
            word.text += piece;
            word.end = std::max<int64_t>(start, end) / 100.0;
            word.t1 = token.t1 / 100.0;
            if (start < 0 || end < start) continue;
            if (first < 0) first = start;
            last = std::max(last, end);
        }
        flush();
        if (first >= t0 && first < t1) t0 = first;
        if (last > t0 && last <= t1) t1 = last;
        seg.start = t0 / 100.0;
        seg.end = t1 / 100.0;
        seg.text = text;
        // DTW gives a single time per token: make words end where the next begins (capped at the segment end).
        for (size_t w = 0; w < seg.words.size(); ++w) {
            WordTime &wt = seg.words[w];
            const double next = w + 1 < seg.words.size() ? seg.words[w + 1].start : seg.end;
            if (wt.end <= wt.start) wt.end = std::max(wt.start + 0.05, std::min(next, wt.start + 1.0));
            wt.start = std::clamp(wt.start, seg.start, seg.end);
            wt.end = std::clamp(wt.end, wt.start, std::max(seg.end, wt.start));
        }
        result.segments.push_back(std::move(seg));
    }
    whisper_free(context);
    if (progress) progress(1.0);
    result.ok = true;
    return result;
}

} // namespace vtbd
