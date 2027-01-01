#include "RadioReceiver.h"
#include "RtlSdrDevice.h"
#include "WelleDabDevice.h"

#include <jni.h>

#define NOMINMAX
#include <windows.h>

#include <iomanip>
#include <atomic>
#include <algorithm>
#include <cstdint>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

namespace {

class SnapshotObserver final : public radio::StateObserver {
public:
    void onStateChanged(const radio::ReceiverState& state) override {
        state_ = state;
    }

    const radio::ReceiverState& state() const {
        return state_;
    }

private:
    radio::ReceiverState state_;
};

struct ReceiverSession {
    ReceiverSession() {
        receiver.addObserver(&observer);
    }

    ~ReceiverSession() {
        device.stop();
        receiver.removeObserver(&observer);
    }

    std::mutex mutex;
    std::atomic<std::uint64_t> bandScanGeneration{0};
    std::atomic<int> bandScanProgress{-1};
    radio::RadioReceiver receiver;
    SnapshotObserver observer;
    radio::RtlSdrDevice device;
    bool emergencyChannelWasActive = false;
    double emergencyReturnFrequencyMHz = 0.0;
    int emergencyReturnModulation = 0;
    double emergencyReturnBandwidthKHz = 15.0;
    double emergencyReturnRfBandwidthKHz = 200.0;
};

struct DabSession {
    std::mutex mutex;
    radio::WelleDabDevice device;
};

ReceiverSession* sessionFrom(jlong handle) {
    return reinterpret_cast<ReceiverSession*>(handle);
}

DabSession* dabSessionFrom(jlong handle) {
    return reinterpret_cast<DabSession*>(handle);
}

std::string stringFromJava(JNIEnv* env, jstring value) {
    if (value == nullptr) return {};
    const char* characters = env->GetStringUTFChars(value, nullptr);
    if (characters == nullptr) return {};
    std::string result(characters);
    env->ReleaseStringUTFChars(value, characters);
    return result;
}

void throwIllegalState(JNIEnv* env, const std::string& message) {
    jclass exceptionClass = env->FindClass("java/lang/IllegalStateException");
    if (exceptionClass != nullptr) env->ThrowNew(exceptionClass, message.c_str());
}

jstring newJavaString(JNIEnv* env, const std::string& utf8) {
    if (utf8.empty()) return env->NewString(nullptr, 0);
    const int characterCount = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, utf8.data(),
                                                    static_cast<int>(utf8.size()), nullptr, 0);
    if (characterCount <= 0) return env->NewStringUTF(utf8.c_str());
    std::vector<jchar> characters(static_cast<std::size_t>(characterCount));
    MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, utf8.data(), static_cast<int>(utf8.size()),
                        reinterpret_cast<wchar_t*>(characters.data()), characterCount);
    return env->NewString(characters.data(), characterCount);
}

void syncEmergencyState(ReceiverSession& session) {
    const bool active = session.device.emergencyWatchState().channelActive;
    if (active == session.emergencyChannelWasActive) return;
    if (active) {
        session.receiver.tune(156.8);
        session.receiver.setModulation(2);
        session.receiver.setAudioBandwidthKHz(2.5);
        session.receiver.setRfBandwidthKHz(15.0);
        session.receiver.setHardwareStatus(true, "Emergency watch: priority reception on 156.800 MHz");
    } else {
        session.receiver.tune(session.emergencyReturnFrequencyMHz);
        session.receiver.setModulation(session.emergencyReturnModulation);
        session.receiver.setAudioBandwidthKHz(session.emergencyReturnBandwidthKHz);
        session.receiver.setRfBandwidthKHz(session.emergencyReturnRfBandwidthKHz);
        session.receiver.setHardwareStatus(true, "Emergency watch: restored the previous station");
    }
    session.emergencyChannelWasActive = active;
}

}

