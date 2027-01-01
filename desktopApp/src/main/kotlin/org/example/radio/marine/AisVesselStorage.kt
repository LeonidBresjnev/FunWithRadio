package org.example.radio.marine

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal interface AisVesselStore {
    fun load(): Map<Long, AisVessel>
    fun save(vessels: Map<Long, AisVessel>)
}

internal object NoOpAisVesselStore : AisVesselStore {
    override fun load(): Map<Long, AisVessel> = emptyMap()
    override fun save(vessels: Map<Long, AisVessel>) = Unit
}

internal class JsonAisVesselStore(
    val file: File = defaultStoreFile(),
) : AisVesselStore {
    private val json = Json { prettyPrint = true }

    override fun load(): Map<Long, AisVessel> {
        if (!file.isFile || !file.canRead()) return emptyMap()
        return runCatching {
            val content = file.readText(StandardCharsets.UTF_8)
            if (content.isBlank()) return emptyMap()
            val array = json.parseToJsonElement(content).jsonArray
            buildMap {
                for (element in array) {
                    val vessel = decodeVessel(element.jsonObject) ?: continue
                    put(vessel.mmsi, vessel)
                }
            }
        }.getOrElse { emptyMap() }
    }

    override fun save(vessels: Map<Long, AisVessel>) {
        runCatching {
            file.parentFile?.mkdirs()
            val array = buildJsonArray {
                vessels.values.sortedBy { it.mmsi }.forEach { vessel ->
                    add(encodeVessel(vessel))
                }
            }
            val encoded = json.encodeToString(JsonArray.serializer(), array)
            val tmpFile = File(file.parentFile, "${file.name}.tmp")
            tmpFile.writeText(encoded, StandardCharsets.UTF_8)
            Files.move(
                tmpFile.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun encodeVessel(v: AisVessel): JsonObject = buildJsonObject {
        put("mmsi", v.mmsi)
        put("latitude", v.latitude)
        put("longitude", v.longitude)
        put("speedKnots", v.speedKnots)
        put("courseDegrees", v.courseDegrees)
        put("msgType", v.msgType)
        v.vesselName?.let { put("vesselName", it) }
        v.callSign?.let { put("callSign", it) }
        put("shipType", v.shipType)
        v.destination?.let { put("destination", it) }
        put("imoNumber", v.imoNumber)
        v.dimensionString?.let { put("dimensionString", it) }
        put("epfdFixType", v.epfdFixType)
        v.etaString?.let { put("etaString", it) }
        put("draughtMeters", v.draughtMeters)
        put("dte", v.dte)
        put("aisVersion", v.aisVersion)
        v.channel?.let { put("channel", it) }
        v.navStatus?.let { put("navStatus", it) }
        put(
            "track",
            buildJsonArray {
                v.track.forEach { pt ->
                    add(
                        buildJsonObject {
                            put("lat", pt.lat)
                            put("lon", pt.lon)
                        },
                    )
                }
            },
        )
    }

    private fun decodeVessel(obj: JsonObject): AisVessel? {
        val mmsi = obj["mmsi"]?.jsonPrimitive?.longOrNull ?: return null
        val lat = obj["latitude"]?.jsonPrimitive?.doubleOrNull ?: 0.0
        val lon = obj["longitude"]?.jsonPrimitive?.doubleOrNull ?: 0.0
        val rawTrack = obj["track"]?.jsonArray?.mapNotNull { elem ->
            val ptObj = elem as? JsonObject ?: return@mapNotNull null
            val pLat = ptObj["lat"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val pLon = ptObj["lon"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            GeoPoint(pLat, pLon)
        }.orEmpty()
        val track = if (rawTrack.isNotEmpty()) {
            rawTrack
        } else if (lat != 0.0 || lon != 0.0) {
            listOf(GeoPoint(lat, lon))
        } else {
            emptyList()
        }

        return AisVessel(
            mmsi = mmsi,
            latitude = lat,
            longitude = lon,
            speedKnots = obj["speedKnots"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            courseDegrees = obj["courseDegrees"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            msgType = obj["msgType"]?.jsonPrimitive?.intOrNull ?: 1,
            vesselName = obj.stringOrNull("vesselName"),
            callSign = obj.stringOrNull("callSign"),
            shipType = obj["shipType"]?.jsonPrimitive?.intOrNull ?: 0,
            destination = obj.stringOrNull("destination"),
            imoNumber = obj["imoNumber"]?.jsonPrimitive?.longOrNull ?: 0L,
            dimensionString = obj.stringOrNull("dimensionString"),
            epfdFixType = obj["epfdFixType"]?.jsonPrimitive?.intOrNull ?: 0,
            etaString = obj.stringOrNull("etaString"),
            draughtMeters = obj["draughtMeters"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            dte = obj["dte"]?.jsonPrimitive?.intOrNull ?: 0,
            aisVersion = obj["aisVersion"]?.jsonPrimitive?.intOrNull ?: 0,
            channel = obj.stringOrNull("channel"),
            navStatus = obj["navStatus"]?.jsonPrimitive?.intOrNull?.takeIf { it in 0..15 },
            track = track,
        )
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        return primitive.content.takeIf { it.isNotBlank() }
    }

    companion object {
        fun defaultStoreFile(): File =
            File(System.getProperty("user.home"), ".radio-receiver/ais_vessels.json")
    }
}
