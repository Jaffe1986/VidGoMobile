// Voice changer effects on interleaved float: chipmunk, deep, robot, echo, reverb, telephone, megaphone.
#pragma once

#include "dsp.h"

#include <string>
#include <vector>

namespace vtbd {

/// A pitch shifter with two crossfaded read heads on a delay line (granular, no latency to speak of).
class PitchShifter {
public:
    void init(int rate, double ratio);
    float process(float x);

private:
    std::vector<float> m_buf;
    size_t m_write = 0;
    double m_phase = 0;
    double m_ratio = 1;
    double m_window = 0;
};

class VoiceFx {
public:
    VoiceFx(int channels, int rate, const std::string &type);
    void process(float *interleaved, int frames);

private:
    std::string m_type;
    int m_channels, m_rate;
    std::vector<PitchShifter> m_pitch;
    std::vector<Biquad> m_bp1, m_bp2;
    std::vector<Freeverb> m_reverb;
    std::vector<std::vector<float>> m_delay;
    size_t m_delayPos = 0;
    double m_ringPhase = 0;
};

} // namespace vtbd
