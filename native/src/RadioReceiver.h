#pragma once

#include <string>
#include <vector>

namespace radio {

struct ReceiverState {
    bool running = false;
    double frequencyMHz = 99.5;
    int volume = 50;
    double audioBandwidthKHz = 15.0;
    double rfBandwidthKHz = 200.0;
    double frequencyDeviationKHz = 75.0;
    int modulation = 0;
    std::string backendName = "NESDR SMArt v5 (RTL-SDR)";
    std::string statusMessage = "Ready to start RTL-SDR";
};

class StateObserver {
public:
    virtual ~StateObserver() = default;
    virtual void onStateChanged(const ReceiverState& state) = 0;
};

class RadioReceiver {
public:
    void addObserver(StateObserver* observer);
    void removeObserver(StateObserver* observer);

    void setRunning(bool running);
    void tune(double frequencyMHz);
    void setVolume(int volume);
    void setModulation(int modulation);
    void setAudioBandwidthKHz(double bandwidthKHz);
    void setRfBandwidthKHz(double bandwidthKHz);
    void setFrequencyDeviationKHz(double deviationKHz);
    void setHardwareStatus(bool running, std::string statusMessage);

    const ReceiverState& state() const;

private:
    void notifyObservers();

    ReceiverState state_;
    std::vector<StateObserver*> observers_;
};

}