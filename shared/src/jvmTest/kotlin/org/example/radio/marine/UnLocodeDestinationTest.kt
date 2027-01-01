package org.example.radio.marine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class UnLocodeDestinationTest {

    @Test
    fun longearthDestinationResolvesLvlpxToLatvia() = runBlocking {
        val repo = AisDestinationResolver.ensureLoaded()
        assertTrue(repo.portMap.size > 10_000, "Expected UN/LOCODE ports to be loaded, got ${repo.portMap.size}")

        val message =
            "[AIS TYPE 5 STATIC] MMSI: 244637000 | Ver: 2 | IMO: 9988114 | Name: LONGEARTH | Call: PGXN | Type: 70 | Dim: 20x110x10x6m | EPFD: 1 | ETA: 01-02 16:00 | Draught: 4.0m | Dest: LVLPX | DTE: 0 | Msg Type 5 | Ch: AIS 2 (162.025 MHz)"

        val vessel = parseAisVessel(message)
        assertNotNull(vessel)
        assertEquals(244637000L, vessel.mmsi)
        assertEquals("LONGEARTH", vessel.vesselName)
        assertEquals("PGXN", vessel.callSign)
        assertEquals(9988114L, vessel.imoNumber)
        assertEquals(70, vessel.shipType)
        assertEquals(4.0, vessel.draughtMeters, 0.001)
        assertEquals("AIS 2 (162.025 MHz)", vessel.channel)
        assertEquals("Latvia - Liepaja", vessel.destination)
        assertTrue(vessel.destination!!.contains("Latvia", ignoreCase = true))
    }

    @Test
    fun unLocodeResolverHandlesSpacedCodesAndFallsBackToRawText() = runBlocking {
        AisDestinationResolver.ensureLoaded()

        assertEquals("Latvia - Liepaja", AisDestinationResolver.resolveDestination("LV LPX"))
        assertEquals("Latvia - Liepaja", AisDestinationResolver.resolveDestination("LV-LPX"))
        assertEquals("Denmark - København", AisDestinationResolver.resolveDestination("DKCPH"))
        assertEquals("ROTTERDAM", AisDestinationResolver.resolveDestination("ROTTERDAM"))
        assertEquals("COPENHAGEN", AisDestinationResolver.resolveDestination("COPENHAGEN"))
        assertEquals("ZZ999", AisDestinationResolver.resolveDestination("ZZ999"))
        // Idempotent when called again on an already-resolved destination
        assertEquals("Latvia - Liepaja", AisDestinationResolver.resolveDestination("Latvia - Liepaja"))
    }
}
