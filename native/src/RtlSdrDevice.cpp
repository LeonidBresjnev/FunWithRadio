#include "RtlSdrDevice.h"

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <complex>
#include <cstdint>
#include <cstring>
#include <exception>
#include <iomanip>
#include <iostream>
#include <sstream>
#include <thread>
#include <utility>
#include <vector>

#define NOMINMAX
#include <windows.h>
#include <mmsystem.h>

namespace radio {

namespace {

constexpr double kSampleRate = 2'400'000.0;
constexpr unsigned int kAudioRate = 48'000;
constexpr unsigned int kDecimation = 50;
constexpr unsigned int kAudioSlots = 12;
constexpr unsigned int kAudioSamplesPerSlot = 2048;
constexpr unsigned int kSpectrumFftSize = 4096;
constexpr unsigned int kSpectrumDisplayBins = 256;
constexpr unsigned int kFullBandDisplayBins = 1024;
constexpr double kSpectrumBinWidthHz = kSampleRate / kSpectrumFftSize;
constexpr double kPeakSearchRadiusHz = 150'000.0;
constexpr double kDcExclusionHz = 15'000.0;
constexpr double kReceiverBandMinimumMHz = 20.0;
constexpr double kReceiverBandMaximumMHz = 240.0;
constexpr double kScanBandMaximumMHz = 240.0;
constexpr double kSweepCenterStepMHz = 1.8;
constexpr double kSweepCenterOffsetMHz = 1.0;
constexpr double kEmergencyChannelMHz = 156.8;
constexpr double kEmergencyCaptureRadiusMHz = 1.0;
constexpr double kEmergencySignalHalfBandwidthHz = 12'500.0;
constexpr unsigned int kEmergencySignalConfirmBuffers = 3;
constexpr unsigned int kEmergencySilenceRestoreBuffers = 100;
constexpr unsigned int kScanDiscardBuffersAfterTune = 4;
constexpr auto kScanSampleTimeout = std::chrono::milliseconds(1500);

}

struct RtlSdrDevice::AudioOutput {
    struct Buffer {
        WAVEHDR header{};
        std::array<short, kAudioSamplesPerSlot> samples{};
        bool prepared = false;
    };

