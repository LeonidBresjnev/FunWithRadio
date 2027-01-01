package org.example.radio

internal interface ReceiverBackend {
    fun snapshot(): RadioState
    fun spectrum(): SpectrumSnapshot?
    fun setRunning(running: Boolean)
    fun tune(frequencyMHz: Double)
    fun setModulation(modulation: RadioModulation)
    fun setVolume(volume: Int)
    fun setTunerGain(gainDb: Double) = Unit
    fun setDirectSamplingMode(mode: Int) = Unit
    fun setEmergencyWatchEnabled(enabled: Boolean): Boolean
    fun probeEmergencyChannel(resumePrevious: Boolean): Boolean = false
    fun setAudioBandwidth(bandwidthKHz: Double)
    fun setAudioFilterBypassed(bypassed: Boolean) = Unit
    fun setAisDualChannelSplit(enabled: Boolean) = Unit
    fun setRfBandwidth(bandwidthKHz: Double)
    fun setFrequencyDeviation(deviationKHz: Double)
    fun autoAudioBandwidth(): Double?
    fun fineTune(): Double?
    fun scanFullBand(startMHz: Double = 20.0, endMHz: Double = 240.0): BandSpectrumSnapshot?
    fun prepareFullBandScan(): Long = 0L
    fun scanFullBand(scanToken: Long, startMHz: Double = 20.0, endMHz: Double = 240.0): BandSpectrumSnapshot? = scanFullBand(startMHz, endMHz)
    fun cancelFullBandScan() = Unit
    fun fullBandScanProgress(): Int? = null
    fun close()
}