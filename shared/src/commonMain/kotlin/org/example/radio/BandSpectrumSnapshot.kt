package org.example.radio


data class BandSpectrumSnapshot(
    val powerDb: List<Float>,
    val startFrequencyMHz: Double = 20.0,
    val endFrequencyMHz: Double = 240.0,
)

