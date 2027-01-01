package org.example.radio.dab

data class DabService(
    val id: String,
    val label: String,
    val nowPlaying: String? = null,
)
