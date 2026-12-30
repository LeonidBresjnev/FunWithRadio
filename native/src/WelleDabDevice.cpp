#include "WelleDabDevice.h"

#include <algorithm>
#include <array>
#include <cctype>
#include <chrono>
#include <cmath>
#include <iomanip>
#include <iostream>
#include <sstream>
#include <stdexcept>
#include <utility>

#define NOMINMAX
#include <windows.h>
#include <mmsystem.h>

namespace radio {

namespace {

constexpr unsigned int kDabSampleRate = 2'048'000;
constexpr unsigned int kCaptureBufferBytes = 262'144;
constexpr std::size_t kMaximumQueuedSamples = 1'048'576;
constexpr std::size_t kMaximumQueuedAudioSamples = 192'000;
constexpr std::size_t kAudioBufferSamples = 8'192;
constexpr std::size_t kAudioBufferCount = 8;
constexpr auto kAudioBufferWait = std::chrono::milliseconds(250);

template <typename Function>
bool resolveSymbol(HMODULE library, const char* name, Function& function) {
    function = reinterpret_cast<Function>(GetProcAddress(library, name));
    return function != nullptr;
}

}

struct WelleDabDevice::AudioOutput {
    struct Buffer {
        WAVEHDR header{};
        std::array<std::int16_t, kAudioBufferSamples> samples{};
        bool prepared = false;
    };

