#include "Resampler.h"

#include <algorithm>
#include <cmath>
#include <numbers>

namespace vtbd {

namespace {
double besselI0(double x) {
    double sum = 1.0, term = 1.0;
    for (int k = 1; k < 30; ++k) {
        term *= (x / (2.0 * k)) * (x / (2.0 * k));
        sum += term;
    }
    return sum;
}
} // namespace

Resampler::Resampler(int channels, int inRate, int outRate, int halfTaps)
    : m_channels(std::max(1, channels)), m_inRate(inRate), m_outRate(outRate) {
    m_step = double(inRate) / double(outRate);
    // The filter length counts in output samples: downsampling needs proportionally more input taps
    // for the same (narrow) transition band.
    m_half = std::max(4, int(std::ceil(halfTaps * std::max(1.0, m_step))));
    // Downsampling: cut below the output Nyquist (with a little room for the transition band).
    m_cutoff = std::min(1.0, 1.0 / m_step) * 0.95;
    m_table.resize(size_t(kPhases + 1) * size_t(2 * m_half));
    for (int p = 0; p <= kPhases; ++p) {
        const double frac = double(p) / kPhases;
        double sum = 0;
        for (int t = 0; t < 2 * m_half; ++t) {
            const double x = double(t - m_half + 1) - frac;
            const double v = kernel(x);
            m_table[size_t(p) * size_t(2 * m_half) + size_t(t)] = float(v);
            sum += v;
        }
        // Unity gain at DC for every phase.
        for (int t = 0; t < 2 * m_half; ++t) m_table[size_t(p) * size_t(2 * m_half) + size_t(t)] /= float(sum);
    }
    // Start with half a filter of silence so the first output is centred on the first input.
    m_history.assign(size_t(m_half - 1) * size_t(m_channels), 0.0f);
}

double Resampler::kernel(double x) const {
    const double beta = 8.0;
    const double r = x / m_half;
    if (std::abs(r) >= 1.0) return 0.0;
    const double w = besselI0(beta * std::sqrt(1.0 - r * r)) / besselI0(beta);
    const double s = x == 0.0 ? 1.0 : std::sin(std::numbers::pi * m_cutoff * x) / (std::numbers::pi * m_cutoff * x);
    return m_cutoff * s * w;
}

int Resampler::process(const float *in, int frames, std::vector<float> &out) {
    m_history.insert(m_history.end(), in, in + size_t(frames) * size_t(m_channels));
    const int available = int(m_history.size() / size_t(m_channels));
    const int taps = 2 * m_half;
    int produced = 0;
    // Output frame at m_pos needs input frames floor(m_pos) - half + 1 .. floor(m_pos) + half.
    while (true) {
        const int base = int(std::floor(m_pos));
        if (base + m_half >= available) break;
        const double frac = m_pos - base;
        const int phase = int(std::lround(frac * kPhases));
        const float *k = &m_table[size_t(phase) * size_t(taps)];
        const int first = base - m_half + 1;
        for (int c = 0; c < m_channels; ++c) {
            double acc = 0;
            for (int t = 0; t < taps; ++t) {
                const int i = first + t;
                if (i >= 0) acc += double(k[t]) * m_history[size_t(i) * size_t(m_channels) + size_t(c)];
            }
            out.push_back(float(acc));
        }
        ++produced;
        m_pos += m_step;
    }
    // Drop input no longer needed.
    const int keepFrom = std::max(0, int(std::floor(m_pos)) - m_half + 1);
    if (keepFrom > 0) {
        m_history.erase(m_history.begin(), m_history.begin() + long(keepFrom) * m_channels);
        m_pos -= keepFrom;
    }
    return produced;
}

int Resampler::flush(std::vector<float> &out) {
    std::vector<float> silence(size_t(m_half) * 2 * size_t(m_channels), 0.0f);
    return process(silence.data(), m_half * 2, out);
}

} // namespace vtbd
