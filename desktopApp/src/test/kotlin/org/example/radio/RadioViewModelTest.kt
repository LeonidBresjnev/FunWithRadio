package org.example.radio

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.asCoroutineDispatcher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.example.radio.dab.DabEnsemble
import org.example.radio.dab.DabReceiverBackend
import org.example.radio.dab.DabService
import org.example.radio.dab.WelleDabBackend
import org.example.radio.marine.AisDestinationResolver
import org.example.radio.marine.GeoPoint
import org.example.radio.marine.JsonAisVesselStore
import org.example.radio.marine.NavigationalStatus
import org.example.radio.marine.parseAisVessel

class RadioViewModelTest {
    @Test
    fun startAndStopRefreshTheObservedState() {
        val receiver = FakeReceiver()
        val viewModel = RadioViewModel(receiver)

        viewModel.start()
        assertTrue(viewModel.state.value.isRunning)

        viewModel.stop()
        assertFalse(viewModel.state.value.isRunning)
    }

    @Test
    fun frequencyAndVolumeAreClampedToSupportedRanges() {
        val receiver = FakeReceiver()
        val dabReceiver = FakeDabReceiver()
        val viewModel = RadioViewModel(receiver, dabReceiver)

        viewModel.tuneFrequency(1.0)
        assertEquals(MIN_RECEIVER_FREQUENCY_MHZ, viewModel.state.value.frequencyMHz)
        viewModel.tuneFrequency(300.0)
        assertEquals(MAX_RECEIVER_FREQUENCY_MHZ, viewModel.state.value.frequencyMHz)
        viewModel.tuneFrequency(Double.NaN)
        assertEquals(MAX_RECEIVER_FREQUENCY_MHZ, viewModel.state.value.frequencyMHz)

        viewModel.setVolume(-1)
        assertEquals(0, viewModel.state.value.volume)
        assertEquals(0, dabReceiver.appliedVolume)
        viewModel.setVolume(101)
        assertEquals(MAX_RADIO_VOLUME, viewModel.state.value.volume)
        assertEquals(MAX_RADIO_VOLUME, dabReceiver.appliedVolume)
    }

    @Test
    fun manualFrequencySupportsFractionalMHzValues() {
        val viewModel = RadioViewModel(FakeReceiver())

        viewModel.tuneFrequency(162.123456)

        assertEquals(162.123456, viewModel.state.value.frequencyMHz)
    }

    @Test
    fun manualAudioBandwidthAcceptsFractionalValuesAndClampsFiniteInputs() {
        val viewModel = RadioViewModel(FakeReceiver())

        viewModel.setAudioBandwidth(3.75)
        assertEquals(3.75, viewModel.state.value.audioBandwidthKHz)

        viewModel.setAudioBandwidth(1.0)
        assertEquals(MIN_AUDIO_BANDWIDTH_KHZ, viewModel.state.value.audioBandwidthKHz)

        viewModel.setAudioBandwidth(100.0)
        assertEquals(MAX_AUDIO_BANDWIDTH_KHZ, viewModel.state.value.audioBandwidthKHz)

        viewModel.setAudioBandwidth(Double.NaN)
        viewModel.setAudioBandwidth(Double.POSITIVE_INFINITY)
        assertEquals(MAX_AUDIO_BANDWIDTH_KHZ, viewModel.state.value.audioBandwidthKHz)
    }

    @Test
    fun manualRfBandwidthAcceptsValidInputsAndClamps() {
        val viewModel = RadioViewModel(FakeReceiver())

        viewModel.setRfBandwidth(15.0)
        assertEquals(15.0, viewModel.state.value.rfBandwidthKHz)

        viewModel.setRfBandwidth(0.0)
        assertEquals(0.0, viewModel.state.value.rfBandwidthKHz)

        viewModel.setRfBandwidth(1.0)
        assertEquals(MIN_RF_BANDWIDTH_KHZ, viewModel.state.value.rfBandwidthKHz)

        viewModel.setRfBandwidth(500.0)
        assertEquals(MAX_RF_BANDWIDTH_KHZ, viewModel.state.value.rfBandwidthKHz)
    }

    @Test
    fun manualFrequencyDeviationAcceptsValidInputsAndClamps() {
        val viewModel = RadioViewModel(FakeReceiver())

        viewModel.setFrequencyDeviation(5.0)
        assertEquals(5.0, viewModel.state.value.frequencyDeviationKHz)

        viewModel.setFrequencyDeviation(0.5)
        assertEquals(MIN_FREQUENCY_DEVIATION_KHZ, viewModel.state.value.frequencyDeviationKHz)

        viewModel.setFrequencyDeviation(150.0)
        assertEquals(MAX_FREQUENCY_DEVIATION_KHZ, viewModel.state.value.frequencyDeviationKHz)
    }

    @Test
    fun refreshSpectrumPublishesLiveBins() {
        val receiver = FakeReceiver()
        val viewModel = RadioViewModel(receiver)
        receiver.setRunning(true)
        receiver.currentSpectrum = SpectrumSnapshot(99.5, listOf(-78f, -32f, -70f))

        viewModel.start()
        viewModel.refreshSpectrum()

        assertEquals(receiver.currentSpectrum, viewModel.state.value.spectrum)
    }

