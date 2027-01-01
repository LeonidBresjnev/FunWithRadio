package org.example.radio.marine

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoogleMapsPlatformTest {

    @Test
    fun parseApiKeySupportsRawKeyAndKeyValueFormats() {
        assertEquals("TEST_KEY_123", parseApiKeyFromSecretContent("  TEST_KEY_123 \n"))
        assertEquals("TEST_KEY_456", parseApiKeyFromSecretContent("# comment\nGOOGLE_MAPS_API_KEY=\"TEST_KEY_456\"\n"))
        assertNull(parseApiKeyFromSecretContent("# only comment\n   \n"))
    }

    @Test
    fun webMercatorProjectionRoundTripsAccurately() {
        val lat = 55.6761
        val lon = 12.5683
        val zoom = 12
        val wx = mercatorX(lon, zoom)
        val wy = mercatorY(lat, zoom)
        val back = worldToLatLon(wx, wy, zoom)
        assertTrue(abs(back.lat - lat) < 1e-6, "Expected lat $lat, got ${back.lat}")
        assertTrue(abs(back.lon - lon) < 1e-6, "Expected lon $lon, got ${back.lon}")

        val camera = GoogleMapCamera(lat, lon, zoom)
        val (u, v) = projectToNormalizedMapCoords(lat, lon, camera)
        assertTrue(abs(u - 0.5) < 1e-9)
        assertTrue(abs(v - 0.5) < 1e-9)
    }

    @Test
    fun autoFitCameraFitsMultipleVesselsInsideViewport() {
        val v1 = AisVessel(mmsi = 219000001L, latitude = 55.62, longitude = 12.55)
        val v2 = AisVessel(mmsi = 219000002L, latitude = 55.76, longitude = 12.80)
        val camera = computeAutoFitCamera(listOf(v1, v2))
        assertTrue(camera.zoom in 4..15)
        val (u1, v1y) = projectToNormalizedMapCoords(v1.latitude, v1.longitude, camera)
        val (u2, v2y) = projectToNormalizedMapCoords(v2.latitude, v2.longitude, camera)
        assertTrue(u1 in 0.05..0.95 && v1y in 0.05..0.95)
        assertTrue(u2 in 0.05..0.95 && v2y in 0.05..0.95)
    }
}
