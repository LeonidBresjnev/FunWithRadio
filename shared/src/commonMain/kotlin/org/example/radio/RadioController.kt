package org.example.radio

import androidx.compose.runtime.State

const val MIN_RECEIVER_FREQUENCY_MHZ = 20.0
const val MAX_ANALOG_RECEIVER_FREQUENCY_MHZ = 240.0
const val MAX_RECEIVER_FREQUENCY_MHZ = 240.0
const val MIN_AUDIO_BANDWIDTH_KHZ = 2.5
const val MAX_AUDIO_BANDWIDTH_KHZ = 75.0
const val MIN_RF_BANDWIDTH_KHZ = 5.0
const val MAX_RF_BANDWIDTH_KHZ = 250.0
const val MIN_FREQUENCY_DEVIATION_KHZ = 1.0
const val MAX_FREQUENCY_DEVIATION_KHZ = 100.0
const val MAX_RADIO_VOLUME = 100





val FREQUENCY_SERVICE_BANDS = listOf(
    FrequencyServiceBand(20.0, 26.965, "Shortwave (HF) & Amateur 15m/12m", RadioModulation.AM, "International broadcast, marine HF & amateur SSB/CW", 0xFF3B82F6, defaultAudioBandwidthKHz = 5.0, defaultRfBandwidthKHz = 5.0, defaultFrequencyDeviationKHz = 0.0),
    FrequencyServiceBand(26.965, 27.405, "CB Radio (Truckers / 11m Band)", RadioModulation.NARROW_FM, "License-free 40-channel walkie-talkie & trucker band", 0xFFF59E0B, defaultAudioBandwidthKHz = 3.0, defaultRfBandwidthKHz = 12.5, defaultFrequencyDeviationKHz = 2.5),
    FrequencyServiceBand(27.405, 28.0, "Business Radio & RC Control", RadioModulation.NARROW_FM, "Land mobile business radio, paging & RC models", 0xFF8B5CF6, defaultAudioBandwidthKHz = 3.0, defaultRfBandwidthKHz = 12.5, defaultFrequencyDeviationKHz = 2.5),
    FrequencyServiceBand(28.0, 29.7, "Amateur Radio (10m Band)", RadioModulation.NARROW_FM, "Long-distance HF amateur radio (SSB, CW & FM)", 0xFF10B981, defaultAudioBandwidthKHz = 3.0, defaultRfBandwidthKHz = 12.5, defaultFrequencyDeviationKHz = 2.5),
    FrequencyServiceBand(29.7, 50.0, "Military VHF Low Band & Business", RadioModulation.NARROW_FM, "VHF Low Band tactical military, industrial & ISM (40.68 MHz)", 0xFFEF4444, defaultAudioBandwidthKHz = 3.0, defaultRfBandwidthKHz = 25.0, defaultFrequencyDeviationKHz = 5.0),
    FrequencyServiceBand(50.0, 52.0, "Amateur Radio (6m Magic Band)", RadioModulation.NARROW_FM, "VHF amateur radio known for Sporadic-E propagation", 0xFF14B8A6, defaultAudioBandwidthKHz = 3.0, defaultRfBandwidthKHz = 12.5, defaultFrequencyDeviationKHz = 2.5),
    FrequencyServiceBand(52.0, 68.0, "Defense & Government Networks", RadioModulation.NARROW_FM, "Defense & special radio networks (legacy TV Ch 3-4)", 0xFFEC4899, defaultAudioBandwidthKHz = 3.0, defaultRfBandwidthKHz = 25.0, defaultFrequencyDeviationKHz = 5.0),
    FrequencyServiceBand(68.0, 87.5, "Land Mobile Business & Utilities", RadioModulation.NARROW_FM, "Contractors, cranes, utilities, rail & dispatchers", 0xFFEAB308, defaultAudioBandwidthKHz = 3.0, defaultRfBandwidthKHz = 12.5, defaultFrequencyDeviationKHz = 2.5),
    FrequencyServiceBand(87.5, 108.0, "FM Broadcast Music Radio", RadioModulation.WIDE_FM, "Wideband FM audio", 0xFF48A9A6, defaultAudioBandwidthKHz = 15.0, defaultRfBandwidthKHz = 200.0, defaultFrequencyDeviationKHz = 75.0),
    FrequencyServiceBand(108.0, 117.975, "Aircraft Navigation (VOR / ILS)", RadioModulation.AM, "Beacon signals; no navigation decoding", 0xFF6C8AE4, defaultAudioBandwidthKHz = 5.0, defaultRfBandwidthKHz = 10.0, defaultFrequencyDeviationKHz = 0.0),
    FrequencyServiceBand(118.0, 137.0, "Civil Airband", RadioModulation.AM, "Air-to-ground voice and ATIS", 0xFFE7A34B, defaultAudioBandwidthKHz = 5.0, defaultRfBandwidthKHz = 8.33, defaultFrequencyDeviationKHz = 0.0),
    FrequencyServiceBand(137.0, 138.0, "Weather Satellites (NOAA / Meteor APT)", RadioModulation.NARROW_FM, "Satellite APT/telemetry decoding not included", 0xFF9B72CF, defaultAudioBandwidthKHz = 15.0, defaultRfBandwidthKHz = 40.0, defaultFrequencyDeviationKHz = 17.0),
    FrequencyServiceBand(138.0, 144.0, "Military Aviation & Defense", RadioModulation.NARROW_FM, "Mode varies; reception subject to local law", 0xFFCF6679, defaultAudioBandwidthKHz = 3.0, defaultRfBandwidthKHz = 12.5, defaultFrequencyDeviationKHz = 2.5),
    FrequencyServiceBand(144.0, 146.0, "Amateur Radio (2m Band - Voice & APRS)", RadioModulation.NARROW_FM, "NFM voice & digital APRS", 0xFF74B866, defaultAudioBandwidthKHz = 3.0, defaultRfBandwidthKHz = 12.5, defaultFrequencyDeviationKHz = 2.5),
    FrequencyServiceBand(146.0, 156.0, "Business Radio, Land Mobile & Rail", RadioModulation.NARROW_FM, "NFM voice land mobile and rail", 0xFFD19A66, defaultAudioBandwidthKHz = 2.5, defaultRfBandwidthKHz = 12.5, defaultFrequencyDeviationKHz = 2.5),
    FrequencyServiceBand(156.0, 162.025, "Marine VHF & AIS", RadioModulation.NARROW_FM, "Marine VHF voice & AIS data", 0xFF4F86C6, defaultAudioBandwidthKHz = 2.5, defaultRfBandwidthKHz = 15.0, defaultFrequencyDeviationKHz = 2.5),
    FrequencyServiceBand(162.025, 174.0, "Land Mobile Business & Paging", RadioModulation.NARROW_FM, "Land mobile commercial paging & dispatch", 0xFFE5C07B, defaultAudioBandwidthKHz = 2.5, defaultRfBandwidthKHz = 12.5, defaultFrequencyDeviationKHz = 2.5),
    FrequencyServiceBand(174.0, 240.0, "DAB+ Digital Radio (VHF Band III)", RadioModulation.DAB_PLUS, "Band III ensembles; select a valid channel and discovered service", 0xFF9B59B6, defaultAudioBandwidthKHz = 15.0, defaultRfBandwidthKHz = 1536.0, defaultFrequencyDeviationKHz = 0.0),
)
val DAB_BAND_III_CHANNELS = listOf(
    DabChannel("5A", 174.928), DabChannel("5B", 176.640), DabChannel("5C", 178.352), DabChannel("5D", 180.064),
    DabChannel("6A", 181.936), DabChannel("6B", 183.648), DabChannel("6C", 185.360), DabChannel("6D", 187.072),
    DabChannel("7A", 188.928), DabChannel("7B", 190.640), DabChannel("7C", 192.352), DabChannel("7D", 194.064),
    DabChannel("8A", 195.936), DabChannel("8B", 197.648), DabChannel("8C", 199.360), DabChannel("8D", 201.072),
    DabChannel("9A", 202.928), DabChannel("9B", 204.640), DabChannel("9C", 206.352), DabChannel("9D", 208.064),
    DabChannel("10A", 209.936), DabChannel("10B", 211.648), DabChannel("10C", 213.360), DabChannel("10D", 215.072),
    DabChannel("11A", 216.928), DabChannel("11B", 218.640), DabChannel("11C", 220.352), DabChannel("11D", 222.064),
    DabChannel("12A", 223.936), DabChannel("12B", 225.648), DabChannel("12C", 227.360), DabChannel("12D", 229.072),
    DabChannel("13A", 230.784), DabChannel("13B", 232.496), DabChannel("13C", 234.208), DabChannel("13D", 235.776),
    DabChannel("13E", 237.488), DabChannel("13F", 239.200),
)