    HWAVEOUT handle = nullptr;
    unsigned int sampleRate = 0;
    std::array<Buffer, kAudioBufferCount> buffers{};
    std::size_t nextBuffer = 0;
    bool playbackStarted = false;
};

WelleDabDevice::WelleDabDevice() = default;

WelleDabDevice::~WelleDabDevice() {
    stop();
    if (library_ != nullptr && ownsLibraryReference_) {
        FreeLibrary(static_cast<HMODULE>(library_));
    }
}

bool WelleDabDevice::discover(const std::string& channelId, unsigned int frequencyHz, std::string& error) {
    if (channelId.empty() || frequencyHz < 174'000'000 || frequencyHz > 240'000'000) {
        error = "Invalid DAB Band III channel or frequency";
        return false;
    }

    stop();
    {
        std::lock_guard<std::mutex> lock(stateMutex_);
        services_.clear();
        ensembleLabel_.clear();
        nowPlaying_.clear();
        selectedServiceId_.clear();
        statusMessage_ = "Tuning embedded welle.io decoder to " + channelId;
    }
    audioOutputFailureReported_.store(false, std::memory_order_release);
    audioQueueOverrunReported_.store(false, std::memory_order_release);
    stateChanged_.notify_all();

    if (!openDevice(frequencyHz, error)) {
        return false;
    }
    serviceCatalogDirty_.store(false, std::memory_order_release);

    try {
        std::clog << "DAB: constructing decoder for " << channelId << std::endl;
        receiver_.reset(new RadioReceiver(
            static_cast<RadioControllerInterface&>(*this),
            static_cast<InputInterface&>(*this),
            RadioReceiverOptions{}));
        // OFDMProcessor::restart calls our input restart before starting its worker.
        receiver_->restart(false);
        audioStopping_.store(false, std::memory_order_release);
        audioThread_ = std::thread(&WelleDabDevice::audioLoop, this);
        captureThreadActive_.store(true, std::memory_order_release);
        captureThread_ = std::thread(&WelleDabDevice::captureLoop, this);
        std::clog << "DAB: capture started; waiting for ensemble sync" << std::endl;
    } catch (const std::exception& exception) {
        captureThreadActive_.store(false, std::memory_order_release);
        error = std::string("Could not start embedded DAB decoder: ") + exception.what();
        stop();
        return false;
    }

    return true;
}

bool WelleDabDevice::playService(const std::string& serviceId, std::string& error) {
    std::uint32_t numericId = 0;
    try {
        std::size_t parsedLength = 0;
        numericId = static_cast<std::uint32_t>(std::stoul(serviceId, &parsedLength, 16));
        if (parsedLength != serviceId.size()) {
            error = "Invalid DAB service ID";
            return false;
        }
    } catch (const std::exception&) {
        error = "Invalid DAB service ID";
        return false;
    }

    std::unique_lock<std::mutex> lock(stateMutex_);
    if (services_.find(numericId) == services_.end() || receiver_ == nullptr) {
        error = "DAB service is no longer available";
        return false;
    }
    // Decoder callbacks take stateMutex_ while holding the FIG parser lock.
    lock.unlock();
    const Service service = receiver_->getService(numericId);
    if (service.serviceId == 0 || !receiver_->playSingleProgramme(*this, std::string(), service)) {
        error = "The selected DAB service has no supported audio component";
        return false;
    }
    lock.lock();
    const auto found = services_.find(numericId);
    if (found == services_.end()) {
        error = "DAB ensemble changed while selecting a service";
        return false;
    }
    selectedServiceId_ = formatServiceId(numericId);
    nowPlaying_.clear();
    statusMessage_ = "Selected " + found->second.label + "; waiting for decoded DAB+ audio";
    found->second.nowPlaying.clear();
    return true;
}

std::string WelleDabDevice::snapshotJson() {
    if (serviceCatalogDirty_.exchange(false, std::memory_order_acq_rel)) {
        refreshDiscoveredServices();
    }
    std::lock_guard<std::mutex> lock(stateMutex_);
    std::ostringstream json;
    json << "{\"ensemble\":";
    if (ensembleLabel_.empty()) json << "null";
    else json << jsonString(ensembleLabel_);
    json << ",\"status\":" << jsonString(statusMessage_) << ",\"services\":[";
    bool first = true;
    for (const auto& entry : services_) {
        if (!first) json << ',';
        first = false;
        json << "{\"id\":" << jsonString(formatServiceId(entry.second.id))
             << ",\"label\":" << jsonString(entry.second.label) << ",\"nowPlaying\":";
        if (entry.second.nowPlaying.empty()) json << "null";
        else json << jsonString(entry.second.nowPlaying);
        json << '}';
    }
    json << "]}";
    return json.str();
}

void WelleDabDevice::stop() {
    stopping_.store(true, std::memory_order_release);
    if (captureThread_.joinable() && device_ != nullptr && cancelAsync_ != nullptr) {
        while (captureThreadActive_.load(std::memory_order_acquire)) {
            cancelAsync_(device_);
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
    }
    if (captureThread_.joinable()) {
        captureThread_.join();
    }
    if (receiver_ != nullptr) {
        receiver_->stop();
        receiver_.reset();
    }
    audioStopping_.store(true, std::memory_order_release);
    {
        std::lock_guard<std::mutex> lock(audioQueueMutex_);
        audioQueue_.clear();
        queuedAudioSamples_ = 0;
    }
    audioQueueChanged_.notify_all();
    if (audioThread_.joinable()) {
        audioThread_.join();
    }
    closeDevice();
    {
        std::lock_guard<std::mutex> lock(sampleMutex_);
        sampleReadIndex_ = 0;
        sampleWriteIndex_ = 0;
        sampleCount_ = 0;
    }
    {
        std::lock_guard<std::mutex> lock(audioMutex_);
        if (audio_ != nullptr && audio_->handle != nullptr) {
            waveOutReset(audio_->handle);
            for (auto& buffer : audio_->buffers) {
                if (buffer.prepared) {
                    waveOutUnprepareHeader(audio_->handle, &buffer.header, sizeof(buffer.header));
                    buffer.prepared = false;
                }
            }
            waveOutClose(audio_->handle);
            audio_->handle = nullptr;
        }
        audio_.reset();
    }
}

void WelleDabDevice::setVolume(int volume) {
    volume_.store(std::clamp(volume, 0, 100), std::memory_order_relaxed);
}

bool WelleDabDevice::loadLibrary(std::string& error) {
    if (library_ != nullptr) return true;

    HMODULE library = GetModuleHandleW(L"librtlsdr.dll");
    if (library == nullptr) library = GetModuleHandleW(L"rtlsdr.dll");
    if (library != nullptr) {
        ownsLibraryReference_ = false;
    } else {
        library = LoadLibraryW(L"librtlsdr.dll");
        if (library == nullptr) library = LoadLibraryW(L"rtlsdr.dll");
        ownsLibraryReference_ = library != nullptr;
    }
    if (library == nullptr) {
        error = "librtlsdr.dll was not found in the application's native directory";
        return false;
    }

    const bool resolved =
        resolveSymbol(library, "rtlsdr_open", open_) &&
        resolveSymbol(library, "rtlsdr_close", close_) &&
        resolveSymbol(library, "rtlsdr_set_center_freq", setCenterFrequency_) &&
        resolveSymbol(library, "rtlsdr_set_sample_rate", setSampleRate_) &&
        resolveSymbol(library, "rtlsdr_set_tuner_gain_mode", setTunerGainMode_) &&
        resolveSymbol(library, "rtlsdr_reset_buffer", resetBuffer_) &&
        resolveSymbol(library, "rtlsdr_read_async", readAsync_) &&
        resolveSymbol(library, "rtlsdr_cancel_async", cancelAsync_);
    if (!resolved) {
        if (ownsLibraryReference_) FreeLibrary(library);
        ownsLibraryReference_ = false;
        error = "The RTL-SDR library is missing required asynchronous capture functions";
        return false;
    }
    setDirectSampling_ = reinterpret_cast<decltype(setDirectSampling_)>(GetProcAddress(library, "rtlsdr_set_direct_sampling"));
    library_ = library;
    return true;
}

bool WelleDabDevice::openDevice(unsigned int frequencyHz, std::string& error) {
    if (!loadLibrary(error)) return false;
    std::clog << "DAB: opening RTL-SDR for " << frequencyHz << " Hz" << std::endl;
    const int openResult = open_(&device_, 0);
    if (openResult != 0) {
        device_ = nullptr;
        if (openResult == -3) {
            error = "Windows denied RTL-SDR USB access (-3). Close other receivers and radio tests, reconnect the dongle and retry. Check WinUSB in Device Manager if this persists.";
        } else {
            error = "No RTL-SDR device found or the device is already in use (open error " + std::to_string(openResult) + ')';
        }
        return false;
    }
    const auto configure = [&](const char* step, auto operation, auto... args) {
        std::clog << "DAB: " << step << std::endl;
        const int result = operation(device_, args...);
        if (result == 0) return true;
        error = std::string("RTL-SDR failed to ") + step + " (error " + std::to_string(result) + ")";
        return false;
    };
    if ((setDirectSampling_ && !configure("disable direct sampling", setDirectSampling_, 0)) ||
        !configure("set DAB sample rate", setSampleRate_, kDabSampleRate) ||
        !configure("enable automatic gain", setTunerGainMode_, 0) ||
        !configure("tune DAB frequency", setCenterFrequency_, frequencyHz) ||
        !configure("reset USB sample buffer", resetBuffer_)) {
        closeDevice();
        return false;
    }
    frequencyHz_.store(static_cast<int>(frequencyHz), std::memory_order_release);
    inputFailed_.store(false, std::memory_order_release);
    stopping_.store(false, std::memory_order_release);
    return true;
}

void WelleDabDevice::closeDevice() {
    if (device_ != nullptr && close_ != nullptr) {
        close_(device_);
        device_ = nullptr;
    }
}

void WelleDabDevice::captureLoop() {
    SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_ABOVE_NORMAL);
    const int result = readAsync_(device_, &WelleDabDevice::onSamples, this, 0, kCaptureBufferBytes);
    if (result != 0 && !stopping_.load(std::memory_order_acquire)) {
        inputFailed_.store(true, std::memory_order_release);
        {
            std::lock_guard<std::mutex> lock(stateMutex_);
            statusMessage_ = "RTL-SDR asynchronous DAB capture stopped unexpectedly";
        }
        stateChanged_.notify_all();
        onInputFailure();
    }
    captureThreadActive_.store(false, std::memory_order_release);
}

void WelleDabDevice::processSamples(const unsigned char* samples, unsigned int length) {
    std::lock_guard<std::mutex> lock(sampleMutex_);
    if (samples_.empty()) return;
    const std::size_t count = length / 2;
    std::size_t incomingSkip = count > kMaximumQueuedSamples ? count - kMaximumQueuedSamples : 0;
    const std::size_t incomingCount = count - incomingSkip;
    const std::size_t excess = sampleCount_ + incomingCount > samples_.size()
        ? sampleCount_ + incomingCount - samples_.size()
        : 0;
    const std::size_t discardFromQueue = std::min(excess, sampleCount_);
    sampleReadIndex_ = (sampleReadIndex_ + discardFromQueue) % samples_.size();
    sampleCount_ -= discardFromQueue;
    incomingSkip += excess - discardFromQueue;
    for (std::size_t sampleIndex = incomingSkip; sampleIndex < count; ++sampleIndex) {
        const std::size_t index = sampleIndex * 2;
        const float i = (static_cast<float>(samples[index]) - 127.5f) / 128.0f;
        const float q = (static_cast<float>(samples[index + 1]) - 127.5f) / 128.0f;
        samples_[sampleWriteIndex_] = DSPCOMPLEX(i, q);
        if (++sampleWriteIndex_ == samples_.size()) sampleWriteIndex_ = 0;
    }
    sampleCount_ += count - incomingSkip;
}

void WelleDabDevice::onSamples(unsigned char* samples, unsigned int length, void* context) {
    auto* device = static_cast<WelleDabDevice*>(context);
    if (device != nullptr && !device->stopping_.load(std::memory_order_acquire)) {
        device->processSamples(samples, length);
    }
}

std::string WelleDabDevice::jsonString(const std::string& value) {
    std::ostringstream escaped;
    escaped << '"';
    for (const unsigned char character : value) {
        switch (character) {
            case '"': escaped << "\\\""; break;
            case '\\': escaped << "\\\\"; break;
            case '\b': escaped << "\\b"; break;
            case '\f': escaped << "\\f"; break;
            case '\n': escaped << "\\n"; break;
            case '\r': escaped << "\\r"; break;
            case '\t': escaped << "\\t"; break;
            default:
                if (character < 0x20) {
                    escaped << "\\u" << std::hex << std::setw(4) << std::setfill('0') << static_cast<int>(character);
                } else {
                    escaped << static_cast<char>(character);
                }
        }
    }
    escaped << '"';
    return escaped.str();
}

std::string WelleDabDevice::formatServiceId(std::uint32_t id) {
    std::ostringstream formatted;
    formatted << std::uppercase << std::hex << id;
    return formatted.str();
}

void WelleDabDevice::onSNR(float) {}
void WelleDabDevice::onFrequencyCorrectorChange(int, int) {}
void WelleDabDevice::onSignalPresence(bool) {}
void WelleDabDevice::onDateTimeUpdate(const dab_date_time_t&) {}
void WelleDabDevice::onFIBDecodeSuccess(bool success, const std::uint8_t*) {
    if (success) serviceCatalogDirty_.store(true, std::memory_order_release);
}
void WelleDabDevice::onNewImpulseResponse(std::vector<float>&&) {}
void WelleDabDevice::onConstellationPoints(std::vector<DSPCOMPLEX>&&) {}
void WelleDabDevice::onNewNullSymbol(std::vector<DSPCOMPLEX>&&) {}
void WelleDabDevice::onTIIMeasurement(tii_measurement_t&&) {}

void WelleDabDevice::onSyncChange(char isSync) {
    std::lock_guard<std::mutex> lock(stateMutex_);
    statusMessage_ = isSync ? "DAB ensemble synchronization acquired" : "Searching for DAB ensemble synchronization";
}

void WelleDabDevice::onServiceDetected(std::uint32_t serviceId) {
    (void)serviceId;
    // welle.io invokes this while holding its FIG mutex. Querying the receiver
    // here would re-enter that mutex and can deadlock the decoder thread.
    serviceCatalogDirty_.store(true, std::memory_order_release);
    stateChanged_.notify_all();
}

bool WelleDabDevice::hasDabPlusAudio(const Service& service) const {
    if (receiver_ == nullptr) return false;
    for (const auto& component : receiver_->getComponents(service)) {
        if (component.transportMode() == TransportMode::Audio &&
            component.audioType() == AudioServiceComponentType::DABPlus) {
            return true;
        }
    }
    return false;
}

void WelleDabDevice::refreshDiscoveredServices() {
    if (receiver_ == nullptr) return;
    auto services = receiver_->getServiceList();
    services.erase(std::remove_if(services.begin(), services.end(), [this](const Service& service) {
        return service.serviceId == 0 || !hasDabPlusAudio(service);
    }), services.end());
    bool changed = false;
    {
        std::lock_guard<std::mutex> lock(stateMutex_);
        for (const auto& service : services) {
            const std::string label = service.serviceLabel.utf8_label();
            const auto existing = services_.find(service.serviceId);
            const auto currentNowPlaying = existing == services_.end() ? std::string() : existing->second.nowPlaying;
            const DabServiceSnapshot snapshot{
                service.serviceId,
                label.empty() ? "Service " + formatServiceId(service.serviceId) : label,
                currentNowPlaying,
            };
            if (existing == services_.end() || existing->second.label != snapshot.label) changed = true;
            services_[service.serviceId] = snapshot;
        }
    }
    if (changed) stateChanged_.notify_all();
}

void WelleDabDevice::onNewEnsemble(std::uint16_t) {
    std::lock_guard<std::mutex> lock(stateMutex_);
    services_.clear();
    ensembleLabel_.clear();
    nowPlaying_.clear();
    selectedServiceId_.clear();
    stateChanged_.notify_all();
}

void WelleDabDevice::onSetEnsembleLabel(DabLabel& label) {
    {
        std::lock_guard<std::mutex> lock(stateMutex_);
        ensembleLabel_ = label.utf8_label();
    }
    stateChanged_.notify_all();
}

void WelleDabDevice::onMessage(message_level_t level, const std::string& text, const std::string&) {
    if (level != message_level_t::Error) return;
    std::lock_guard<std::mutex> lock(stateMutex_);
    if (text.find("udev") != std::string::npos || text.find("rtl-sdr.rules") != std::string::npos) {
        statusMessage_ = "The decoder emitted Linux-only permission guidance. On Windows, close other receivers and bind RTL2832U Bulk-In Interface 0 to WinUSB with Zadig.";
    } else {
        statusMessage_ = text;
    }
}

void WelleDabDevice::onInputFailure() {
    std::lock_guard<std::mutex> lock(stateMutex_);
    if (statusMessage_.empty()) statusMessage_ = "RTL-SDR input failed";
}

void WelleDabDevice::onFrameErrors(int) {}
void WelleDabDevice::onRsErrors(bool, int) {}
void WelleDabDevice::onAacErrors(int) {}
void WelleDabDevice::onMOT(const mot_file_t&) {}
void WelleDabDevice::onPADLengthError(std::size_t, std::size_t) {}

void WelleDabDevice::onNewAudio(std::vector<std::int16_t>&& audioData, int sampleRate, const std::string&) {
    if (sampleRate <= 0 || audioData.empty() || audioStopping_.load(std::memory_order_acquire)) return;
    bool queueOverrun = false;
    if (audioData.size() > kMaximumQueuedAudioSamples) {
        std::size_t discard = audioData.size() - kMaximumQueuedAudioSamples;
        if ((discard & 1U) != 0) ++discard;
        audioData.erase(audioData.begin(), audioData.begin() + static_cast<std::ptrdiff_t>(discard));
        queueOverrun = true;
    }
    {
        std::lock_guard<std::mutex> lock(audioQueueMutex_);
        if (audioStopping_.load(std::memory_order_acquire)) return;
        while (!audioQueue_.empty() && queuedAudioSamples_ + audioData.size() > kMaximumQueuedAudioSamples) {
            queuedAudioSamples_ -= audioQueue_.front().samples.size();
            audioQueue_.pop_front();
            queueOverrun = true;
        }
        audioQueue_.push_back(QueuedAudio{std::move(audioData), sampleRate});
        queuedAudioSamples_ += audioQueue_.back().samples.size();
    }
    if (queueOverrun && !audioQueueOverrunReported_.exchange(true, std::memory_order_acq_rel)) {
        {
            std::lock_guard<std::mutex> stateLock(stateMutex_);
            statusMessage_ = "DAB audio queue overran; older decoded samples were dropped";
        }
        stateChanged_.notify_all();
    }
    audioQueueChanged_.notify_one();
}

void WelleDabDevice::audioLoop() {
    SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_ABOVE_NORMAL);
    while (true) {
        QueuedAudio audioData;
        {
            std::unique_lock<std::mutex> lock(audioQueueMutex_);
            audioQueueChanged_.wait(lock, [this] {
                return audioStopping_.load(std::memory_order_acquire) || !audioQueue_.empty();
            });
            if (audioStopping_.load(std::memory_order_acquire)) return;
            audioData = std::move(audioQueue_.front());
            queuedAudioSamples_ -= audioData.samples.size();
            audioQueue_.pop_front();
        }
        if (!audioOutputFailureReported_.load(std::memory_order_acquire)) {
            writeAudio(audioData.samples, audioData.sampleRate);
        }
    }
}

