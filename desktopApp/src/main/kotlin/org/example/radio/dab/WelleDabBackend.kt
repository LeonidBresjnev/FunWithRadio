package org.example.radio.dab

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.example.radio.MAX_RADIO_VOLUME

internal class WelleDabBackend : DabReceiverBackend {
    private var handle = try {
        nativeDabCreate()
    } catch (failure: LinkageError) {
        0L
    } catch (failure: SecurityException) {
        0L
    }
    private val unavailableReason = if (handle == 0L) "Embedded welle.io decoder is unavailable" else null
    private var discoveredServices: List<DabService> = emptyList()

    @Synchronized
    override fun discoverServices(channelId: String): DabEnsemble {
        ensureOpen()
        val channel = DAB_BAND_III_CHANNELS.firstOrNull { it.id == channelId }
            ?: throw IllegalArgumentException("Unknown DAB Band III channel $channelId")
        return parseEnsemble(nativeDabDiscover(handle, channelId, (channel.centerFrequencyMHz * 1_000_000.0).toInt()))
            .also { discoveredServices = it.services }
    }

    @Synchronized
    override fun refreshEnsemble(): DabEnsemble? {
        if (handle == 0L) return null
        return parseEnsemble(nativeDabSnapshot(handle)).also { discoveredServices = it.services }
    }

    @Synchronized
    override fun playService(service: DabService) {
        require(service in discoveredServices) { "DAB service is no longer available" }
        ensureOpen()
        nativeDabPlayService(handle, service.id)
    }

    @Synchronized
    override fun setVolume(volume: Int) {
        if (handle != 0L) nativeDabSetVolume(handle, volume.coerceIn(0, MAX_RADIO_VOLUME))
    }

    @Synchronized
    override fun stop() {
        discoveredServices = emptyList()
        if (handle != 0L) {
            nativeDabStop(handle)
        }
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            nativeDabDestroy(handle)
            handle = 0L
        }
        discoveredServices = emptyList()
    }

    private fun ensureOpen() {
        check(handle != 0L) { unavailableReason ?: "Embedded welle.io decoder is closed" }
    }

    companion object {
        internal fun parseEnsemble(json: String): DabEnsemble {
            val root = Json.parseToJsonElement(json).jsonObject
            val label = root["ensemble"]?.takeUnless { it is JsonNull }
                ?.jsonPrimitive?.content?.takeIf(String::isNotBlank)
            val status = root["status"]?.takeUnless { it is JsonNull }
                ?.jsonPrimitive?.content?.takeIf(String::isNotBlank)
            val services = root["services"]?.jsonArray ?: return DabEnsemble(label, emptyList(), status)
            return DabEnsemble(label, services.mapNotNull { item ->
                val service = item.jsonObject
                val id = service["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val label = service["label"]?.jsonPrimitive?.content?.takeIf(String::isNotBlank)
                    ?: return@mapNotNull null
                val nowPlaying = service["nowPlaying"]?.takeUnless { it is JsonNull }
                    ?.jsonPrimitive?.content?.takeIf(String::isNotBlank)
                if (id.matches(Regex("[A-Fa-f0-9]{1,8}"))) DabService(id.uppercase(), label, nowPlaying) else null
            }.distinctBy(DabService::id), status)
        }
    }

    private external fun nativeDabCreate(): Long
    private external fun nativeDabDestroy(handle: Long)
    private external fun nativeDabDiscover(handle: Long, channelId: String, frequencyHz: Int): String
    private external fun nativeDabSnapshot(handle: Long): String
    private external fun nativeDabPlayService(handle: Long, serviceId: String)
    private external fun nativeDabSetVolume(handle: Long, volume: Int)
    private external fun nativeDabStop(handle: Long)
}