extern "C" JNIEXPORT jlong JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeCreate(JNIEnv*, jobject) {
    return reinterpret_cast<jlong>(new ReceiverSession());
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_example_radio_dab_WelleDabBackend_nativeDabCreate(JNIEnv*, jobject) {
    return reinterpret_cast<jlong>(new DabSession());
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_dab_WelleDabBackend_nativeDabDestroy(JNIEnv*, jobject, jlong handle) {
    delete dabSessionFrom(handle);
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_example_radio_dab_WelleDabBackend_nativeDabDiscover(JNIEnv* env, jobject, jlong handle,
                                                          jstring channelId, jint frequencyHz) {
    DabSession* session = dabSessionFrom(handle);
    if (session == nullptr) {
        throwIllegalState(env, "Embedded DAB decoder is closed");
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(session->mutex);
    std::string error;
    if (!session->device.discover(stringFromJava(env, channelId), static_cast<unsigned int>(frequencyHz), error)) {
        throwIllegalState(env, error);
        return nullptr;
    }
    const std::string snapshot = session->device.snapshotJson();
    return newJavaString(env, snapshot);
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_example_radio_dab_WelleDabBackend_nativeDabSnapshot(JNIEnv* env, jobject, jlong handle) {
    DabSession* session = dabSessionFrom(handle);
    if (session == nullptr) {
        throwIllegalState(env, "Embedded DAB decoder is closed");
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(session->mutex);
    const std::string snapshot = session->device.snapshotJson();
    return newJavaString(env, snapshot);
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_dab_WelleDabBackend_nativeDabPlayService(JNIEnv* env, jobject, jlong handle, jstring serviceId) {
    DabSession* session = dabSessionFrom(handle);
    if (session == nullptr) {
        throwIllegalState(env, "Embedded DAB decoder is closed");
        return;
    }
    std::lock_guard<std::mutex> lock(session->mutex);
    std::string error;
    if (!session->device.playService(stringFromJava(env, serviceId), error)) throwIllegalState(env, error);
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_dab_WelleDabBackend_nativeDabSetVolume(JNIEnv* env, jobject, jlong handle, jint volume) {
    DabSession* session = dabSessionFrom(handle);
    if (session == nullptr) {
        throwIllegalState(env, "Embedded DAB decoder is closed");
        return;
    }
    std::lock_guard<std::mutex> lock(session->mutex);
    session->device.setVolume(volume);
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_dab_WelleDabBackend_nativeDabStop(JNIEnv*, jobject, jlong handle) {
    if (DabSession* session = dabSessionFrom(handle)) {
        std::lock_guard<std::mutex> lock(session->mutex);
        session->device.stop();
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeDestroy(JNIEnv*, jobject, jlong handle) {
    delete sessionFrom(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeSetRunning(JNIEnv*, jobject, jlong handle, jboolean running) {
    if (ReceiverSession* session = sessionFrom(handle)) {
        std::lock_guard<std::mutex> lock(session->mutex);
        if (running == JNI_FALSE) {
            std::string ignoredError;
            session->device.setEmergencyWatchEnabled(false, ignoredError);
            session->device.stop();
            syncEmergencyState(*session);
            session->receiver.setHardwareStatus(false, "Stopped");
            return;
        }
        std::string error;
        session->device.setVolume(session->receiver.state().volume);
        session->device.setModulation(session->receiver.state().modulation);
        if (session->device.start(session->receiver.state().frequencyMHz, session->receiver.state().volume, error)) {
            const char* modeName = session->receiver.state().modulation == 1 ? "AM" :
                                   session->receiver.state().modulation == 2 ? "narrow FM" : "wide FM";
            session->receiver.setHardwareStatus(true, std::string("Receiving mono ") + modeName + " audio");
        } else {
            session->receiver.setHardwareStatus(false, error);
        }
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeTune(JNIEnv*, jobject, jlong handle, jdouble frequencyMHz) {
    if (ReceiverSession* session = sessionFrom(handle)) {
        std::lock_guard<std::mutex> lock(session->mutex);
        std::string emergencyError;
        if (!session->device.setEmergencyWatchEnabled(false, emergencyError)) {
            session->receiver.setHardwareStatus(session->receiver.state().running, emergencyError);
            return;
        }
        syncEmergencyState(*session);
        session->receiver.tune(frequencyMHz);
        const double tunedFrequencyMHz = session->receiver.state().frequencyMHz;
        const double defaultBandwidthKHz = tunedFrequencyMHz >= 146.0 && tunedFrequencyMHz <= 174.0 ? 2.5 : 15.0;
        session->receiver.setAudioBandwidthKHz(defaultBandwidthKHz);
        session->device.setAudioBandwidthKHz(defaultBandwidthKHz);
        if (session->receiver.state().running) {
            std::string error;
            if (!session->device.setFrequency(session->receiver.state().frequencyMHz, error)) {
                session->device.stop();
                session->receiver.setHardwareStatus(false, error);
            }
        }
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeSetVolume(JNIEnv*, jobject, jlong handle, jint volume) {
    if (ReceiverSession* session = sessionFrom(handle)) {
        std::lock_guard<std::mutex> lock(session->mutex);
        session->receiver.setVolume(volume);
        session->device.setVolume(session->receiver.state().volume);
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeSetEmergencyWatchEnabled(JNIEnv* env, jobject, jlong handle,
                                                                           jboolean enabled) {
    ReceiverSession* session = sessionFrom(handle);
    if (session == nullptr) {
        throwIllegalState(env, "Native receiver is closed");
        return JNI_FALSE;
    }
    std::lock_guard<std::mutex> lock(session->mutex);
    const bool requested = enabled == JNI_TRUE;
    if (requested) {
        const radio::ReceiverState& state = session->receiver.state();
        session->emergencyReturnFrequencyMHz = state.frequencyMHz;
        session->emergencyReturnModulation = state.modulation;
        session->emergencyReturnBandwidthKHz = state.audioBandwidthKHz;
        session->emergencyReturnRfBandwidthKHz = state.rfBandwidthKHz;
    }
    std::string error;
    if (!session->device.setEmergencyWatchEnabled(requested, error)) {
        session->receiver.setHardwareStatus(session->receiver.state().running, error);
        return JNI_FALSE;
    }
    syncEmergencyState(*session);
    if (requested) {
        session->receiver.setHardwareStatus(true, "Watching 156.800 MHz for a marine emergency transmission");
    } else if (!session->emergencyChannelWasActive) {
        session->receiver.setHardwareStatus(session->receiver.state().running, "156.8 MHz emergency watch disabled");
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeProbeEmergencyChannel(JNIEnv* env, jobject, jlong handle,
                                                                        jboolean resumePrevious) {
    ReceiverSession* session = sessionFrom(handle);
    if (session == nullptr) {
        throwIllegalState(env, "Native receiver is closed");
        return JNI_FALSE;
    }
    std::lock_guard<std::mutex> lock(session->mutex);
    const radio::ReceiverState previous = session->receiver.state();
    bool signalFound = false;
    std::string error;
    const bool resumeAnalogue = resumePrevious == JNI_TRUE;
    if (!session->device.probeEmergencyChannel(resumeAnalogue, signalFound, error)) {
        session->emergencyChannelWasActive = false;
        session->receiver.setHardwareStatus(resumeAnalogue && session->device.captureActive(),
                                             error.empty() ? "Channel 16 check failed" : error);
        return JNI_FALSE;
    }
    if (signalFound) {
        session->emergencyReturnFrequencyMHz = resumeAnalogue ? previous.frequencyMHz : 156.8;
        session->emergencyReturnModulation = resumeAnalogue ? previous.modulation : 2;
        session->emergencyReturnBandwidthKHz = resumeAnalogue ? previous.audioBandwidthKHz : 2.5;
        session->receiver.tune(156.8);
        session->receiver.setModulation(2);
        session->receiver.setAudioBandwidthKHz(2.5);
        session->receiver.setHardwareStatus(true, "Emergency signal detected; receiving marine Channel 16");
        session->emergencyChannelWasActive = true;
    } else if (resumeAnalogue) {
        session->receiver.setHardwareStatus(true, "Channel 16 check complete; previous station restored");
    } else {
        session->receiver.setHardwareStatus(false, "No Channel 16 signal; DAB+ can resume");
    }
    return signalFound ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeSetModulation(JNIEnv*, jobject, jlong handle, jint modulation) {
    if (ReceiverSession* session = sessionFrom(handle)) {
        std::lock_guard<std::mutex> lock(session->mutex);
        std::string emergencyError;
        if (!session->device.setEmergencyWatchEnabled(false, emergencyError)) {
            session->receiver.setHardwareStatus(session->receiver.state().running, emergencyError);
            return;
        }
        syncEmergencyState(*session);
        session->receiver.setModulation(modulation);
        session->device.setModulation(session->receiver.state().modulation);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeSetAudioBandwidth(JNIEnv*, jobject, jlong handle, jdouble bandwidthKHz) {
    if (ReceiverSession* session = sessionFrom(handle)) {
        std::lock_guard<std::mutex> lock(session->mutex);
        std::string emergencyError;
        if (!session->device.setEmergencyWatchEnabled(false, emergencyError)) {
            session->receiver.setHardwareStatus(session->receiver.state().running, emergencyError);
            return;
        }
        syncEmergencyState(*session);
        session->receiver.setAudioBandwidthKHz(bandwidthKHz);
        session->device.setAudioBandwidthKHz(session->receiver.state().audioBandwidthKHz);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeSetRfBandwidth(JNIEnv*, jobject, jlong handle, jdouble bandwidthKHz) {
    if (ReceiverSession* session = sessionFrom(handle)) {
        std::lock_guard<std::mutex> lock(session->mutex);
        std::string emergencyError;
        if (!session->device.setEmergencyWatchEnabled(false, emergencyError)) {
            session->receiver.setHardwareStatus(session->receiver.state().running, emergencyError);
            return;
        }
        syncEmergencyState(*session);
        session->receiver.setRfBandwidthKHz(bandwidthKHz);
        session->device.setRfBandwidthKHz(session->receiver.state().rfBandwidthKHz);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeSetFrequencyDeviation(JNIEnv*, jobject, jlong handle, jdouble deviationKHz) {
    if (ReceiverSession* session = sessionFrom(handle)) {
        std::lock_guard<std::mutex> lock(session->mutex);
        std::string emergencyError;
        if (!session->device.setEmergencyWatchEnabled(false, emergencyError)) {
            session->receiver.setHardwareStatus(session->receiver.state().running, emergencyError);
            return;
        }
        syncEmergencyState(*session);
        session->receiver.setFrequencyDeviationKHz(deviationKHz);
        session->device.setFrequencyDeviationKHz(session->receiver.state().frequencyDeviationKHz);
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeSnapshot(JNIEnv* environment, jobject, jlong handle) {
    ReceiverSession* session = sessionFrom(handle);
    if (session == nullptr) {
        return environment->NewStringUTF("");
    }

    std::lock_guard<std::mutex> lock(session->mutex);
    syncEmergencyState(*session);
    std::string captureError;
    if (session->device.takeCaptureError(captureError)) {
        std::string ignoredError;
        session->device.setEmergencyWatchEnabled(false, ignoredError);
        session->device.stop();
        syncEmergencyState(*session);
        session->receiver.setHardwareStatus(false, captureError);
    }
    const radio::ReceiverState& state = session->observer.state();
    std::ostringstream snapshot;
    snapshot << (state.running ? "true" : "false")
             << '|' << std::fixed << std::setprecision(6) << state.frequencyMHz
             << '|' << state.volume
             << '|' << state.backendName
             << '|' << state.statusMessage
             << '|' << state.audioBandwidthKHz
             << '|' << state.rfBandwidthKHz
             << '|' << state.frequencyDeviationKHz
             << '|' << state.modulation;
    const radio::EmergencyWatchState emergency = session->device.emergencyWatchState();
    snapshot << '|' << (emergency.enabled ? "true" : "false")
             << '|' << (emergency.available ? "true" : "false")
             << '|' << (emergency.channelActive ? "true" : "false")
             << '|';
    std::string rdsText = session->device.rdsText();
    std::replace(rdsText.begin(), rdsText.end(), '|', ' ');
    snapshot << (rdsText.empty() ? "-" : rdsText) << '|';
    std::string aisText = session->device.aisText();
    std::replace(aisText.begin(), aisText.end(), '|', '/');
    snapshot << (aisText.empty() ? "-" : aisText) << '|'
             << (session->device.isAudioFilterBypassed() ? "true" : "false") << '|'
             << std::fixed << std::setprecision(1) << session->device.tunerGainDb() << '|'
             << session->device.directSamplingMode() << '|'
             << (session->device.isAisDualChannelSplit() ? "true" : "false");
    return newJavaString(environment, snapshot.str());
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeSetAisDualChannelSplit(JNIEnv*, jobject, jlong handle, jboolean enabled) {
    if (ReceiverSession* session = sessionFrom(handle)) {
        std::lock_guard<std::mutex> lock(session->mutex);
        session->device.setAisDualChannelSplit(enabled == JNI_TRUE);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeSetDirectSamplingMode(JNIEnv*, jobject, jlong handle, jint mode) {
    if (ReceiverSession* session = sessionFrom(handle)) {
        std::lock_guard<std::mutex> lock(session->mutex);
        session->device.setDirectSamplingMode(mode);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeSetTunerGain(JNIEnv*, jobject, jlong handle, jdouble gainDb) {
    if (ReceiverSession* session = sessionFrom(handle)) {
        std::lock_guard<std::mutex> lock(session->mutex);
        session->device.setTunerGainDb(gainDb);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeSetAudioFilterBypassed(JNIEnv*, jobject, jlong handle, jboolean bypassed) {
    if (ReceiverSession* session = sessionFrom(handle)) {
        std::lock_guard<std::mutex> lock(session->mutex);
        session->device.setAudioFilterBypassed(bypassed == JNI_TRUE);
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeSpectrum(JNIEnv* environment, jobject, jlong handle) {
    ReceiverSession* session = sessionFrom(handle);
    if (session == nullptr) {
        return environment->NewStringUTF("");
    }

    std::lock_guard<std::mutex> lock(session->mutex);
    syncEmergencyState(*session);
    std::string captureError;
    if (session->device.takeCaptureError(captureError)) {
        std::string ignoredError;
        session->device.setEmergencyWatchEnabled(false, ignoredError);
        session->device.stop();
        syncEmergencyState(*session);
        session->receiver.setHardwareStatus(false, captureError);
    }
    radio::SpectrumSnapshot spectrum;
    if (!session->device.spectrumSnapshot(spectrum)) {
        return environment->NewStringUTF("");
    }

    std::ostringstream encoded;
    encoded << std::fixed << std::setprecision(6) << spectrum.centerFrequencyMHz << ';' << std::setprecision(1);
    for (std::size_t index = 0; index < spectrum.powerDb.size(); ++index) {
        if (index != 0) encoded << ',';
        encoded << spectrum.powerDb[index];
    }
    return environment->NewStringUTF(encoded.str().c_str());
}

extern "C" JNIEXPORT jdouble JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeFineTune(JNIEnv*, jobject, jlong handle) {
    ReceiverSession* session = sessionFrom(handle);
    if (session == nullptr) return 0.0;

    std::lock_guard<std::mutex> lock(session->mutex);
    const radio::ReceiverState& state = session->receiver.state();
    if (!state.running) return 0.0;

    double peakFrequencyMHz = 0.0;
    if (!session->device.findNearestPeak(state.frequencyMHz, peakFrequencyMHz)) return 0.0;
    std::string error;
    if (!session->device.setFrequency(peakFrequencyMHz, error)) {
        session->device.stop();
        session->receiver.setHardwareStatus(false, error);
        return 0.0;
    }
    session->receiver.tune(peakFrequencyMHz);
    return session->receiver.state().frequencyMHz;
}

extern "C" JNIEXPORT jdouble JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeAutoAudioBandwidth(JNIEnv*, jobject, jlong handle) {
    ReceiverSession* session = sessionFrom(handle);
    if (session == nullptr) return 0.0;

    std::lock_guard<std::mutex> lock(session->mutex);
    std::string captureError;
    if (session->device.takeCaptureError(captureError)) {
        session->device.stop();
        session->receiver.setHardwareStatus(false, captureError);
    }
    const radio::ReceiverState& state = session->receiver.state();
    if (!state.running) return 0.0;

    const double bandwidthKHz = session->device.autoAudioBandwidthKHz(state.frequencyMHz);
    if (bandwidthKHz == 0.0) return 0.0;
    session->device.setAudioBandwidthKHz(bandwidthKHz);
    session->receiver.setAudioBandwidthKHz(bandwidthKHz);
    return bandwidthKHz;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeScanFullBand(JNIEnv* environment, jobject, jlong handle,
                                                               jlong scanToken, jdouble startMHz, jdouble endMHz) {
    ReceiverSession* session = sessionFrom(handle);
    if (session == nullptr) return environment->NewStringUTF("");

    std::lock_guard<std::mutex> lock(session->mutex);
    const auto& state = session->receiver.state();
    const bool temporaryCapture = !state.running;

    std::vector<float> powerDb;
    std::string error;
    const auto scanGeneration = static_cast<std::uint64_t>(scanToken);
    if (session->bandScanGeneration.load() != scanGeneration) return environment->NewStringUTF("");
    const bool ready = !temporaryCapture || session->device.start(state.frequencyMHz, state.volume, error, false);
    const bool success = ready && session->device.scanFullBand(startMHz, endMHz, powerDb, error, session->bandScanGeneration,
                                                               scanGeneration, session->bandScanProgress);
    if (temporaryCapture && ready) session->device.stop();
    if (!success) {
        session->bandScanProgress.store(-1, std::memory_order_release);
        if (error == "Full-band scan cancelled") {
            session->receiver.setHardwareStatus(session->device.captureActive(), "VHF scan cancelled");
            return environment->NewStringUTF("");
        }
        const std::string status = error.empty() ? "Full-band scan failed" : "Full-band scan failed: " + error;
        session->receiver.setHardwareStatus(session->device.captureActive(), status);
        return environment->NewStringUTF("");
    }
    std::ostringstream result;
    result << std::fixed << std::setprecision(6) << startMHz << ';' << endMHz << ';';
    for (size_t index = 0; index < powerDb.size(); ++index) {
        if (index > 0) result << ',';
        result << std::fixed << std::setprecision(2) << powerDb[index];
    }
    return newJavaString(environment, result.str());
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_example_radio_NativeRadioReceiver_nativePrepareFullBandScan(JNIEnv*, jobject, jlong handle) {
    ReceiverSession* session = sessionFrom(handle);
    if (session == nullptr) return 0;
    session->bandScanProgress.store(0, std::memory_order_release);
    return static_cast<jlong>(session->bandScanGeneration.fetch_add(1, std::memory_order_acq_rel) + 1);
}

extern "C" JNIEXPORT void JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeCancelFullBandScan(JNIEnv*, jobject, jlong handle) {
    if (ReceiverSession* session = sessionFrom(handle)) {
        session->bandScanGeneration.fetch_add(1, std::memory_order_acq_rel);
        session->bandScanProgress.store(-1, std::memory_order_release);
        session->device.wakeScanWait();
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_org_example_radio_NativeRadioReceiver_nativeFullBandScanProgress(JNIEnv*, jobject, jlong handle) {
    ReceiverSession* session = sessionFrom(handle);
    return session == nullptr ? -1 : session->bandScanProgress.load(std::memory_order_acquire);
}