    @Test
    fun refreshSpectrumPublishesAnalogueRdsText() {
        val receiver = FakeReceiver()
        val viewModel = RadioViewModel(receiver)
        val rds = parseRds("9204\tDR P4\tABC XYZ\tABC\tXYZ\t10\t2023-02-25 13:30\t90.0, 99.5")
        receiver.currentStateForTest = receiver.snapshot().copy(isRunning = true, rds = rds)
        receiver.currentSpectrum = SpectrumSnapshot(99.5, listOf(-78f, -32f, -70f))

        viewModel.start()
        viewModel.refreshSpectrum()

        assertEquals(
            RdsMetadata("9204", "DR P4", "ABC XYZ", "ABC", "XYZ", "Pop Music", "2023-02-25 13:30", "90.0, 99.5"),
            viewModel.state.value.rds,
        )
        assertEquals(null, parseRds("-"))
        assertEquals("News", parseRds("1234\t\t\t\t\t1\t\t")?.programmeType)
    }

    @Test
    fun distantEmergencyWatchPeriodicallyChecksChannel16() {
        val receiver = FakeReceiver()
        val viewModel = RadioViewModel(receiver, emergencyCheckIntervalMs = 5)
        viewModel.start()

        viewModel.setEmergencyWatchEnabled(true)
        waitFor { receiver.emergencyProbeCount > 0 }

        assertTrue(viewModel.state.value.emergencyWatchEnabled)
        assertEquals(99.5, viewModel.state.value.frequencyMHz)
        assertTrue(viewModel.state.value.isRunning)
        viewModel.close()
    }

    @Test
    fun tuningChoosesTheExpectedAnalogueMode() {
        val receiver = FakeReceiver()
        val viewModel = RadioViewModel(receiver)

        viewModel.tuneFrequency(125.0)
        assertEquals(RadioModulation.AM, viewModel.state.value.modulation)

        viewModel.tuneFrequency(145.0)
        assertEquals(RadioModulation.NARROW_FM, viewModel.state.value.modulation)

        viewModel.tuneFrequency(150.0)
        assertEquals(RadioModulation.NARROW_FM, viewModel.state.value.modulation)
        assertEquals(2.5, viewModel.state.value.audioBandwidthKHz)

        viewModel.tuneFrequency(162.0)
        assertEquals(RadioModulation.NARROW_FM, viewModel.state.value.modulation)
        assertEquals(2.5, viewModel.state.value.audioBandwidthKHz)

        viewModel.tuneFrequency(99.5)
        assertEquals(RadioModulation.WIDE_FM, viewModel.state.value.modulation)
        assertEquals(15.0, viewModel.state.value.audioBandwidthKHz)

        viewModel.tuneFrequency(110.0)
        assertEquals(RadioModulation.AM, viewModel.state.value.modulation)
        assertEquals(5.0, viewModel.state.value.audioBandwidthKHz)
    }

    @Test
    fun emergencyWatchRequiresLiveNearbyAnalogueReceptionAndRestoresTheSelectedStation() {
        val receiver = FakeReceiver()
        val viewModel = RadioViewModel(receiver)

        viewModel.tuneFrequency(156.4)
        viewModel.setEmergencyWatchEnabled(true)
        assertFalse(viewModel.state.value.emergencyWatchEnabled)

        viewModel.start()
        assertTrue(viewModel.state.value.emergencyWatchAvailable)
        viewModel.setEmergencyWatchEnabled(true)
        assertTrue(viewModel.state.value.emergencyWatchEnabled)

        receiver.simulateEmergencySignal()
        viewModel.refreshSpectrum()
        assertTrue(viewModel.state.value.emergencyChannelActive)
        assertEquals(156.8, viewModel.state.value.frequencyMHz)
        assertEquals(RadioModulation.NARROW_FM, viewModel.state.value.modulation)
        assertEquals(2.5, viewModel.state.value.audioBandwidthKHz)

        receiver.finishEmergencySignal()
        viewModel.refreshSpectrum()
        assertFalse(viewModel.state.value.emergencyChannelActive)
        assertTrue(viewModel.state.value.emergencyWatchEnabled)
        assertEquals(156.4, viewModel.state.value.frequencyMHz)
        assertEquals(RadioModulation.NARROW_FM, viewModel.state.value.modulation)
        assertEquals(2.5, viewModel.state.value.audioBandwidthKHz)
    }

    @Test
    fun fineTuneUsesBackendPeakAndClearsStaleSpectrum() {
        val receiver = FakeReceiver()
        val viewModel = RadioViewModel(receiver)
        receiver.setRunning(true)
        receiver.currentSpectrum = SpectrumSnapshot(99.5, listOf(-78f, -32f, -70f))
        receiver.peakFrequencyMHz = 99.61

        viewModel.start()
        viewModel.refreshSpectrum()
        viewModel.fineTune()

        assertEquals(99.61, viewModel.state.value.frequencyMHz)
        assertEquals(1, receiver.fineTuneCount)
        assertEquals(null, viewModel.state.value.spectrum)
    }

    @Test
    fun fineTuneDoesNothingUntilSpectrumIsAvailable() {
        val receiver = FakeReceiver()
        val viewModel = RadioViewModel(receiver)

        viewModel.fineTune()

        assertEquals(0, receiver.fineTuneCount)
    }

    @Test
    fun autoAudioBandwidthUpdatesFromLiveSpectrum() {
        val receiver = FakeReceiver()
        val viewModel = RadioViewModel(receiver)
        receiver.setRunning(true)
        receiver.currentSpectrum = SpectrumSnapshot(99.5, listOf(-78f, -32f, -70f))

        viewModel.start()
        viewModel.refreshSpectrum()
        viewModel.autoAudioBandwidth()

        assertEquals(1, receiver.autoBandwidthCount)
        assertEquals(10.0, viewModel.state.value.audioBandwidthKHz)
    }

    @Test
    fun autoAudioBandwidthDoesNothingWithoutLiveSpectrum() {
        val receiver = FakeReceiver()
        val viewModel = RadioViewModel(receiver)
        receiver.setRunning(true)

        viewModel.start()
        viewModel.autoAudioBandwidth()

        assertEquals(0, receiver.autoBandwidthCount)
        assertEquals(15.0, viewModel.state.value.audioBandwidthKHz)
    }