fun dabChannelForFrequency(frequencyMHz: Double): DabChannel? =
    DAB_BAND_III_CHANNELS.firstOrNull { kotlin.math.abs(it.centerFrequencyMHz - frequencyMHz) <= 0.05 }

fun defaultModulationForFrequency(frequencyMHz: Double): RadioModulation =
    FREQUENCY_SERVICE_BANDS.firstOrNull { (val startMHz, val endMHz) ->
        frequencyMHz >= startMHz &&
            (frequencyMHz < endMHz || endMHz== MAX_RECEIVER_FREQUENCY_MHZ && frequencyMHz ==endMHz)
    }
        ?.defaultModulation ?: RadioModulation.NARROW_FM

fun defaultAudioBandwidthForFrequency(frequencyMHz: Double): Double =
    FREQUENCY_SERVICE_BANDS.firstOrNull { (val startMHz, val endMHz) ->
        frequencyMHz >= startMHz &&
            (frequencyMHz < endMHz || endMHz == MAX_RECEIVER_FREQUENCY_MHZ && frequencyMHz == endMHz)
    }
        ?.defaultAudioBandwidthKHz ?: 15.0

fun defaultRfBandwidthForFrequency(frequencyMHz: Double): Double =
    FREQUENCY_SERVICE_BANDS.firstOrNull { (val startMHz, val endMHz) ->
        frequencyMHz >= startMHz &&
            (frequencyMHz < endMHz || endMHz == MAX_RECEIVER_FREQUENCY_MHZ && frequencyMHz == endMHz)
    }
        ?.defaultRfBandwidthKHz ?: 200.0

