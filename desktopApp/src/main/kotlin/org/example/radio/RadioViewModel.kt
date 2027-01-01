package org.example.radio

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds
import org.example.radio.dab.DAB_BAND_III_CHANNELS
import org.example.radio.dab.DabEnsemble
import org.example.radio.dab.DabReceiverBackend
import org.example.radio.dab.DabService
import org.example.radio.dab.WelleDabBackend
import org.example.radio.dab.dabChannelForFrequency
import org.example.radio.marine.AisDestinationResolver
import org.example.radio.marine.AisVesselStore
import org.example.radio.marine.GeoPoint
import org.example.radio.marine.NoOpAisVesselStore
import org.example.radio.marine.parseAisVessel

private const val EMERGENCY_CHECK_INTERVAL_MS = 30_000L
private const val EMERGENCY_CHANNEL_FREQUENCY_MHZ = 156.8

internal class RadioViewModel(
    private val receiver: ReceiverBackend,
    private val dabReceiver: DabReceiverBackend = WelleDabBackend(),
    private val backendDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    private val emergencyCheckIntervalMs: Long = EMERGENCY_CHECK_INTERVAL_MS,
    private val vesselStore: AisVesselStore = NoOpAisVesselStore,
) : RadioController, AutoCloseable {
    private val mutableState = mutableStateOf(
        receiver.snapshot().let { initial ->
            val saved = vesselStore.load()
            if (saved.isEmpty()) initial else initial.copy(aisVessels = saved)
        },
    )
    private val scope = CoroutineScope(SupervisorJob() + backendDispatcher)
    private var dabDiscoveryJob: Job? = null
    private val spectrumRefreshQueued = AtomicBoolean(false)
    private val dabMetadataRefreshQueued = AtomicBoolean(false)
    private val bandScanCancellationRequested = AtomicBoolean(false)
    private val bandScanRequested = AtomicBoolean(false)
    private var emergencyWatchJob: Job? = null
    private var emergencyDabReturnState: RadioState? = null
    @Volatile private var emergencyWatchRequested = false
    @Volatile private var closeRequested = false
    @Volatile private var dabPrepared = false
    @Volatile private var closed = false

    init {
        AisDestinationResolver.preloadInBackground()
    }

    override val state: State<RadioState>
        get() = mutableState

    override fun start() {
        if (state.value.isStarting || bandScanRequested.get()) return
        enqueueBackend {
            if (closeRequested || state.value.isRunning) return@enqueueBackend
            if (state.value.modulation != RadioModulation.DAB_PLUS) {
                mutableState.value = state.value.copy(isStarting = true, statusMessage = "Starting RTL-SDR receiver…")
            }
            try {
                startNow()
            } finally {
                if (!closed && state.value.isStarting) {
                    mutableState.value = state.value.copy(isStarting = false)
                }
            }
        }
    }

    private fun startNow() {
        if (state.value.modulation == RadioModulation.DAB_PLUS) {
            startDabPlayback()
            return
        }
        if (state.value.isRunning) return
        update { receiver.setRunning(true) }
    }

    override fun stop() {
        if (closed || closeRequested) return
        if (bandScanRequested.get() || state.value.isScanningBand) {
            bandScanCancellationRequested.set(true)
            receiver.cancelFullBandScan()
        }
        enqueueBackend { stopNow() }
    }

    private fun stopNow() {
        emergencyWatchJob?.cancel()
        emergencyWatchJob = null
        emergencyWatchRequested = false
        dabDiscoveryJob?.cancel()
        dabDiscoveryJob = null
        val current = state.value
        if (current.modulation == RadioModulation.DAB_PLUS || emergencyDabReturnState != null) {
            receiver.setEmergencyWatchEnabled(false)
            receiver.setRunning(false)
            dabReceiver.stop()
            dabPrepared = false
            emergencyDabReturnState = null
            mutableState.value = current.copy(
                isRunning = false,
                isScanningDab = false,
                spectrum = null,
                emergencyWatchEnabled = false,
                emergencyChannelActive = false,
                statusMessage = if (current.isScanningDab) "DAB+ discovery cancelled" else "DAB+ playback stopped",
            )
            return
        }
        receiver.setEmergencyWatchEnabled(false)
        dabReceiver.stop()
        dabPrepared = false
        update { receiver.setRunning(false) }
    }

    override fun tuneFrequency(frequencyMHz: Double) {
        enqueueBackend { tuneFrequencyNow(frequencyMHz) }
    }

    private fun tuneFrequencyNow(frequencyMHz: Double) {
        dabDiscoveryJob?.cancel()
        dabDiscoveryJob = null
        dabPrepared = false
        emergencyWatchRequested = false
        emergencyWatchJob?.cancel()
        emergencyWatchJob = null
        emergencyDabReturnState = null
        receiver.setEmergencyWatchEnabled(false)
        val clampedFrequency = if (frequencyMHz.isNaN()) {
            state.value.frequencyMHz
        } else {
            frequencyMHz.coerceIn(MIN_RECEIVER_FREQUENCY_MHZ, MAX_RECEIVER_FREQUENCY_MHZ)
        }
        val mod = defaultModulationForFrequency(clampedFrequency)
        if (mod == RadioModulation.DAB_PLUS) {
            val dabChannel = dabChannelForFrequency(clampedFrequency)
            mutableState.value = state.value.copy(
                frequencyMHz = clampedFrequency,
                modulation = RadioModulation.DAB_PLUS,
                dabChannelId = dabChannel?.id ?: state.value.dabChannelId ?: DEFAULT_DAB_CHANNEL_ID,
                statusMessage = dabChannel?.let { "DAB channel ${it.id} selected; discover services" }
                    ?: "Choose a DAB channel centre, such as 220.352 MHz (11C)",
                spectrum = null,
                dabServices = emptyList(),
                dabEnsembleName = null,
                selectedDabServiceId = null,
                dabNowPlaying = null,
            )
            return
        }

        dabReceiver.stop()
        val current = state.value
        val audioBw = defaultAudioBandwidthForFrequency(clampedFrequency)
        val dev = if (current.isAutoDeviationEnabled) defaultFrequencyDeviationForFrequency(clampedFrequency) else current.frequencyDeviationKHz
        val rfBw = if (current.isAutoRfBandwidthEnabled) defaultRfBandwidthForFrequency(clampedFrequency) else current.rfBandwidthKHz
        update {
            receiver.tune(clampedFrequency)
            receiver.setModulation(mod)
            receiver.setAudioBandwidth(audioBw)
            receiver.setFrequencyDeviation(dev)
            receiver.setRfBandwidth(rfBw)
        }
    }

    override fun scanDabServices() {
        enqueueBackend { scanDabServicesNow() }
    }

    private fun scanDabServicesNow() {
        val current = state.value
        if (closed || current.isScanningDab) return
        val channel = dabChannelForFrequency(current.frequencyMHz)
        if (channel == null) {
            mutableState.value = current.copy(statusMessage = "Choose an exact DAB channel centre before discovering services")
            return
        }
        dabPrepared = false
        receiver.setRunning(false)
        val releasedReceiver = receiver.snapshot()
        if (releasedReceiver.isRunning) {
            mutableState.value = current.copy(
                isRunning = false,
                isScanningDab = false,
                statusMessage = "Could not release the analogue RTL-SDR receiver before DAB discovery: ${releasedReceiver.statusMessage}",
            )
            return
        }
        mutableState.value = current.copy(
            isRunning = false,
            isScanningDab = true,
            modulation = RadioModulation.DAB_PLUS,
            statusMessage = "Opening the RTL-SDR for DAB+ channel ${channel.id}…",
            dabServices = emptyList(),
            dabChannelId = channel.id,
            dabEnsembleName = null,
            selectedDabServiceId = null,
            dabNowPlaying = null,
        )
        dabDiscoveryJob = scope.launch {
            try {
                val deadline = System.nanoTime() + DAB_DISCOVERY_TIMEOUT_NANOS
                val ensemble = dabReceiver.discoverServices(channel.id)
                if (!isActive || closed) return@launch
                check(System.nanoTime() < deadline) { "RTL-SDR startup timed out on ${channel.id}" }
                dabPrepared = true
                publishDabDiscovery(channel.id, ensemble)
                var previousServiceIds = state.value.dabServices.map(DabService::id)
                var quietSince = System.nanoTime()
                while (isActive && !closed && System.nanoTime() < deadline) {
                    delay(DAB_DISCOVERY_POLL_MILLIS.milliseconds)
                    val snapshot = dabReceiver.refreshEnsemble() ?: continue
                    publishDabDiscovery(channel.id, snapshot)
                    val serviceIds = state.value.dabServices.map(DabService::id)
                    if (serviceIds != previousServiceIds) {
                        previousServiceIds = serviceIds
                        quietSince = System.nanoTime()
                    }
                    if (serviceIds.isNotEmpty() && System.nanoTime() - quietSince >= DAB_DISCOVERY_QUIET_NANOS) break
                }
                if (!closed && isActive) {
                    val discovered = state.value.dabServices.size
                    val discoveryStatus = state.value.statusMessage
                    if (discovered == 0) releaseFailedDabSession()
                    mutableState.value = state.value.copy(
                        isScanningDab = false,
                        statusMessage = when (discovered) {
                            0 if isDabErrorStatus(discoveryStatus) -> {
                                discoveryStatus
                            }
                            0 -> {
                                "No DAB+ audio services found on ${channel.id}"
                            }
                            else -> {
                                "$discovered DAB+ services found on ${channel.id}"
                            }
                        },
                    )
                }
            } catch (failure: Exception) {
                if (!isActive || closed) return@launch
                releaseFailedDabSession()
                if (!closed && isActive) mutableState.value = state.value.copy(
                    isRunning = false,
                    isScanningDab = false,
                    statusMessage = "DAB+ discovery failed: ${formatDabStatus(failure.message ?: "embedded decoder error")}",
                )
            }
        }
    }

    override fun refreshDabMetadata() {
        if (closed || closeRequested || !dabMetadataRefreshQueued.compareAndSet(false, true)) return
        scope.launch {
            try {
                if (!closed) refreshDabMetadataNow()
            } catch (failure: Exception) {
                if (!closed) mutableState.value = state.value.copy(
                    statusMessage = "DAB+ metadata refresh failed: ${failure.message ?: "decoder error"}",
                )
            } finally {
                dabMetadataRefreshQueued.set(false)
            }
        }
    }

    private fun refreshDabMetadataNow() {
        val current = state.value
        if (closed || current.modulation != RadioModulation.DAB_PLUS || current.dabChannelId == null || current.isScanningDab) return
        val ensemble = dabReceiver.refreshEnsemble() ?: return
        val selected = ensemble.services.firstOrNull { it.id == current.selectedDabServiceId }
        mutableState.value = current.copy(
            dabServices = ensemble.services,
            dabEnsembleName = ensemble.label ?: current.dabEnsembleName,
            dabNowPlaying = selected?.nowPlaying,
            statusMessage = ensemble.status?.let(::formatDabStatus) ?: current.statusMessage,
        )
    }

    override fun selectDabService(serviceId: String) {
        enqueueBackend { selectDabServiceNow(serviceId) }
    }

    private fun selectDabServiceNow(serviceId: String) {
        val current = state.value
        val service = current.dabServices.firstOrNull { it.id == serviceId } ?: return
        if (current.isScanningDab) return
        if (current.isRunning) {
            dabReceiver.stop()
            dabPrepared = false
        }
        mutableState.value = current.copy(
            isRunning = false,
            modulation = RadioModulation.DAB_PLUS,
            selectedDabServiceId = service.id,
            dabNowPlaying = null,
            statusMessage = "Selected ${service.label}; press Start to play",
        )
    }

    override fun selectDabChannel(channelId: String) {
        enqueueBackend { selectDabChannelNow(channelId) }
    }

    private fun selectDabChannelNow(channelId: String) {
        val channel = DAB_BAND_III_CHANNELS.firstOrNull { it.id == channelId } ?: return
        emergencyWatchRequested = false
        emergencyWatchJob?.cancel()
        emergencyWatchJob = null
        receiver.setEmergencyWatchEnabled(false)
        receiver.setRunning(false)
        mutableState.value = state.value.copy(
            frequencyMHz = channel.centerFrequencyMHz,
            modulation = RadioModulation.DAB_PLUS,
            dabChannelId = channel.id,
            statusMessage = "DAB channel ${channel.id} selected; discover services",
            spectrum = null,
            dabServices = emptyList(),
            dabEnsembleName = null,
            selectedDabServiceId = null,
            dabNowPlaying = null,
        )
    }

    override fun setModulation(modulation: RadioModulation) {
        enqueueBackend { setModulationNow(modulation) }
    }

    private fun setModulationNow(modulation: RadioModulation) {
        if (closed || state.value.modulation == modulation) return
        if (modulation == RadioModulation.DAB_PLUS) {
            val channel = dabChannelForFrequency(state.value.frequencyMHz)
                ?: DAB_BAND_III_CHANNELS.first { it.id == DEFAULT_DAB_CHANNEL_ID }
            emergencyWatchRequested = false
            emergencyWatchJob?.cancel()
            emergencyWatchJob = null
            receiver.setEmergencyWatchEnabled(false)
            receiver.setRunning(false)
            mutableState.value = state.value.copy(
                frequencyMHz = channel.centerFrequencyMHz,
                modulation = RadioModulation.DAB_PLUS,
                dabChannelId = channel.id,
                statusMessage = "DAB channel ${channel.id} selected; discover services",
                spectrum = null,
                dabServices = emptyList(),
                dabEnsembleName = null,
                selectedDabServiceId = null,
                dabNowPlaying = null,
            )
            return
        }
        if (state.value.modulation == RadioModulation.DAB_PLUS) {
            tuneFrequencyNow(state.value.frequencyMHz.coerceAtMost(MAX_ANALOG_RECEIVER_FREQUENCY_MHZ))
        }
        emergencyWatchRequested = false
        emergencyWatchJob?.cancel()
        emergencyWatchJob = null
        receiver.setEmergencyWatchEnabled(false)
        update {
            receiver.setModulation(modulation)
            if (modulation == RadioModulation.WIDE_FM) {
                receiver.setFrequencyDeviation(75.0)
                receiver.setRfBandwidth(200.0)
                receiver.setAudioBandwidth(15.0)
            } else if (modulation == RadioModulation.NARROW_FM) {
                receiver.setFrequencyDeviation(5.0)
                receiver.setRfBandwidth(15.0)
                receiver.setAudioBandwidth(3.0)
            }
        }
    }

    override fun setVolume(volume: Int) {
        enqueueBackend { setVolumeNow(volume) }
    }

    private fun setVolumeNow(volume: Int) {
        val boundedVolume = volume.coerceIn(0, MAX_RADIO_VOLUME)
        dabReceiver.setVolume(boundedVolume)
        if (state.value.modulation == RadioModulation.DAB_PLUS) {
            receiver.setVolume(boundedVolume)
            mutableState.value = state.value.copy(volume = boundedVolume)
            return
        }
        update { receiver.setVolume(boundedVolume) }
    }

    override fun setTunerGain(gainDb: Double) {
        enqueueBackend { setTunerGainNow(gainDb) }
    }

    private fun setTunerGainNow(gainDb: Double) {
        if (closed || !gainDb.isFinite()) return
        val clamped = gainDb.coerceIn(0.0, 50.0)
        receiver.setTunerGain(clamped)
        mutableState.value = state.value.copy(tunerGainDb = clamped)
    }

    override fun setDirectSamplingMode(mode: Int) {
        enqueueBackend { setDirectSamplingModeNow(mode) }
    }

    private fun setDirectSamplingModeNow(mode: Int) {
        if (closed) return
        val clamped = mode.coerceIn(0, 2)
        receiver.setDirectSamplingMode(clamped)
        mutableState.value = state.value.copy(directSamplingMode = clamped)
    }

    override fun setEmergencyWatchEnabled(enabled: Boolean) {
        enqueueBackend { setEmergencyWatchEnabledNow(enabled) }
    }

    private fun setEmergencyWatchEnabledNow(enabled: Boolean) {
        if (closed) return
        val current = state.value
        if (!enabled) {
            emergencyWatchRequested = false
            receiver.setEmergencyWatchEnabled(false)
            if (current.modulation == RadioModulation.DAB_PLUS && emergencyDabReturnState == null) {
                emergencyWatchJob?.cancel()
                emergencyWatchJob = null
                mutableState.value = current.copy(
                    emergencyWatchEnabled = false,
                    statusMessage = "Channel 16 priority disabled",
                )
                return
            }
            if (emergencyDabReturnState != null && current.emergencyChannelActive) {
                mutableState.value = current.copy(
                    emergencyWatchEnabled = false,
                    statusMessage = "Channel 16 priority disabled; current emergency reception will finish before DAB resumes",
                )
            } else {
                emergencyWatchJob?.cancel()
                emergencyWatchJob = null
                mutableState.value = receiver.snapshot().withUiStateFrom(current).copy(
                    spectrum = current.spectrum,
                    bandSpectrum = current.bandSpectrum,
                    isScanningBand = current.isScanningBand,
                    emergencyWatchEnabled = false,
                )
            }
            return
        }
        if (!current.isRunning || current.isScanningDab || current.isScanningBand) {
            mutableState.value = current.copy(
                statusMessage = "Start analogue or DAB+ playback before enabling Channel 16 priority checks",
            )
            return
        }
        emergencyWatchRequested = true
        if (current.modulation != RadioModulation.DAB_PLUS && current.emergencyWatchAvailable) {
            receiver.setEmergencyWatchEnabled(true)
        }
        mutableState.value = current.copy(
            emergencyWatchEnabled = true,
            emergencyWatchAvailable = true,
            statusMessage = "Channel 16 priority enabled; brief periodic checks may interrupt playback",
        )
        startEmergencyWatchMonitor()
    }

    private fun startEmergencyWatchMonitor() {
        if (emergencyWatchJob?.isActive == true) return
        emergencyWatchJob = scope.launch {
            while (isActive && !closed && (emergencyWatchRequested || emergencyDabReturnState != null)) {
                delay(emergencyCheckIntervalMs)
                val current = state.value
                if (!current.isRunning || current.isScanningDab || current.isScanningBand) continue
                if (current.modulation == RadioModulation.DAB_PLUS) {
                    checkEmergencyWhileOnDab(current)
                } else if (kotlin.math.abs(current.frequencyMHz - EMERGENCY_CHANNEL_FREQUENCY_MHZ) > 1.0 &&
                    !current.emergencyChannelActive) {
                    val signalFound = receiver.probeEmergencyChannel(resumePrevious = true)
                    if (signalFound) {
                        publishEmergencyReceiverSnapshot(current)
                        waitForEmergencySignalEnd()
                    } else {
                        publishEmergencyReceiverSnapshot(current)
                    }
                }
            }
        }
    }

    private suspend fun checkEmergencyWhileOnDab(current: RadioState) {
        dabReceiver.stop()
        dabPrepared = false
        val signalFound = receiver.probeEmergencyChannel(resumePrevious = false)
        if (signalFound) {
            emergencyDabReturnState = current
            mutableState.value = current.copy(
                frequencyMHz = EMERGENCY_CHANNEL_FREQUENCY_MHZ,
                modulation = RadioModulation.NARROW_FM,
                audioBandwidthKHz = MIN_AUDIO_BANDWIDTH_KHZ,
                emergencyWatchEnabled = emergencyWatchRequested,
                emergencyWatchAvailable = true,
                emergencyChannelActive = true,
                statusMessage = "Emergency signal detected; receiving marine Channel 16",
            )
            waitForEmergencySignalEnd()
        } else {
            resumeDabAfterEmergencyCheck(current)
        }
    }

    private suspend fun waitForEmergencySignalEnd() {
        while (currentCoroutineContext().isActive && !closed) {
            delay(250)
            val snapshot = receiver.snapshot()
            if (!snapshot.emergencyChannelActive) break
            val current = state.value
            mutableState.value = snapshot.withUiStateFrom(current).copy(
                emergencyWatchEnabled = emergencyWatchRequested,
                emergencyWatchAvailable = true,
                bandSpectrum = current.bandSpectrum,
                statusMessage = snapshot.statusMessage,
            )
        }
        val dabReturn = emergencyDabReturnState
        if (dabReturn != null && !closed) resumeDabAfterEmergencyCheck(dabReturn)
        else if (!closed) publishEmergencyReceiverSnapshot(state.value)
    }

    private fun resumeDabAfterEmergencyCheck(previous: RadioState) {
        receiver.setEmergencyWatchEnabled(false)
        receiver.setRunning(false)
        emergencyDabReturnState = null
        dabPrepared = false
        mutableState.value = previous.copy(
            isRunning = false,
            isScanningDab = false,
            emergencyWatchEnabled = emergencyWatchRequested,
            emergencyWatchAvailable = true,
            emergencyChannelActive = false,
            statusMessage = "Channel 16 check complete; resuming ${previous.selectedDabServiceId ?: "DAB+"}",
        )
        if (emergencyWatchRequested) startEmergencyWatchMonitor()
        startDabPlayback()
    }

    private fun publishEmergencyReceiverSnapshot(previous: RadioState) {
        val snapshot = receiver.snapshot()
        mutableState.value = snapshot.withUiStateFrom(previous).copy(
            emergencyWatchEnabled = emergencyWatchRequested || snapshot.emergencyWatchEnabled,
            emergencyWatchAvailable = snapshot.emergencyWatchAvailable || emergencyWatchRequested,
            bandSpectrum = previous.bandSpectrum,
            statusMessage = if (snapshot.emergencyChannelActive) snapshot.statusMessage else previous.statusMessage,
        )
    }

    override fun setAudioBandwidth(bandwidthKHz: Double) {
        enqueueBackend { setAudioBandwidthNow(bandwidthKHz) }
    }

    private fun setAudioBandwidthNow(bandwidthKHz: Double) {
        if (closed || state.value.modulation == RadioModulation.DAB_PLUS || !bandwidthKHz.isFinite()) return
        update {
            receiver.setAudioBandwidth(bandwidthKHz.coerceIn(MIN_AUDIO_BANDWIDTH_KHZ, MAX_AUDIO_BANDWIDTH_KHZ))
        }
    }

    override fun setAudioFilterBypassed(bypassed: Boolean) {
        enqueueBackend {
            if (closed) return@enqueueBackend
            receiver.setAudioFilterBypassed(bypassed)
            mutableState.value = state.value.copy(isAudioFilterBypassed = bypassed)
        }
    }

    override fun setRfBandwidth(bandwidthKHz: Double) {
        enqueueBackend { setRfBandwidthNow(bandwidthKHz) }
    }

    private fun setRfBandwidthNow(bandwidthKHz: Double) {
        if (closed || state.value.modulation == RadioModulation.DAB_PLUS || !bandwidthKHz.isFinite()) return
        val clamped = if (bandwidthKHz <= 0.0) 0.0 else bandwidthKHz.coerceIn(MIN_RF_BANDWIDTH_KHZ, MAX_RF_BANDWIDTH_KHZ)
        update {
            receiver.setRfBandwidth(clamped)
        }
        mutableState.value = state.value.copy(isAutoRfBandwidthEnabled = (bandwidthKHz <= 0.0))
    }

    override fun setFrequencyDeviation(deviationKHz: Double) {
        enqueueBackend { setFrequencyDeviationNow(deviationKHz) }
    }

    private fun setFrequencyDeviationNow(deviationKHz: Double) {
        if (closed || state.value.modulation == RadioModulation.DAB_PLUS || !deviationKHz.isFinite()) return
        val clamped = deviationKHz.coerceIn(MIN_FREQUENCY_DEVIATION_KHZ, MAX_FREQUENCY_DEVIATION_KHZ)
        update {
            receiver.setFrequencyDeviation(clamped)
        }
        mutableState.value = state.value.copy(isAutoDeviationEnabled = false)
    }

    override fun setAutoDeviationEnabled(enabled: Boolean) {
        enqueueBackend {
            if (closed || state.value.modulation == RadioModulation.DAB_PLUS) return@enqueueBackend
            mutableState.value = state.value.copy(isAutoDeviationEnabled = enabled)
            if (enabled) applyRecommendedDeviationNow()
        }
    }

    override fun setAutoRfBandwidthEnabled(enabled: Boolean) {
        enqueueBackend {
            if (closed || state.value.modulation == RadioModulation.DAB_PLUS) return@enqueueBackend
            mutableState.value = state.value.copy(isAutoRfBandwidthEnabled = enabled)
            if (enabled) applyRecommendedRfBandwidthNow()
        }
    }

    override fun applyRecommendedDeviation() {
        enqueueBackend { applyRecommendedDeviationNow() }
    }

    private fun applyRecommendedDeviationNow() {
        if (closed || state.value.modulation == RadioModulation.DAB_PLUS) return
        val recommended = defaultFrequencyDeviationForFrequency(state.value.frequencyMHz)
        update {
            receiver.setFrequencyDeviation(recommended)
        }
    }

    override fun applyRecommendedRfBandwidth() {
        enqueueBackend { applyRecommendedRfBandwidthNow() }
    }

    override fun applyAisPreset() {
        enqueueBackend {
            if (closed) return@enqueueBackend
            receiver.setDirectSamplingMode(0)
            receiver.tune(162.000)
            receiver.setModulation(RadioModulation.NARROW_FM)
            receiver.setVolume(0)
            receiver.setTunerGain(42.0)
            receiver.setAudioFilterBypassed(true)
            receiver.setAisDualChannelSplit(true)
            receiver.setRfBandwidth(25.0)
            receiver.setFrequencyDeviation(2.5)

            val current = state.value
            mutableState.value = current.copy(
                frequencyMHz = 162.000,
                modulation = RadioModulation.NARROW_FM,
                volume = 0,
                tunerGainDb = 42.0,
                isAudioFilterBypassed = true,
                isAisDualChannelSplit = true,
                rfBandwidthKHz = 25.0,
                frequencyDeviationKHz = 2.5,
                isAutoDeviationEnabled = false,
                isAutoRfBandwidthEnabled = false,
                directSamplingMode = 0,
                scanMinMHz = 156.0,
                scanMaxMHz = 162.025,
                selectedSpectrumBandName = "Marine VHF & AIS",
            )
        }
    }

    override fun setAisDualChannelSplit(enabled: Boolean) {
        enqueueBackend {
            if (closed) return@enqueueBackend
            receiver.setAisDualChannelSplit(enabled)
            mutableState.value = state.value.copy(isAisDualChannelSplit = enabled)
        }
    }

    private fun applyRecommendedRfBandwidthNow() {
        if (closed || state.value.modulation == RadioModulation.DAB_PLUS) return
        val recommended = defaultRfBandwidthForFrequency(state.value.frequencyMHz)
        update {
            receiver.setRfBandwidth(recommended)
        }
    }

    override fun autoAudioBandwidth() {
        enqueueBackend { autoAudioBandwidthNow() }
    }

    private fun autoAudioBandwidthNow() {
        val current = state.value
        if (closed || current.modulation == RadioModulation.DAB_PLUS || !current.isRunning || current.isScanningBand || current.spectrum == null) return
        receiver.autoAudioBandwidth()
        val updated = receiver.snapshot()
        mutableState.value = updated.withUiStateFrom(current).copy(
            emergencyWatchEnabled = emergencyWatchRequested || updated.emergencyWatchEnabled,
            emergencyWatchAvailable = updated.emergencyWatchAvailable || emergencyWatchRequested,
            spectrum = current.spectrum.takeIf {
                updated.isRunning && updated.frequencyMHz == current.frequencyMHz
            },
            bandSpectrum = current.bandSpectrum,
            isScanningBand = current.isScanningBand,
        )
    }

    override fun refreshSpectrum() {
        if (closed || closeRequested || !spectrumRefreshQueued.compareAndSet(false, true)) return
        scope.launch {
            try {
                if (!closed) refreshSpectrumNow()
            } catch (failure: Exception) {
                if (!closed) mutableState.value = state.value.copy(
                    statusMessage = "Spectrum refresh failed: ${failure.message ?: "receiver error"}",
                )
            } finally {
                spectrumRefreshQueued.set(false)
            }
        }
    }

    private fun refreshSpectrumNow() {
        if (closed) return
        val current = state.value
        if (current.modulation == RadioModulation.DAB_PLUS) return
        if (current.isScanningBand) return
        if (!current.isRunning) {
            if (current.spectrum != null) mutableState.value = current.copy(spectrum = null)
            return
        }
        val spectrum = receiver.spectrum()
        val updated = receiver.snapshot()
        mutableState.value = updated.withUiStateFrom(current).copy(
            emergencyWatchEnabled = emergencyWatchRequested || updated.emergencyWatchEnabled,
            emergencyWatchAvailable = updated.emergencyWatchAvailable || emergencyWatchRequested,
            spectrum = spectrum?.takeIf { updated.isRunning && it.centerFrequencyMHz == updated.frequencyMHz },
            bandSpectrum = current.bandSpectrum,
            isScanningBand = current.isScanningBand,
        )
    }

    override fun fineTune() {
        enqueueBackend { fineTuneNow() }
    }

    private fun fineTuneNow() {
        val current = state.value
        if (closed || current.modulation == RadioModulation.DAB_PLUS || !current.isRunning || current.spectrum == null) return
        receiver.setEmergencyWatchEnabled(false)
        emergencyWatchRequested = false
        emergencyWatchJob?.cancel()
        emergencyWatchJob = null
        receiver.fineTune()
        val updated = receiver.snapshot()
        mutableState.value = updated.withUiStateFrom(current).copy(
            spectrum = null,
            bandSpectrum = current.bandSpectrum,
            emergencyWatchEnabled = false,
        )
    }

    override fun scanFullBand() {
        val current = state.value
        if (closed || closeRequested || current.modulation == RadioModulation.DAB_PLUS ||
            !bandScanRequested.compareAndSet(false, true)) return
        bandScanCancellationRequested.set(false)
        enqueueBackend {
            try {
                scanFullBandNow()
            } finally {
                bandScanRequested.set(false)
                if (state.value.isScanningBand) mutableState.value = state.value.copy(isScanningBand = false)
            }
        }
    }

    private fun scanFullBandNow() {
        if (closed || closeRequested || bandScanCancellationRequested.get() ||
            state.value.modulation == RadioModulation.DAB_PLUS) return
        var scan: BandSpectrumSnapshot? = null
        var failure: Exception? = null
        try {
            receiver.setEmergencyWatchEnabled(false)
            val scanToken = receiver.prepareFullBandScan()
            if (bandScanCancellationRequested.get() || closeRequested) {
                mutableState.value = state.value.copy(
                    isScanningBand = false,
                    statusMessage = if (closeRequested) state.value.statusMessage else "Band scan cancelled",
                )
                return
            }
            val startMHz = state.value.scanMinMHz
            val endMHz = state.value.scanMaxMHz
            val minInt = startMHz.toInt()
            val maxInt = endMHz.toInt()
            mutableState.value = state.value.copy(isScanningBand = true, statusMessage = "Scanning $minInt–$maxInt MHz…")
            scan = receiver.scanFullBand(scanToken, startMHz, endMHz)
        } catch (exception: Exception) {
            failure = exception
        }
        if (closed) return
        val previous = state.value
        val updated = try {
            receiver.snapshot()
        } catch (_: Exception) {
            previous
        }
        mutableState.value = updated.withUiStateFrom(previous).copy(
            emergencyWatchEnabled = emergencyWatchRequested || updated.emergencyWatchEnabled,
            emergencyWatchAvailable = updated.emergencyWatchAvailable || emergencyWatchRequested,
            isStarting = false,
            spectrum = null,
            bandSpectrum = scan?.takeUnless { bandScanCancellationRequested.get() } ?: previous.bandSpectrum,
            isScanningBand = false,
            statusMessage = if (bandScanCancellationRequested.get()) {
                "Band scan cancelled"
            } else if (failure != null) {
                "VHF scan failed: ${failure.message ?: "receiver error"}"
            } else {
                updated.statusMessage
            },
        )
    }

    override fun bandScanProgress(): Int? {
        if (closed || closeRequested || !state.value.isScanningBand || bandScanCancellationRequested.get()) return null
        return receiver.fullBandScanProgress()
    }

    override fun selectServiceBandForSpectrum(band: FrequencyServiceBand?) {
        if (band == null) {
            resetSpectrumRangeToFull()
        } else {
            enqueueBackend {
                if (closed) return@enqueueBackend
                val clampedMin = band.startMHz.coerceIn(MIN_RECEIVER_FREQUENCY_MHZ, MAX_RECEIVER_FREQUENCY_MHZ - 0.5)
                val clampedMax = band.endMHz.coerceIn(clampedMin + 0.5, MAX_RECEIVER_FREQUENCY_MHZ)
                val current = state.value
                val targetFreq = if (current.frequencyMHz !in clampedMin..clampedMax) {
                    (clampedMin + clampedMax) / 2.0
                } else {
                    current.frequencyMHz
                }
                tuneFrequencyNow(targetFreq)
                mutableState.value = state.value.copy(
                    scanMinMHz = clampedMin,
                    scanMaxMHz = clampedMax,
                    selectedSpectrumBandName = band.service,
                )
            }
        }
    }

    override fun setSpectrumRange(minMHz: Double, maxMHz: Double, serviceBandName: String?) {
        enqueueBackend {
            if (closed) return@enqueueBackend
            val clampedMin = minMHz.coerceIn(MIN_RECEIVER_FREQUENCY_MHZ, MAX_RECEIVER_FREQUENCY_MHZ - 0.5)
            val clampedMax = maxMHz.coerceIn(clampedMin + 0.5, MAX_RECEIVER_FREQUENCY_MHZ)
            mutableState.value = state.value.copy(
                scanMinMHz = clampedMin,
                scanMaxMHz = clampedMax,
                selectedSpectrumBandName = serviceBandName,
            )
        }
    }

    override fun resetSpectrumRangeToFull() {
        enqueueBackend {
            if (closed) return@enqueueBackend
            mutableState.value = state.value.copy(
                scanMinMHz = MIN_RECEIVER_FREQUENCY_MHZ,
                scanMaxMHz = MAX_RECEIVER_FREQUENCY_MHZ,
                selectedSpectrumBandName = null,
            )
        }
    }

    fun saveAisVessels() {
        vesselStore.save(state.value.aisVessels)
    }

    fun clearAisVessels() {
        mutableState.value = state.value.copy(aisVessels = emptyMap())
        vesselStore.save(emptyMap())
    }

    override fun close() {
        closeAsync()
    }

    fun closeAsync(onClosed: () -> Unit = {}) {
        if (closed || closeRequested) return
        closeRequested = true
        saveAisVessels()
        emergencyWatchJob?.cancel()
        emergencyWatchJob = null
        emergencyWatchRequested = false
        if (bandScanRequested.get() || state.value.isScanningBand) {
            bandScanCancellationRequested.set(true)
            receiver.cancelFullBandScan()
        }
        scope.launch {
            dabDiscoveryJob?.cancel()
            dabDiscoveryJob = null
            try {
                dabReceiver.close()
            } finally {
                try {
                    receiver.close()
                } finally {
                    closed = true
                    onClosed()
                    scope.cancel()
                    (backendDispatcher as? ExecutorCoroutineDispatcher)?.close()
                }
            }
        }
    }

    private fun enqueueBackend(operation: () -> Unit) {
        if (closed || closeRequested) return
        scope.launch {
            if (closed) return@launch
            try {
                operation()
            } catch (failure: Exception) {
                if (!closed) mutableState.value = state.value.copy(
                    statusMessage = "Receiver operation failed: ${failure.message ?: "backend error"}",
                )
            }
        }
    }

    private fun startDabPlayback() {
        val current = state.value
        if (closed || current.isRunning || current.isScanningDab) return
        val selectedService = current.dabServices.firstOrNull { it.id == current.selectedDabServiceId }
        if (selectedService == null) {
            mutableState.value = current.copy(statusMessage = "Discover services and select a service before pressing Start")
            return
        }
        if (dabPrepared) {
            playDabService(selectedService)
            return
        }
        val channelId = current.dabChannelId
        if (channelId == null) {
            mutableState.value = current.copy(statusMessage = "Select a DAB+ channel before pressing Start")
            return
        }
        val channel = DAB_BAND_III_CHANNELS.firstOrNull { it.id == channelId }
        if (channel == null) {
            mutableState.value = current.copy(statusMessage = "Unknown DAB+ channel $channelId")
            return
        }

        mutableState.value = current.copy(
            isScanningDab = true,
            statusMessage = "Preparing ${selectedService.label} on $channelId for playback…",
        )
        dabDiscoveryJob = scope.launch {
            try {
                val initialEnsemble = dabReceiver.discoverServices(channel.id)
                if (!isActive || closed) return@launch
                dabPrepared = true
                publishDabDiscovery(channel.id, initialEnsemble)
                val deadline = System.nanoTime() + DAB_DISCOVERY_TIMEOUT_NANOS
                while (isActive && !closed && System.nanoTime() < deadline) {
                    val ensemble = dabReceiver.refreshEnsemble()
                    if (ensemble != null) {
                        publishDabDiscovery(channel.id, ensemble)
                        val service = ensemble.services.firstOrNull { it.id == selectedService.id }
                        if (service != null) {
                            playDabService(service)
                            return@launch
                        }
                    }
                    delay(DAB_DISCOVERY_POLL_MILLIS)
                }
                if (closed || !isActive) return@launch
                releaseFailedDabSession()
                mutableState.value = state.value.copy(
                    isScanningDab = false,
                    statusMessage = "Selected DAB+ service was not found on $channelId; discover services and try again",
                )
            } catch (failure: Exception) {
                if (!isActive || closed) return@launch
                releaseFailedDabSession()
                if (!closed && isActive) mutableState.value = state.value.copy(
                    isRunning = false,
                    isScanningDab = false,
                    statusMessage = "DAB+ playback failed: ${failure.message ?: "embedded decoder error"}",
                )
            }
        }
    }

    private fun releaseFailedDabSession() {
        dabPrepared = false
        runCatching { dabReceiver.stop() }
    }

    private fun playDabService(service: DabService) {
        try {
            dabReceiver.playService(service)
            mutableState.value = state.value.copy(
                isRunning = true,
                isScanningDab = false,
                selectedDabServiceId = service.id,
                dabNowPlaying = null,
                statusMessage = "Playing ${service.label}",
            )
        } catch (failure: Exception) {
            releaseFailedDabSession()
            mutableState.value = state.value.copy(
                isRunning = false,
                isScanningDab = false,
                statusMessage = "DAB+ playback failed: ${failure.message ?: "stream error"}",
            )
        }
    }

    private fun publishDabDiscovery(channelId: String, ensemble: DabEnsemble) {
        if (closed) return
        val current = state.value
        val refreshedServices = ensemble.services.associateBy(DabService::id)
        val services = (current.dabServices + ensemble.services)
            .distinctBy(DabService::id)
            .map { old -> refreshedServices[old.id] ?: old }
        mutableState.value = current.copy(
            dabServices = services,
            dabEnsembleName = ensemble.label ?: current.dabEnsembleName,
            statusMessage = ensemble.status?.let(::formatDabStatus)
                ?: "Discovering DAB+ services on $channelId… ${services.size} found",
        )
    }

    private fun appendTrackPoint(existingTrack: List<GeoPoint>, lat: Double, lon: Double): List<GeoPoint> {
        if (lat == 0.0 && lon == 0.0) return existingTrack
        val last = existingTrack.lastOrNull()
        if (last != null &&
            kotlin.math.abs(last.lat - lat) < 1e-6 &&
            kotlin.math.abs(last.lon - lon) < 1e-6
        ) {
            return existingTrack
        }
        val next = existingTrack + GeoPoint(lat, lon)
        return if (next.size > MAX_VESSEL_TRACK_POINTS) next.takeLast(MAX_VESSEL_TRACK_POINTS) else next
    }

    private fun RadioState.withUiStateFrom(previous: RadioState): RadioState {
        val newVessel = parseAisVessel(aisMessage)
        val updatedVessels = if (newVessel != null) {
            val existing = previous.aisVessels[newVessel.mmsi]
            val merged = if (existing != null) {
                val updatedTrack = appendTrackPoint(existing.track, newVessel.latitude, newVessel.longitude)
                if (newVessel.msgType in listOf(1, 2, 3, 18)) {
                    // 1. Position Report (Type 1, 2, 3, 18): update position, speed, course, navStatus, track; preserve static metadata
                    existing.copy(
                        latitude = if (newVessel.latitude != 0.0) newVessel.latitude else existing.latitude,
                        longitude = if (newVessel.longitude != 0.0) newVessel.longitude else existing.longitude,
                        speedKnots = newVessel.speedKnots,
                        courseDegrees = newVessel.courseDegrees,
                        msgType = newVessel.msgType,
                        channel = newVessel.channel?.takeIf { it.isNotBlank() } ?: existing.channel,
                        navStatus = newVessel.navStatus ?: existing.navStatus,
                        track = updatedTrack,
                    )
                } else if (newVessel.msgType in listOf(5, 24)) {
                    // 2. Static Data (Type 5, 24): update vessel name, call sign, ship type, destination, IMO, dimensions, ETA, draught; preserve position, navStatus & track
                    existing.copy(
                        msgType = newVessel.msgType,
                        vesselName = newVessel.vesselName?.takeIf { it.isNotBlank() } ?: existing.vesselName,
                        callSign = newVessel.callSign?.takeIf { it.isNotBlank() } ?: existing.callSign,
                        shipType = if (newVessel.shipType > 0) newVessel.shipType else existing.shipType,
                        destination = newVessel.destination?.takeIf { it.isNotBlank() } ?: existing.destination,
                        imoNumber = if (newVessel.imoNumber > 0L) newVessel.imoNumber else existing.imoNumber,
                        dimensionString = newVessel.dimensionString?.takeIf { it.isNotBlank() } ?: existing.dimensionString,
                        epfdFixType = if (newVessel.epfdFixType > 0) newVessel.epfdFixType else existing.epfdFixType,
                        etaString = newVessel.etaString?.takeIf { it.isNotBlank() } ?: existing.etaString,
                        draughtMeters = if (newVessel.draughtMeters > 0.0) newVessel.draughtMeters else existing.draughtMeters,
                        dte = newVessel.dte,
                        aisVersion = newVessel.aisVersion,
                        channel = newVessel.channel?.takeIf { it.isNotBlank() } ?: existing.channel,
                    )
                } else {
                    existing.copy(
                        latitude = if (newVessel.latitude != 0.0) newVessel.latitude else existing.latitude,
                        longitude = if (newVessel.longitude != 0.0) newVessel.longitude else existing.longitude,
                        speedKnots = if (newVessel.speedKnots != 0.0) newVessel.speedKnots else existing.speedKnots,
                        courseDegrees = if (newVessel.courseDegrees != 0.0) newVessel.courseDegrees else existing.courseDegrees,
                        msgType = newVessel.msgType,
                        vesselName = newVessel.vesselName?.takeIf { it.isNotBlank() } ?: existing.vesselName,
                        callSign = newVessel.callSign?.takeIf { it.isNotBlank() } ?: existing.callSign,
                        shipType = if (newVessel.shipType > 0) newVessel.shipType else existing.shipType,
                        destination = newVessel.destination?.takeIf { it.isNotBlank() } ?: existing.destination,
                        channel = newVessel.channel?.takeIf { it.isNotBlank() } ?: existing.channel,
                        navStatus = newVessel.navStatus ?: existing.navStatus,
                        track = updatedTrack,
                    )
                }
            } else {
                newVessel
            }
            previous.aisVessels + (merged.mmsi to merged)
        } else {
            previous.aisVessels
        }
        return copy(
            scanMinMHz = previous.scanMinMHz,
            scanMaxMHz = previous.scanMaxMHz,
            selectedSpectrumBandName = previous.selectedSpectrumBandName,
            isAutoDeviationEnabled = previous.isAutoDeviationEnabled,
            isAutoRfBandwidthEnabled = previous.isAutoRfBandwidthEnabled,
            isAudioFilterBypassed = previous.isAudioFilterBypassed,
            isAisDualChannelSplit = previous.isAisDualChannelSplit,
            tunerGainDb = previous.tunerGainDb,
            directSamplingMode = previous.directSamplingMode,
            aisVessels = updatedVessels,
        )
    }

    private fun update(operation: () -> Unit) {
        if (closed) return
        val previous = state.value
        operation()
        val updated = receiver.snapshot()
        val spectrum = previous.spectrum.takeIf {
            updated.isRunning && previous.isRunning && updated.frequencyMHz == previous.frequencyMHz
        }
        mutableState.value = updated.withUiStateFrom(previous).copy(
            emergencyWatchEnabled = emergencyWatchRequested || updated.emergencyWatchEnabled,
            emergencyWatchAvailable = updated.emergencyWatchAvailable || emergencyWatchRequested,
            spectrum = spectrum,
            bandSpectrum = previous.bandSpectrum,
            isScanningBand = previous.isScanningBand,
        )
    }

    private fun formatDabStatus(message: String): String {
        return if (message.contains("udev", ignoreCase = true) ||
            (message.contains("device permissions", ignoreCase = true) && message.contains("rtl-sdr.rules", ignoreCase = true))
        ) {
            "Windows denied RTL-SDR access. Close other receivers and radio tests, then reconnect the dongle and retry. Check WinUSB in Device Manager if this persists."
        } else {
            message
        }
    }

    private fun isDabErrorStatus(message: String): Boolean =
        listOf("error", "failed", "denied", "unavailable", "WinUSB", "no RTL-SDR", "device is already in use")
            .any { message.contains(it, ignoreCase = true) }

    private companion object {
        const val DEFAULT_DAB_CHANNEL_ID = "11C"
        const val DAB_DISCOVERY_POLL_MILLIS = 200L
        const val DAB_DISCOVERY_TIMEOUT_NANOS = 15_000_000_000L
        const val DAB_DISCOVERY_QUIET_NANOS = 1_000_000_000L
        const val MAX_VESSEL_TRACK_POINTS = 500
    }
}