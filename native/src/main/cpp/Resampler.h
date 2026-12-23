// Streaming band-limited resampler (windowed sinc, Kaiser window, any ratio), interleaved float.
// Replaces the desktop's 7-tap FIR + 3:1 decimation for speech (SpeechToText.cpp) with a proper
// anti-aliasing filter, and converts every decoded source to the engine's 48 kHz.
#pragma once

#include <vector>

namespace vtbd {

class Resampler {
public:
    Resampler(int channels, int inRate, int outRate, int halfTaps = 16);
    /// Feeds @p frames input frames; appends the produced output frames to @p out. Returns frames produced.
    int process(const float *in, int frames, std::vector<float> &out);
    /// Flushes the filter's tail (call once at the end of the stream).
    int flush(std::vector<float> &out);
    int channels() const { return m_channels; }

private:
    double kernel(double x) const;
    int m_channels, m_inRate, m_outRate, m_half;
    double m_step;   ///< input frames per output frame
    double m_cutoff; ///< as a fraction of the input Nyquist
    double m_pos = 0; ///< position of the next output frame in the history buffer
    static constexpr int kPhases = 512;
    std::vector<float> m_table; ///< kernel at kPhases + 1 fractional offsets, 2 * half taps each
    std::vector<float> m_history; ///< interleaved input not yet fully used
};

} // namespace vtbd
