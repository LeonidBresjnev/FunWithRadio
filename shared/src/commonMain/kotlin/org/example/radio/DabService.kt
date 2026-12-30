package org.example.radio

data class DabService(
    val id: String,
    val label: String,
    val nowPlaying: String? = null,
)

