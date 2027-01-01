package org.example.radio.marine

import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import ovh.plrapps.mapcompose.core.TileStreamProvider

private val tileCacheRoot: File by lazy {
    File(System.getProperty("java.io.tmpdir"), "radio-mapcompose-tiles").apply { mkdirs() }
}

private fun buildCachedHttpTileProvider(
    cacheName: String,
    urlForTile: (z: Int, x: Int, y: Int) -> String,
): TileStreamProvider = TileStreamProvider { row, col, zoomLvl ->
    val maxTile = (1 shl zoomLvl.coerceIn(0, 18)) - 1
    if (zoomLvl < 0 || col < 0 || row < 0 || col > maxTile || row > maxTile) {
        return@TileStreamProvider null
    }
    withContext(Dispatchers.IO) {
        val cacheFile = File(tileCacheRoot, "$cacheName/$zoomLvl/$col/$row.png")
        try {
            if (cacheFile.isFile && cacheFile.length() > 0L) {
                val cachedBytes = cacheFile.readBytes()
                if (cachedBytes.isNotEmpty()) {
                    return@withContext bytesToRawSource(cachedBytes)
                }
            }
            val url = urlForTile(zoomLvl, col, row)
            val connection = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", "RadioAISReceiver/1.0 (Desktop Compose Multiplatform)")
            }
            try {
                if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                    val bytes = connection.inputStream.use { it.readBytes() }
                    if (bytes.isNotEmpty()) {
                        runCatching {
                            cacheFile.parentFile?.mkdirs()
                            cacheFile.writeBytes(bytes)
                        }
                        return@withContext bytesToRawSource(bytes)
                    }
                }
                null
            } finally {
                connection.disconnect()
            }
        } catch (_: Throwable) {
            null
        }
    }
}

private fun bytesToRawSource(bytes: ByteArray): RawSource {
    return Buffer().apply { write(bytes) }
}

internal actual fun createOpenStreetMapTileProvider(): TileStreamProvider =
    buildCachedHttpTileProvider("osm") { z, x, y ->
        "https://tile.openstreetmap.org/$z/$x/$y.png"
    }

internal actual fun createOpenSeaMapTileProvider(): TileStreamProvider =
    buildCachedHttpTileProvider("openseamap") { z, x, y ->
        "https://tiles.openseamap.org/seamark/$z/$x/$y.png"
    }
