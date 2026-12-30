#pragma once

#include <array>
#include <complex>
#include <set>
#include <cstdint>
#include <mutex>
#include <string>

namespace radio {

class RdsDecoder final {
public:
    void process(float multiplexSample);
    void reset();
    std::string text() const;

private:
    struct Timing {
        std::complex<float> sum{}, previous{};
        std::array<std::uint32_t, 4> blocks{};
    };
    void processBit(Timing& timing, bool bit);
    void clearStation();
    void alternativeFrequency(unsigned code);
    void processGroup(std::uint16_t blockB, std::uint16_t blockC, std::uint16_t blockD);
    void updateText();
    static std::uint16_t syndrome(std::uint32_t codeword);
    static char displayCharacter(std::uint8_t value);

    float carrierCosine_ = 1.0f;
    float carrierSine_ = 0.0f;
    std::array<Timing, 8> timings_{};
    std::array<std::complex<float>, 4> filter_{};
    float lowPassI_ = 0.0f;
    float lowPassQ_ = 0.0f;
    unsigned int decimationCount_ = 0;
    unsigned int oscillatorNormalizeCount_ = 0;
    double symbolPhase_ = 0.0;
    unsigned symbolPart_ = 0;
    unsigned programmeId_ = 0;
    unsigned programmeType_ = 0;
    std::string clock_;
    int tagGroup_ = -1;
    std::uint64_t tags_ = 0;
    std::set<unsigned> frequencies_, pendingFrequencies_;
    unsigned frequencyCount_ = 0;
    bool skipFrequency_ = false;
    std::array<char, 8> programmeService_{};
    std::array<char, 64> radioText_{};
    std::uint8_t programmeServiceSegments_ = 0;
    std::uint16_t radioTextSegments_ = 0;
    int radioTextVersion_ = -1;
    int radioTextAB_ = -1;
    std::string programmeServiceLabel_;
    std::string radioTextLabel_;
    mutable std::mutex textMutex_;
    std::string publishedText_;
};

}