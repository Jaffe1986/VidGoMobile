#include "AudioCleaner.h"

#include <rnnoise.h>

#include <algorithm>
#include <cmath>

namespace vtbd {

AudioCleaner::AudioCleaner(int channels) : m_channels(std::max(1, channels)) {
    for (int c = 0; c < m_channels; ++c) m_rnn.push_back(rnnoise_create(nullptr));
    m_in.resize(size_t(m_channels));
    m_out.resize(size_t(m_channels));
    m_dry.resize(size_t(m_channels));
    m_highPass.resize(size_t(m_channels));
    m_presence.resize(size_t(m_channels));
    m_mud.resize(size_t(m_channels));
    for (int c = 0; c < m_channels; ++c) {
        m_highPass[size_t(c)].set(EqBand::HighPass, 80.0, 0.0, 0.707, kRate);
        m_presence[size_t(c)].set(EqBand::Peak, 3500.0, 3.0, 0.9, kRate);
        m_mud[size_t(c)].set(EqBand::Peak, 300.0, -2.5, 1.0, kRate);
    }
    // The desktop denoiser's defaults are 12 dB and -50 dBFS. After RNNoise only a gentle 6 dB is needed.
    m_denoiser.configure(m_channels, kRate, 6.0, -60.0, true);
    reset();
}

AudioCleaner::~AudioCleaner() {
    for (DenoiseState *s : m_rnn) rnnoise_destroy(s);
}

void AudioCleaner::configure(float strength, bool enhanceVoice, bool repair) {
    m_strength = std::clamp(strength, 0.0f, 1.0f);
    m_enhance = enhanceVoice;
    m_repair = repair;
}

void AudioCleaner::reset() {
    for (int c = 0; c < m_channels; ++c) {
        rnnoise_destroy(m_rnn[size_t(c)]);
        m_rnn[size_t(c)] = rnnoise_create(nullptr);
        m_in[size_t(c)].clear();
        // Prime the output with one frame of silence. The cleaned sound then lags the input by kLatency
        // frames: this frame, RNNoise's own frame of delay and one more (measured on device). The dry path is
        // delayed by the same amount so the strength mix doesn't comb-filter.
        m_out[size_t(c)].assign(kFrame, 0.0f);
        m_dry[size_t(c)].assign(kLatency, 0.0f);
        m_highPass[size_t(c)].reset();
        m_presence[size_t(c)].reset();
        m_mud[size_t(c)].reset();
    }
    m_denoiser.reset();
}

float AudioCleaner::process(float *data, int frames) {
    float vadSum = 0;
    int vadCount = 0;
    float frame[kFrame];
    for (int c = 0; c < m_channels; ++c) {
        auto &in = m_in[size_t(c)];
        auto &out = m_out[size_t(c)];
        auto &dry = m_dry[size_t(c)];
        for (int i = 0; i < frames; ++i) in.push_back(data[size_t(i) * size_t(m_channels) + size_t(c)]);
        size_t used = 0;
        while (in.size() - used >= kFrame) {
            // RNNoise expects 16-bit scale.
            for (int i = 0; i < kFrame; ++i) frame[i] = in[used + size_t(i)] * 32768.0f;
            const float vad = rnnoise_process_frame(m_rnn[size_t(c)], frame, frame);
            vadSum += vad;
            ++vadCount;
            for (int i = 0; i < kFrame; ++i) out.push_back(frame[i] / 32768.0f);
            dry.insert(dry.end(), in.begin() + long(used), in.begin() + long(used) + kFrame);
            used += kFrame;
        }
        in.erase(in.begin(), in.begin() + long(used));
    }
    // Interleave the ready output (always at least `frames` thanks to the primed frame).
    m_scratch.assign(size_t(frames) * size_t(m_channels), 0.0f);
    for (int c = 0; c < m_channels; ++c) {
        auto &out = m_out[size_t(c)];
        const int n = std::min<int>(frames, int(out.size()));
        for (int i = 0; i < n; ++i) m_scratch[size_t(i) * size_t(m_channels) + size_t(c)] = out[size_t(i)];
        out.erase(out.begin(), out.begin() + n);
    }
    m_denoiser.process(m_scratch.data(), frames);
    if (m_repair) {
        repairClicks(m_scratch.data(), frames, m_channels, 0.5);
        repairClipping(m_scratch.data(), frames, m_channels, 0.5);
    }
    for (int c = 0; c < m_channels; ++c) {
        auto &dry = m_dry[size_t(c)];
        const int n = std::min<int>(frames, int(dry.size()));
        for (int i = 0; i < frames; ++i) {
            const size_t k = size_t(i) * size_t(m_channels) + size_t(c);
            float wet = m_scratch[k];
            if (m_enhance) wet = m_presence[size_t(c)].process(m_mud[size_t(c)].process(m_highPass[size_t(c)].process(wet)));
            const float d = i < n ? dry[size_t(i)] : 0.0f;
            data[k] = d + (wet - d) * m_strength;
        }
        dry.erase(dry.begin(), dry.begin() + n);
    }
    return vadCount ? vadSum / float(vadCount) : 0.0f;
}

std::vector<float> voiceActivity(const float *mono, int frames) {
    DenoiseState *s = rnnoise_create(nullptr);
    std::vector<float> out;
    float frame[AudioCleaner::kFrame];
    for (int pos = 0; pos + AudioCleaner::kFrame <= frames; pos += AudioCleaner::kFrame) {
        for (int i = 0; i < AudioCleaner::kFrame; ++i) frame[i] = mono[pos + i] * 32768.0f;
        out.push_back(rnnoise_process_frame(s, frame, frame));
    }
    rnnoise_destroy(s);
    return out;
}

} // namespace vtbd