void WelleDabDevice::writeAudio(const std::vector<std::int16_t>& audioData, int sampleRate) {
    std::unique_lock<std::mutex> lock(audioMutex_);
    if (audio_ == nullptr) audio_ = std::make_unique<AudioOutput>();
    if (audio_->handle == nullptr || audio_->sampleRate != static_cast<unsigned int>(sampleRate)) {
        if (audio_->handle != nullptr) {
            waveOutReset(audio_->handle);
            for (auto& buffer : audio_->buffers) {
                if (buffer.prepared) {
                    waveOutUnprepareHeader(audio_->handle, &buffer.header, sizeof(buffer.header));
                    buffer.prepared = false;
                }
            }
            waveOutClose(audio_->handle);
            audio_->handle = nullptr;
        }
        WAVEFORMATEX format{};
        format.wFormatTag = WAVE_FORMAT_PCM;
        format.nChannels = 2;
        format.nSamplesPerSec = static_cast<DWORD>(sampleRate);
        format.wBitsPerSample = 16;
        format.nBlockAlign = format.nChannels * format.wBitsPerSample / 8;
        format.nAvgBytesPerSec = format.nSamplesPerSec * format.nBlockAlign;
        const MMRESULT result = waveOutOpen(&audio_->handle, WAVE_MAPPER, &format, 0, 0, CALLBACK_NULL);
        if (result != MMSYSERR_NOERROR) {
            audio_->handle = nullptr;
            reportAudioFailure("Could not open Windows audio output (waveOut error " + std::to_string(result) + ")");
            return;
        }
        audio_->sampleRate = static_cast<unsigned int>(sampleRate);
        audio_->playbackStarted = false;
    }

    const float gain = std::clamp(volume_.load(std::memory_order_relaxed), 0, 100) / 100.0f;
    std::size_t offset = 0;
    while (offset < audioData.size()) {
        AudioOutput::Buffer* buffer = nullptr;
        const auto deadline = std::chrono::steady_clock::now() + kAudioBufferWait;
        while (buffer == nullptr) {
            if (audioStopping_.load(std::memory_order_acquire)) return;
            for (std::size_t attempt = 0; attempt < audio_->buffers.size(); ++attempt) {
                auto& candidate = audio_->buffers[(audio_->nextBuffer + attempt) % audio_->buffers.size()];
                if (!candidate.prepared || (candidate.header.dwFlags & WHDR_DONE) != 0) {
                    buffer = &candidate;
                    audio_->nextBuffer = (audio_->nextBuffer + attempt + 1) % audio_->buffers.size();
                    break;
                }
            }
            if (buffer != nullptr) break;
            if (std::chrono::steady_clock::now() >= deadline) {
                reportAudioFailure("Windows audio output could not keep up with decoded DAB+ audio");
                return;
            }
            std::this_thread::sleep_for(std::chrono::milliseconds(2));
        }
        if (buffer->prepared) {
            const MMRESULT result = waveOutUnprepareHeader(audio_->handle, &buffer->header, sizeof(buffer->header));
            if (result != MMSYSERR_NOERROR) {
                reportAudioFailure("Could not recycle a Windows audio buffer (waveOut error " + std::to_string(result) + ")");
                return;
            }
            buffer->prepared = false;
        }
        std::size_t count = std::min(kAudioBufferSamples, audioData.size() - offset);
        if ((count & 1U) != 0) --count;
        if (count == 0) return;
        for (std::size_t index = 0; index < count; ++index) {
            const long scaled = std::lround(static_cast<float>(audioData[offset + index]) * gain);
            buffer->samples[index] = static_cast<std::int16_t>(std::clamp(scaled, -32768L, 32767L));
        }
        buffer->header = WAVEHDR{};
        buffer->header.lpData = reinterpret_cast<LPSTR>(buffer->samples.data());
        buffer->header.dwBufferLength = static_cast<DWORD>(count * sizeof(std::int16_t));
        const MMRESULT prepareResult = waveOutPrepareHeader(audio_->handle, &buffer->header, sizeof(buffer->header));
        if (prepareResult != MMSYSERR_NOERROR) {
            reportAudioFailure("Could not prepare a Windows audio buffer (waveOut error " + std::to_string(prepareResult) + ")");
            return;
        }
        buffer->prepared = true;
        const MMRESULT writeResult = waveOutWrite(audio_->handle, &buffer->header, sizeof(buffer->header));
        if (writeResult != MMSYSERR_NOERROR) {
            waveOutUnprepareHeader(audio_->handle, &buffer->header, sizeof(buffer->header));
            buffer->prepared = false;
            reportAudioFailure("Could not queue decoded audio to Windows output (waveOut error " + std::to_string(writeResult) + ")");
            return;
        }
        offset += count;
    }
    if (!audio_->playbackStarted) {
        audio_->playbackStarted = true;
        std::lock_guard<std::mutex> stateLock(stateMutex_);
        const auto selected = std::find_if(services_.begin(), services_.end(), [this](const auto& entry) {
            return formatServiceId(entry.first) == selectedServiceId_;
        });
        if (selected != services_.end()) statusMessage_ = "Playing " + selected->second.label + " through Windows audio output";
        stateChanged_.notify_all();
    }
}

