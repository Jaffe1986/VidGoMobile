// Ported unchanged from the desktop VideoTBD (src/engine/AudioRepair.cpp); only the MLT filter wrappers are left out.
#include "AudioRepair.h"

#include <algorithm>
#include <cmath>
#include <numbers>

namespace vtbd {

// --- Denoiser ------------------------------------------------------------------------------

void Denoiser::configure(int channels, int sampleRate, double reductionDb, double floorDb, bool adaptive)
{
    const bool changed = channels != m_channels || sampleRate != m_rate;
    m_channels = std::max(1, channels);
    m_rate = std::max(8000, sampleRate);
    m_minGain = std::pow(10.0, -std::clamp(reductionDb, 0.0, 96.0) / 20.0);
    m_startFloor = std::pow(10.0, std::clamp(floorDb, -120.0, 0.0) / 20.0);
    m_adaptive = adaptive;
    if (!changed && !m_lowPasses.empty())
        return;
    // Butterworth low-passes an octave apart from 100 Hz.
    m_lowPasses.clear();
    for (double cutoff = 100.0; cutoff < m_rate * 0.3; cutoff *= 2.0) {
        const double w0 = 2.0 * std::numbers::pi * cutoff / m_rate;
        const double alpha = std::sin(w0) / (2.0 * std::numbers::sqrt2 / 2.0);
        const double a0 = 1.0 + alpha;
        const double c = std::cos(w0);
        m_lowPasses.push_back({(1.0 - c) / 2.0 / a0, (1.0 - c) / a0, (1.0 - c) / 2.0 / a0, -2.0 * c / a0, (1.0 - alpha) / a0});
    }
    reset();
}

void Denoiser::reset()
{
    // Each band's share of the starting floor, as if the noise were white.
    const size_t bands = m_lowPasses.size() + 1;
    const double bandFloor = m_startFloor / std::sqrt(double(bands));
    m_filters.assign(size_t(m_channels) * m_lowPasses.size(), LowPassState());
    m_state.assign(size_t(m_channels) * bands, State());
    for (State &s : m_state) {
        s.envelope = bandFloor;
        s.windowMin = bandFloor;
        s.previousMin = bandFloor;
    }
}

void Denoiser::process(float *data, int frames)
{
    if (m_lowPasses.empty())
        return;
    const size_t crossovers = m_lowPasses.size();
    const size_t bands = crossovers + 1;
    std::vector<double> low(crossovers);
    // Envelope ~40 ms; gain opens in ~5 ms and closes in ~80 ms. The noise
    // floor is the lowest envelope over the last one to two windows of
    // 0.75 s (minimum statistics), or the given floor's share per band.
    const double envelopeKeep = std::exp(-1.0 / (0.040 * m_rate));
    const double openKeep = std::exp(-1.0 / (0.005 * m_rate));
    const double closeKeep = std::exp(-1.0 / (0.080 * m_rate));
    const int window = int(0.75 * m_rate);
    const double fixedFloor = m_startFloor / std::sqrt(double(bands));
    for (int i = 0; i < frames; ++i) {
        for (int c = 0; c < m_channels; ++c) {
            float &sample = data[size_t(i) * size_t(m_channels) + size_t(c)];
            const double x = sample;
            for (size_t k = 0; k < crossovers; ++k) {
                const Biquad &f = m_lowPasses[k];
                LowPassState &z = m_filters[size_t(c) * crossovers + k];
                const double y = f.b0 * x + z.z[0];
                z.z[0] = f.b1 * x - f.a1 * y + z.z[1];
                z.z[1] = f.b2 * x - f.a2 * y;
                low[k] = y;
            }
            double out = x;
            for (size_t b = 0; b < bands; ++b) {
                // Band b: between low-pass b-1 and low-pass b (the top: above the last).
                const double y = (b < crossovers ? low[b] : x) - (b > 0 ? low[b - 1] : 0.0);
                State &s = m_state[size_t(c) * bands + b];
                s.envelope = std::sqrt(envelopeKeep * s.envelope * s.envelope + (1.0 - envelopeKeep) * y * y);
                double floor = fixedFloor;
                if (m_adaptive) {
                    s.windowMin = std::min(s.windowMin, s.envelope);
                    if (++s.count >= window) {
                        s.previousMin = s.windowMin;
                        s.windowMin = s.envelope;
                        s.count = 0;
                    }
                    floor = std::max(1e-7, std::min(s.previousMin, s.windowMin));
                }
                // Near the floor the band is turned down, steeply (1:3
                // expansion), never further than the reduction allows. The
                // lowest envelope sits well under the noise's usual level,
                // hence the margin.
                const double threshold = floor * 4.0;
                double target = 1.0;
                if (s.envelope < threshold)
                    target = std::max(m_minGain, std::pow(s.envelope / threshold, 2.0));
                const double keep = target > s.gain ? openKeep : closeKeep;
                s.gain = keep * s.gain + (1.0 - keep) * target;
                out += (s.gain - 1.0) * y;
            }
            sample = float(out);
        }
    }
}

// --- Clicks and clipping ----------------------------------------------------------------------

void repairClicks(float *data, int frames, int channels, double sensitivity)
{
    // A click: a jump many times the recent average slope that turns back.
    const double factor = 4.0 + (1.0 - std::clamp(sensitivity, 0.0, 1.0)) * 16.0;
    for (int c = 0; c < channels; ++c) {
        auto at = [&](int i) -> float & { return data[size_t(i) * size_t(channels) + size_t(c)]; };
        double slope = 0.0;
        int seen = 0;
        for (int i = 1; i + 3 < frames; ++i) {
            const double d = at(i) - at(i - 1);
            const double average = seen > 32 ? slope : 1e9;
            if (std::abs(d) > factor * average && std::abs(d) > 0.02) {
                // Springs back within three samples: bridge the click.
                int end = -1;
                for (int j = i; j <= i + 2 && j + 1 < frames; ++j)
                    if ((at(j + 1) - at(j)) * d < 0 && std::abs(at(j + 1) - at(i - 1)) < std::abs(d) * 0.5) {
                        end = j + 1;
                        break;
                    }
                if (end > 0) {
                    const double from = at(i - 1);
                    const double to = at(end);
                    for (int j = i; j < end; ++j)
                        at(j) = float(from + (to - from) * double(j - i + 1) / double(end - i + 1));
                    i = end;
                    continue;
                }
            }
            slope = seen < 64 ? (slope * seen + std::abs(d)) / (seen + 1) : slope * 0.985 + std::abs(d) * 0.015;
            ++seen;
        }
    }
}

void repairClipping(float *data, int frames, int channels, double sensitivity)
{
    const float threshold = float(0.999 - std::clamp(sensitivity, 0.0, 1.0) * 0.1);
    for (int c = 0; c < channels; ++c) {
        auto at = [&](int i) -> float & { return data[size_t(i) * size_t(channels) + size_t(c)]; };
        for (int i = 2; i + 2 < frames; ++i) {
            if (std::abs(at(i)) < threshold)
                continue;
            const bool positive = at(i) > 0;
            int end = i;
            while (end + 1 < frames && std::abs(at(end + 1)) >= threshold && (at(end + 1) > 0) == positive)
                ++end;
            if (end == i || end + 2 >= frames) { // one sample isn't a flat top
                i = end;
                continue;
            }
            // A parabola through the two samples on each side, fitted by the
            // slopes there, rises over the flat top.
            const int a = i - 1;
            const int b = end + 1;
            const double ya = at(a);
            const double yb = at(b);
            const double slopeA = at(a) - at(a - 1);
            const double slopeB = at(b + 1) - at(b);
            const double span = b - a;
            for (int j = i; j <= end; ++j) {
                const double t = (j - a) / span;
                // Cubic Hermite through both ends with their slopes.
                const double h00 = 2 * t * t * t - 3 * t * t + 1;
                const double h10 = t * t * t - 2 * t * t + t;
                const double h01 = -2 * t * t * t + 3 * t * t;
                const double h11 = t * t * t - t * t;
                double v = h00 * ya + h10 * span * slopeA + h01 * yb + h11 * span * slopeB;
                v = positive ? std::max(v, double(at(j))) : std::min(v, double(at(j))); // never lower than the clip
                at(j) = float(std::clamp(v, -1.5, 1.5));
            }
            i = end;
        }
    }
}

} // namespace vtbd
