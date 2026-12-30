#pragma once

#include <algorithm>
#include <array>
#include <cmath>

namespace radio {

class BiquadSection {
public:
    void setCoefficients(float b0, float b1, float b2, float a1, float a2) {
        b0_ = b0; b1_ = b1; b2_ = b2;
        a1_ = a1; a2_ = a2;
    }

    float b0() const { return b0_; }
    float b1() const { return b1_; }
    float b2() const { return b2_; }
    float a1() const { return a1_; }
    float a2() const { return a2_; }

    float process(float in) {
        float out = b0_ * in + b1_ * x1_ + b2_ * x2_ - a1_ * y1_ - a2_ * y2_;
        x2_ = x1_;
        x1_ = in;
        y2_ = y1_;
        y1_ = out;
        return out;
    }

    void reset() {
        x1_ = x2_ = y1_ = y2_ = 0.0f;
    }

private:
    float b0_ = 1.0f, b1_ = 0.0f, b2_ = 0.0f;
    float a1_ = 0.0f, a2_ = 0.0f;
    float x1_ = 0.0f, x2_ = 0.0f;
    float y1_ = 0.0f, y2_ = 0.0f;
};

// 4th-order Chebyshev Type I Low-Pass Filter for post-demodulation audio filtering
class ChebyshevLowPassFilter {
public:
    ChebyshevLowPassFilter() = default;

    void design(double cutoffHz, double sampleRateHz, double rippleDb = 0.5) {
        if (cutoffHz <= 0.0 || sampleRateHz <= 0.0) return;

        constexpr double pi = 3.14159265358979323846;
        const double nyquist = sampleRateHz * 0.5;
        const double clampedCutoff = std::min(cutoffHz, nyquist * 0.95);

        // Pre-warped angular frequency
        const double omegaC = 2.0 * sampleRateHz * std::tan(pi * clampedCutoff / sampleRateHz);

        const double epsilon = std::sqrt(std::pow(10.0, rippleDb / 10.0) - 1.0);
        constexpr int N = 4; // 4th order -> 2 biquad sections

        const double v0 = std::asinh(1.0 / epsilon) / static_cast<double>(N);
        const double sinh_v0 = std::sinh(v0);
        const double cosh_v0 = std::cosh(v0);

        double sectionGains = 1.0;
        for (int k = 1; k <= N / 2; ++k) {
            const double phi_k = pi * (2 * k - 1) / (2.0 * N);
            const double sigma_k = -sinh_v0 * std::sin(phi_k);
            const double omega_k = cosh_v0 * std::cos(phi_k);

            const double a_k = sigma_k * omegaC;
            const double b_k = omega_k * omegaC;
            const double poleMagSq = a_k * a_k + b_k * b_k;

            const double fs = sampleRateHz;
            const double D_k = 4.0 * fs * fs - 4.0 * fs * a_k + poleMagSq;

            const double num0 = (omegaC * omegaC) / D_k;
            const double num1 = 2.0 * num0;
            const double num2 = num0;

            const double den1 = 2.0 * (omegaC * omegaC - 4.0 * fs * fs) / D_k;
            const double den2 = (4.0 * fs * fs + 4.0 * fs * a_k + poleMagSq) / D_k;

            sections_[k - 1].setCoefficients(
                static_cast<float>(num0),
                static_cast<float>(num1),
                static_cast<float>(num2),
                static_cast<float>(den1),
                static_cast<float>(den2)
            );

            const double dcGain = (num0 + num1 + num2) / (1.0 + den1 + den2);
            sectionGains *= dcGain;
        }

        const double targetDcGain = 1.0 / std::sqrt(1.0 + epsilon * epsilon);
        const float scale = static_cast<float>(targetDcGain / (sectionGains > 1e-12 ? sectionGains : 1.0));

        sections_[0].setCoefficients(
            sections_[0].b0() * scale,
            sections_[0].b1() * scale,
            sections_[0].b2() * scale,
            sections_[0].a1(),
            sections_[0].a2()
        );
    }

    float process(float sample) {
        float s = sections_[0].process(sample);
        return sections_[1].process(s);
    }

    void reset() {
        sections_[0].reset();
        sections_[1].reset();
    }

private:
    std::array<BiquadSection, 2> sections_;
};

inline void designButterworthLpf(double cutoffHz, double sampleRateHz, BiquadSection& section) {
    if (cutoffHz <= 0.0 || sampleRateHz <= 0.0) return;
    constexpr double pi = 3.14159265358979323846;
    const double nyquist = sampleRateHz * 0.5;
    const double clampedCutoff = std::min(cutoffHz, nyquist * 0.95);
    const double omegaC = 2.0 * sampleRateHz * std::tan(pi * clampedCutoff / sampleRateHz);
    const double fs = sampleRateHz;
    const double D = 4.0 * fs * fs + 2.82842712474619 * fs * omegaC + omegaC * omegaC;
    const double b0 = (omegaC * omegaC) / D;
    const double b1 = 2.0 * b0;
    const double b2 = b0;
    const double a1 = 2.0 * (omegaC * omegaC - 4.0 * fs * fs) / D;
    const double a2 = (4.0 * fs * fs - 2.82842712474619 * fs * omegaC + omegaC * omegaC) / D;
    section.setCoefficients(
        static_cast<float>(b0), static_cast<float>(b1), static_cast<float>(b2),
        static_cast<float>(a1), static_cast<float>(a2));
}

} // namespace radio