void WelleDabDevice::reportAudioFailure(const std::string& message) {
    if (audioOutputFailureReported_.exchange(true, std::memory_order_acq_rel)) return;
    {
        std::lock_guard<std::mutex> lock(stateMutex_);
        statusMessage_ = message;
    }
    stateChanged_.notify_all();
}

void WelleDabDevice::onNewDynamicLabel(const std::string& label) {
    std::lock_guard<std::mutex> lock(stateMutex_);
    nowPlaying_ = label;
    if (!selectedServiceId_.empty()) {
        try {
            const auto id = static_cast<std::uint32_t>(std::stoul(selectedServiceId_, nullptr, 16));
            const auto found = services_.find(id);
            if (found != services_.end()) found->second.nowPlaying = label;
        } catch (const std::exception&) {
        }
    }
}

void WelleDabDevice::setFrequency(int frequency) {
    frequencyHz_.store(frequency, std::memory_order_release);
    if (device_ != nullptr && setCenterFrequency_ != nullptr) {
        setCenterFrequency_(device_, static_cast<unsigned int>(frequency));
    }
}

int WelleDabDevice::getFrequency() const {
    return frequencyHz_.load(std::memory_order_acquire);
}

bool WelleDabDevice::is_ok() {
    return device_ != nullptr && !inputFailed_.load(std::memory_order_acquire);
}

