#pragma once

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "radio-receiver.h"

struct rtlsdr_dev;

namespace radio {

struct DabServiceSnapshot {
    std::uint32_t id = 0;
    std::string label;
    std::string nowPlaying;
};

class WelleDabDevice final : private RadioControllerInterface,
                             private ProgrammeHandlerInterface,
                             private InputInterface {
public:
    WelleDabDevice();
    ~WelleDabDevice() override;

    WelleDabDevice(const WelleDabDevice&) = delete;
    WelleDabDevice& operator=(const WelleDabDevice&) = delete;

    bool discover(const std::string& channelId, unsigned int frequencyHz, std::string& error);
    bool playService(const std::string& serviceId, std::string& error);
    std::string snapshotJson();
    void setVolume(int volume);
    void stop() override;

private:
    using ReadAsyncCallback = void (*)(unsigned char*, unsigned int, void*);
    using ReadAsync = int (*)(::rtlsdr_dev*, ReadAsyncCallback, void*, unsigned int, unsigned int);

    bool loadLibrary(std::string& error);
    bool openDevice(unsigned int frequencyHz, std::string& error);
    void closeDevice();
    void captureLoop();
    void processSamples(const unsigned char* samples, unsigned int length);
    static void onSamples(unsigned char* samples, unsigned int length, void* context);
    static std::string jsonString(const std::string& value);
    static std::string formatServiceId(std::uint32_t id);
    bool hasDabPlusAudio(const Service& service) const;
    void refreshDiscoveredServices();
    void audioLoop();
    void writeAudio(const std::vector<std::int16_t>& audioData, int sampleRate);

    void onSNR(float) override;
    void onFrequencyCorrectorChange(int, int) override;
    void onSyncChange(char isSync) override;
    void onSignalPresence(bool) override;
    void onServiceDetected(std::uint32_t serviceId) override;
    void onNewEnsemble(std::uint16_t) override;
    void onSetEnsembleLabel(DabLabel& label) override;
    void onDateTimeUpdate(const dab_date_time_t&) override;
    void onFIBDecodeSuccess(bool, const std::uint8_t*) override;
    void onNewImpulseResponse(std::vector<float>&&) override;
    void onConstellationPoints(std::vector<DSPCOMPLEX>&&) override;
    void onNewNullSymbol(std::vector<DSPCOMPLEX>&&) override;
    void onTIIMeasurement(tii_measurement_t&&) override;
    void onMessage(message_level_t level, const std::string& text, const std::string&) override;
    void onInputFailure() override;

    void onFrameErrors(int) override;
    void onNewAudio(std::vector<std::int16_t>&& audioData, int sampleRate, const std::string& mode) override;
    void onRsErrors(bool, int) override;
    void onAacErrors(int) override;
    void onNewDynamicLabel(const std::string& label) override;
    void onMOT(const mot_file_t&) override;
    void onPADLengthError(std::size_t, std::size_t) override;

    void setFrequency(int frequency) override;
    int getFrequency() const override;
    bool is_ok() override;
    bool restart() override;
    void reset() override;
    std::int32_t getSamples(DSPCOMPLEX* buffer, std::int32_t size) override;
    std::vector<DSPCOMPLEX> getSpectrumSamples(int size) override;
    std::int32_t getSamplesToRead() override;
    float setGain(int gain) override;
    float getGain() const override;
    int getGainCount() override;
    void setAgc(bool agc) override;
    std::string getDescription() override;

    void* library_ = nullptr;
    bool ownsLibraryReference_ = false;
    ::rtlsdr_dev* device_ = nullptr;
    int (*open_)(::rtlsdr_dev**, unsigned int) = nullptr;
    int (*close_)(::rtlsdr_dev*) = nullptr;
    int (*setCenterFrequency_)(::rtlsdr_dev*, unsigned int) = nullptr;
    int (*setSampleRate_)(::rtlsdr_dev*, unsigned int) = nullptr;
    int (*setTunerGainMode_)(::rtlsdr_dev*, int) = nullptr;
    int (*setDirectSampling_)(::rtlsdr_dev*, int) = nullptr;
    int (*resetBuffer_)(::rtlsdr_dev*) = nullptr;
    ReadAsync readAsync_ = nullptr;
    int (*cancelAsync_)(::rtlsdr_dev*) = nullptr;

    std::unique_ptr<RadioReceiver> receiver_;
    std::thread captureThread_;
    std::atomic<bool> stopping_{true};
    std::atomic<bool> captureThreadActive_{false};
    std::atomic<bool> inputFailed_{false};
    std::atomic<bool> serviceCatalogDirty_{false};
    std::atomic<bool> audioOutputFailureReported_{false};
    std::atomic<int> frequencyHz_{0};
    std::atomic<int> volume_{50};

    mutable std::mutex sampleMutex_;
    std::vector<DSPCOMPLEX> samples_;
    std::size_t sampleReadIndex_ = 0;
    std::size_t sampleWriteIndex_ = 0;
    std::size_t sampleCount_ = 0;

    mutable std::mutex stateMutex_;
    std::condition_variable stateChanged_;
    std::map<std::uint32_t, DabServiceSnapshot> services_;
    std::string ensembleLabel_;
    std::string nowPlaying_;
    std::string selectedServiceId_;
    std::string statusMessage_;

    std::mutex audioMutex_;
    struct AudioOutput;
    std::unique_ptr<AudioOutput> audio_;
    void reportAudioFailure(const std::string& message);

    std::mutex audioQueueMutex_;
    std::condition_variable audioQueueChanged_;
    struct QueuedAudio {
        std::vector<std::int16_t> samples;
        int sampleRate = 0;
    };
    std::deque<QueuedAudio> audioQueue_;
    std::size_t queuedAudioSamples_ = 0;
    std::thread audioThread_;
    std::atomic<bool> audioStopping_{true};
    std::atomic<bool> audioQueueOverrunReported_{false};
};

}