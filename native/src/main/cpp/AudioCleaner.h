// The "Clean audio" chain: RNNoise (a small recurrent neural network trained on speech in noise),
// then the desktop Denoiser on what remains, then click and clipping repair, an optional voice
// enhancement EQ, and a wet/dry strength mix. Works on interleaved float at 48 kHz (the engine's rate).
//
// RNNoise works on 10 ms frames (480 samples); the output lags the input by kLatency (1440 frames, 30 ms).
// The dry signal is delayed to match, so the strength mix lines up. Callers that need sync compensate.
#pragma once

#include "Resampler.h"
#include "dsp.h"
#include "ported/AudioRepair.h"

#include <vector>

struct DenoiseState;

namespace vtbd {

class AudioCleaner {
public:
    static constexpr int kRate = 48000;
    static constexpr int kFrame = 480;
    /// Frames the output lags the input (cleaned and dry alike).
    static constexpr int kLatency = 3 * kFrame;

    explicit AudioCleaner(int channels);
    ~AudioCleaner();
    AudioCleaner(const AudioCleaner &) = delete;
    AudioCleaner &operator=(const AudioCleaner &) = delete;

    void configure(float strength, bool enhanceVoice, bool repair);
    void reset();
    /// Cleans in place. Returns the mean voice probability RNNoise saw (0..1) over the frames completed.
    float process(float *interleaved, int frames);

private:
    int m_channels;
    float m_strength = 0.8f;
    bool m_enhance = false;
    bool m_repair = true;
    std::vector<DenoiseState *> m_rnn;
    std::vector<std::vector<float>> m_in;   ///< per channel: input waiting for a full frame
    std::vector<std::vector<float>> m_out;  ///< per channel: cleaned output ready
    std::vector<std::vector<float>> m_dry;  ///< per channel: delayed dry signal (same latency)
    Denoiser m_denoiser;
    std::vector<Biquad> m_highPass, m_presence, m_mud;
    std::vector<float> m_scratch;
};

/// Voice probability per 10 ms frame of mono 48 kHz audio (for Scan audio, silence removal and ducking).
std::vector<float> voiceActivity(const float *mono, int frames);

} // namespace vtbd
