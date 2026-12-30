package org.example.radio

import java.io.IOException


internal class NativeRadioReceiver private constructor() : ReceiverBackend {
    @Volatile
    private var handle = nativeCreate()

    @Synchronized
    override fun snapshot(): RadioState {
        ensureOpen()
        val values = nativeSnapshot(handle).split('|')
        check(values.size == 13) { "Unexpected native receiver state: found ${values.size} items instead of 13" }
        val running = values[0].toBooleanStrict()
        return RadioState(
            isRunning = running,
            frequencyMHz = values[1].toDouble(),
            volume = values[2].toInt(),
            backendName = values[3],
            statusMessage = values[4],
            audioBandwidthKHz = values[5].toDouble(),
            rfBandwidthKHz = values[6].toDouble(),
            frequencyDeviationKHz = values[7].toDouble(),
            modulation = RadioModulation.fromNativeCode(values[8].toInt()),
            emergencyWatchEnabled = values[9].toBooleanStrict(),
            emergencyWatchAvailable = values[10].toBooleanStrict(),
            emergencyChannelActive = values[11].toBooleanStrict(),
            rds = if (running) parseRds(values[12]) else null,
        )
    }

    @Synchronized
    override fun spectrum(): SpectrumSnapshot? {
        ensureOpen()
        val encoded = nativeSpectrum(handle)
        if (encoded.isBlank()) return null
        val separator = encoded.indexOf(';')
        if (separator <= 0) return null
        return try {
            val centerFrequencyMHz = encoded.substring(0, separator).toDouble()
            val powerDb = encoded.substring(separator + 1).split(',').map(String::toFloat)
            if (powerDb.isEmpty()) null else SpectrumSnapshot(centerFrequencyMHz, powerDb)
        } catch (_: NumberFormatException) {
            null
        }
    }

    @Synchronized
    override fun setRunning(running: Boolean) {
        ensureOpen()
        nativeSetRunning(handle, running)
    }

    @Synchronized
    override fun tune(frequencyMHz: Double) {
        ensureOpen()
        nativeTune(handle, frequencyMHz)
    }

    @Synchronized
    override fun setModulation(modulation: RadioModulation) {
        ensureOpen()
        nativeSetModulation(handle, modulation.nativeCode)
    }

    @Synchronized
    override fun setAudioBandwidth(bandwidthKHz: Double) {
        ensureOpen()
        nativeSetAudioBandwidth(handle, bandwidthKHz)
    }

    @Synchronized
    override fun setRfBandwidth(bandwidthKHz: Double) {
        ensureOpen()
        nativeSetRfBandwidth(handle, bandwidthKHz)
    }

    @Synchronized
    override fun setFrequencyDeviation(deviationKHz: Double) {
        ensureOpen()
        nativeSetFrequencyDeviation(handle, deviationKHz)
    }

    @Synchronized
    override fun setVolume(volume: Int) {
        ensureOpen()
        nativeSetVolume(handle, volume)
    }

    @Synchronized
    override fun setEmergencyWatchEnabled(enabled: Boolean): Boolean {
        ensureOpen()
        return nativeSetEmergencyWatchEnabled(handle, enabled)
    }

    @Synchronized
    override fun probeEmergencyChannel(resumePrevious: Boolean): Boolean {
        ensureOpen()
        return nativeProbeEmergencyChannel(handle, resumePrevious)
    }

    @Synchronized
    override fun autoAudioBandwidth(): Double? {
        ensureOpen()
        return nativeAutoAudioBandwidth(handle).takeIf { it.isFinite() && it in 2.5..15.0 }
    }

    @Synchronized
    override fun fineTune(): Double? {
        ensureOpen()
        val frequencyMHz = nativeFineTune(handle)
        return frequencyMHz.takeIf { it.isFinite() && it in MIN_RECEIVER_FREQUENCY_MHZ..MAX_RECEIVER_FREQUENCY_MHZ }
    }

    @Synchronized
    override fun scanFullBand(): BandSpectrumSnapshot? {
        return scanFullBand(prepareFullBandScan())
    }

    @Synchronized
    override fun prepareFullBandScan(): Long {
        ensureOpen()
        return nativePrepareFullBandScan(handle)
    }

    @Synchronized
    override fun scanFullBand(scanToken: Long): BandSpectrumSnapshot? {
        ensureOpen()
        val encoded = nativeScanFullBand(handle, scanToken)
        if (encoded.isBlank()) return null
        return try {
            val powerDb = encoded.split(',').map(String::toFloat)
            if (powerDb.isEmpty()) null else BandSpectrumSnapshot(powerDb)
        } catch (_: NumberFormatException) {
            null
        }
    }

    override fun cancelFullBandScan() {
        val currentHandle = handle
        if (currentHandle != 0L) nativeCancelFullBandScan(currentHandle)
    }

    override fun fullBandScanProgress(): Int? {
        val currentHandle = handle
        if (currentHandle == 0L) return null
        return nativeFullBandScanProgress(currentHandle).takeIf { it in 0..100 }
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

    private fun ensureOpen() {
        check(handle != 0L) { "Native receiver is closed" }
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeSetRunning(handle: Long, running: Boolean)
    private external fun nativeTune(handle: Long, frequencyMHz: Double)
    private external fun nativeSetModulation(handle: Long, modulation: Int)
    private external fun nativeSetAudioBandwidth(handle: Long, bandwidthKHz: Double)
    private external fun nativeSetRfBandwidth(handle: Long, bandwidthKHz: Double)
    private external fun nativeSetFrequencyDeviation(handle: Long, deviationKHz: Double)
    private external fun nativeSetVolume(handle: Long, volume: Int)
    private external fun nativeSetEmergencyWatchEnabled(handle: Long, enabled: Boolean): Boolean
    private external fun nativeProbeEmergencyChannel(handle: Long, resumePrevious: Boolean): Boolean
    private external fun nativeAutoAudioBandwidth(handle: Long): Double
    private external fun nativeSnapshot(handle: Long): String
    private external fun nativeSpectrum(handle: Long): String
    private external fun nativeFineTune(handle: Long): Double
    private external fun nativeScanFullBand(handle: Long, scanToken: Long): String
    private external fun nativePrepareFullBandScan(handle: Long): Long
    private external fun nativeCancelFullBandScan(handle: Long)
    private external fun nativeFullBandScanProgress(handle: Long): Int

    companion object {
        fun createOrUnavailable(): ReceiverBackend {
            return try {
                NativeRadioLibrary.load()
                NativeRadioReceiver()
            } catch (failure: IOException) {
                UnavailableRadioReceiver("Native receiver unavailable: ${failure.message}")
            } catch (failure: LinkageError) {
                UnavailableRadioReceiver("Native receiver unavailable: ${failure.message ?: "library load failed"}")
            } catch (failure: SecurityException) {
                UnavailableRadioReceiver("Native receiver unavailable: ${failure.message ?: "library access denied"}")
            }
        }

    }
}

