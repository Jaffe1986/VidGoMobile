// Ported unchanged from the desktop VideoTBD (src/engine/Loudness.cpp); only the MLT filter wrappers are left out.
#include "Loudness.h"

#include <cmath>
#include <limits>
#include <numbers>

namespace vtbd {

void LoudnessMeter::reset(int channels, int sampleRate)
{
    m_channels = std::max(0, channels);
    m_sampleRate = std::max(1, sampleRate);
    // K-weighting for any sample rate, from the analogue prototypes of the
    // BS.1770 filters: a +4 dB shelf above ~1.7 kHz, then a ~38 Hz high pass.
    {
        const double f0 = 1681.974450955533;
        const double gain = 3.999843853973347;
        const double q = 0.7071752369554196;
        const double k = std::tan(std::numbers::pi * f0 / m_sampleRate);
        const double vh = std::pow(10.0, gain / 20.0);
        const double vb = std::pow(vh, 0.4996667741545416);
        const double a0 = 1.0 + k / q + k * k;
        m_shelf.b0 = (vh + vb * k / q + k * k) / a0;
        m_shelf.b1 = 2.0 * (k * k - vh) / a0;
        m_shelf.b2 = (vh - vb * k / q + k * k) / a0;
        m_shelf.a1 = 2.0 * (k * k - 1.0) / a0;
        m_shelf.a2 = (1.0 - k / q + k * k) / a0;
    }
    {
        const double f0 = 38.13547087602444;
        const double q = 0.5003270373238773;
        const double k = std::tan(std::numbers::pi * f0 / m_sampleRate);
        const double a0 = 1.0 + k / q + k * k;
        m_highPass.b0 = 1.0;
        m_highPass.b1 = -2.0;
        m_highPass.b2 = 1.0;
        m_highPass.a1 = 2.0 * (k * k - 1.0) / a0;
        m_highPass.a2 = (1.0 - k / q + k * k) / a0;
    }
    m_state.assign(m_channels, ChannelState());
    // Channel weights for 5.1 (L R C LFE Ls Rs): the LFE is left out and the
    // surrounds count +1.5 dB.
    if (m_channels == 6) {
        m_state[3].weight = 0.0;
        m_state[4].weight = 1.41;
        m_state[5].weight = 1.41;
    }
    m_stepLength = std::max(1, m_sampleRate / 10);
    m_blocks.clear();
    restartWindows();
}

void LoudnessMeter::restartWindows()
{
    for (ChannelState &c : m_state) {
        c = ChannelState{{0, 0, 0, 0}, c.weight, 0.0};
    }
    m_stepFill = 0;
    m_steps.clear();
}

void LoudnessMeter::add(const float *interleaved, int frames)
{
    if (m_channels <= 0 || !interleaved)
        return;
    for (int i = 0; i < frames; ++i) {
        for (int c = 0; c < m_channels; ++c) {
            ChannelState &s = m_state[c];
            // Direct form II transposed, shelf then high pass.
            const double x = interleaved[i * m_channels + c];
            const double y1 = m_shelf.b0 * x + s.z[0];
            s.z[0] = m_shelf.b1 * x - m_shelf.a1 * y1 + s.z[1];
            s.z[1] = m_shelf.b2 * x - m_shelf.a2 * y1;
            const double y2 = m_highPass.b0 * y1 + s.z[2];
            s.z[2] = m_highPass.b1 * y1 - m_highPass.a1 * y2 + s.z[3];
            s.z[3] = m_highPass.b2 * y1 - m_highPass.a2 * y2;
            s.sum += y2 * y2;
        }
        if (++m_stepFill == m_stepLength)
            finishStep();
    }
}

void LoudnessMeter::finishStep()
{
    double power = 0.0;
    for (ChannelState &c : m_state) {
        power += c.weight * c.sum / m_stepLength;
        c.sum = 0.0;
    }
    m_stepFill = 0;
    m_steps.push_back(power);
    if (m_steps.size() > 30)
        m_steps.pop_front();
    // Every step completes a 400 ms gating block (75 % overlap).
    if (m_steps.size() >= 4) {
        double block = 0.0;
        for (auto it = m_steps.end() - 4; it != m_steps.end(); ++it)
            block += *it;
        m_blocks.push_back(block / 4.0);
    }
}

double LoudnessMeter::windowLoudness(int steps) const
{
    if (m_steps.empty())
        return -std::numeric_limits<double>::infinity();
    const int n = std::min<int>(steps, int(m_steps.size()));
    double power = 0.0;
    for (auto it = m_steps.end() - n; it != m_steps.end(); ++it)
        power += *it;
    // Under the absolute gate counts as silence.
    const double loudness = toLufs(power / n);
    return loudness > -70.0 ? loudness : -std::numeric_limits<double>::infinity();
}

double LoudnessMeter::integrated() const
{
    // Absolute gate, then a relative gate 10 LU under the absolutely gated mean.
    const double absoluteGate = std::pow(10.0, (-70.0 + 0.691) / 10.0);
    double sum = 0.0;
    int count = 0;
    for (double block : m_blocks) {
        if (block > absoluteGate) {
            sum += block;
            ++count;
        }
    }
    if (count == 0)
        return -std::numeric_limits<double>::infinity();
    const double relativeGate = sum / count * std::pow(10.0, -10.0 / 10.0);
    sum = 0.0;
    count = 0;
    for (double block : m_blocks) {
        if (block > absoluteGate && block > relativeGate) {
            sum += block;
            ++count;
        }
    }
    return count ? toLufs(sum / count) : -std::numeric_limits<double>::infinity();
}

double LoudnessMeter::toLufs(double power)
{
    if (power <= 0.0)
        return -std::numeric_limits<double>::infinity();
    return -0.691 + 10.0 * std::log10(power);
}

} // namespace vtbd
