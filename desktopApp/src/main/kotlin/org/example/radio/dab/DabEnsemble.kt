package org.example.radio.dab

internal data class DabEnsemble(
    val label: String?,
    val services: List<DabService>,
    val status: String? = null,
)
