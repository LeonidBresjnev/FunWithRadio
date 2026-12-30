package org.example.radio

data class FrequencyServiceBand(
    val startMHz: Double,
    val endMHz: Double,
    val service: String,
    val defaultModulation: RadioModulation,
    val details: String,
    val colorArgb: Long,
    val defaultAudioBandwidthKHz: Double = 15.0,
)
