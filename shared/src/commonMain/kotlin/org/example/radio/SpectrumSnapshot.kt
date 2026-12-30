package org.example.radio

data class SpectrumSnapshot(
    val centerFrequencyMHz: Double,
    val powerDb: List<Float>,
)