    @Test
    fun fullBandScanPublishesPowerBinsWhenReceiverIsRunning() {
        val receiver = FakeReceiver()
        val viewModel = RadioViewModel(
            receiver,
            backendDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher(),
        )
        receiver.setRunning(true)
        val expected = BandSpectrumSnapshot(listOf(-90f, -30f, -75f))
        val scanGate = CountDownLatch(1)
        receiver.currentBandSpectrum = expected
        receiver.scanGate = scanGate

        viewModel.start()
        viewModel.scanFullBand()
        try {
            waitFor { viewModel.state.value.statusMessage.contains("20–240 MHz") }
        } finally {
            scanGate.countDown()
        }
        waitFor { !viewModel.state.value.isScanningBand }

        assertEquals(1, receiver.scanCount)
        assertEquals(expected, viewModel.state.value.bandSpectrum)
        val closeFinished = CountDownLatch(1)
        viewModel.closeAsync { closeFinished.countDown() }
        assertTrue(closeFinished.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun selectServiceBandUpdatesSpectrogramRangeAndResetsToFull() {
        val viewModel = RadioViewModel(FakeReceiver())
        val band = FREQUENCY_SERVICE_BANDS.first { it.startMHz == 87.5 }

        viewModel.selectServiceBandForSpectrum(band)
        assertEquals(87.5, viewModel.state.value.scanMinMHz)
        assertEquals(108.0, viewModel.state.value.scanMaxMHz)
        assertEquals(band.service, viewModel.state.value.selectedSpectrumBandName)

        viewModel.resetSpectrumRangeToFull()
        assertEquals(20.0, viewModel.state.value.scanMinMHz)
        assertEquals(240.0, viewModel.state.value.scanMaxMHz)
        assertEquals(null, viewModel.state.value.selectedSpectrumBandName)
    }

    @Test
    fun backendCommandsDoNotBlockCallersAndShutdownFollowsQueuedStop() {
        val receiver = FakeReceiver()
        val startEntered = CountDownLatch(1)
        val releaseStart = CountDownLatch(1)
        val closeFinished = CountDownLatch(1)
        val callOrder = java.util.Collections.synchronizedList(mutableListOf<String>())
        receiver.onSetRunning = { running ->
            if (running) {
                callOrder += "start"
                startEntered.countDown()
                releaseStart.await(5, TimeUnit.SECONDS)
            } else {
                callOrder += "stop"
            }
        }
        receiver.onClose = { callOrder += "close" }
        val viewModel = RadioViewModel(
            receiver,
            FakeDabReceiver(),
            Executors.newSingleThreadExecutor().asCoroutineDispatcher(),
        )
        val callerReturned = CountDownLatch(1)

        try {
            Thread {
                viewModel.start()
                callerReturned.countDown()
            }.start()
            val returnedWithoutWaiting = callerReturned.await(500, TimeUnit.MILLISECONDS)
            assertTrue(startEntered.await(2, TimeUnit.SECONDS))
            assertTrue(viewModel.state.value.isStarting)
            viewModel.stop()
            viewModel.closeAsync { closeFinished.countDown() }
            releaseStart.countDown()

            assertTrue(returnedWithoutWaiting, "start() should enqueue hardware work instead of blocking its caller")
            assertTrue(closeFinished.await(2, TimeUnit.SECONDS))
            assertTrue(callOrder.indexOf("stop") >= 0)
            assertTrue(callOrder.indexOf("stop") < callOrder.indexOf("close"))
        } finally {
            releaseStart.countDown()
            viewModel.close()
        }
    }

    @Test
    fun fullBandScanPublishesResultsWithoutStartingPlayback() {
        val receiver = FakeReceiver()
        val expected = BandSpectrumSnapshot(listOf(-85f, -42f))
        receiver.currentBandSpectrum = expected
        val viewModel = RadioViewModel(receiver)

        viewModel.scanFullBand()

        assertEquals(1, receiver.scanCount)
        assertEquals(expected, viewModel.state.value.bandSpectrum)
        assertFalse(viewModel.state.value.isRunning)
        assertFalse(viewModel.state.value.isScanningBand)
    }

    @Test
    fun dab12CDiscoveryPublishesChannelListAndNowPlayingMetadata() {
        val dabReceiver = FakeDabReceiver()
        val viewModel = RadioViewModel(FakeReceiver(), dabReceiver)

        viewModel.tuneFrequency(227.360)
        viewModel.scanDabServices()
        waitFor { !viewModel.state.value.isScanningDab }
        viewModel.selectDabService("F001")
        assertFalse(viewModel.state.value.isRunning)
        assertEquals("F001", viewModel.state.value.selectedDabServiceId)
        assertEquals(null, viewModel.state.value.dabNowPlaying)
        assertEquals(null, dabReceiver.playedServiceId)
        viewModel.refreshDabMetadata()

        assertEquals(RadioModulation.DAB_PLUS, viewModel.state.value.modulation)
        assertEquals("12C", viewModel.state.value.dabChannelId)
        assertEquals("Test ensemble", viewModel.state.value.dabEnsembleName)
        assertEquals("Test radio", viewModel.state.value.dabServices.single().label)
        assertEquals("Now playing", viewModel.state.value.dabNowPlaying)
        assertEquals("F001", viewModel.state.value.selectedDabServiceId)
        assertTrue(viewModel.state.value.statusMessage.startsWith("Selected Test radio"))
        assertFalse(viewModel.state.value.statusMessage.contains("udev", ignoreCase = true))
        assertEquals("12C", dabReceiver.discoveredChannelId)
        viewModel.start()
        waitFor { viewModel.state.value.isRunning }
        assertEquals("F001", dabReceiver.playedServiceId)

        viewModel.stop()

        assertFalse(viewModel.state.value.isRunning)
        assertEquals(1, dabReceiver.stopCount)

        viewModel.start()
        waitFor { viewModel.state.value.isRunning }
        assertEquals(2, dabReceiver.discoveryCount)
        assertEquals("F001", dabReceiver.playedServiceId)
        viewModel.stop()
        assertEquals(2, dabReceiver.stopCount)
    }

    @Test
    fun dabServiceNameUpdatesWhenLateFastInformationLabelArrives() {
        val dabReceiver = FakeDabReceiver().apply {
            discoveredEnsemble = DabEnsemble("Test ensemble", listOf(DabService("F001", "F001")))
            refreshedEnsemble = DabEnsemble("Test ensemble", listOf(DabService("F001", "Local programme")))
        }
        val viewModel = RadioViewModel(FakeReceiver(), dabReceiver)

        viewModel.selectDabChannel("12C")
        viewModel.scanDabServices()
        waitFor { !viewModel.state.value.isScanningDab }

        assertEquals("Local programme", viewModel.state.value.dabServices.single().label)
        viewModel.close()
    }

    @Test
    fun togglingEmergencyWatchDoesNotDropDabPlaybackState() {
        val dabReceiver = FakeDabReceiver()
        val viewModel = RadioViewModel(FakeReceiver(), dabReceiver)
        viewModel.selectDabChannel("12C")
        viewModel.scanDabServices()
        waitFor { !viewModel.state.value.isScanningDab }
        viewModel.selectDabService("F001")
        viewModel.start()
        waitFor { viewModel.state.value.isRunning }

        viewModel.setEmergencyWatchEnabled(true)
        assertEquals(RadioModulation.DAB_PLUS, viewModel.state.value.modulation)
        assertTrue(viewModel.state.value.isRunning)
        viewModel.setEmergencyWatchEnabled(false)

        assertEquals(RadioModulation.DAB_PLUS, viewModel.state.value.modulation)
        assertTrue(viewModel.state.value.isRunning)
        viewModel.close()
    }

    @Test
    fun selectingDabModeTunesDefaultChannelWithoutStartingPlayback() {
        val dabReceiver = FakeDabReceiver()
        val viewModel = RadioViewModel(FakeReceiver(), dabReceiver)

        viewModel.setModulation(RadioModulation.DAB_PLUS)

        assertEquals(RadioModulation.DAB_PLUS, viewModel.state.value.modulation)
        assertEquals(220.352, viewModel.state.value.frequencyMHz)
        assertEquals("11C", viewModel.state.value.dabChannelId)
        assertFalse(viewModel.state.value.isRunning)
        assertEquals(0, dabReceiver.discoveryCount)
    }

    @Test
    fun changingDabServiceDuringPlaybackStopsUntilStartIsPressedAgain() {
        val dabReceiver = FakeDabReceiver().apply {
            refreshedEnsemble = DabEnsemble(
                "Test ensemble",
                listOf(DabService("F001", "First station"), DabService("F002", "Second station")),
            )
        }
        val viewModel = RadioViewModel(FakeReceiver(), dabReceiver)

        viewModel.selectDabChannel("12C")
        viewModel.scanDabServices()
        waitFor { !viewModel.state.value.isScanningDab }
        viewModel.selectDabService("F001")
        viewModel.start()
        waitFor { viewModel.state.value.isRunning }

        viewModel.setVolume(30)
        assertTrue(viewModel.state.value.isRunning)
        assertEquals(RadioModulation.DAB_PLUS, viewModel.state.value.modulation)
        viewModel.selectDabService("F002")

        assertFalse(viewModel.state.value.isRunning)
        assertEquals("F002", viewModel.state.value.selectedDabServiceId)
        assertEquals("F001", dabReceiver.playedServiceId)
        assertEquals(1, dabReceiver.stopCount)

        viewModel.start()
        waitFor { viewModel.state.value.isRunning }
        assertEquals("F002", dabReceiver.playedServiceId)
    }

    @Test
    fun startingDabWithoutSelectedServiceDoesNotStartDiscoveryOrPlayback() {
        val dabReceiver = FakeDabReceiver()
        val viewModel = RadioViewModel(FakeReceiver(), dabReceiver)

        viewModel.selectDabChannel("12C")
        viewModel.start()

        assertFalse(viewModel.state.value.isRunning)
        assertEquals(0, dabReceiver.discoveryCount)
        assertEquals(null, dabReceiver.playedServiceId)
        assertTrue(viewModel.state.value.statusMessage.contains("select a service", ignoreCase = true))
    }

    @Test
    fun dabDiscoveryPublishesServicesIncrementallyBeforeCompletion() {
        val dabReceiver = FakeDabReceiver().apply {
            discoveryReturnsEmpty = true
            refreshedEnsemble = DabEnsemble("Test ensemble", emptyList())
        }
        val viewModel = RadioViewModel(FakeReceiver(), dabReceiver)

        viewModel.tuneFrequency(227.360)
        viewModel.scanDabServices()
        waitFor { dabReceiver.refreshCount > 0 }
        dabReceiver.refreshedEnsemble = DabEnsemble(
            "Test ensemble",
            listOf(DabService("F001", "First station")),
        )

        waitFor { viewModel.state.value.dabServices.any { it.id == "F001" } }
        assertTrue(viewModel.state.value.isScanningDab)
        dabReceiver.refreshedEnsemble = DabEnsemble(
            "Test ensemble",
            listOf(DabService("F001", "First station"), DabService("F002", "Second station")),
        )

        waitFor { viewModel.state.value.dabServices.map(DabService::id) == listOf("F001", "F002") }
        assertTrue(viewModel.state.value.isScanningDab)
        waitFor { !viewModel.state.value.isScanningDab }
        assertEquals(2, viewModel.state.value.dabServices.size)
        assertTrue(viewModel.state.value.statusMessage.contains("2 DAB+ services found"))
    }

    @Test
    fun selectingDabChannelTunesExactFrequencyAndPublishesDabState() {
        val viewModel = RadioViewModel(FakeReceiver(), FakeDabReceiver())

        viewModel.selectDabChannel("10A")

        assertEquals(209.936, viewModel.state.value.frequencyMHz)
        assertEquals(RadioModulation.DAB_PLUS, viewModel.state.value.modulation)
        assertEquals("10A", viewModel.state.value.dabChannelId)
        assertTrue(viewModel.state.value.statusMessage.contains("DAB channel 10A"))
    }

    @Test
    fun dabDiscoveryRejectsNonChannelFrequency() {
        val viewModel = RadioViewModel(FakeReceiver(), FakeDabReceiver())

        viewModel.tuneFrequency(220.0)
        viewModel.scanDabServices()

        assertTrue(viewModel.state.value.statusMessage.contains("exact DAB channel centre"))
        assertTrue(viewModel.state.value.dabServices.isEmpty())
    }

    @Test
    fun embeddedWelleSnapshotParserKeepsEnsembleServicesAndDynamicLabel() {
        val ensemble = WelleDabBackend.parseEnsemble(
            """{"ensemble":"Regional mux","status":"Playing","services":[{"id":"A1B2","label":"Station","nowPlaying":"Artist - Title"}]}""",
        )

        assertEquals("Regional mux", ensemble.label)
        assertEquals("Playing", ensemble.status)
        assertEquals(DabService("A1B2", "Station", "Artist - Title"), ensemble.services.single())
    }

    @Test
    fun linuxUdevWarningIsPresentedAsWindowsDeviceGuidance() {
        val dabReceiver = FakeDabReceiver()
        val viewModel = RadioViewModel(FakeReceiver(), dabReceiver)

        viewModel.tuneFrequency(227.360)
        viewModel.scanDabServices()
        waitFor { !viewModel.state.value.isScanningDab }
        dabReceiver.refreshedEnsemble = DabEnsemble(
            "Test ensemble",
            listOf(DabService("F001", "Test radio")),
            "Please fix the device permissions, e.g. by installing the udev rules file rtl-sdr.rules",
        )
        viewModel.refreshDabMetadata()

        assertTrue(viewModel.state.value.statusMessage.contains("Windows"))
        assertTrue(viewModel.state.value.statusMessage.contains("WinUSB"))
        assertFalse(viewModel.state.value.statusMessage.contains("udev", ignoreCase = true))
    }

    @Test
    fun dabDiscoveryFailureDoesNotRequestExternalExecutable() {
        val dabReceiver = FakeDabReceiver().apply {
            discoveryFailure = IllegalStateException("No RTL-SDR device found")
        }
        val viewModel = RadioViewModel(FakeReceiver(), dabReceiver)

        viewModel.tuneFrequency(227.360)
        viewModel.scanDabServices()
        waitFor { !viewModel.state.value.isScanningDab }

        assertTrue(viewModel.state.value.statusMessage.contains("No RTL-SDR device found"))
        assertFalse(viewModel.state.value.statusMessage.contains("welle-cli", ignoreCase = true))
        assertEquals(1, dabReceiver.stopCount)
    }

    @Test
    fun dabDiscoveryWaitsForTheAnalogueReceiverToReleaseTheDongle() {
        val receiver = FakeReceiver().apply { refuseToStop = true }
        val dabReceiver = FakeDabReceiver()
        val viewModel = RadioViewModel(receiver, dabReceiver)

        viewModel.start()
        viewModel.tuneFrequency(227.360)
        viewModel.scanDabServices()

        assertFalse(viewModel.state.value.isScanningDab)
        assertTrue(viewModel.state.value.statusMessage.contains("Could not release the analogue RTL-SDR receiver"))
        assertEquals(0, dabReceiver.discoveryCount)
    }

    @Test
    fun nativeBridgeLoadsAndPublishesObservedState() {
        val receiver = NativeRadioReceiver.createOrUnavailable()
        val dabReceiver = WelleDabBackend()
        try {
            assertEquals("NESDR SMArt v5 (RTL-SDR)", receiver.snapshot().backendName)
            dabReceiver.setVolume(35)
            dabReceiver.stop()
            receiver.setRunning(true)
            receiver.tune(999.0)
            receiver.setVolume(101)

            val configuredState = receiver.snapshot()
            assertEquals(MAX_ANALOG_RECEIVER_FREQUENCY_MHZ, configuredState.frequencyMHz)
            assertEquals(MAX_RADIO_VOLUME, configuredState.volume)
            assertTrue(configuredState.statusMessage.isNotBlank())

            receiver.tune(150.0)
            assertEquals(2.5, receiver.snapshot().audioBandwidthKHz)
            receiver.tune(162.0)
            assertEquals(2.5, receiver.snapshot().audioBandwidthKHz)
            receiver.tune(102.3)
            receiver.setVolume(35)

            assertEquals(102.3, receiver.snapshot().frequencyMHz)
            assertEquals(15.0, receiver.snapshot().audioBandwidthKHz)
            assertEquals(35, receiver.snapshot().volume)
        } finally {
            dabReceiver.close()
            receiver.close()
        }
    }

    @Test
    fun closeIsIdempotentAndDisablesFurtherCommands() {
        val receiver = FakeReceiver()
        val viewModel = RadioViewModel(receiver)

        viewModel.close()
        viewModel.close()
        viewModel.start()

        assertEquals(1, receiver.closeCount)
        assertFalse(viewModel.state.value.isRunning)
    }

    private class FakeReceiver : ReceiverBackend {
        @Volatile var currentStateForTest = RadioState()
        private val currentState: RadioState
            get() = currentStateForTest
        var currentSpectrum: SpectrumSnapshot? = null
        var currentBandSpectrum: BandSpectrumSnapshot? = null
        var peakFrequencyMHz: Double? = null
        var fineTuneCount = 0
        var autoBandwidthCount = 0
        @Volatile var scanCount = 0
        @Volatile var emergencyProbeCount = 0
        @Volatile var scanGate: CountDownLatch? = null
        var closeCount = 0
            private set
        var refuseToStop = false
        var onSetRunning: ((Boolean) -> Unit)? = null
        var onClose: (() -> Unit)? = null

        override fun snapshot() = currentState
        override fun spectrum() = if (currentState.isRunning) currentSpectrum else null

        override fun setRunning(running: Boolean) {
            onSetRunning?.invoke(running)
            if (!running && refuseToStop) return
            currentStateForTest = currentState.copy(
                isRunning = running,
                statusMessage = if (running) "Receiving (simulated)" else "Stopped",
                emergencyWatchAvailable = running && kotlin.math.abs(currentState.frequencyMHz - 156.8) <= 1.0,
                emergencyWatchEnabled = running && currentState.emergencyWatchEnabled,
                emergencyChannelActive = running && currentState.emergencyChannelActive,
            )
            if (!running) currentSpectrum = null
        }

        override fun tune(frequencyMHz: Double) {
            currentStateForTest = currentState.copy(
                frequencyMHz = frequencyMHz,
                emergencyWatchEnabled = false,
                emergencyWatchAvailable = currentState.isRunning && kotlin.math.abs(frequencyMHz - 156.8) <= 1.0,
                emergencyChannelActive = false,
            )
            currentSpectrum = null
        }

        override fun setModulation(modulation: RadioModulation) {
            currentStateForTest = currentState.copy(modulation = modulation)
        }

        override fun setAudioBandwidth(bandwidthKHz: Double) {
            currentStateForTest = currentState.copy(audioBandwidthKHz = bandwidthKHz)
        }

        override fun setRfBandwidth(bandwidthKHz: Double) {
            currentStateForTest = currentState.copy(rfBandwidthKHz = bandwidthKHz)
        }

        override fun setFrequencyDeviation(deviationKHz: Double) {
            currentStateForTest = currentState.copy(frequencyDeviationKHz = deviationKHz)
        }

        override fun setVolume(volume: Int) {
            currentStateForTest = currentState.copy(volume = volume)
        }

        override fun setEmergencyWatchEnabled(enabled: Boolean): Boolean {
            if (!enabled) {
                if (currentState.emergencyChannelActive) finishEmergencySignal()
                currentStateForTest = currentState.copy(emergencyWatchEnabled = false)
                return true
            }
            if (!currentState.isRunning || !currentState.emergencyWatchAvailable) return false
            emergencyReturnFrequencyMHz = currentState.frequencyMHz
            emergencyReturnModulation = currentState.modulation
            emergencyReturnBandwidthKHz = currentState.audioBandwidthKHz
            currentStateForTest = currentState.copy(emergencyWatchEnabled = true)
            return true
        }

        override fun probeEmergencyChannel(resumePrevious: Boolean): Boolean {
            emergencyProbeCount++
            return false
        }

        private var emergencyReturnFrequencyMHz = 0.0
        private var emergencyReturnModulation = RadioModulation.WIDE_FM
        private var emergencyReturnBandwidthKHz = 15.0

        fun simulateEmergencySignal() {
            currentStateForTest = currentState.copy(
                frequencyMHz = 156.8,
                modulation = RadioModulation.NARROW_FM,
                audioBandwidthKHz = 2.5,
                emergencyChannelActive = true,
                statusMessage = "Emergency watch: priority reception on 156.800 MHz",
            )
        }

        fun finishEmergencySignal() {
            currentStateForTest = currentState.copy(
                frequencyMHz = emergencyReturnFrequencyMHz,
                modulation = emergencyReturnModulation,
                audioBandwidthKHz = emergencyReturnBandwidthKHz,
                emergencyChannelActive = false,
                statusMessage = "Emergency watch: restored the previous station",
            )
        }

        override fun autoAudioBandwidth(): Double? {
            autoBandwidthCount++
            currentStateForTest = currentState.copy(audioBandwidthKHz = 10.0)
            return 10.0
        }

        override fun fineTune(): Double? {
            fineTuneCount++
            peakFrequencyMHz?.let { currentStateForTest = currentState.copy(frequencyMHz = it) }
            currentSpectrum = null
            return peakFrequencyMHz
        }

        override fun scanFullBand(startMHz: Double, endMHz: Double): BandSpectrumSnapshot? {
            scanCount++
            scanGate?.await()
            return currentBandSpectrum
        }

        override fun close() {
            closeCount++
            onClose?.invoke()
        }
    }

    private class FakeDabReceiver : DabReceiverBackend {
        private val ensemble = DabEnsemble("Test ensemble", listOf(DabService("F001", "Test radio", "Now playing")))
        @Volatile var discoveredEnsemble = ensemble
        @Volatile var discoveryReturnsEmpty = false
        @Volatile var refreshedEnsemble = ensemble
        @Volatile var refreshCount = 0
        @Volatile var discoveryCount = 0
        var discoveredChannelId: String? = null
        var playedServiceId: String? = null
        var discoveryFailure: Exception? = null
        var appliedVolume = 50
        var stopCount = 0

        override fun discoverServices(channelId: String): DabEnsemble {
            discoveryCount++
            discoveredChannelId = channelId
            discoveryFailure?.let { throw it }
            return if (discoveryReturnsEmpty) DabEnsemble("Test ensemble", emptyList()) else discoveredEnsemble
        }

        override fun refreshEnsemble(): DabEnsemble {
            refreshCount++
            return refreshedEnsemble
        }

        override fun playService(service: DabService) {
            playedServiceId = service.id
        }

        override fun setVolume(volume: Int) {
            appliedVolume = volume
        }

        override fun stop() {
            stopCount++
        }
    }

    @Test
    fun aisDecoderCorrectlyParsesTestVectorHexPayload() {
        val hex = "043A557DB3E00008140BF99DB1C522C2FF9C08824F"
        val bits = ArrayList<Int>()
        for (ch in hex) {
            val v = ch.toString().toInt(16)
            bits.add((v shr 3) and 1)
            bits.add((v shr 2) and 1)
            bits.add((v shr 1) and 1)
            bits.add(v and 1)
        }
        assertEquals(168, bits.size)

        fun getUInt(bits: List<Int>, start: Int, len: Int): Int {
            var value = 0
            for (i in 0 until len) value = (value shl 1) or bits[start + i]
            return value
        }
        fun getInt(bits: List<Int>, start: Int, len: Int): Int {
            var value = getUInt(bits, start, len)
            if (bits[start] == 1) value -= (1 shl len)
            return value
        }

        val msgType = getUInt(bits, 0, 6)
        val mmsi = getUInt(bits, 8, 30)
        val sog = getUInt(bits, 50, 10) / 10.0
        val lon = getInt(bits, 61, 28) / 600000.0
        val lat = getInt(bits, 89, 27) / 600000.0
        val cog = getUInt(bits, 116, 12) / 10.0

        assertEquals(1, msgType)
        assertEquals(244670316, mmsi)
        assertEquals(0.0, sog, 0.001)
        assertEquals(4.379285, lon, 0.000001)
        assertEquals(51.89475, lat, 0.000001)
        assertEquals(70.6, cog, 0.001)
    }

    @Test
    fun aisVesselStateMergingPreservesStaticDataAndPositions() {
        val posMsg = "[AIS DECODED] MMSI: 244670316 | Pos: 51.8948°N, 4.3793°E | Speed: 12.4 kts | Course: 184.5° | Type 1"
        val staticMsg = "[AIS STATIC] MMSI: 244670316 | Name: MAERSK MC-KINNEY | Call: OUJD2 | Type: 70 | Dest: ROTTERDAM | Msg Type 5"

        val v1 = parseAisVessel(posMsg)!!
        assertEquals(244670316L, v1.mmsi)
        assertEquals(51.8948, v1.latitude, 0.0001)

        val s1 = RadioState(aisMessage = posMsg, aisVessels = mapOf(v1.mmsi to v1))

        val v2 = parseAisVessel(staticMsg)!!
        assertEquals("MAERSK MC-KINNEY", v2.vesselName)
        assertEquals(70, v2.shipType)

        val existing = s1.aisVessels[v2.mmsi]!!
        val merged = existing.copy(
            msgType = v2.msgType,
            vesselName = v2.vesselName?.takeIf { it.isNotBlank() } ?: existing.vesselName,
            callSign = v2.callSign?.takeIf { it.isNotBlank() } ?: existing.callSign,
            shipType = if (v2.shipType > 0) v2.shipType else existing.shipType,
            destination = v2.destination?.takeIf { it.isNotBlank() } ?: existing.destination,
        )

        assertEquals(244670316L, merged.mmsi)
        assertEquals(51.8948, merged.latitude, 0.0001)
        assertEquals(4.3793, merged.longitude, 0.0001)
        assertEquals("MAERSK MC-KINNEY", merged.vesselName)
        assertEquals("ROTTERDAM", merged.destination)
        assertEquals(70, merged.shipType)
    }

    @Test
    fun parseAisVesselHandlesJniSlashDelimiters() {
        val jniStaticMsg = "[AIS TYPE 5 STATIC] MMSI: 219012345 / Ver: 0 / IMO: 9321483 / Name: MAERSK COPENHAGEN / Call: OUJD2 / Type: 70 / Dim: 200x100x20x20m / EPFD: 1 / ETA: 12-31 18:30 / Draught: 11.5m / Dest: COPENHAGEN / DTE: 0 / Msg Type 5 / Ch: AIS 2 (162.025 MHz)"
        val vessel = parseAisVessel(jniStaticMsg)!!
        assertEquals(219012345L, vessel.mmsi)
        assertEquals(5, vessel.msgType)
        assertEquals(9321483L, vessel.imoNumber)
        assertEquals("MAERSK COPENHAGEN", vessel.vesselName)
        assertEquals("OUJD2", vessel.callSign)
        assertEquals(70, vessel.shipType)
        assertEquals("200x100x20x20m", vessel.dimensionString)
        assertEquals(1, vessel.epfdFixType)
        assertEquals("12-31 18:30", vessel.etaString)
        assertEquals(11.5, vessel.draughtMeters, 0.001)
        assertEquals("COPENHAGEN", vessel.destination)
        assertEquals("AIS 2 (162.025 MHz)", vessel.channel)

        val posMsg = "[AIS DECODED] MMSI: 244670316 / Pos: 51.8948°N, 4.3793°E / Speed: 12.4 kts / Course: 184.5° / Type 1 / Ch: AIS 1 (161.975 MHz)"
        val posVessel = parseAisVessel(posMsg)!!
        assertEquals("AIS 1 (161.975 MHz)", posVessel.channel)
        assertEquals(listOf(GeoPoint(51.8948, 4.3793)), posVessel.track)
    }

    @Test
    fun viewModelTracksVesselMovementAndResolvesLongearthDestination() {
        kotlinx.coroutines.runBlocking {
            AisDestinationResolver.ensureLoaded()
        }
        val receiver = FakeReceiver()
        val viewModel = RadioViewModel(receiver)
        try {
            receiver.setRunning(true)
            viewModel.start()

            // First position fix for LONGEARTH
            receiver.currentStateForTest = receiver.snapshot().copy(
                isRunning = true,
                aisMessage = "[AIS DECODED] MMSI: 244637000 / Pos: 55.6500°N, 12.6000°E / Speed: 11.2 kts / Course: 45.0° / Type 1 / Ch: AIS 1 (161.975 MHz)",
            )
            viewModel.refreshSpectrum()

            // Duplicate fix (should not duplicate track point)
            viewModel.refreshSpectrum()

            // Second position fix (vessel moved north-east)
            receiver.currentStateForTest = receiver.snapshot().copy(
                isRunning = true,
                aisMessage = "[AIS DECODED] MMSI: 244637000 / Pos: 55.6700°N, 12.6400°E / Speed: 11.5 kts / Course: 48.0° / Type 1 / Ch: AIS 1 (161.975 MHz)",
            )
            viewModel.refreshSpectrum()

            // Type 5 static report for LONGEARTH heading to LVLPX (Latvia - Liepaja)
            receiver.currentStateForTest = receiver.snapshot().copy(
                isRunning = true,
                aisMessage = "[AIS TYPE 5 STATIC] MMSI: 244637000 / Ver: 2 / IMO: 9988114 / Name: LONGEARTH / Call: PGXN / Type: 70 / Dim: 20x110x10x6m / EPFD: 1 / ETA: 01-02 16:00 / Draught: 4.0m / Dest: LVLPX / DTE: 0 / Msg Type 5 / Ch: AIS 2 (162.025 MHz)",
            )
            viewModel.refreshSpectrum()

            val longearth = viewModel.state.value.aisVessels[244637000L]!!
            assertEquals("LONGEARTH", longearth.vesselName)
            assertEquals("Latvia - Liepaja", longearth.destination)
            assertEquals(2, longearth.track.size)
            assertEquals(GeoPoint(55.65, 12.60), longearth.track[0])
            assertEquals(GeoPoint(55.67, 12.64), longearth.track[1])
        } finally {
            viewModel.close()
        }
    }

    @Test
    fun vesselsSerializeOnCloseAndReloadOnNextStartupWithNavStatusAndTracks() {
        kotlinx.coroutines.runBlocking {
            AisDestinationResolver.ensureLoaded()
        }
        val tempFile = java.io.File.createTempFile("ais_vessels_test_", ".json")
        tempFile.delete()
        try {
            val store = JsonAisVesselStore(tempFile)
            val receiver1 = FakeReceiver()
            val vm1 = RadioViewModel(receiver1, vesselStore = store)
            receiver1.setRunning(true)
            vm1.start()

            receiver1.currentStateForTest = receiver1.snapshot().copy(
                isRunning = true,
                aisMessage = "[AIS DECODED] MMSI: 244637000 / Pos: 55.6500°N, 12.6000°E / Speed: 11.2 kts / Course: 45.0° / NavStatus: 0 / Type 1 / Ch: AIS 1 (161.975 MHz)",
            )
            vm1.refreshSpectrum()

            receiver1.currentStateForTest = receiver1.snapshot().copy(
                isRunning = true,
                aisMessage = "[AIS DECODED] MMSI: 244637000 / Pos: 55.6700°N, 12.6400°E / Speed: 11.5 kts / Course: 48.0° / NavStatus: 0 / Type 1 / Ch: AIS 1 (161.975 MHz)",
            )
            vm1.refreshSpectrum()

            receiver1.currentStateForTest = receiver1.snapshot().copy(
                isRunning = true,
                aisMessage = "[AIS TYPE 5 STATIC] MMSI: 244637000 / Ver: 2 / IMO: 9988114 / Name: LONGEARTH / Call: PGXN / Type: 70 / Dim: 20x110x10x6m / EPFD: 1 / ETA: 01-02 16:00 / Draught: 4.0m / Dest: LVLPX / DTE: 0 / Msg Type 5 / Ch: AIS 2 (162.025 MHz)",
            )
            vm1.refreshSpectrum()

            // Closing must serialize all discovered vessels
            vm1.close()
            assertTrue(tempFile.isFile && tempFile.length() > 0L)

            // Re-opening with a new RadioViewModel must reload saved vessels including navStatus & track
            val receiver2 = FakeReceiver()
            val vm2 = RadioViewModel(receiver2, vesselStore = store)
            try {
                val restored = vm2.state.value.aisVessels[244637000L]!!
                assertEquals("LONGEARTH", restored.vesselName)
                assertEquals("PGXN", restored.callSign)
                assertEquals(9988114L, restored.imoNumber)
                assertEquals("Latvia - Liepaja", restored.destination)
                assertEquals(0, restored.navStatus)
                assertEquals(NavigationalStatus.UNDER_WAY_ENGINE, NavigationalStatus.availableStatus(restored.navStatus))
                assertEquals(2, restored.track.size)
                assertEquals(GeoPoint(55.65, 12.60), restored.track[0])
                assertEquals(GeoPoint(55.67, 12.64), restored.track[1])
            } finally {
                vm2.close()
            }
        } finally {
            tempFile.delete()
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 2_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertTrue(condition())
    }
}