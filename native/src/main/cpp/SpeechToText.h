// Speech to text with whisper.cpp: a port of the desktop SpeechToText.cpp `transcribe` (same parameters:
// greedy, token timestamps, DTW-aligned times for known models, split on words, max_len), which also
// returns per-word times for word highlighting and text-based editing.
#pragma once

#include <functional>
#include <string>
#include <vector>

namespace vtbd {

struct WordTime {
    std::string text;
    double start = 0, end = 0;
    float p = 1;
    /// The two timing methods, for diagnostics: whisper's token timestamps (t0/t1) and DTW alignment.
    double t0 = -1, t1 = -1, dtw = -1;
};

struct Segment {
    double start = 0, end = 0;
    std::string text;
    std::vector<WordTime> words;
};

struct TranscribeResult {
    bool ok = false;
    bool cancelled = false;
    std::string error;
    std::string language;
    std::vector<Segment> segments;
};

/// @p audio: 16 kHz mono float. @p language: "auto" or a code. @p progress gets 0..1 and returns false to stop.
TranscribeResult transcribe(const std::vector<float> &audio, const std::string &modelPath, const std::string &language,
                            int maxCharacters, int threads, const std::function<bool(double)> &progress);

} // namespace vtbd