    HWAVEOUT handle = nullptr;
    std::array<Buffer, kAudioSlots> buffers{};
    unsigned int nextBuffer = 0;
};

RtlSdrDevice::~RtlSdrDevice() {
    stop();
    if (library_ != nullptr) {
        FreeLibrary(static_cast<HMODULE>(library_));
    }
}

bool RtlSdrDevice::start(double frequencyMHz, int volume, std::string& error, bool withAudio) {
    if (device_ != nullptr || captureThread_.joinable()) {
        stop();
    }
    if (!load(error)) {
        return false;
    }
    std::clog << "VHF: opening RTL-SDR" << std::endl;
    const int result = open_(&device_, 0);
    if (result != 0) {
        error = "Cannot open RTL-SDR (error " + std::to_string(result) + "). Check the USB connection and close other receivers.";
        device_ = nullptr;
        return false;
    }
    std::clog << "VHF: configuring tuner at " << frequencyMHz << " MHz" << std::endl;
    const int dsMode = directSamplingMode_.load(std::memory_order_acquire);
    // Apply direct sampling BEFORE gain/frequency: librtlsdr's rtlsdr_set_direct_sampling(dev, 0)
    // re-initializes the tuner chip and resets gain/frequency registers. A freshly opened device is already mode 0.
    if (dsMode != 0 && setDirectSampling_) {
        setDirectSampling_(device_, dsMode);
    }
    setTunerGainMode_(device_, 1);
    if (setTunerGain_) setTunerGain_(device_, tunerGainTenthsDb_.load(std::memory_order_acquire));
    if (setSampleRate_(device_, static_cast<unsigned int>(kSampleRate)) != 0 ||
        !setFrequency(frequencyMHz, error) ||
        resetBuffer_(device_) != 0) {
        if (error.empty()) error = "Could not configure RTL-SDR device";
        stop();
        return false;
    }
    if (withAudio) std::clog << "VHF: opening Windows audio" << std::endl;
    if (withAudio && !openAudio(error)) {
        stop();
        return false;
    }

    volume_.store(std::clamp(volume, 0, 100), std::memory_order_relaxed);
    stopping_.store(false, std::memory_order_release);
    captureEnded_.store(false, std::memory_order_release);
    captureError_.clear();
    dcI_ = dcQ_ = previousI_ = previousQ_ = 0.0f;
    deemphasis_ = envelopeDc_ = decimationSum_ = 0.0f;
    decimationCount_ = 0;
    hasPreviousIq_ = false;
    nfmDecimator_.reset();
    rdsDecoder_.reset();
    aisDecoder_.reset();
    aisDecoderUpper_.reset();
    {
        std::lock_guard<std::mutex> lock(aisReportMutex_);
        lastAisReport_.clear();
        nextAisFromUpper_ = false;
    }
    updateAisChannelLabels();
    aisResetGenerationSeen_ = aisResetGeneration_.load(std::memory_order_acquire);
    try {
        std::clog << "VHF: starting sample capture" << std::endl;
        captureThread_ = std::thread(&RtlSdrDevice::captureLoop, this);
    } catch (const std::exception& exception) {
        error = std::string("Could not start RTL-SDR capture: ") + exception.what();
        captureEnded_.store(true, std::memory_order_release);
        stop();
        return false;
    }
    return true;
}

bool RtlSdrDevice::setFrequency(double frequencyMHz, std::string& error) {
    std::lock_guard<std::mutex> emergencyLock(emergencyMutex_);
    if (emergencyWatchEnabled_.load(std::memory_order_acquire)) {
        emergencyWatchEnabled_.store(false, std::memory_order_release);
        emergencySignalCount_ = 0;
        emergencySilenceCount_ = 0;
        if (emergencyChannelActive_.load(std::memory_order_acquire) && !restoreEmergencyFrequency(error)) {
            return false;
        }
    }
    return setFrequencyWithoutEmergencyLock(frequencyMHz, error);
}

bool RtlSdrDevice::setFrequencyWithoutEmergencyLock(double frequencyMHz, std::string& error) {
    if (device_ == nullptr) {
        error = "RTL-SDR device is not running";
        return false;
    }
    const auto frequencyHz = static_cast<unsigned int>(frequencyMHz * 1'000'000.0 + 0.5);
    if (setCenterFrequency_(device_, frequencyHz) != 0) {
        error = "RTL-SDR rejected the requested frequency";
        return false;
    }
    centerFrequencyMHz_.store(frequencyMHz, std::memory_order_release);
    spectrumGeneration_.fetch_add(1, std::memory_order_acq_rel);
    audioFilterGeneration_.fetch_add(1, std::memory_order_acq_rel);
    aisResetGeneration_.fetch_add(1, std::memory_order_acq_rel);
    {
        std::lock_guard<std::mutex> lock(spectrumMutex_);
        latestSpectrum_ = {};
        fullSpectrumPowerDb_.clear();
        hasSpectrum_ = false;
    }
    return true;
}

void RtlSdrDevice::setTunerGainDb(double gainDb) {
    const int tenths = static_cast<int>(std::round(std::clamp(gainDb, 0.0, 50.0) * 10.0));
    tunerGainTenthsDb_.store(tenths, std::memory_order_release);
    if (device_ && setTunerGainMode_) {
        setTunerGainMode_(device_, 1);
        if (setTunerGain_) setTunerGain_(device_, tenths);
    }
}

double RtlSdrDevice::tunerGainDb() const {
    return static_cast<double>(tunerGainTenthsDb_.load(std::memory_order_acquire)) / 10.0;
}

void RtlSdrDevice::setDirectSamplingMode(int mode) {
    const int clamped = std::clamp(mode, 0, 2);
    const int previous = directSamplingMode_.exchange(clamped, std::memory_order_acq_rel);
    if (device_ && setDirectSampling_ && clamped != previous) {
        setDirectSampling_(device_, clamped);
        // Switching back to quadrature mode (0) re-initializes the tuner chip in librtlsdr,
        // so re-apply manual gain and center frequency.
        if (clamped == 0) {
            if (setTunerGainMode_) setTunerGainMode_(device_, 1);
            if (setTunerGain_) setTunerGain_(device_, tunerGainTenthsDb_.load(std::memory_order_acquire));
            const auto frequencyHz = static_cast<unsigned int>(
                centerFrequencyMHz_.load(std::memory_order_acquire) * 1'000'000.0 + 0.5);
            if (setCenterFrequency_) setCenterFrequency_(device_, frequencyHz);
        }
    }
}

int RtlSdrDevice::directSamplingMode() const {
    return directSamplingMode_.load(std::memory_order_acquire);
}

bool RtlSdrDevice::setEmergencyWatchEnabled(bool enabled, std::string& error) {
    std::lock_guard<std::mutex> emergencyLock(emergencyMutex_);
    if (!enabled) {
        emergencyWatchEnabled_.store(false, std::memory_order_release);
        emergencySignalCount_ = 0;
        emergencySilenceCount_ = 0;
        if (emergencyChannelActive_.load(std::memory_order_acquire) && !restoreEmergencyFrequency(error)) {
            return false;
        }
        return true;
    }
    if (!captureActive()) {
        error = "Start analogue reception before enabling the 156.8 MHz emergency watch";
        return false;
    }
    const double currentFrequencyMHz = centerFrequencyMHz_.load(std::memory_order_acquire);
    if (std::abs(currentFrequencyMHz - kEmergencyChannelMHz) > kEmergencyCaptureRadiusMHz) {
        error = "156.8 MHz is outside the current RTL-SDR capture window; tune within 1 MHz to enable emergency watch";
        return false;
    }
    emergencyReturnFrequencyMHz_ = currentFrequencyMHz;
    emergencyReturnModulation_ = modulation_.load(std::memory_order_acquire);
    emergencyReturnBandwidthKHz_ = audioBandwidthKHz_.load(std::memory_order_acquire);
    emergencySignalCount_ = 0;
    emergencySilenceCount_ = 0;
    emergencyWatchEnabled_.store(true, std::memory_order_release);
    return true;
}

EmergencyWatchState RtlSdrDevice::emergencyWatchState() const {
    const bool enabled = emergencyWatchEnabled_.load(std::memory_order_acquire);
    const bool active = emergencyChannelActive_.load(std::memory_order_acquire);
    const bool available = captureActive() &&
        (enabled || active || std::abs(centerFrequencyMHz_.load(std::memory_order_acquire) - kEmergencyChannelMHz) <=
                       kEmergencyCaptureRadiusMHz);
    return EmergencyWatchState{enabled, available, active};
}

bool RtlSdrDevice::probeEmergencyChannel(bool resumePrevious, bool& signalFound, std::string& error) {
    signalFound = false;
    const double previousFrequencyMHz = centerFrequencyMHz_.load(std::memory_order_acquire);
    const int previousModulation = modulation_.load(std::memory_order_acquire);
    const double previousBandwidthKHz = audioBandwidthKHz_.load(std::memory_order_acquire);
    const int currentVolume = volume_.load(std::memory_order_acquire);
    stop();
    setModulation(2);
    setAudioBandwidthKHz(2.5);
    emergencyProbeMode_.store(true, std::memory_order_release);
    if (!start(kEmergencyChannelMHz, currentVolume, error, false)) {
        emergencyProbeMode_.store(false, std::memory_order_release);
        if (resumePrevious) {
            setModulation(previousModulation);
            setAudioBandwidthKHz(previousBandwidthKHz);
            start(previousFrequencyMHz, currentVolume, error, true);
        }
        return false;
    }

    const auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(900);
    while (std::chrono::steady_clock::now() < deadline) {
        std::vector<float> powerDb;
        {
            std::lock_guard<std::mutex> lock(spectrumMutex_);
            if (hasSpectrum_) powerDb = fullSpectrumPowerDb_;
        }
        if (powerDb.size() == kSpectrumFftSize) {
            const int signalRadius = static_cast<int>(kEmergencySignalHalfBandwidthHz / kSpectrumBinWidthHz);
            const int noiseOffset = static_cast<int>(40'000.0 / kSpectrumBinWidthHz);
            const int noiseRadius = static_cast<int>(100'000.0 / kSpectrumBinWidthHz);
            const int targetBin = static_cast<int>(kSpectrumFftSize / 2);
            std::vector<float> noiseBins;
            noiseBins.reserve((noiseRadius - noiseOffset + 1) * 2);
            for (int offset = noiseOffset; offset <= noiseRadius; ++offset) {
                noiseBins.push_back(powerDb[targetBin - offset]);
                noiseBins.push_back(powerDb[targetBin + offset]);
            }
            const auto middle = noiseBins.begin() + static_cast<std::ptrdiff_t>(noiseBins.size() / 2);
            std::nth_element(noiseBins.begin(), middle, noiseBins.end());
            const float noiseFloor = *middle;
            double signalPower = 0.0;
            int includedSignalBins = 0;
            int strongSignalBins = 0;
            for (int offset = -signalRadius; offset <= signalRadius; ++offset) {
                if (std::abs(offset) <= 1) continue;
                const float binPowerDb = powerDb[targetBin + offset];
                signalPower += std::pow(10.0, binPowerDb / 10.0);
                ++includedSignalBins;
                if (binPowerDb >= noiseFloor + 8.0f) ++strongSignalBins;
            }
            const double noisePower = std::pow(10.0, noiseFloor / 10.0) * includedSignalBins;
            const float signalToNoiseDb = static_cast<float>(10.0 * std::log10(signalPower / noisePower + 1e-12));
            signalFound = signalToNoiseDb >= 6.0f && strongSignalBins >= 3;
            break;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(25));
    }

    stop();
    emergencyProbeMode_.store(false, std::memory_order_release);
    if (signalFound) {
        setModulation(2);
        setAudioBandwidthKHz(2.5);
        if (!start(kEmergencyChannelMHz, currentVolume, error, true)) return false;
        std::lock_guard<std::mutex> lock(emergencyMutex_);
        emergencyReturnFrequencyMHz_ = resumePrevious ? previousFrequencyMHz : kEmergencyChannelMHz;
        emergencyReturnModulation_ = resumePrevious ? previousModulation : 2;
        emergencyReturnBandwidthKHz_ = resumePrevious ? static_cast<float>(previousBandwidthKHz) : 2.5f;
        emergencySignalCount_ = 0;
        emergencySilenceCount_ = 0;
        emergencyWatchEnabled_.store(true, std::memory_order_release);
        emergencyChannelActive_.store(true, std::memory_order_release);
        return true;
    }

    if (resumePrevious) {
        setModulation(previousModulation);
        setAudioBandwidthKHz(previousBandwidthKHz);
        if (!start(previousFrequencyMHz, currentVolume, error, true)) return false;
    }
    return true;
}

bool RtlSdrDevice::restoreEmergencyFrequency(std::string& error) {
    if (!setFrequencyWithoutEmergencyLock(emergencyReturnFrequencyMHz_, error)) return false;
    modulation_.store(emergencyReturnModulation_, std::memory_order_release);
    audioBandwidthKHz_.store(emergencyReturnBandwidthKHz_, std::memory_order_release);
    audioFilterGeneration_.fetch_add(1, std::memory_order_acq_rel);
    emergencyChannelActive_.store(false, std::memory_order_release);
    return true;
}

void RtlSdrDevice::setVolume(int volume) {
    volume_.store(std::clamp(volume, 0, 100), std::memory_order_relaxed);
}

void RtlSdrDevice::setModulation(int modulation) {
    const int clamped = std::clamp(modulation, 0, 2);
    if (modulation_.exchange(clamped, std::memory_order_acq_rel) != clamped) {
        audioFilterGeneration_.fetch_add(1, std::memory_order_acq_rel);
    }
}

void RtlSdrDevice::setAudioBandwidthKHz(double bandwidthKHz) {
    if (!std::isfinite(bandwidthKHz)) return;
    const float clamped = static_cast<float>(std::clamp(bandwidthKHz, 1.0, 75.0));
    if (audioBandwidthKHz_.exchange(clamped, std::memory_order_acq_rel) != clamped) {
        audioFilterGeneration_.fetch_add(1, std::memory_order_acq_rel);
    }
}

void RtlSdrDevice::setRfBandwidthKHz(double bandwidthKHz) {
    if (!std::isfinite(bandwidthKHz)) return;
    const float clamped = (bandwidthKHz <= 0.0) ? 0.0f : static_cast<float>(std::clamp(bandwidthKHz, 5.0, 250.0));
    if (rfBandwidthKHz_.exchange(clamped, std::memory_order_acq_rel) != clamped) {
        audioFilterGeneration_.fetch_add(1, std::memory_order_acq_rel);
    }
}

void RtlSdrDevice::setFrequencyDeviationKHz(double deviationKHz) {
    if (!std::isfinite(deviationKHz)) return;
    const float clamped = static_cast<float>(std::clamp(deviationKHz, 1.0, 100.0));
    if (frequencyDeviationKHz_.exchange(clamped, std::memory_order_acq_rel) != clamped) {
        audioFilterGeneration_.fetch_add(1, std::memory_order_acq_rel);
    }
}

double RtlSdrDevice::audioBandwidthKHz() const {
    return audioBandwidthKHz_.load(std::memory_order_acquire);
}

double RtlSdrDevice::autoAudioBandwidthKHz(double frequencyMHz) const {
    std::lock_guard<std::mutex> lock(spectrumMutex_);
    if (!hasSpectrum_ || fullSpectrumPowerDb_.size() != kSpectrumFftSize) return 0;

    const double tunedOffsetHz = (frequencyMHz - latestSpectrum_.centerFrequencyMHz) * 1'000'000.0;
    const int selectedBin = static_cast<int>(std::lround(tunedOffsetHz / kSpectrumBinWidthHz)) +
                            static_cast<int>(kSpectrumFftSize / 2);
    const int searchRadiusBins = static_cast<int>(kPeakSearchRadiusHz / kSpectrumBinWidthHz);
    const int firstBin = std::max(1, selectedBin - searchRadiusBins);
    const int lastBin = std::min(static_cast<int>(kSpectrumFftSize) - 2, selectedBin + searchRadiusBins);
    if (firstBin >= lastBin) return 0;

    std::vector<float> noisePower;
    for (int bin = 0; bin < static_cast<int>(kSpectrumFftSize); ++bin) {
        const double offsetHz = (bin - static_cast<int>(kSpectrumFftSize / 2)) * kSpectrumBinWidthHz;
        const double distanceFromStationHz = std::abs(offsetHz - tunedOffsetHz);
        if (distanceFromStationHz >= 250'000.0 && distanceFromStationHz <= 500'000.0) {
            noisePower.push_back(fullSpectrumPowerDb_[bin]);
        }
    }
    if (noisePower.empty()) return 0;
    const auto middle = noisePower.begin() + static_cast<std::ptrdiff_t>(noisePower.size() / 2);
    std::nth_element(noisePower.begin(), middle, noisePower.end());
    const float noiseFloor = *middle;

    int peakBin = -1;
    float peakPower = noiseFloor + 4.0f;
    for (int bin = firstBin; bin <= lastBin; ++bin) {
        const double offsetHz = (bin - static_cast<int>(kSpectrumFftSize / 2)) * kSpectrumBinWidthHz;
        if (std::abs(offsetHz) < kDcExclusionHz) continue;
        if (fullSpectrumPowerDb_[bin] > peakPower) {
            peakPower = fullSpectrumPowerDb_[bin];
            peakBin = bin;
        }
    }
    if (peakBin < 0) return 0;

    int firstSignalBin = lastBin;
    int lastSignalBin = firstBin;
    const float signalThreshold = noiseFloor + 8.0f;
    for (int bin = firstBin; bin <= lastBin; ++bin) {
        const double offsetHz = (bin - static_cast<int>(kSpectrumFftSize / 2)) * kSpectrumBinWidthHz;
        if (std::abs(offsetHz) >= kDcExclusionHz && fullSpectrumPowerDb_[bin] >= signalThreshold) {
            firstSignalBin = std::min(firstSignalBin, bin);
            lastSignalBin = std::max(lastSignalBin, bin);
        }
    }
    if (lastSignalBin <= firstSignalBin) return 0;

    const double occupiedBandwidthHz = (lastSignalBin - firstSignalBin) * kSpectrumBinWidthHz;
    if (occupiedBandwidthHz < 100'000.0) return 8;
    if (occupiedBandwidthHz < 140'000.0) return 10;
    if (occupiedBandwidthHz < 180'000.0) return 12;
    return 15;
}

void RtlSdrDevice::stop() {
    {
        std::lock_guard<std::mutex> emergencyLock(emergencyMutex_);
        emergencyWatchEnabled_.store(false, std::memory_order_release);
        emergencyChannelActive_.store(false, std::memory_order_release);
        emergencySignalCount_ = 0;
        emergencySilenceCount_ = 0;
    }
    stopping_.store(true, std::memory_order_release);
    if (captureThread_.joinable()) {
        while (!captureEnded_.load(std::memory_order_acquire)) {
            if (device_ != nullptr && cancelAsync_ != nullptr) {
                cancelAsync_(device_);
            }
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
        captureThread_.join();
    }
    closeAudio();
    if (device_ != nullptr) {
        close_(device_);
        device_ = nullptr;
    }
    std::lock_guard<std::mutex> lock(spectrumMutex_);
    latestSpectrum_ = {};
    fullSpectrumPowerDb_.clear();
    hasSpectrum_ = false;
}

void RtlSdrDevice::wakeScanWait() {
    scanSampleReady_.notify_all();
}

bool RtlSdrDevice::takeCaptureError(std::string& error) {
    if (!captureEnded_.load(std::memory_order_acquire) || stopping_.load(std::memory_order_acquire) ||
        captureError_.empty()) {
        return false;
    }
    error = captureError_;
    return true;
}

bool RtlSdrDevice::captureActive() const {
    return device_ != nullptr && !stopping_.load(std::memory_order_acquire) &&
           !captureEnded_.load(std::memory_order_acquire);
}

void RtlSdrDevice::setAisDualChannelSplit(bool enabled) {
    if (aisDualChannelSplit_.exchange(enabled, std::memory_order_acq_rel) != enabled) {
        updateAisChannelLabels();
        aisResetGeneration_.fetch_add(1, std::memory_order_acq_rel);
    }
}

void RtlSdrDevice::updateAisChannelLabels() {
    const double centerMHz = centerFrequencyMHz_.load(std::memory_order_acquire);
    const bool dualSplit = aisDualChannelSplit_.load(std::memory_order_acquire);
    auto formatLabel = [](double freqMHz, const char* offsetSuffix) {
        if (std::abs(freqMHz - 161.975) <= 0.010) return std::string("AIS 1 (161.975 MHz)");
        if (std::abs(freqMHz - 162.025) <= 0.010) return std::string("AIS 2 (162.025 MHz)");
        std::ostringstream ss;
        ss << std::fixed << std::setprecision(3) << freqMHz << " MHz";
        if (offsetSuffix != nullptr) ss << " (" << offsetSuffix << ")";
        return ss.str();
    };
    if (dualSplit) {
        aisDecoder_.setChannelLabel(formatLabel(centerMHz - 0.025, "-25 kHz"));
        aisDecoderUpper_.setChannelLabel(formatLabel(centerMHz + 0.025, "+25 kHz"));
    } else {
        aisDecoder_.setChannelLabel(formatLabel(centerMHz, nullptr));
        aisDecoderUpper_.setChannelLabel("");
    }
}

std::string RtlSdrDevice::rdsText() const {
    return rdsDecoder_.text();
}

std::string RtlSdrDevice::aisText() const {
    std::lock_guard<std::mutex> lock(aisReportMutex_);
    std::string report;
    if (aisDualChannelSplit_.load(std::memory_order_acquire)) {
        // Round-robin drain both lower (-25 kHz) and upper (+25 kHz) channels fairly
        const bool firstUpper = nextAisFromUpper_;
        const bool popped = firstUpper
            ? (aisDecoderUpper_.popPendingReport(report) || aisDecoder_.popPendingReport(report))
            : (aisDecoder_.popPendingReport(report) || aisDecoderUpper_.popPendingReport(report));
        if (popped) {
            nextAisFromUpper_ = !firstUpper;
            lastAisReport_ = report;
        }
        return lastAisReport_;
    }
    if (aisDecoder_.popPendingReport(report)) {
        lastAisReport_ = report;
    }
    return lastAisReport_;
}

bool RtlSdrDevice::spectrumSnapshot(SpectrumSnapshot& snapshot) const {
    std::lock_guard<std::mutex> lock(spectrumMutex_);
    if (!hasSpectrum_) return false;
    snapshot = latestSpectrum_;
    return true;
}

bool RtlSdrDevice::findNearestPeak(double frequencyMHz, double& peakFrequencyMHz) const {
    std::lock_guard<std::mutex> lock(spectrumMutex_);
    if (!hasSpectrum_ || fullSpectrumPowerDb_.size() != kSpectrumFftSize) return false;

    const double centerFrequencyMHz = latestSpectrum_.centerFrequencyMHz;
    const double selectedOffsetHz = (frequencyMHz - centerFrequencyMHz) * 1'000'000.0;
    const int selectedBin = static_cast<int>(std::lround(selectedOffsetHz / kSpectrumBinWidthHz)) +
                            static_cast<int>(kSpectrumFftSize / 2);
    const int searchRadiusBins = static_cast<int>(kPeakSearchRadiusHz / kSpectrumBinWidthHz);
    const int firstBin = std::max(1, selectedBin - searchRadiusBins);
    const int lastBin = std::min(static_cast<int>(kSpectrumFftSize) - 2, selectedBin + searchRadiusBins);
    if (firstBin >= lastBin) return false;

    std::vector<float> localPower;
    localPower.reserve(lastBin - firstBin + 1);
    for (int bin = firstBin; bin <= lastBin; ++bin) {
        const double offsetHz = (bin - static_cast<int>(kSpectrumFftSize / 2)) * kSpectrumBinWidthHz;
        if (std::abs(offsetHz) >= kDcExclusionHz) {
            localPower.push_back(fullSpectrumPowerDb_[bin]);
        }
    }
    if (localPower.empty()) return false;
    const auto middle = localPower.begin() + static_cast<std::ptrdiff_t>(localPower.size() / 2);
    std::nth_element(localPower.begin(), middle, localPower.end());
    const float minimumPeakPower = *middle + 4.0f;

    int peakBin = -1;
    float peakPower = minimumPeakPower;
    for (int bin = firstBin; bin <= lastBin; ++bin) {
        const double offsetHz = (bin - static_cast<int>(kSpectrumFftSize / 2)) * kSpectrumBinWidthHz;
        if (std::abs(offsetHz) < kDcExclusionHz) continue;
        const float power = fullSpectrumPowerDb_[bin];
        if (power >= fullSpectrumPowerDb_[bin - 1] && power > fullSpectrumPowerDb_[bin + 1] && power > peakPower) {
            peakPower = power;
            peakBin = bin;
        }
    }
    if (peakBin < 0) return false;

    const double left = fullSpectrumPowerDb_[peakBin - 1];
    const double center = fullSpectrumPowerDb_[peakBin];
    const double right = fullSpectrumPowerDb_[peakBin + 1];
    const double denominator = left - 2.0 * center + right;
    const double interpolation = denominator == 0.0 ? 0.0 : std::clamp(0.5 * (left - right) / denominator, -0.5, 0.5);
    const double offsetHz = (peakBin + interpolation - static_cast<int>(kSpectrumFftSize / 2)) * kSpectrumBinWidthHz;
    peakFrequencyMHz = std::clamp(centerFrequencyMHz + offsetHz / 1'000'000.0,
                                  kReceiverBandMinimumMHz, kReceiverBandMaximumMHz);
    return true;
}

bool RtlSdrDevice::scanFullBand(double startFrequencyMHz, double endFrequencyMHz,
                                std::vector<float>& powerDb, std::string& error,
                                const std::atomic<std::uint64_t>& scanGeneration,
                                std::uint64_t expectedGeneration, std::atomic<int>& progressPercent) {
    if (device_ == nullptr || stopping_.load(std::memory_order_acquire)) {
        error = "Start the RTL-SDR receiver before scanning the VHF band";
        return false;
    }

    const double scanStart = std::clamp(startFrequencyMHz, kReceiverBandMinimumMHz, kScanBandMaximumMHz);
    const double scanEnd = std::clamp(endFrequencyMHz, scanStart + 0.5, kScanBandMaximumMHz);

    const double selectedFrequencyMHz = centerFrequencyMHz_.load(std::memory_order_acquire);
    scanning_.store(true, std::memory_order_release);
    progressPercent.store(0, std::memory_order_release);
    bool scanSucceeded = false;
    bool cancelled = false;
    int completedSlices = 0;
    std::vector<double> scannedPowerLinear(kFullBandDisplayBins, 0.0);
    std::vector<unsigned int> scannedPowerCounts(kFullBandDisplayBins, 0);
    const int sweepSliceCount = std::max(1, static_cast<int>(std::ceil((scanEnd - scanStart) / kSweepCenterStepMHz)));
    int sliceIndex = 0;
    for (double centerFrequencyMHz = scanStart + kSweepCenterOffsetMHz;
         centerFrequencyMHz - 1.0 <= scanEnd;
         centerFrequencyMHz += kSweepCenterStepMHz, ++sliceIndex) {
        if (scanGeneration.load(std::memory_order_acquire) != expectedGeneration ||
            stopping_.load(std::memory_order_acquire)) {
            cancelled = true;
            break;
        }
        std::unique_lock<std::mutex> waitLock(scanWaitMutex_);
        if (!setFrequency(centerFrequencyMHz, error)) {
            break;
        }
        const std::uint64_t previousSampleGeneration = scanSampleGeneration_.load(std::memory_order_acquire);
        scanDiscardBuffers_.store(kScanDiscardBuffersAfterTune, std::memory_order_release);
        const bool sampleReady = scanSampleReady_.wait_for(waitLock, kScanSampleTimeout, [&] {
            return scanSampleGeneration_.load(std::memory_order_acquire) > previousSampleGeneration ||
                   scanGeneration.load(std::memory_order_acquire) != expectedGeneration ||
                   stopping_.load(std::memory_order_acquire) ||
                   captureEnded_.load(std::memory_order_acquire);
        });
        waitLock.unlock();
        if (scanGeneration.load(std::memory_order_acquire) != expectedGeneration ||
            stopping_.load(std::memory_order_acquire)) {
            cancelled = true;
            break;
        }
        if (!sampleReady || captureEnded_.load(std::memory_order_acquire)) {
            error = "Timed out waiting for fresh RTL-SDR samples during the VHF scan";
            break;
        }
        SpectrumSnapshot slice;
        if (!spectrumSnapshot(slice) || std::abs(slice.centerFrequencyMHz - centerFrequencyMHz) > 0.001) {
            error = "No usable RF samples were captured during the VHF scan";
            break;
        }

        for (unsigned int index = 0; index < slice.powerDb.size(); ++index) {
            const double frequencyMHz = centerFrequencyMHz - 1.2 +
                                        (index + 0.5) * 2.4 / slice.powerDb.size();
            const double offsetHz = (frequencyMHz - centerFrequencyMHz) * 1'000'000.0;
            if (std::abs(offsetHz) < kDcExclusionHz || std::abs(offsetHz) > 1'000'000.0 ||
                frequencyMHz < scanStart ||
                frequencyMHz > scanEnd) {
                continue;
            }
            const auto bandIndex = static_cast<unsigned int>(
                (frequencyMHz - scanStart) / (scanEnd - scanStart) *
                kFullBandDisplayBins);
            if (bandIndex < kFullBandDisplayBins) {
                scannedPowerLinear[bandIndex] += std::pow(10.0, slice.powerDb[index] / 10.0);
                ++scannedPowerCounts[bandIndex];
            }
        }
        ++completedSlices;
        progressPercent.store(std::min(99, (sliceIndex + 1) * 100 / sweepSliceCount), std::memory_order_release);
    }
    scanSucceeded = completedSlices == sweepSliceCount;

    std::string restoreError;
    const bool frequencyRestored = setFrequency(selectedFrequencyMHz, restoreError);
    scanDiscardBuffers_.store(kScanDiscardBuffersAfterTune, std::memory_order_release);
    scanning_.store(false, std::memory_order_release);
    scanSampleReady_.notify_all();
    if (!frequencyRestored) {
        error = restoreError.empty() ? "RTL-SDR could not restore the selected station after scanning" : restoreError;
        progressPercent.store(-1, std::memory_order_release);
        return false;
    }

    if (cancelled) {
        error = "Full-band scan cancelled";
        progressPercent.store(-1, std::memory_order_release);
        return false;
    }
    if (!scanSucceeded) {
        progressPercent.store(-1, std::memory_order_release);
        return false;
    }
    powerDb.resize(kFullBandDisplayBins, -120.0f);
    for (unsigned int index = 0; index < kFullBandDisplayBins; ++index) {
        if (scannedPowerCounts[index] != 0) {
            const double averagePower = scannedPowerLinear[index] / scannedPowerCounts[index];
            powerDb[index] = static_cast<float>(10.0 * std::log10(averagePower + 1e-12));
        }
    }
    progressPercent.store(100, std::memory_order_release);
    return true;
}

bool RtlSdrDevice::load(std::string& error) {
    if (library_ != nullptr) return true;
    library_ = LoadLibraryW(L"librtlsdr.dll");
    if (library_ == nullptr) library_ = LoadLibraryW(L"rtlsdr.dll");
    if (library_ == nullptr) {
        error = "librtlsdr.dll was not found. Install an RTL-SDR librtlsdr build and bind WinUSB with Zadig.";
        return false;
    }
    const auto symbol = [this](const char* name) {
        return GetProcAddress(static_cast<HMODULE>(library_), name);
    };
    open_ = reinterpret_cast<decltype(open_)>(symbol("rtlsdr_open"));
    close_ = reinterpret_cast<decltype(close_)>(symbol("rtlsdr_close"));
    setCenterFrequency_ = reinterpret_cast<decltype(setCenterFrequency_)>(symbol("rtlsdr_set_center_freq"));
    setSampleRate_ = reinterpret_cast<decltype(setSampleRate_)>(symbol("rtlsdr_set_sample_rate"));
    setTunerGainMode_ = reinterpret_cast<decltype(setTunerGainMode_)>(symbol("rtlsdr_set_tuner_gain_mode"));
    setTunerGain_ = reinterpret_cast<decltype(setTunerGain_)>(symbol("rtlsdr_set_tuner_gain"));
    setDirectSampling_ = reinterpret_cast<decltype(setDirectSampling_)>(symbol("rtlsdr_set_direct_sampling"));
    resetBuffer_ = reinterpret_cast<decltype(resetBuffer_)>(symbol("rtlsdr_reset_buffer"));
    readAsync_ = reinterpret_cast<ReadAsync>(symbol("rtlsdr_read_async"));
    cancelAsync_ = reinterpret_cast<decltype(cancelAsync_)>(symbol("rtlsdr_cancel_async"));
    if (!open_ || !close_ || !setCenterFrequency_ || !setSampleRate_ || !setTunerGainMode_ ||
        !resetBuffer_ || !readAsync_ || !cancelAsync_) {
        error = "librtlsdr.dll does not expose the required RTL-SDR streaming API";
        FreeLibrary(static_cast<HMODULE>(library_));
        library_ = nullptr;
        return false;
    }
    return true;
}

bool RtlSdrDevice::openAudio(std::string& error) {
    auto* output = new AudioOutput();
    WAVEFORMATEX format{};
    format.wFormatTag = WAVE_FORMAT_PCM;
    format.nChannels = 1;
    format.nSamplesPerSec = kAudioRate;
    format.wBitsPerSample = 16;
    format.nBlockAlign = format.nChannels * format.wBitsPerSample / 8;
    format.nAvgBytesPerSec = format.nSamplesPerSec * format.nBlockAlign;
    const MMRESULT result = waveOutOpen(&output->handle, WAVE_MAPPER, &format, 0, 0, CALLBACK_NULL);
    if (result != MMSYSERR_NOERROR) {
        std::ostringstream message;
        message << "Windows audio output could not be opened (waveOut error " << result << ')';
        error = message.str();
        delete output;
        return false;
    }
    audio_ = output;
    return true;
}

void RtlSdrDevice::closeAudio() {
    if (audio_ == nullptr) return;
    waveOutReset(audio_->handle);
    for (auto& buffer : audio_->buffers) {
        if (buffer.prepared) {
            waveOutUnprepareHeader(audio_->handle, &buffer.header, sizeof(buffer.header));
            buffer.prepared = false;
        }
    }
    waveOutClose(audio_->handle);
    delete audio_;
    audio_ = nullptr;
}

void RtlSdrDevice::captureLoop() {
    SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_HIGHEST);
    const int result = readAsync_(device_, &RtlSdrDevice::onSamples, this, 0, 0x10000);
    if (!stopping_.load(std::memory_order_acquire)) {
        if (result == 0) {
            captureError_ = "RTL-SDR sample stream stopped unexpectedly";
        } else {
            captureError_ = "RTL-SDR sample capture failed (error " + std::to_string(result) + ')';
        }
    }
    captureEnded_.store(true, std::memory_order_release);
    scanSampleReady_.notify_all();
}

void RtlSdrDevice::onSamples(unsigned char* samples, unsigned int length, void* context) {
    static_cast<RtlSdrDevice*>(context)->processSamples(samples, length);
}

void RtlSdrDevice::processSamples(const unsigned char* samples, unsigned int length) {
    if (scanning_.load(std::memory_order_acquire)) {
        // Never block the USB callback on a tuner control transfer.
        std::unique_lock<std::mutex> lock(scanWaitMutex_, std::try_to_lock);
        if (!lock.owns_lock()) return;
        unsigned int discardCount = scanDiscardBuffers_.load(std::memory_order_acquire);
        while (discardCount != 0) {
            if (scanDiscardBuffers_.compare_exchange_weak(discardCount, discardCount - 1,
                                                          std::memory_order_acq_rel)) return;
        }
        if (length < kSpectrumFftSize * 2) return;
        updateSpectrum(samples, length);
        scanSampleGeneration_.fetch_add(1, std::memory_order_acq_rel);
        scanSampleReady_.notify_one();
        return;
    }
    if (!audio_) {
        if (emergencyProbeMode_.load(std::memory_order_acquire)) updateSpectrum(samples, length);
        return;
    }
    const unsigned long long aisResetGen = aisResetGeneration_.load(std::memory_order_acquire);
    if (aisResetGen != aisResetGenerationSeen_) {
        nfmDecimator_.reset();
        aisDecoder_.reset();
        aisDecoderUpper_.reset();
        updateAisChannelLabels();
        aisResetGenerationSeen_ = aisResetGen;
    }

    const unsigned long long filterGeneration = audioFilterGeneration_.load(std::memory_order_acquire);
    if (filterGeneration != audioFilterGenerationSeen_) {
        const int mod = modulation_.load(std::memory_order_relaxed);
        const float audioBwKHz = audioBandwidthKHz_.load(std::memory_order_relaxed);
        const float rfBwKHz = rfBandwidthKHz_.load(std::memory_order_relaxed);
        const float devKHz = frequencyDeviationKHz_.load(std::memory_order_relaxed);
        const double audioBwHz = static_cast<double>(audioBwKHz) * 1000.0;
        const double deviationHz = static_cast<double>(devKHz) * 1000.0;

        // 1. Post-demodulation audio Chebyshev low-pass filter at 48 kHz
        audioChebyshevFilter_.design(audioBwHz, static_cast<double>(kAudioRate), 0.5);
        audioChebyshevFilter_.reset();

        // 2. Pre-demodulation RF/IF low-pass filter
        double rfBandwidthHz;
        if (rfBwKHz > 0.0f) {
            rfBandwidthHz = static_cast<double>(rfBwKHz) * 1000.0;
        } else {
            if (mod == 0) { // WFM
                rfBandwidthHz = 200'000.0;
            } else if (mod == 1) { // AM
                rfBandwidthHz = std::clamp(2.0 * audioBwHz, 6'000.0, 20'000.0);
            } else { // NFM: Carson's Rule B_RF = 2 * (Dev + F_audio)
                rfBandwidthHz = std::clamp(2.0 * (deviationHz + audioBwHz), 12'500.0, 40'000.0);
            }
        }

        // Update 48 kSPS complex channel filter for NFM audio branch
        nfmDecimator_.setAudioRfBandwidthHz(rfBandwidthHz);

        const double rfCutoffHz = std::clamp(rfBandwidthHz * 0.5, 100'000.0, kSampleRate * 0.45);
        designButterworthLpf(rfCutoffHz, kSampleRate, rfFilterI_);
        designButterworthLpf(rfCutoffHz, kSampleRate, rfFilterQ_);
        rfFilterI_.reset();
        rfFilterQ_.reset();

        deemphasis_ = envelopeDc_ = decimationSum_ = 0.0f;
        decimationCount_ = 0;
        rdsDecoder_.reset();
        audioFilterGenerationSeen_ = filterGeneration;
    }

    updateSpectrum(samples, length);
    std::array<short, kAudioSamplesPerSlot> output{};
    unsigned int outputCount = 0;
    const float iqDcAlpha = 0.00002f;
    const float deemphasisAlpha = static_cast<float>(1.0 - std::exp(-1.0 / (kAudioRate * 75e-6)));
    const int modulation = modulation_.load(std::memory_order_relaxed);
    const double deviationHz = std::max(1000.0, static_cast<double>(frequencyDeviationKHz_.load(std::memory_order_relaxed)) * 1000.0);
    const bool audioFilterBypassed = isAudioFilterBypassed_.load(std::memory_order_relaxed);
    const float volumeScale = 0.8f * volume_.load(std::memory_order_relaxed) / 100.0f;

    if (modulation == 2) {
        // Narrow FM & AIS: decimate and channel-filter complex IQ (2.4 MSPS -> 240 kSPS -> 48 kSPS)
        // BEFORE the nonlinear FM discriminator to gain >20 dB SNR and reject adjacent channels.
        const bool dualSplit = aisDualChannelSplit_.load(std::memory_order_relaxed);
        for (unsigned int index = 0; index + 1 < length; index += 2) {
            const float rawI = (static_cast<float>(samples[index]) - 127.5f) / 127.5f;
            const float rawQ = (static_cast<float>(samples[index + 1]) - 127.5f) / 127.5f;
            dcI_ += iqDcAlpha * (rawI - dcI_);
            dcQ_ += iqDcAlpha * (rawQ - dcQ_);
            const float iUnfiltered = rawI - dcI_;
            const float qUnfiltered = rawQ - dcQ_;

            float audioInstFreqHz = 0.0f;
            bool sampleReady = false;
            if (dualSplit) {
                float aisLowerHz = 0.0f;
                float aisUpperHz = 0.0f;
                if (nfmDecimator_.processSampleDualAis(iUnfiltered, qUnfiltered, audioInstFreqHz, aisLowerHz, aisUpperHz)) {
                    aisDecoder_.processSample(aisLowerHz);
                    aisDecoderUpper_.processSample(aisUpperHz);
                    sampleReady = true;
                }
            } else {
                float aisInstFreqHz = 0.0f;
                if (nfmDecimator_.processSample(iUnfiltered, qUnfiltered, audioInstFreqHz, aisInstFreqHz)) {
                    aisDecoder_.processSample(aisInstFreqHz);
                    sampleReady = true;
                }
            }

            if (sampleReady) {
                // User NFM audio branch
                float processedSample = audioInstFreqHz / static_cast<float>(deviationHz);
                if (!audioFilterBypassed) {
                    processedSample = audioChebyshevFilter_.process(processedSample);
                }
                const float scaled = std::clamp(processedSample * volumeScale, -1.0f, 1.0f);
                if (outputCount < output.size()) {
                    output[outputCount++] = static_cast<short>(scaled * 32767.0f);
                }
            }
        }
    } else {
        for (unsigned int index = 0; index + 1 < length; index += 2) {
            const float rawI = (static_cast<float>(samples[index]) - 127.5f) / 127.5f;
            const float rawQ = (static_cast<float>(samples[index + 1]) - 127.5f) / 127.5f;
            dcI_ += iqDcAlpha * (rawI - dcI_);
            dcQ_ += iqDcAlpha * (rawQ - dcQ_);
            const float iUnfiltered = rawI - dcI_;
            const float qUnfiltered = rawQ - dcQ_;

            // Pre-demodulation RF/IF bandwidth filter on raw IQ samples
            const float i = rfFilterI_.process(iUnfiltered);
            const float q = rfFilterQ_.process(qUnfiltered);

            if (hasPreviousIq_) {
                const float cross = previousI_ * q - previousQ_ * i;
                const float dot = previousI_ * i + previousQ_ * q;
                float demodulated;
                if (modulation == 1) { // AM
                    const float envelope = std::sqrt(i * i + q * q);
                    envelopeDc_ += 0.0002f * (envelope - envelopeDc_);
                    demodulated = (envelope - envelopeDc_) * 2.0f;
                } else { // WFM
                    demodulated = std::atan2(cross, dot) *
                                  static_cast<float>(kSampleRate / (2.0 * 3.14159265358979323846 * deviationHz));
                }
                if (modulation == 0) rdsDecoder_.process(demodulated);

                decimationSum_ += demodulated;
                if (++decimationCount_ == kDecimation) {
                    const float audioSample = decimationSum_ / kDecimation;
                    decimationSum_ = 0.0f;
                    decimationCount_ = 0;
                    float processedSample = audioSample;
                    if (modulation == 0) {
                        deemphasis_ += deemphasisAlpha * (audioSample - deemphasis_);
                        processedSample = deemphasis_;
                    }

                    // Post-demodulation audio Chebyshev low-pass filter (at 48 kHz audio rate)
                    if (!audioFilterBypassed) {
                        processedSample = audioChebyshevFilter_.process(processedSample);
                    }

                    const float scaled = std::clamp(processedSample * volumeScale, -1.0f, 1.0f);
                    if (outputCount < output.size()) {
                        output[outputCount++] = static_cast<short>(scaled * 32767.0f);
                    }
                }
            }
            previousI_ = i;
            previousQ_ = q;
            hasPreviousIq_ = true;
        }
    }
    queueAudio(output.data(), outputCount);
}

void RtlSdrDevice::updateSpectrum(const unsigned char* samples, unsigned int length) {
    if (length < kSpectrumFftSize * 2) return;
    const unsigned long long generation = spectrumGeneration_.load(std::memory_order_acquire);
    const unsigned int windowCount = length / (kSpectrumFftSize * 2);
    std::vector<double> averagePower(kSpectrumFftSize, 0.0);
    double windowSum = 0.0;
    for (unsigned int index = 0; index < kSpectrumFftSize; ++index) {
        const double window = 0.5 - 0.5 * std::cos(2.0 * 3.14159265358979323846 * index / (kSpectrumFftSize - 1));
        windowSum += window;
    }

    for (unsigned int windowIndex = 0; windowIndex < windowCount; ++windowIndex) {
        std::array<std::complex<float>, kSpectrumFftSize> fft{};
        const unsigned int sampleOffset = windowIndex * kSpectrumFftSize * 2;
        for (unsigned int index = 0; index < kSpectrumFftSize; ++index) {
            const double window = 0.5 - 0.5 * std::cos(2.0 * 3.14159265358979323846 * index / (kSpectrumFftSize - 1));
            const float i = (static_cast<float>(samples[sampleOffset + index * 2]) - 127.5f) / 127.5f;
            const float q = (static_cast<float>(samples[sampleOffset + index * 2 + 1]) - 127.5f) / 127.5f;
            fft[index] = std::complex<float>(i * static_cast<float>(window), q * static_cast<float>(window));
        }

        for (unsigned int index = 1, reversed = 0; index < kSpectrumFftSize; ++index) {
            unsigned int bit = kSpectrumFftSize >> 1;
            while (reversed & bit) {
                reversed ^= bit;
                bit >>= 1;
            }
            reversed ^= bit;
            if (index < reversed) std::swap(fft[index], fft[reversed]);
        }
        for (unsigned int size = 2; size <= kSpectrumFftSize; size <<= 1) {
            const double angle = -2.0 * 3.14159265358979323846 / size;
            const std::complex<float> step(static_cast<float>(std::cos(angle)), static_cast<float>(std::sin(angle)));
            for (unsigned int offset = 0; offset < kSpectrumFftSize; offset += size) {
                std::complex<float> factor(1.0f, 0.0f);
                for (unsigned int index = 0; index < size / 2; ++index) {
                    const auto even = fft[offset + index];
                    const auto odd = fft[offset + index + size / 2] * factor;
                    fft[offset + index] = even + odd;
                    fft[offset + index + size / 2] = even - odd;
                    factor *= step;
                }
            }
        }

        const double normalization = windowSum * windowSum;
        for (unsigned int index = 0; index < kSpectrumFftSize; ++index) {
            const unsigned int shiftedIndex = (index + kSpectrumFftSize / 2) % kSpectrumFftSize;
            averagePower[shiftedIndex] += std::norm(fft[index]) / normalization;
        }
    }

    std::vector<float> fullPowerDb(kSpectrumFftSize);
    for (unsigned int index = 0; index < kSpectrumFftSize; ++index) {
        const double power = averagePower[index] / windowCount;
        fullPowerDb[index] = static_cast<float>(10.0 * std::log10(power + 1e-12));
    }

    const double centerFrequencyMHz = centerFrequencyMHz_.load(std::memory_order_acquire);
    updateEmergencyWatch(fullPowerDb, centerFrequencyMHz, generation);

    SpectrumSnapshot snapshot;
    snapshot.centerFrequencyMHz = centerFrequencyMHz_.load(std::memory_order_acquire);
    snapshot.powerDb.resize(kSpectrumDisplayBins);
    for (unsigned int displayIndex = 0; displayIndex < kSpectrumDisplayBins; ++displayIndex) {
        double displayPower = 0.0;
        for (unsigned int subBin = 0; subBin < kSpectrumFftSize / kSpectrumDisplayBins; ++subBin) {
            const float binDb = fullPowerDb[displayIndex * (kSpectrumFftSize / kSpectrumDisplayBins) + subBin];
            displayPower += std::pow(10.0, binDb / 10.0);
        }
        displayPower /= kSpectrumFftSize / kSpectrumDisplayBins;
        snapshot.powerDb[displayIndex] = static_cast<float>(10.0 * std::log10(displayPower + 1e-12));
    }

    std::lock_guard<std::mutex> lock(spectrumMutex_);
    if (generation != spectrumGeneration_.load(std::memory_order_acquire)) return;
    latestSpectrum_ = std::move(snapshot);
    fullSpectrumPowerDb_ = std::move(fullPowerDb);
    hasSpectrum_ = true;
}

void RtlSdrDevice::updateEmergencyWatch(const std::vector<float>& fullPowerDb, double centerFrequencyMHz,
                                       unsigned long long generation) {
    if (!emergencyWatchEnabled_.load(std::memory_order_acquire)) return;
    std::lock_guard<std::mutex> emergencyLock(emergencyMutex_);
    if (!emergencyWatchEnabled_.load(std::memory_order_acquire) ||
        generation != spectrumGeneration_.load(std::memory_order_acquire)) return;

    const int targetBin = static_cast<int>(std::lround((kEmergencyChannelMHz - centerFrequencyMHz) * 1'000'000.0 /
                                                       kSpectrumBinWidthHz)) +
                          static_cast<int>(kSpectrumFftSize / 2);
    const int signalRadius = static_cast<int>(kEmergencySignalHalfBandwidthHz / kSpectrumBinWidthHz);
    const int noiseOffset = static_cast<int>(40'000.0 / kSpectrumBinWidthHz);
    const int noiseRadius = static_cast<int>(100'000.0 / kSpectrumBinWidthHz);
    if (targetBin - noiseRadius < 0 || targetBin + noiseRadius >= static_cast<int>(kSpectrumFftSize)) return;

    std::vector<float> noiseBins;
    noiseBins.reserve((noiseRadius - noiseOffset + 1) * 2);
    for (int offset = noiseOffset; offset <= noiseRadius; ++offset) {
        noiseBins.push_back(fullPowerDb[targetBin - offset]);
        noiseBins.push_back(fullPowerDb[targetBin + offset]);
    }
    const auto middle = noiseBins.begin() + static_cast<std::ptrdiff_t>(noiseBins.size() / 2);
    std::nth_element(noiseBins.begin(), middle, noiseBins.end());
    const float noiseFloor = *middle;

    double signalPower = 0.0;
    int includedSignalBins = 0;
    int strongSignalBins = 0;
    for (int offset = -signalRadius; offset <= signalRadius; ++offset) {
        if (std::abs(offset) <= 1) continue;
        const float binPowerDb = fullPowerDb[targetBin + offset];
        signalPower += std::pow(10.0, binPowerDb / 10.0);
        ++includedSignalBins;
        if (binPowerDb >= noiseFloor + 8.0f) ++strongSignalBins;
    }
    const double noisePower = std::pow(10.0, noiseFloor / 10.0) * includedSignalBins;
    const float signalToNoiseDb = static_cast<float>(10.0 * std::log10(signalPower / noisePower + 1e-12));
    const bool signalPresent = signalToNoiseDb >= 6.0f && strongSignalBins >= 3;

    if (!emergencyChannelActive_.load(std::memory_order_acquire)) {
        emergencySilenceCount_ = 0;
        emergencySignalCount_ = signalPresent ? emergencySignalCount_ + 1 : 0;
        if (emergencySignalCount_ < kEmergencySignalConfirmBuffers) return;

        emergencyReturnFrequencyMHz_ = centerFrequencyMHz;
        emergencyReturnModulation_ = modulation_.load(std::memory_order_acquire);
        emergencyReturnBandwidthKHz_ = audioBandwidthKHz_.load(std::memory_order_acquire);
        std::string retuneError;
        if (setFrequencyWithoutEmergencyLock(kEmergencyChannelMHz, retuneError)) {
            modulation_.store(2, std::memory_order_release);
            audioBandwidthKHz_.store(2.5f, std::memory_order_release);
            audioFilterGeneration_.fetch_add(1, std::memory_order_acq_rel);
            emergencyChannelActive_.store(true, std::memory_order_release);
        } else {
            emergencyWatchEnabled_.store(false, std::memory_order_release);
        }
        emergencySignalCount_ = 0;
        return;
    }

    emergencySignalCount_ = 0;
    emergencySilenceCount_ = signalPresent ? 0 : emergencySilenceCount_ + 1;
    if (emergencySilenceCount_ >= kEmergencySilenceRestoreBuffers) {
        std::string restoreError;
        if (restoreEmergencyFrequency(restoreError)) {
            emergencySignalCount_ = 0;
            emergencySilenceCount_ = 0;
        }
    }
}

void RtlSdrDevice::queueAudio(const short* samples, unsigned int count) {
    if (audio_ == nullptr || count == 0) return;
    for (unsigned int offset = 0; offset < audio_->buffers.size(); ++offset) {
        auto& buffer = audio_->buffers[(audio_->nextBuffer + offset) % audio_->buffers.size()];
        if (buffer.prepared) {
            if ((buffer.header.dwFlags & WHDR_DONE) == 0 ||
                waveOutUnprepareHeader(audio_->handle, &buffer.header, sizeof(buffer.header)) != MMSYSERR_NOERROR) {
                continue;
            }
            buffer.prepared = false;
        }
        const unsigned int copied = std::min(count, kAudioSamplesPerSlot);
        std::memcpy(buffer.samples.data(), samples, copied * sizeof(short));
        buffer.header = {};
        buffer.header.lpData = reinterpret_cast<LPSTR>(buffer.samples.data());
        buffer.header.dwBufferLength = copied * sizeof(short);
        if (waveOutPrepareHeader(audio_->handle, &buffer.header, sizeof(buffer.header)) != MMSYSERR_NOERROR) {
            return;
        }
        buffer.prepared = true;
        if (waveOutWrite(audio_->handle, &buffer.header, sizeof(buffer.header)) != MMSYSERR_NOERROR) {
            waveOutUnprepareHeader(audio_->handle, &buffer.header, sizeof(buffer.header));
            buffer.prepared = false;
            return;
        }
        audio_->nextBuffer = (audio_->nextBuffer + offset + 1) % audio_->buffers.size();
        return;
    }
}

}