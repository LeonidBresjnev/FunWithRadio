#pragma once

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "ChebyshevFilter.h"
#include "NfmIqDecimator.h"
#include "RdsDecoder.h"
#include "AisDecoder.h"

struct rtlsdr_dev;

namespace radio {

struct SpectrumSnapshot {
    double centerFrequencyMHz = 0.0;
    std::vector<float> powerDb;
};

struct EmergencyWatchState {
    bool enabled = false;
    bool available = false;
    bool channelActive = false;
};

class RtlSdrDevice final {
public:
    RtlSdrDevice() = default;
    ~RtlSdrDevice();

    RtlSdrDevice(const RtlSdrDevice&) = delete;
    RtlSdrDevice& operator=(const RtlSdrDevice&) = delete;

    bool start(double frequencyMHz, int volume, std::string& error, bool withAudio = true);
    bool setFrequency(double frequencyMHz, std::string& error);
    void setModulation(int modulation);
    void setVolume(int volume);
    void setTunerGainDb(double gainDb);
    double tunerGainDb() const;
    void setDirectSamplingMode(int mode);
    int directSamplingMode() const;
    void setAudioBandwidthKHz(double bandwidthKHz);
    void setAudioFilterBypassed(bool bypassed) { isAudioFilterBypassed_.store(bypassed, std::memory_order_release); }
    bool isAudioFilterBypassed() const { return isAudioFilterBypassed_.load(std::memory_order_acquire); }
    void setAisDualChannelSplit(bool enabled);
    bool isAisDualChannelSplit() const { return aisDualChannelSplit_.load(std::memory_order_acquire); }
    void setRfBandwidthKHz(double bandwidthKHz);
    void setFrequencyDeviationKHz(double deviationKHz);
    double autoAudioBandwidthKHz(double frequencyMHz) const;
    double audioBandwidthKHz() const;
    void stop();
    void wakeScanWait();
    bool takeCaptureError(std::string& error);
    bool captureActive() const;
    std::string rdsText() const;
    std::string aisText() const;
    bool spectrumSnapshot(SpectrumSnapshot& snapshot) const;
    bool findNearestPeak(double frequencyMHz, double& peakFrequencyMHz) const;
    bool scanFullBand(double startFrequencyMHz, double endFrequencyMHz,
                      std::vector<float>& powerDb, std::string& error,
                      const std::atomic<std::uint64_t>& scanGeneration, std::uint64_t expectedGeneration,
                      std::atomic<int>& progressPercent);
    bool setEmergencyWatchEnabled(bool enabled, std::string& error);
    EmergencyWatchState emergencyWatchState() const;
    bool probeEmergencyChannel(bool resumePrevious, bool& signalFound, std::string& error);

private:
    using ReadAsyncCallback = void (*)(unsigned char*, unsigned int, void*);
    using ReadAsync = int (*)(::rtlsdr_dev*, ReadAsyncCallback, void*, unsigned int, unsigned int);

    struct AudioOutput;

    bool load(std::string& error);
    bool openAudio(std::string& error);
    void closeAudio();
    void captureLoop();
    void processSamples(const unsigned char* samples, unsigned int length);
    void updateSpectrum(const unsigned char* samples, unsigned int length);
    void updateEmergencyWatch(const std::vector<float>& fullPowerDb, double centerFrequencyMHz,
                              unsigned long long generation);
    void updateAisChannelLabels();
    bool setFrequencyWithoutEmergencyLock(double frequencyMHz, std::string& error);
    bool restoreEmergencyFrequency(std::string& error);
    void queueAudio(const short* samples, unsigned int count);
    static void onSamples(unsigned char* samples, unsigned int length, void* context);

    void* library_ = nullptr;
    ::rtlsdr_dev* device_ = nullptr;
    int (*open_)(::rtlsdr_dev**, unsigned int) = nullptr;
    int (*close_)(::rtlsdr_dev*) = nullptr;
    int (*setCenterFrequency_)(::rtlsdr_dev*, unsigned int) = nullptr;
    int (*setSampleRate_)(::rtlsdr_dev*, unsigned int) = nullptr;
    int (*setTunerGainMode_)(::rtlsdr_dev*, int) = nullptr;
    int (*setTunerGain_)(::rtlsdr_dev*, int) = nullptr;
    int (*setDirectSampling_)(::rtlsdr_dev*, int) = nullptr;
    int (*resetBuffer_)(::rtlsdr_dev*) = nullptr;
    ReadAsync readAsync_ = nullptr;
    int (*cancelAsync_)(::rtlsdr_dev*) = nullptr;
    AudioOutput* audio_ = nullptr;
    std::thread captureThread_;
    std::atomic<bool> stopping_{true};
    std::atomic<bool> captureEnded_{true};
    std::atomic<bool> scanning_{false};
    std::atomic<unsigned int> scanDiscardBuffers_{0};
    std::atomic<std::uint64_t> scanSampleGeneration_{0};
    std::atomic<int> volume_{50};
    std::atomic<int> tunerGainTenthsDb_{250};
    std::atomic<int> directSamplingMode_{0};
    std::atomic<int> modulation_{0};
    std::atomic<float> audioBandwidthKHz_{15.0f};
    std::atomic<bool> isAudioFilterBypassed_{false};
    std::atomic<bool> aisDualChannelSplit_{false};
    std::atomic<float> rfBandwidthKHz_{200.0f};
    std::atomic<float> frequencyDeviationKHz_{75.0f};
    std::atomic<unsigned long long> audioFilterGeneration_{0};
    std::atomic<unsigned long long> aisResetGeneration_{0};
    std::atomic<double> centerFrequencyMHz_{99.5};
    std::atomic<unsigned long long> spectrumGeneration_{0};
    std::atomic<bool> emergencyWatchEnabled_{false};
    std::atomic<bool> emergencyChannelActive_{false};
    std::atomic<bool> emergencyProbeMode_{false};
    double emergencyReturnFrequencyMHz_ = 0.0;
    int emergencyReturnModulation_ = 0;
    float emergencyReturnBandwidthKHz_ = 15.0f;
    unsigned int emergencySignalCount_ = 0;
    unsigned int emergencySilenceCount_ = 0;
    std::string captureError_;

    mutable std::mutex emergencyMutex_;

    mutable std::mutex spectrumMutex_;
    mutable std::mutex scanWaitMutex_;
    std::condition_variable scanSampleReady_;
    SpectrumSnapshot latestSpectrum_;
    std::vector<float> fullSpectrumPowerDb_;
    bool hasSpectrum_ = false;

    float dcI_ = 0.0f;
    float dcQ_ = 0.0f;
    float previousI_ = 0.0f;
    float previousQ_ = 0.0f;
    BiquadSection rfFilterI_;
    BiquadSection rfFilterQ_;
    ChebyshevLowPassFilter audioChebyshevFilter_;
    float deemphasis_ = 0.0f;
    float envelopeDc_ = 0.0f;
    float decimationSum_ = 0.0f;
    unsigned int decimationCount_ = 0;
    NfmIqDecimator nfmDecimator_;
    unsigned long long audioFilterGenerationSeen_ = 0;
    unsigned long long aisResetGenerationSeen_ = 0;
    bool hasPreviousIq_ = false;
    RdsDecoder rdsDecoder_;
    AisDecoder aisDecoder_;
    AisDecoder aisDecoderUpper_;
    mutable std::mutex aisReportMutex_;
    mutable std::string lastAisReport_;
    mutable bool nextAisFromUpper_ = false;
};

}