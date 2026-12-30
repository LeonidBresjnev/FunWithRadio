package org.example.radio

data class FrequencyServiceBand(
    val startMHz: Double,
    val endMHz: Double,
    val service: String,
    val defaultModulation: RadioModulation,
    val details: String,
    val colorArgb: Long,
    val defaultAudioBandwidthKHz: Double = 15.0,
    val defaultRfBandwidthKHz: Double = 200.0,
    val defaultFrequencyDeviationKHz: Double = 75.0,
)
