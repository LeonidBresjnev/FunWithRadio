package org.example.radio.marine

import androidx.compose.ui.graphics.toComposeImageBitmap
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image

internal actual fun loadGoogleMapsApiKey(): String? {
    val searchDirs = buildList {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(4) {
            val current = dir ?: return@repeat
            add(current)
            dir = current.parentFile
        }
    }
    for (dir in searchDirs) {
        val candidate = File(dir, "secret")
        if (candidate.isFile && candidate.canRead()) {
            val key = runCatching { parseApiKeyFromSecretContent(candidate.readText(StandardCharsets.UTF_8)) }.getOrNull()
            if (!key.isNullOrBlank()) return key
        }
    }
    return null
}

internal actual suspend fun fetchGoogleStaticMap(
    apiKey: String,
    camera: GoogleMapCamera,
    widthPx: Int,
    heightPx: Int,
    mapType: String,
): StaticMapResult = withContext(Dispatchers.IO) {
    val safeMapType = when (mapType.lowercase(Locale.US)) {
        "satellite", "hybrid", "terrain", "roadmap" -> mapType.lowercase(Locale.US)
        else -> "roadmap"
    }
    val encodedKey = URLEncoder.encode(apiKey, StandardCharsets.UTF_8.name())
    val centerParam = String.format(Locale.US, "%.6f,%.6f", camera.centerLat, camera.centerLon)
    val urlStr = "https://maps.googleapis.com/maps/api/staticmap" +
        "?center=$centerParam" +
        "&zoom=${camera.zoom.coerceIn(1, 20)}" +
        "&size=${widthPx.coerceIn(100, 640)}x${heightPx.coerceIn(100, 640)}" +
        "&scale=2" +
        "&maptype=$safeMapType" +
        "&format=png" +
        "&key=$encodedKey"

    var connection: HttpURLConnection? = null
    try {
        connection = (URI(urlStr).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", "RadioAISReceiver/1.0")
        }
        val status = connection.responseCode
        if (status == HttpURLConnection.HTTP_OK) {
            val bytes = connection.inputStream.use { it.readBytes() }
            if (bytes.isEmpty()) {
                StaticMapResult(errorMessage = "Google Maps returned an empty image.")
            } else {
                val bitmap = Image.makeFromEncoded(bytes).toComposeImageBitmap()
                StaticMapResult(image = bitmap)
            }
        } else {
            val rawError = runCatching {
                connection.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
            }.getOrNull().orEmpty().replace(apiKey, "***").trim()
            val hint = if (status == 403) {
                " Ensure 'Maps Static API' is enabled and billing is active on your Google Cloud project."
            } else {
                ""
            }
            val detail = if (rawError.isNotBlank()) " — ${rawError.take(220)}" else ""
            StaticMapResult(errorMessage = "Google Maps Static API error (HTTP $status)$detail.$hint")
        }
    } catch (ex: Exception) {
        val cleanMessage = (ex.message ?: ex.javaClass.simpleName).replace(apiKey, "***")
        StaticMapResult(errorMessage = "Could not load Google Map: $cleanMessage")
    } finally {
        connection?.disconnect()
    }
}
