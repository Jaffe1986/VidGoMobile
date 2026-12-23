// Small DSP building blocks shared by the cleaner, voice effects and beat detection.
// Biquad (RBJ cookbook), Freeverb and the radix-2 FFT come from the desktop VideoTBD (AudioDsp.cpp,
// AudioAnalysis.cpp), lifted out of their MLT filters.
#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <complex>
#include <numbers>
#include <vector>

namespace vtbd {

enum class EqBand { LowShelf, HighShelf, Peak, HighPass, LowPass, BandPass, Notch };

struct Biquad {
    double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
    double z0 = 0, z1 = 0;

    /// RBJ Audio EQ Cookbook coefficients, normalised by a0 (desktop AudioDsp.cpp bandCoefficients).
    void set(EqBand type, double frequency, double gain, double q, int rate) {
        frequency = std::clamp(frequency, 1.0, rate * 0.49);
        q = std::max(0.01, q);
        const double a = std::pow(10.0, gain / 40.0);
        const double w0 = 2.0 * std::numbers::pi * frequency / rate;
        const double cosw = std::cos(w0);
        const double alpha = std::sin(w0) / (2.0 * q);
        const double root = 2.0 * std::sqrt(a) * alpha;
        double B0 = 1, B1 = 0, B2 = 0, A0 = 1, A1 = 0, A2 = 0;
        switch (type) {
        case EqBand::Peak:
            B0 = 1 + alpha * a; B1 = -2 * cosw; B2 = 1 - alpha * a;
            A0 = 1 + alpha / a; A1 = -2 * cosw; A2 = 1 - alpha / a;
            break;
        case EqBand::LowShelf:
            B0 = a * ((a + 1) - (a - 1) * cosw + root); B1 = 2 * a * ((a - 1) - (a + 1) * cosw);
            B2 = a * ((a + 1) - (a - 1) * cosw - root); A0 = (a + 1) + (a - 1) * cosw + root;
            A1 = -2 * ((a - 1) + (a + 1) * cosw); A2 = (a + 1) + (a - 1) * cosw - root;
            break;
        case EqBand::HighShelf:
            B0 = a * ((a + 1) + (a - 1) * cosw + root); B1 = -2 * a * ((a - 1) + (a + 1) * cosw);
            B2 = a * ((a + 1) + (a - 1) * cosw - root); A0 = (a + 1) - (a - 1) * cosw + root;
            A1 = 2 * ((a - 1) - (a + 1) * cosw); A2 = (a + 1) - (a - 1) * cosw - root;
            break;
        case EqBand::HighPass:
            B0 = (1 + cosw) / 2; B1 = -(1 + cosw); B2 = (1 + cosw) / 2;
            A0 = 1 + alpha; A1 = -2 * cosw; A2 = 1 - alpha;
            break;
        case EqBand::LowPass:
            B0 = (1 - cosw) / 2; B1 = 1 - cosw; B2 = (1 - cosw) / 2;
            A0 = 1 + alpha; A1 = -2 * cosw; A2 = 1 - alpha;
            break;
        case EqBand::BandPass:
            B0 = alpha; B1 = 0; B2 = -alpha;
            A0 = 1 + alpha; A1 = -2 * cosw; A2 = 1 - alpha;
            break;
        case EqBand::Notch:
            B0 = 1; B1 = -2 * cosw; B2 = 1;
            A0 = 1 + alpha; A1 = -2 * cosw; A2 = 1 - alpha;
            break;
        }
        b0 = B0 / A0; b1 = B1 / A0; b2 = B2 / A0; a1 = A1 / A0; a2 = A2 / A0;
    }

    float process(float x) {
        // Transposed direct form II, as the desktop equalizer.
        const double y = b0 * x + z0;
        z0 = b1 * x - a1 * y + z1;
        z1 = b2 * x - a2 * y;
        return float(y);
    }

    void reset() { z0 = z1 = 0; }
};

/// Freeverb (desktop AudioDsp.cpp), mono in, one channel out.
class Freeverb {
public:
    void init(int rate, int spread) {
        static constexpr std::array<int, 8> comb{1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
        static constexpr std::array<int, 4> allPass{556, 441, 341, 225};
        const double scale = rate / 44100.0;
        for (size_t i = 0; i < comb.size(); ++i) m_combs[i].buffer.assign(size_t(std::max(1.0, (comb[i] + spread) * scale)), 0.0f);
        for (size_t i = 0; i < allPass.size(); ++i) m_allPasses[i].buffer.assign(size_t(std::max(1.0, (allPass[i] + spread) * scale)), 0.0f);
    }
    void setRoom(float room, float damping) {
        m_feedback = room * 0.28f + 0.7f;
        m_damp1 = damping * 0.4f;
        m_damp2 = 1.0f - m_damp1;
    }
    float process(float input) {
        input *= 0.015f;
        float out = 0.0f;
        for (Comb &c : m_combs) out += c.process(input, m_feedback, m_damp1, m_damp2);
        for (AllPass &a : m_allPasses) out = a.process(out);
        return out;
    }

private:
    struct Comb {
        std::vector<float> buffer;
        size_t index = 0;
        float store = 0.0f;
        float process(float input, float feedback, float damp1, float damp2) {
            const float output = buffer[index];
            store = output * damp2 + store * damp1;
            buffer[index] = input + store * feedback;
            if (++index == buffer.size()) index = 0;
            return output;
        }
    };
    struct AllPass {
        std::vector<float> buffer;
        size_t index = 0;
        float process(float input) {
            const float delayed = buffer[index];
            buffer[index] = input + delayed * 0.5f;
            if (++index == buffer.size()) index = 0;
            return delayed - input;
        }
    };
    std::array<Comb, 8> m_combs;
    std::array<AllPass, 4> m_allPasses;
    float m_feedback = 0.84f, m_damp1 = 0.2f, m_damp2 = 0.8f;
};

using Complex = std::complex<double>;

/// In-place radix-2 FFT (size a power of two); @p inverse scales by 1/n. From desktop AudioAnalysis.cpp.
inline void fft(std::vector<Complex> &a, bool inverse) {
    const size_t n = a.size();
    for (size_t i = 1, j = 0; i < n; ++i) {
        size_t bit = n >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) std::swap(a[i], a[j]);
    }
    for (size_t length = 2; length <= n; length <<= 1) {
        const double angle = 2.0 * std::numbers::pi / double(length) * (inverse ? 1.0 : -1.0);
        const Complex step(std::cos(angle), std::sin(angle));
        for (size_t i = 0; i < n; i += length) {
            Complex w(1.0);
            for (size_t k = 0; k < length / 2; ++k) {
                const Complex u = a[i + k];
                const Complex v = a[i + k + length / 2] * w;
                a[i + k] = u + v;
                a[i + k + length / 2] = u - v;
                w *= step;
            }
        }
    }
    if (inverse)
        for (Complex &x : a) x /= double(n);
}

} // namespace vtbd
