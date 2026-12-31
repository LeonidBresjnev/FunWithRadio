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
//   At 48 kSPS:
//     - Dedicated AIS branch: 31-tap linear-phase FIR (fc=11.5 kHz, 23 kHz RF BW) + FM discriminator (Hz)
//     - User audio NFM branch: configurable complex RF channel filter + FM discriminator (Hz)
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

        stage2BufI_.fill(0.0f);
        stage2BufQ_.fill(0.0f);
        stage2Pos_ = 0;
        firCount_ = 0;

        aisBufI_.fill(0.0f);
        aisBufQ_.fill(0.0f);
        aisPos_ = 0;

        audioRfI1_.reset();
        audioRfI2_.reset();
        audioRfQ1_.reset();
        audioRfQ2_.reset();

        prevAisI_ = prevAisQ_ = 0.0f;
        prevAudioI_ = prevAudioQ_ = 0.0f;
        hasPrev48_ = false;
    }

    // Feed one 2.4 MSPS DC-removed complex IQ sample.
    // Returns true every 50 input samples (at 48 kSPS), populating audioInstFreqHz and aisInstFreqHz in Hz.
    bool processSample(float iSample, float qSample, float& audioInstFreqHz, float& aisInstFreqHz) {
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

        // 240 kSPS comb stages
        const int64_t c1I = intI3_ - combI1_; combI1_ = intI3_;
        const int64_t c2I = c1I - combI2_;    combI2_ = c1I;
        const int64_t c3I = c2I - combI3_;    combI3_ = c2I;

        const int64_t c1Q = intQ3_ - combQ1_; combQ1_ = intQ3_;
        const int64_t c2Q = c1Q - combQ2_;    combQ2_ = c1Q;
        const int64_t c3Q = c2Q - combQ3_;    combQ3_ = c2Q;

        const float i240 = static_cast<float>(static_cast<double>(c3I) * kCicInvGain);
        const float q240 = static_cast<float>(static_cast<double>(c3Q) * kCicInvGain);

        // Push into Stage 2 circular buffer at 240 kSPS
        stage2BufI_[stage2Pos_] = i240;
        stage2BufQ_[stage2Pos_] = q240;

        if (++firCount_ < kFirDecimation) {
            stage2Pos_ = (stage2Pos_ + 1) % kStage2Taps;
            return false;
        }
        firCount_ = 0;

        // Evaluate 55-tap linear-phase FIR once every 5 samples -> 48 kSPS complex IQ
        float i48 = 0.0f;
        float q48 = 0.0f;
        size_t idx = stage2Pos_;
        for (size_t k = 0; k < kStage2Taps; ++k) {
            const float h = stage2Taps_[k];
            i48 += h * stage2BufI_[idx];
            q48 += h * stage2BufQ_[idx];
            idx = (idx == 0) ? (kStage2Taps - 1) : (idx - 1);
        }
        stage2Pos_ = (stage2Pos_ + 1) % kStage2Taps;

        // Stage 3A: Dedicated linear-phase AIS complex channel filter (fc = 11.5 kHz, 23 kHz RF BW)
        aisBufI_[aisPos_] = i48;
        aisBufQ_[aisPos_] = q48;
        float iAis = 0.0f;
        float qAis = 0.0f;
        size_t aIdx = aisPos_;
        for (size_t k = 0; k < kAisTaps; ++k) {
            const float h = aisTaps_[k];
            iAis += h * aisBufI_[aIdx];
            qAis += h * aisBufQ_[aIdx];
            aIdx = (aIdx == 0) ? (kAisTaps - 1) : (aIdx - 1);
        }
        aisPos_ = (aisPos_ + 1) % kAisTaps;

        // Stage 3B: Configurable 4th-order Butterworth complex channel filter for user audio NFM
        const float iAud = audioRfI2_.process(audioRfI1_.process(i48));
        const float qAud = audioRfQ2_.process(audioRfQ1_.process(q48));

        constexpr float kRadToHz = static_cast<float>(kOutputSampleRate / (2.0 * 3.14159265358979323846));
        if (hasPrev48_) {
            const float aisCross = prevAisI_ * qAis - prevAisQ_ * iAis;
            const float aisDot   = prevAisI_ * iAis + prevAisQ_ * qAis;
            aisInstFreqHz = std::atan2(aisCross, aisDot) * kRadToHz;

            const float audCross = prevAudioI_ * qAud - prevAudioQ_ * iAud;
            const float audDot   = prevAudioI_ * iAud + prevAudioQ_ * qAud;
            audioInstFreqHz = std::atan2(audCross, audDot) * kRadToHz;
        } else {
            aisInstFreqHz = 0.0f;
            audioInstFreqHz = 0.0f;
            hasPrev48_ = true;
        }

        prevAisI_ = iAis;
        prevAisQ_ = qAis;
        prevAudioI_ = iAud;
        prevAudioQ_ = qAud;
        return true;
    }

private:
    static constexpr size_t kStage2Taps = 55;
    static constexpr size_t kAisTaps = 31;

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

    std::array<float, kStage2Taps> stage2Taps_{};
    std::array<float, kStage2Taps> stage2BufI_{};
    std::array<float, kStage2Taps> stage2BufQ_{};
    size_t stage2Pos_{0};
    unsigned int firCount_{0};

    std::array<float, kAisTaps> aisTaps_{};
    std::array<float, kAisTaps> aisBufI_{};
    std::array<float, kAisTaps> aisBufQ_{};
    size_t aisPos_{0};

    BiquadSection audioRfI1_, audioRfI2_;
    BiquadSection audioRfQ1_, audioRfQ2_;

    float prevAisI_{0.0f}, prevAisQ_{0.0f};
    float prevAudioI_{0.0f}, prevAudioQ_{0.0f};
    bool hasPrev48_{false};
};

} // namespace radio
