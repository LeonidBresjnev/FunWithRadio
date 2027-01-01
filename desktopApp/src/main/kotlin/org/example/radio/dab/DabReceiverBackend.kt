package org.example.radio.dab

internal interface DabReceiverBackend {
    fun discoverServices(channelId: String): DabEnsemble
    fun refreshEnsemble(): DabEnsemble?
    fun playService(service: DabService)
    fun setVolume(volume: Int) {}
    fun stop()
    fun close() = stop()
}
