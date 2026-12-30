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

private const val EMERGENCY_CHECK_INTERVAL_MS = 30_000L
private const val EMERGENCY_CHANNEL_FREQUENCY_MHZ = 156.8

internal class RadioViewModel(
    private val receiver: ReceiverBackend,
    private val dabReceiver: DabReceiverBackend = WelleDabBackend(),
    private val backendDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    private val emergencyCheckIntervalMs: Long = EMERGENCY_CHECK_INTERVAL_MS,
) : RadioController, AutoCloseable {
    private val mutableState = mutableStateOf(receiver.snapshot())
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
        if (clampedFrequency > MAX_ANALOG_RECEIVER_FREQUENCY_MHZ) {
            if (state.value.modulation == RadioModulation.DAB_PLUS || dabPrepared || state.value.isScanningDab) {
                dabReceiver.stop()
            }
            update {
                receiver.setRunning(false)
                receiver.tune(MAX_ANALOG_RECEIVER_FREQUENCY_MHZ)
            }
            mutableState.value = state.value.copy(
                frequencyMHz = clampedFrequency,
                modulation = RadioModulation.DAB_PLUS,
                statusMessage = dabChannelForFrequency(clampedFrequency)?.let { "DAB channel ${it.id} selected; discover services" }
                    ?: "Choose a DAB channel centre, such as 220.352 MHz (11C)",
                spectrum = null,
                dabServices = emptyList(),
                dabChannelId = dabChannelForFrequency(clampedFrequency)?.id,
                dabEnsembleName = null,
                selectedDabServiceId = null,
                dabNowPlaying = null,
            )
            return
        }
        dabReceiver.stop()
        val mod = defaultModulationForFrequency(clampedFrequency)
        val audioBw = defaultAudioBandwidthForFrequency(clampedFrequency)
        val dev = defaultFrequencyDeviationForFrequency(clampedFrequency)
        val rfBw = defaultRfBandwidthForFrequency(clampedFrequency)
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
        tuneFrequencyNow(channel.centerFrequencyMHz)
    }

    override fun setModulation(modulation: RadioModulation) {
        enqueueBackend { setModulationNow(modulation) }
    }

    private fun setModulationNow(modulation: RadioModulation) {
        if (closed || state.value.modulation == modulation) return
        if (modulation == RadioModulation.DAB_PLUS) {
            val channel = dabChannelForFrequency(state.value.frequencyMHz)
                ?: DAB_BAND_III_CHANNELS.first { it.id == DEFAULT_DAB_CHANNEL_ID }
            tuneFrequencyNow(channel.centerFrequencyMHz)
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
                mutableState.value = receiver.snapshot().copy(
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
            mutableState.value = snapshot.copy(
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
        mutableState.value = snapshot.copy(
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
        mutableState.value = updated.copy(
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
        mutableState.value = updated.copy(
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
        if (closed || state.value.modulation == RadioModulation.DAB_PLUS || !state.value.isRunning || state.value.spectrum == null) return
        receiver.setEmergencyWatchEnabled(false)
        emergencyWatchRequested = false
        emergencyWatchJob?.cancel()
        emergencyWatchJob = null
        receiver.fineTune()
        val updated = receiver.snapshot()
        mutableState.value = updated.copy(
            spectrum = null,
            bandSpectrum = state.value.bandSpectrum,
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
            mutableState.value = state.value.copy(isScanningBand = true, statusMessage = "Scanning 80–240 MHz…")
            scan = receiver.scanFullBand(scanToken)
        } catch (exception: Exception) {
            failure = exception
        }
        if (closed) return
        val updated = try {
            receiver.snapshot()
        } catch (_: Exception) {
            state.value
        }
        mutableState.value = updated.copy(
            emergencyWatchEnabled = emergencyWatchRequested || updated.emergencyWatchEnabled,
            emergencyWatchAvailable = updated.emergencyWatchAvailable || emergencyWatchRequested,
            isStarting = false,
            spectrum = null,
            bandSpectrum = scan?.takeUnless { bandScanCancellationRequested.get() } ?: state.value.bandSpectrum,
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

    override fun close() {
        closeAsync()
    }

    fun closeAsync(onClosed: () -> Unit = {}) {
        if (closed || closeRequested) return
        closeRequested = true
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

    private fun update(operation: () -> Unit) {
        if (closed) return
        val previous = state.value
        operation()
        val updated = receiver.snapshot()
        val spectrum = previous.spectrum.takeIf {
            updated.isRunning && previous.isRunning && updated.frequencyMHz == previous.frequencyMHz
        }
        mutableState.value = updated.copy(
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
    }
}