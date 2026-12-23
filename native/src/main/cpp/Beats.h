// Beat detection for "beat sync": spectral-flux onsets, tempo by autocorrelation (60..180 BPM),
// then a beat grid fitted to the onsets and each beat snapped to its nearest strong onset.
#pragma once

#include <vector>

namespace vtbd {

struct BeatResult {
    double bpm = 0;
    std::vector<double> beats; ///< seconds
};

BeatResult detectBeats(const float *mono, int frames, int rate);

} // namespace vtbd
