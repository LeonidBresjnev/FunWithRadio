package org.example.radio

internal interface ReceiverBackend {
    fun snapshot(): RadioState
    fun spectrum(): SpectrumSnapshot?
    fun setRunning(running: Boolean)
    fun tune(frequencyMHz: Double)
    fun setModulation(modulation: RadioModulation)
    fun setVolume(volume: Int)
    fun setEmergencyWatchEnabled(enabled: Boolean): Boolean
    fun probeEmergencyChannel(resumePrevious: Boolean): Boolean = false
    fun setAudioBandwidth(bandwidthKHz: Double)
    fun setRfBandwidth(bandwidthKHz: Double)
    fun setFrequencyDeviation(deviationKHz: Double)
    fun autoAudioBandwidth(): Double?
    fun fineTune(): Double?
    fun scanFullBand(): BandSpectrumSnapshot?
    fun prepareFullBandScan(): Long = 0L
    fun scanFullBand(scanToken: Long): BandSpectrumSnapshot? = scanFullBand()
    fun cancelFullBandScan() = Unit
    fun fullBandScanProgress(): Int? = null
    fun close()
}