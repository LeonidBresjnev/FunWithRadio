#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>

#include "ChebyshevFilter.h"

namespace radio {

// Multi-stage pre-demodulation complex IQ decimator and channel filter for Narrow FM & AIS:
//   2.4 MSPS -> (3rd-order exact int64 CIC, R=10) -> 240 kSPS
//            -> (55-tap Blackman linear-phase FIR, R=5, fc=16 kHz) -> 48 kSPS
//   Supports both:
//     - Single-channel mode: center carrier (0 Hz) AIS branch + user audio NFM branch
//     - Dual-channel AIS split mode: exact ±25 kHz NCO shift at 240 kSPS into two parallel
//       independent AIS branches (carrier - 25 kHz for AIS 1 & carrier + 25 kHz for AIS 2)
class NfmIqDecimator {
public:
    static constexpr double kInputSampleRate = 2'400'000.0;
    static constexpr double kMidSampleRate = 240'000.0;
    static constexpr double kOutputSampleRate = 48'000.0;
    static constexpr unsigned int kCicDecimation = 10;
    static constexpr unsigned int kFirDecimation = 5;

    NfmIqDecimator() {
        designBlackmanLowPass(stage2Taps_, 16'000.0, kMidSampleRate);
        designHannLowPass(aisTaps_, 11'500.0, kOutputSampleRate);
        initNco25k();
        setAudioRfBandwidthHz(15'000.0);
        reset();
    }

    void setAudioRfBandwidthHz(double rfBandwidthHz) {
        const double cutoffHz = std::clamp(rfBandwidthHz * 0.5, 2'500.0, 21'000.0);
        designButterworthLpf(cutoffHz, kOutputSampleRate, audioRfI1_);
        designButterworthLpf(cutoffHz, kOutputSampleRate, audioRfI2_);
        designButterworthLpf(cutoffHz, kOutputSampleRate, audioRfQ1_);
        designButterworthLpf(cutoffHz, kOutputSampleRate, audioRfQ2_);
        audioRfI1_.reset();
        audioRfI2_.reset();
        audioRfQ1_.reset();
        audioRfQ2_.reset();
    }

    void reset() {
        intI1_ = intI2_ = intI3_ = 0;
        intQ1_ = intQ2_ = intQ3_ = 0;
        combI1_ = combI2_ = combI3_ = 0;
        combQ1_ = combQ2_ = combQ3_ = 0;
        cicCount_ = 0;
        firCount_ = 0;
        ncoIndex_ = 0;

        centerBranch_.reset();
        lowerBranch_.reset();
        upperBranch_.reset();

        audioRfI1_.reset();
        audioRfI2_.reset();
        audioRfQ1_.reset();
        audioRfQ2_.reset();

        prevAudioI_ = prevAudioQ_ = 0.0f;
        hasPrevAudio_ = false;
    }

    // Single-channel mode: feeds 0 Hz (tuned carrier) to both audio and AIS.
    // Returns true every 50 input samples (48 kSPS).
    bool processSample(float iSample, float qSample, float& audioInstFreqHz, float& aisInstFreqHz) {
        float i240 = 0.0f, q240 = 0.0f;
        if (!stepCicTo240k(iSample, qSample, i240, q240)) {
            return false;
        }

        centerBranch_.push240(i240, q240);
        if (++firCount_ < kFirDecimation) {
            return false;
        }
        firCount_ = 0;

        float i48 = 0.0f, q48 = 0.0f;
        aisInstFreqHz = centerBranch_.evaluate48(stage2Taps_, aisTaps_, i48, q48);
        audioInstFreqHz = demodAudio48(i48, q48);
        return true;
    }

    // Dual-channel split mode: splits 240 kSPS IQ into (carrier - 25 kHz) and (carrier + 25 kHz)
    // using an exact drift-free 48-entry LUT (25 kHz / 240 kHz = 5/48), while still demodulating
    // center carrier audio. Returns true every 50 input samples (48 kSPS).
    bool processSampleDualAis(
        float iSample,
        float qSample,
        float& audioInstFreqHz,
        float& aisLowerInstFreqHz,
        float& aisUpperInstFreqHz)
    {
        float i240 = 0.0f, q240 = 0.0f;
        if (!stepCicTo240k(iSample, qSample, i240, q240)) {
            return false;
        }

        const float c = ncoCos_[ncoIndex_];
        const float s = ncoSin_[ncoIndex_];
        ncoIndex_ = (ncoIndex_ + 1) % kNcoTableSize;

        // Lower channel (carrier - 25 kHz, e.g. AIS 1 at 161.975 when carrier = 162.000):
        // shift -25 kHz up to 0 Hz by multiplying by exp(+j*theta) = c + j*s
        const float iLower = i240 * c - q240 * s;
        const float qLower = i240 * s + q240 * c;

        // Upper channel (carrier + 25 kHz, e.g. AIS 2 at 162.025 when carrier = 162.000):
        // shift +25 kHz down to 0 Hz by multiplying by exp(-j*theta) = c - j*s
        const float iUpper = i240 * c + q240 * s;
        const float qUpper = q240 * c - i240 * s;

        centerBranch_.push240(i240, q240);
        lowerBranch_.push240(iLower, qLower);
        upperBranch_.push240(iUpper, qUpper);

        if (++firCount_ < kFirDecimation) {
            return false;
        }
        firCount_ = 0;

        float i48Center = 0.0f, q48Center = 0.0f;
        centerBranch_.decimateTo48(stage2Taps_, i48Center, q48Center);
        audioInstFreqHz = demodAudio48(i48Center, q48Center);

        float i48Unused = 0.0f, q48Unused = 0.0f;
        aisLowerInstFreqHz = lowerBranch_.evaluate48(stage2Taps_, aisTaps_, i48Unused, q48Unused);
        aisUpperInstFreqHz = upperBranch_.evaluate48(stage2Taps_, aisTaps_, i48Unused, q48Unused);
        return true;
    }

private:
    static constexpr size_t kStage2Taps = 55;
    static constexpr size_t kAisTaps = 31;
    static constexpr size_t kNcoTableSize = 48; // 25,000 / 240,000 = 5 / 48 exact period
    static constexpr float kRadToHz = static_cast<float>(kOutputSampleRate / (2.0 * 3.14159265358979323846));

    struct ChannelBranch {
        std::array<float, kStage2Taps> stage2BufI{};
        std::array<float, kStage2Taps> stage2BufQ{};
        size_t stage2Pos{0};

        std::array<float, kAisTaps> aisBufI{};
        std::array<float, kAisTaps> aisBufQ{};
        size_t aisPos{0};

        float prevI{0.0f};
        float prevQ{0.0f};
        bool hasPrev{false};

        void reset() {
            stage2BufI.fill(0.0f);
            stage2BufQ.fill(0.0f);
            stage2Pos = 0;
            aisBufI.fill(0.0f);
            aisBufQ.fill(0.0f);
            aisPos = 0;
            prevI = prevQ = 0.0f;
            hasPrev = false;
        }

        void push240(float i240, float q240) {
            stage2Pos = (stage2Pos + 1) % kStage2Taps;
            stage2BufI[stage2Pos] = i240;
            stage2BufQ[stage2Pos] = q240;
        }

        void decimateTo48(const std::array<float, kStage2Taps>& stage2Taps, float& i48, float& q48) const {
            float accI = 0.0f;
            float accQ = 0.0f;
            size_t idx = stage2Pos;
            for (size_t k = 0; k < kStage2Taps; ++k) {
                const float h = stage2Taps[k];
                accI += h * stage2BufI[idx];
                accQ += h * stage2BufQ[idx];
                idx = (idx == 0) ? (kStage2Taps - 1) : (idx - 1);
            }
            i48 = accI;
            q48 = accQ;
        }

        float evaluate48(
            const std::array<float, kStage2Taps>& stage2Taps,
            const std::array<float, kAisTaps>& aisTaps,
            float& i48Out,
            float& q48Out)
        {
            decimateTo48(stage2Taps, i48Out, q48Out);

            aisPos = (aisPos + 1) % kAisTaps;
            aisBufI[aisPos] = i48Out;
            aisBufQ[aisPos] = q48Out;

            float iAis = 0.0f;
            float qAis = 0.0f;
            size_t aIdx = aisPos;
            for (size_t k = 0; k < kAisTaps; ++k) {
                const float h = aisTaps[k];
                iAis += h * aisBufI[aIdx];
                qAis += h * aisBufQ[aIdx];
                aIdx = (aIdx == 0) ? (kAisTaps - 1) : (aIdx - 1);
            }

            float instFreqHz = 0.0f;
            if (hasPrev) {
                const float cross = prevI * qAis - prevQ * iAis;
                const float dot = prevI * iAis + prevQ * qAis;
                instFreqHz = std::atan2(cross, dot) * kRadToHz;
            } else {
                hasPrev = true;
            }
            prevI = iAis;
            prevQ = qAis;
            return instFreqHz;
        }
    };

    bool stepCicTo240k(float iSample, float qSample, float& i240, float& q240) {
        constexpr double kCicScale = 1048576.0; // 2^20 fixed-point fractional precision
        constexpr double kCicInvGain = 1.0 / (1000.0 * kCicScale); // R^N = 10^3 = 1000

        const int64_t xI = static_cast<int64_t>(std::llround(static_cast<double>(iSample) * kCicScale));
        const int64_t xQ = static_cast<int64_t>(std::llround(static_cast<double>(qSample) * kCicScale));

        intI1_ += xI;
        intI2_ += intI1_;
        intI3_ += intI2_;

        intQ1_ += xQ;
        intQ2_ += intQ1_;
        intQ3_ += intQ2_;

        if (++cicCount_ < kCicDecimation) {
            return false;
        }
        cicCount_ = 0;

        const int64_t c1I = intI3_ - combI1_; combI1_ = intI3_;
        const int64_t c2I = c1I - combI2_;    combI2_ = c1I;
        const int64_t c3I = c2I - combI3_;    combI3_ = c2I;

        const int64_t c1Q = intQ3_ - combQ1_; combQ1_ = intQ3_;
        const int64_t c2Q = c1Q - combQ2_;    combQ2_ = c1Q;
        const int64_t c3Q = c2Q - combQ3_;    combQ3_ = c2Q;

        i240 = static_cast<float>(static_cast<double>(c3I) * kCicInvGain);
        q240 = static_cast<float>(static_cast<double>(c3Q) * kCicInvGain);
        return true;
    }

    float demodAudio48(float i48, float q48) {
        const float iAud = audioRfI2_.process(audioRfI1_.process(i48));
        const float qAud = audioRfQ2_.process(audioRfQ1_.process(q48));
        float instFreqHz = 0.0f;
        if (hasPrevAudio_) {
            const float cross = prevAudioI_ * qAud - prevAudioQ_ * iAud;
            const float dot = prevAudioI_ * iAud + prevAudioQ_ * qAud;
            instFreqHz = std::atan2(cross, dot) * kRadToHz;
        } else {
            hasPrevAudio_ = true;
        }
        prevAudioI_ = iAud;
        prevAudioQ_ = qAud;
        return instFreqHz;
    }

    void initNco25k() {
        constexpr double kPi = 3.14159265358979323846;
        for (size_t k = 0; k < kNcoTableSize; ++k) {
            const double theta = 2.0 * kPi * 5.0 * static_cast<double>(k) / static_cast<double>(kNcoTableSize);
            ncoCos_[k] = static_cast<float>(std::cos(theta));
            ncoSin_[k] = static_cast<float>(std::sin(theta));
        }
    }

    template <size_t N>
    static void designBlackmanLowPass(std::array<float, N>& taps, double cutoffHz, double sampleRateHz) {
        constexpr double kPi = 3.14159265358979323846;
        const double fc = cutoffHz / sampleRateHz;
        const int center = static_cast<int>(N / 2);
        double sum = 0.0;
        for (size_t n = 0; n < N; ++n) {
            const int m = static_cast<int>(n) - center;
            const double sinc = (m == 0) ? (2.0 * fc) : (std::sin(2.0 * kPi * fc * m) / (kPi * m));
            const double ratio = static_cast<double>(n) / static_cast<double>(N - 1);
            const double window = 0.42 - 0.5 * std::cos(2.0 * kPi * ratio) + 0.08 * std::cos(4.0 * kPi * ratio);
            const double coeff = sinc * window;
            taps[n] = static_cast<float>(coeff);
            sum += coeff;
        }
        if (sum > 1e-12) {
            for (float& tap : taps) tap = static_cast<float>(tap / sum);
        }
    }

    template <size_t N>
    static void designHannLowPass(std::array<float, N>& taps, double cutoffHz, double sampleRateHz) {
        constexpr double kPi = 3.14159265358979323846;
        const double fc = cutoffHz / sampleRateHz;
        const int center = static_cast<int>(N / 2);
        double sum = 0.0;
        for (size_t n = 0; n < N; ++n) {
            const int m = static_cast<int>(n) - center;
            const double sinc = (m == 0) ? (2.0 * fc) : (std::sin(2.0 * kPi * fc * m) / (kPi * m));
            const double ratio = static_cast<double>(n) / static_cast<double>(N - 1);
            const double window = 0.5 - 0.5 * std::cos(2.0 * kPi * ratio);
            const double coeff = sinc * window;
            taps[n] = static_cast<float>(coeff);
            sum += coeff;
        }
        if (sum > 1e-12) {
            for (float& tap : taps) tap = static_cast<float>(tap / sum);
        }
    }

    int64_t intI1_{0}, intI2_{0}, intI3_{0};
    int64_t intQ1_{0}, intQ2_{0}, intQ3_{0};
    int64_t combI1_{0}, combI2_{0}, combI3_{0};
    int64_t combQ1_{0}, combQ2_{0}, combQ3_{0};
    unsigned int cicCount_{0};
    unsigned int firCount_{0};

    std::array<float, kNcoTableSize> ncoCos_{};
    std::array<float, kNcoTableSize> ncoSin_{};
    size_t ncoIndex_{0};

    std::array<float, kStage2Taps> stage2Taps_{};
    std::array<float, kAisTaps> aisTaps_{};

    ChannelBranch centerBranch_;
    ChannelBranch lowerBranch_;
    ChannelBranch upperBranch_;

    BiquadSection audioRfI1_, audioRfI2_;
    BiquadSection audioRfQ1_, audioRfQ2_;

    float prevAudioI_{0.0f}, prevAudioQ_{0.0f};
    bool hasPrevAudio_{false};
};

} // namespace radio
