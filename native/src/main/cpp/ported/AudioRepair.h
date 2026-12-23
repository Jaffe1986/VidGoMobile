// Ported unchanged from the desktop VideoTBD (src/engine/AudioRepair.h); only the MLT filter wrappers are left out.
#pragma once

#include <vector>

namespace vtbd {

/// Reduces steady background noise without delaying the sound: the signal
/// is split into octave bands (differences of low-passes, so together they
/// are exactly the signal), and each band is turned down while its level
/// stays near the noise floor (a downward expander). The floor can follow the
/// noise as it changes. Untouched bands add back up to the input.
class Denoiser
{
public:
    /// @p reductionDb: the most a band is turned down; @p floorDb: noise level
    /// to start from; @p adaptive: follow the noise floor.
    void configure(int channels, int sampleRate, double reductionDb, double floorDb, bool adaptive);
    void reset();
    void process(float *interleaved, int frames);

private:
    struct Biquad
    {
        double b0, b1, b2, a1, a2;
    };
    struct LowPassState
    {
        double z[2] = {0, 0};
    };
    struct State
    {
        double envelope = 0;
        double windowMin = 0;   ///< lowest envelope in the current window
        double previousMin = 0; ///< ... and in the one before
        int count = 0;
        double gain = 1;
    };
    int m_channels = 0;
    int m_rate = 0;
    double m_minGain = 0.25;
    double m_startFloor = 0.003;
    bool m_adaptive = true;
    std::vector<Biquad> m_lowPasses;     ///< crossovers, low to high
    std::vector<LowPassState> m_filters; ///< per channel and crossover
    std::vector<State> m_state;          ///< per channel and band (crossovers + 1)
};

/// Bridges clicks and pops: samples that jump far beyond the recent slope
/// and spring back are replaced by a straight line between their neighbours.
/// @p sensitivity from 0 (only the worst clicks) to 1 (also small ones).
void repairClicks(float *interleaved, int frames, int channels, double sensitivity);

/// Rebuilds clipped peaks: runs of samples stuck near full scale become a
/// curve through the samples around them (rising past full scale as the
/// original did). @p sensitivity from 0 (only hard clipping) to 1.
void repairClipping(float *interleaved, int frames, int channels, double sensitivity);

} // namespace vtbd
