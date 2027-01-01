package org.example.radio.marine

import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.sin
import ovh.plrapps.mapcompose.core.TileStreamProvider

internal const val MAPCOMPOSE_LEVEL_COUNT = 19 // OSM zoom levels 0..18
internal const val MAPCOMPOSE_TILE_SIZE = 256
internal const val MAPCOMPOSE_FULL_SIZE = MAPCOMPOSE_TILE_SIZE shl (MAPCOMPOSE_LEVEL_COUNT - 1) // 67,108,864 px

internal fun lonToNormalizedX(lonDeg: Double): Double =
    ((lonDeg.coerceIn(-180.0, 180.0) + 180.0) / 360.0).coerceIn(0.0, 1.0)

internal fun latToNormalizedY(latDeg: Double): Double {
    val clamped = latDeg.coerceIn(-85.05112878, 85.05112878)
    val sinLat = sin(clamped * PI / 180.0)
    return (0.5 - ln((1.0 + sinLat) / (1.0 - sinLat)) / (4.0 * PI)).coerceIn(0.0, 1.0)
}

internal fun osmZoomToScale(zoom: Int): Double {
    val z = zoom.coerceIn(0, MAPCOMPOSE_LEVEL_COUNT - 1)
    return 1.0 / (1 shl (MAPCOMPOSE_LEVEL_COUNT - 1 - z)).toDouble()
}

internal expect fun createOpenStreetMapTileProvider(): TileStreamProvider

internal expect fun createOpenSeaMapTileProvider(): TileStreamProvider
