#include "RadioReceiver.h"

#include <algorithm>
#include <cmath>
#include <utility>

namespace radio {

namespace {
constexpr double minimumFrequencyMHz = 20.0;
constexpr double maximumFrequencyMHz = 240.0;
constexpr int minimumVolume = 0;
constexpr int maximumVolume = 100;
}

void RadioReceiver::addObserver(StateObserver* observer) {
    if (observer == nullptr || std::find(observers_.begin(), observers_.end(), observer) != observers_.end()) {
        return;
    }

    observers_.push_back(observer);
    observer->onStateChanged(state_);
}

void RadioReceiver::removeObserver(StateObserver* observer) {
    observers_.erase(std::remove(observers_.begin(), observers_.end(), observer), observers_.end());
}

void RadioReceiver::setRunning(bool running) {
    if (state_.running == running) {
        return;
    }

    state_.running = running;
    notifyObservers();
}

void RadioReceiver::tune(double frequencyMHz) {
    if (std::isnan(frequencyMHz)) {
        return;
    }

    const double clamped = std::clamp(frequencyMHz, minimumFrequencyMHz, maximumFrequencyMHz);
    if (state_.frequencyMHz == clamped) {
        return;
    }

    state_.frequencyMHz = clamped;
    notifyObservers();
}

void RadioReceiver::setVolume(int volume) {
    const int clamped = std::clamp(volume, minimumVolume, maximumVolume);
    if (state_.volume == clamped) {
        return;
    }

    state_.volume = clamped;
    notifyObservers();
}

void RadioReceiver::setModulation(int modulation) {
    const int clamped = std::clamp(modulation, 0, 2);
    if (state_.modulation == clamped) {
        return;
    }

    state_.modulation = clamped;
    notifyObservers();
}

void RadioReceiver::setAudioBandwidthKHz(double bandwidthKHz) {
    if (!std::isfinite(bandwidthKHz)) {
        return;
    }
    const double clamped = std::clamp(bandwidthKHz, 2.5, 15.0);
    if (state_.audioBandwidthKHz == clamped) {
        return;
    }

    state_.audioBandwidthKHz = clamped;
    notifyObservers();
}

void RadioReceiver::setRfBandwidthKHz(double bandwidthKHz) {
    if (!std::isfinite(bandwidthKHz)) {
        return;
    }
    const double clamped = (bandwidthKHz <= 0.0) ? 0.0 : std::clamp(bandwidthKHz, 5.0, 250.0);
    if (state_.rfBandwidthKHz == clamped) {
        return;
    }

    state_.rfBandwidthKHz = clamped;
    notifyObservers();
}

void RadioReceiver::setFrequencyDeviationKHz(double deviationKHz) {
    if (!std::isfinite(deviationKHz)) {
        return;
    }
    const double clamped = std::clamp(deviationKHz, 1.0, 100.0);
    if (state_.frequencyDeviationKHz == clamped) {
        return;
    }

    state_.frequencyDeviationKHz = clamped;
    notifyObservers();
}

void RadioReceiver::setHardwareStatus(bool running, std::string statusMessage) {
    if (state_.running == running && state_.statusMessage == statusMessage) {
        return;
    }

    state_.running = running;
    state_.statusMessage = std::move(statusMessage);
    notifyObservers();
}

const ReceiverState& RadioReceiver::state() const {
    return state_;
}

void RadioReceiver::notifyObservers() {
    for (StateObserver* observer : observers_) {
        observer->onStateChanged(state_);
    }
}

}