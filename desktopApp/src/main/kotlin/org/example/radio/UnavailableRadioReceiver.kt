package org.example.radio

internal class UnavailableRadioReceiver(private val reason: String) : ReceiverBackend {
    override fun snapshot() = RadioState(
        backendName = "Unavailable",
        statusMessage = reason,
    )

    override fun setRunning(running: Boolean) = Unit
    override fun tune(frequencyMHz: Double) = Unit
    override fun setModulation(modulation: RadioModulation) = Unit
    override fun setAudioBandwidth(bandwidthKHz: Double) = Unit
    override fun setRfBandwidth(bandwidthKHz: Double) = Unit
    override fun setFrequencyDeviation(deviationKHz: Double) = Unit
    override fun setVolume(volume: Int) = Unit
    override fun setEmergencyWatchEnabled(enabled: Boolean) = false
    override fun probeEmergencyChannel(resumePrevious: Boolean) = false
    override fun autoAudioBandwidth(): Double? = null
    override fun spectrum() = null
    override fun fineTune(): Double? = null
    override fun scanFullBand(startMHz: Double, endMHz: Double): BandSpectrumSnapshot? = null
    override fun close() = Unit
}