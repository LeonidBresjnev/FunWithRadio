package org.example.radio.marine

import androidx.compose.ui.graphics.ImageBitmap
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sinh

internal const val GOOGLE_STATIC_MAP_WIDTH_PX = 640
internal const val GOOGLE_STATIC_MAP_HEIGHT_PX = 400
internal const val DEFAULT_MAP_CENTER_LAT = 55.68
internal const val DEFAULT_MAP_CENTER_LON = 12.65

internal data class StaticMapResult(
    val image: ImageBitmap? = null,
    val errorMessage: String? = null,
)

internal data class GoogleMapCamera(
    val centerLat: Double,
    val centerLon: Double,
    val zoom: Int,
)

internal fun parseApiKeyFromSecretContent(content: String): String? {
    for (rawLine in content.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val eqIdx = line.indexOf('=')
        val candidate = if (eqIdx >= 0) line.substring(eqIdx + 1).trim() else line
        val unquoted = candidate.removeSurrounding("\"").removeSurrounding("'").trim()
        if (unquoted.isNotBlank()) return unquoted
    }
    return null
}

// Standard Google Maps Web Mercator (EPSG:3857) projection in logical pixels (256 * 2^zoom world)
internal fun mercatorX(lonDeg: Double, zoom: Int): Double {
    val worldSize = 256.0 * (1 shl zoom.coerceIn(0, 20))
    return ((lonDeg + 180.0) / 360.0) * worldSize
}

internal fun mercatorY(latDeg: Double, zoom: Int): Double {
    val clamped = latDeg.coerceIn(-85.05112878, 85.05112878)
    val sinLat = sin(clamped * PI / 180.0)
    val worldSize = 256.0 * (1 shl zoom.coerceIn(0, 20))
    return (0.5 - ln((1.0 + sinLat) / (1.0 - sinLat)) / (4.0 * PI)) * worldSize
}

internal fun worldToLatLon(worldX: Double, worldY: Double, zoom: Int): GeoPoint {
    val worldSize = 256.0 * (1 shl zoom.coerceIn(0, 20))
    val lon = ((worldX / worldSize) * 360.0 - 180.0).coerceIn(-180.0, 180.0)
    val n = PI - 2.0 * PI * (worldY / worldSize)
    val lat = (atan(sinh(n)) * 180.0 / PI).coerceIn(-85.05112878, 85.05112878)
    return GeoPoint(lat = lat, lon = lon)
}

internal fun projectToNormalizedMapCoords(
    lat: Double,
    lon: Double,
    camera: GoogleMapCamera,
    mapWidthPx: Double = GOOGLE_STATIC_MAP_WIDTH_PX.toDouble(),
    mapHeightPx: Double = GOOGLE_STATIC_MAP_HEIGHT_PX.toDouble(),
): Pair<Double, Double> {
    val cx = mercatorX(camera.centerLon, camera.zoom)
    val cy = mercatorY(camera.centerLat, camera.zoom)
    val vx = mercatorX(lon, camera.zoom)
    val vy = mercatorY(lat, camera.zoom)
    val u = 0.5 + (vx - cx) / mapWidthPx
    val v = 0.5 + (vy - cy) / mapHeightPx
    return u to v
}

internal fun computeAutoFitCamera(
    vessels: List<AisVessel>,
    fallbackLat: Double = DEFAULT_MAP_CENTER_LAT,
    fallbackLon: Double = DEFAULT_MAP_CENTER_LON,
    mapWidthPx: Double = GOOGLE_STATIC_MAP_WIDTH_PX.toDouble(),
    mapHeightPx: Double = GOOGLE_STATIC_MAP_HEIGHT_PX.toDouble(),
): GoogleMapCamera {
    val positioned = vessels.filter { it.latitude != 0.0 || it.longitude != 0.0 }
    if (positioned.isEmpty()) {
        return GoogleMapCamera(fallbackLat, fallbackLon, zoom = 11)
    }
    if (positioned.size == 1) {
        return GoogleMapCamera(positioned[0].latitude, positioned[0].longitude, zoom = 12)
    }
    val minLat = positioned.minOf { it.latitude }
    val maxLat = positioned.maxOf { it.latitude }
    val minLon = positioned.minOf { it.longitude }
    val maxLon = positioned.maxOf { it.longitude }
    val centerLat = (minLat + maxLat) / 2.0
    val centerLon = (minLon + maxLon) / 2.0

    for (zoom in 15 downTo 4) {
        val spanX = kotlin.math.abs(mercatorX(maxLon, zoom) - mercatorX(minLon, zoom))
        val spanY = kotlin.math.abs(mercatorY(minLat, zoom) - mercatorY(maxLat, zoom))
        if (spanX <= mapWidthPx * 0.78 && spanY <= mapHeightPx * 0.78) {
            return GoogleMapCamera(centerLat, centerLon, zoom)
        }
    }
    return GoogleMapCamera(centerLat, centerLon, zoom = 4)
}

internal expect fun loadGoogleMapsApiKey(): String?

internal expect suspend fun fetchGoogleStaticMap(
    apiKey: String,
    camera: GoogleMapCamera,
    widthPx: Int = GOOGLE_STATIC_MAP_WIDTH_PX,
    heightPx: Int = GOOGLE_STATIC_MAP_HEIGHT_PX,
    mapType: String = "roadmap",
): StaticMapResult
