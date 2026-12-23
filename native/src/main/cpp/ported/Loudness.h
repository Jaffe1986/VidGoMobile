// Ported unchanged from the desktop VideoTBD (src/engine/Loudness.h); only the MLT filter wrappers are left out.
#pragma once

#include <deque>
#include <vector>

namespace vtbd {

/// Loudness to ITU-R BS.1770 / EBU R128: K-weighted, channel-weighted mean
/// square over 400 ms (momentary), 3 s (short-term) and the whole programme
/// with the absolute (-70 LUFS) and relative (-10 LU) gates (integrated).
/// Values are LUFS; minus infinity when there is nothing to measure or the
/// level is under the absolute gate.
class LoudnessMeter
{
public:
    LoudnessMeter() = default;
    LoudnessMeter(int channels, int sampleRate) { reset(channels, sampleRate); }

    /// Starts over for audio with @p channels at @p sampleRate.
    void reset(int channels, int sampleRate);
    /// Forgets the recent audio (after a jump in playback) but keeps the
    /// integrated measurement.
    void restartWindows();
    /// Adds @p frames of interleaved samples (full scale = 1).
    void add(const float *interleaved, int frames);

    double momentary() const { return windowLoudness(4); }
    double shortTerm() const { return windowLoudness(30); }
    double integrated() const;
    /// The integrated loudness has at least one 400 ms block.
    bool hasIntegrated() const { return !m_blocks.empty(); }

    int channels() const { return m_channels; }
    int sampleRate() const { return m_sampleRate; }

    /// Loudness of a weighted mean square.
    static double toLufs(double power);

private:
    struct Biquad
    {
        double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
    };
    struct ChannelState
    {
        double z[4] = {0, 0, 0, 0}; ///< two biquad states
        double weight = 1.0;
        double sum = 0.0; ///< squared samples in the current 100 ms step
    };

    double windowLoudness(int steps) const;
    void finishStep();

    int m_channels = 0;
    int m_sampleRate = 0;
    Biquad m_shelf; ///< high shelf (head effects)
    Biquad m_highPass;
    std::vector<ChannelState> m_state;
    int m_stepLength = 0; ///< samples per 100 ms
    int m_stepFill = 0;
    std::deque<double> m_steps;  ///< weighted mean square of the last 30 steps
    std::vector<double> m_blocks; ///< weighted mean square of each 400 ms block
};

} // namespace vtbd
