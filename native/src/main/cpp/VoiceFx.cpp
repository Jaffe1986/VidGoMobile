#include "VoiceFx.h"

#include <cmath>
#include <numbers>

namespace vtbd {

void PitchShifter::init(int rate, double ratio) {
    m_ratio = ratio;
    m_window = rate * 0.05; // 50 ms grains
    m_buf.assign(size_t(m_window * 2 + 8), 0.0f);
    m_write = 0;
    m_phase = 0;
}

float PitchShifter::process(float x) {
    const size_t n = m_buf.size();
    m_buf[m_write] = x;
    // The read heads move through the window at (1 - ratio) per sample relative to the writer.
    m_phase += 1.0 - m_ratio;
    while (m_phase < 0) m_phase += m_window;
    while (m_phase >= m_window) m_phase -= m_window;
    auto read = [&](double delay) {
        double pos = double(m_write) - delay;
        while (pos < 0) pos += double(n);
        const size_t i = size_t(pos) % n;
        const double f = pos - std::floor(pos);
        return float(m_buf[i] * (1 - f) + m_buf[(i + 1) % n] * f);
    };
    const double d1 = m_phase + 1;
    const double d2 = std::fmod(m_phase + m_window / 2, m_window) + 1;
    // Each head fades out as it wraps (triangular windows that sum to 1).
    const double w1 = 1.0 - std::abs(2.0 * m_phase / m_window - 1.0);
    const float y = float(read(d1) * w1 + read(d2) * (1.0 - w1));
    m_write = (m_write + 1) % n;
    return y;
}

VoiceFx::VoiceFx(int channels, int rate, const std::string &type) : m_type(type), m_channels(std::max(1, channels)), m_rate(rate) {
    const size_t c = size_t(m_channels);
    m_pitch.resize(c);
    m_bp1.resize(c);
    m_bp2.resize(c);
    m_reverb.resize(c);
    m_delay.assign(c, std::vector<float>(size_t(rate * 0.28), 0.0f));
    for (size_t i = 0; i < c; ++i) {
        if (type == "chipmunk") m_pitch[i].init(rate, 1.6);
        else if (type == "deep") m_pitch[i].init(rate, 0.72);
        else if (type == "robot") m_pitch[i].init(rate, 1.0);
        if (type == "telephone") {
            m_bp1[i].set(EqBand::HighPass, 400, 0, 0.7, rate);
            m_bp2[i].set(EqBand::LowPass, 3200, 0, 0.7, rate);
        } else if (type == "megaphone") {
            m_bp1[i].set(EqBand::HighPass, 600, 0, 0.9, rate);
            m_bp2[i].set(EqBand::Peak, 2000, 9, 1.2, rate);
        } else if (type == "deep") {
            m_bp1[i].set(EqBand::LowShelf, 200, 3, 0.7, rate);
        }
        m_reverb[i].init(rate, (i % 2) ? 23 : 0);
        m_reverb[i].setRoom(0.85f, 0.4f);
    }
}

void VoiceFx::process(float *data, int frames) {
    const size_t nc = size_t(m_channels);
    for (int s = 0; s < frames; ++s) {
        // Robot: ring modulation at 50 Hz.
        const double ring = std::sin(m_ringPhase);
        m_ringPhase += 2.0 * std::numbers::pi * 50.0 / m_rate;
        if (m_ringPhase > 2.0 * std::numbers::pi) m_ringPhase -= 2.0 * std::numbers::pi;
        for (size_t c = 0; c < nc; ++c) {
            float &x = data[size_t(s) * nc + c];
            if (m_type == "chipmunk") {
                x = m_pitch[c].process(x);
            } else if (m_type == "deep") {
                x = m_bp1[c].process(m_pitch[c].process(x));
            } else if (m_type == "robot") {
                x = float(x * (0.3 + 0.7 * ring));
            } else if (m_type == "telephone") {
                x = std::tanh(m_bp2[c].process(m_bp1[c].process(x)) * 2.0f) * 0.7f;
            } else if (m_type == "megaphone") {
                x = std::tanh(m_bp2[c].process(m_bp1[c].process(x)) * 4.0f) * 0.6f;
            } else if (m_type == "echo") {
                auto &d = m_delay[c];
                const float echoed = d[m_delayPos];
                d[m_delayPos] = x + echoed * 0.45f;
                x = x + echoed * 0.5f;
            } else if (m_type == "reverb") {
                x = x * 0.75f + m_reverb[c].process(x) * 0.9f;
            }
        }
        if (!m_delay.empty() && ++m_delayPos >= m_delay[0].size()) m_delayPos = 0;
    }
}

} // namespace vtbd
