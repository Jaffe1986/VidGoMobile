#include "Beats.h"

#include "dsp.h"

#include <algorithm>
#include <cmath>
#include <numeric>

namespace vtbd {

BeatResult detectBeats(const float *mono, int frames, int rate) {
    constexpr int kSize = 1024;
    const int hop = std::max(1, rate / 100); // 10 ms onset envelope
    BeatResult result;
    if (frames < kSize * 4) return result;
    // Spectral flux on log magnitudes, Hann window.
    std::vector<double> window(kSize);
    for (int i = 0; i < kSize; ++i) window[size_t(i)] = 0.5 - 0.5 * std::cos(2.0 * std::numbers::pi * i / kSize);
    std::vector<double> prev(kSize / 2, 0.0), onset;
    std::vector<Complex> buf(kSize);
    for (int pos = 0; pos + kSize <= frames; pos += hop) {
        for (int i = 0; i < kSize; ++i) buf[size_t(i)] = Complex(mono[pos + i] * window[size_t(i)], 0.0);
        fft(buf, false);
        double flux = 0;
        for (int k = 1; k < kSize / 2; ++k) {
            const double m = std::log1p(1000.0 * std::abs(buf[size_t(k)]));
            flux += std::max(0.0, m - prev[size_t(k)]);
            prev[size_t(k)] = m;
        }
        onset.push_back(flux);
    }
    // Remove the slowly moving mean so only peaks count.
    const size_t n = onset.size();
    std::vector<double> env(n);
    const int half = 25;
    for (size_t i = 0; i < n; ++i) {
        const size_t a = i > size_t(half) ? i - half : 0;
        const size_t b = std::min(n, i + half + 1);
        const double mean = std::accumulate(onset.begin() + long(a), onset.begin() + long(b), 0.0) / double(b - a);
        env[i] = std::max(0.0, onset[i] - mean);
    }
    // Tempo: autocorrelation over lags for 60..180 BPM, weighted toward 120 BPM (perceptual prior).
    const double fps = double(rate) / hop;
    const int minLag = int(fps * 60.0 / 180.0);
    const int maxLag = int(fps * 60.0 / 60.0);
    double best = -1;
    int bestLag = 0;
    std::vector<double> acf(size_t(maxLag + 2), 0.0);
    for (int lag = minLag; lag <= maxLag && size_t(lag) < n; ++lag) {
        double s = 0;
        for (size_t i = size_t(lag); i < n; ++i) s += env[i] * env[i - size_t(lag)];
        acf[size_t(lag)] = s;
    }
    for (int lag = minLag; lag <= maxLag && size_t(lag) < n; ++lag) {
        const double bpm = 60.0 * fps / lag;
        const double prior = std::exp(-0.5 * std::pow(std::log2(bpm / 120.0) / 0.9, 2));
        // Harmonic support: the double lag should also correlate.
        const double harmonic = size_t(2 * lag) < acf.size() ? acf[size_t(2 * lag)] * 0.5 : 0.0;
        const double score = (acf[size_t(lag)] + harmonic) * prior;
        if (score > best) { best = score; bestLag = lag; }
    }
    if (bestLag <= 0) return result;
    // Parabolic interpolation of the peak for a fractional period.
    double period = bestLag;
    if (bestLag > minLag && size_t(bestLag + 1) < acf.size()) {
        const double y0 = acf[size_t(bestLag - 1)], y1 = acf[size_t(bestLag)], y2 = acf[size_t(bestLag + 1)];
        const double d = y0 - 2 * y1 + y2;
        if (d < 0) period += 0.5 * (y0 - y2) / d;
    }
    result.bpm = 60.0 * fps / period;
    // Phase: the offset whose grid collects the most onset energy.
    double bestPhase = 0, bestSum = -1;
    for (int ph = 0; ph < int(period); ++ph) {
        double s = 0;
        for (double t = ph; t < double(n); t += period) s += env[size_t(t)];
        if (s > bestSum) { bestSum = s; bestPhase = ph; }
    }
    // Beats: walk the grid, snapping each beat to the strongest onset within 10 % of a period.
    const int tol = std::max(1, int(period * 0.1));
    for (double t = bestPhase; t < double(n); t += period) {
        const int c = int(std::lround(t));
        int at = c;
        double peak = -1;
        for (int i = std::max(0, c - tol); i <= std::min(int(n) - 1, c + tol); ++i)
            if (env[size_t(i)] > peak) { peak = env[size_t(i)]; at = i; }
        // The onset envelope frame i covers samples i*hop .. i*hop+kSize; its onset is near the window centre.
        result.beats.push_back((double(at) * hop + kSize / 2.0) / rate);
        t = at; // follow small tempo drift
    }
    return result;
}

} // namespace vtbd