fun defaultFrequencyDeviationForFrequency(frequencyMHz: Double): Double =
    FREQUENCY_SERVICE_BANDS.firstOrNull { (val startMHz, val endMHz) ->
        frequencyMHz >= startMHz &&
            (frequencyMHz < endMHz || endMHz == MAX_RECEIVER_FREQUENCY_MHZ && frequencyMHz == endMHz)
    }
        ?.defaultFrequencyDeviationKHz ?: 75.0

interface RadioController {
    val state: State<RadioState>

    fun start()
    fun stop()
    fun tuneFrequency(frequencyMHz: Double)
    fun setModulation(modulation: RadioModulation)
    fun setVolume(volume: Int)
    fun setTunerGain(gainDb: Double)
    fun setDirectSamplingMode(mode: Int)
    fun setEmergencyWatchEnabled(enabled: Boolean)
    fun setAudioBandwidth(bandwidthKHz: Double)
    fun setAudioFilterBypassed(bypassed: Boolean)
    fun setRfBandwidth(bandwidthKHz: Double)
    fun setFrequencyDeviation(deviationKHz: Double)
    fun setAutoDeviationEnabled(enabled: Boolean)
    fun setAutoRfBandwidthEnabled(enabled: Boolean)
    fun applyRecommendedDeviation()
    fun applyRecommendedRfBandwidth()
    fun applyAisPreset()
    fun autoAudioBandwidth()
    fun refreshSpectrum()
    fun fineTune()
    fun selectServiceBandForSpectrum(band: FrequencyServiceBand?)
    fun setSpectrumRange(minMHz: Double, maxMHz: Double, serviceBandName: String? = null)
    fun resetSpectrumRangeToFull()
    fun scanFullBand()
    fun bandScanProgress(): Int? = null
    fun scanDabServices()
    fun refreshDabMetadata()
    fun selectDabChannel(channelId: String)
    fun selectDabService(serviceId: String)
}