bool WelleDabDevice::restart() {
    if (device_ == nullptr) return false;
    std::lock_guard<std::mutex> lock(sampleMutex_);
    if (samples_.empty()) samples_.resize(kMaximumQueuedSamples);
    sampleReadIndex_ = 0;
    sampleWriteIndex_ = 0;
    sampleCount_ = 0;
    return true;
}

void WelleDabDevice::reset() {
    std::lock_guard<std::mutex> lock(sampleMutex_);
    sampleReadIndex_ = 0;
    sampleWriteIndex_ = 0;
    sampleCount_ = 0;
    if (device_ != nullptr && resetBuffer_ != nullptr) resetBuffer_(device_);
}

std::int32_t WelleDabDevice::getSamples(DSPCOMPLEX* buffer, std::int32_t size) {
    if (buffer == nullptr || size <= 0) return 0;
    std::lock_guard<std::mutex> lock(sampleMutex_);
    const auto count = std::min<std::size_t>(sampleCount_, static_cast<std::size_t>(size));
    if (count == 0) return 0;
    const auto first = std::min(count, samples_.size() - sampleReadIndex_);
    std::copy_n(samples_.data() + sampleReadIndex_, first, buffer);
    std::copy_n(samples_.data(), count - first, buffer + first);
    sampleReadIndex_ = (sampleReadIndex_ + count) % samples_.size();
    sampleCount_ -= count;
    return static_cast<std::int32_t>(count);
}

std::vector<DSPCOMPLEX> WelleDabDevice::getSpectrumSamples(int size) {
    return std::vector<DSPCOMPLEX>(static_cast<std::size_t>(std::max(size, 0)));
}

std::int32_t WelleDabDevice::getSamplesToRead() {
    std::lock_guard<std::mutex> lock(sampleMutex_);
    return static_cast<std::int32_t>(std::min<std::size_t>(sampleCount_, static_cast<std::size_t>(INT32_MAX)));
}

float WelleDabDevice::setGain(int) { return 0.0f; }
float WelleDabDevice::getGain() const { return 0.0f; }
int WelleDabDevice::getGainCount() { return 0; }
void WelleDabDevice::setAgc(bool) {}
std::string WelleDabDevice::getDescription() { return "Embedded welle.io DAB+ via RTL-SDR"; }

}