package org.example.radio

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun App(controller: RadioController) {
    val state by controller.state
    val isDabMode = state.modulation == RadioModulation.DAB_PLUS
    val isAnalogueMode = !isDabMode
    var frequencyInput by remember { mutableStateOf(state.frequencyMHz.toString()) }
    var frequencyInputEdited by remember { mutableStateOf(false) }
    var bandwidthInput by remember { mutableStateOf(audioBandwidthLabel(state.audioBandwidthKHz)) }
    var bandwidthInputEdited by remember { mutableStateOf(false) }
    var volumeSliderValue by remember { mutableStateOf(state.volume.toFloat()) }
    var frequencySliderValue by remember { mutableStateOf(state.frequencyMHz.toFloat()) }
    var dabChannelMenuExpanded by remember { mutableStateOf(false) }
    var dabServicesDialogVisible by remember { mutableStateOf(false) }
    var selectedDabChannelId by remember { mutableStateOf(state.dabChannelId ?: "11C") }

    LaunchedEffect(state.frequencyMHz) {
        if (!frequencyInputEdited) frequencyInput = state.frequencyMHz.toString()
    }

    LaunchedEffect(state.audioBandwidthKHz) {
        if (!bandwidthInputEdited) bandwidthInput = audioBandwidthLabel(state.audioBandwidthKHz)
    }

    LaunchedEffect(state.volume) {
        volumeSliderValue = state.volume.toFloat()
    }

    LaunchedEffect(state.frequencyMHz) {
        frequencySliderValue = state.frequencyMHz.toFloat()
    }

    LaunchedEffect(state.dabChannelId) {
        state.dabChannelId?.let { selectedDabChannelId = it }
    }

    LaunchedEffect(state.modulation) {
        if (state.modulation != RadioModulation.DAB_PLUS) {
            dabChannelMenuExpanded = false
            dabServicesDialogVisible = false
        }
    }

    LaunchedEffect(state.isRunning, state.modulation) {
        if (isAnalogueMode && state.isRunning) {
            while (true) {
                controller.refreshSpectrum()
                delay(150.milliseconds)
            }
        } else if (isAnalogueMode) {
            controller.refreshSpectrum()
        }
    }

    var scanProgress by remember(state.isScanningBand) { mutableStateOf<Int?>(null) }
    var scanQueued by remember(state.isStarting) { mutableStateOf(false) }
    var startDelayed by remember(state.isStarting) { mutableStateOf(false) }
    LaunchedEffect(state.isStarting) {
        if (state.isStarting) {
            delay(5_000.milliseconds)
            startDelayed = true
        }
    }
    LaunchedEffect(state.isScanningBand) {
        if (state.isScanningBand) {
            while (true) {
                scanProgress = controller.bandScanProgress()
                delay(250.milliseconds)
            }
        }
    }
    LaunchedEffect(state.dabChannelId, state.selectedDabServiceId, state.isScanningDab, state.modulation, state.isRunning) {
        if (isDabMode && state.isRunning && !state.isScanningDab) {
            while (true) {
                controller.refreshDabMetadata()
                delay(1_000.milliseconds)
            }
        }
    }
    MaterialTheme {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("VHF Radio Receiver", style = MaterialTheme.typography.headlineMedium)
            Text(state.backendName, style = MaterialTheme.typography.titleMedium)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(onClick = controller::start, enabled = !state.isRunning && !state.isStarting && !state.isScanningDab && !state.isScanningBand) {
                    Text(if (state.isStarting) "Starting…" else "Start")
                }
                Button(onClick = controller::stop, enabled = state.isRunning || state.isStarting || state.isScanningDab || state.isScanningBand) {
                    Text("Stop")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Volume: ${volumeSliderValue.toInt()}%")
                    Slider(
                        value = volumeSliderValue,
                        onValueChange = { volumeSliderValue = it },
                        onValueChangeFinished = { controller.setVolume(volumeSliderValue.toInt()) },
                        valueRange = 0f..MAX_RADIO_VOLUME.toFloat(),
                    )
                }
            }
            Text(scanProgress?.let { "Scanning 80–${MAX_RECEIVER_FREQUENCY_MHZ.toInt()} MHz: $it% complete; Stop to cancel" } ?: state.statusMessage)
            if (startDelayed) {
                Text("Waiting for the receiver. Check the last VHF: line in the terminal. Stop takes effect when the driver returns.")
            }

            Spacer(Modifier.height(8.dp))
            Text("Frequency: $frequencySliderValue MHz")
            Text("Mode: ${state.modulation.label}")
            Slider(
                value = frequencySliderValue,
                onValueChange = { frequencySliderValue = it },
                onValueChangeFinished = { controller.tuneFrequency(frequencySliderValue.toDouble()) },
                valueRange = MIN_RECEIVER_FREQUENCY_MHZ.toFloat()..MAX_RECEIVER_FREQUENCY_MHZ.toFloat(),
                steps = 759,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = frequencyInput,
                    onValueChange = {
                        frequencyInput = it
                        frequencyInputEdited = true
                    },
                    label = { Text("Exact frequency (MHz)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                val enteredFrequency = parseDecimalInput(frequencyInput)
                Button(
                    onClick = {
                        enteredFrequency?.let {
                            controller.tuneFrequency(it)
                            frequencyInputEdited = false
                            frequencyInput = controller.state.value.frequencyMHz.toString()
                        }
                    },
                    enabled = enteredFrequency != null && !state.isScanningBand,
                ) {
                    Text("Tune")
                }
            }
            Text("Supported frequency: ${MIN_RECEIVER_FREQUENCY_MHZ}–${MAX_RECEIVER_FREQUENCY_MHZ} MHz")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { controller.tuneFrequency(state.frequencyMHz - 0.1) }) {
                    Text("− 0.1 MHz")
                }
                Button(onClick = { controller.tuneFrequency(state.frequencyMHz + 0.1) }) {
                    Text("+ 0.1 MHz")
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RadioModulation.entries.forEach { modulation ->
                    Button(
                        onClick = { controller.setModulation(modulation) },
                        enabled = state.modulation != modulation,
                    ) {
                        Text(modulation.label)
                    }
                }
            }

            if (isDabMode) {
                Text("DAB+ Band III", style = MaterialTheme.typography.titleSmall)
                Text("Choose a channel, discover its ensemble, then select an audio service.")
                (val id, val centerFrequencyMHz) = DAB_BAND_III_CHANNELS.first { it.id == selectedDabChannelId }
                Box {
                    Button(onClick = { dabChannelMenuExpanded = true }) {
                        Text("Channel $id — ${frequencyLabel(centerFrequencyMHz)} MHz")
                    }
                    DropdownMenu(
                        expanded = dabChannelMenuExpanded,
                        onDismissRequest = { dabChannelMenuExpanded = false },
                    ) {
                        DAB_BAND_III_CHANNELS.forEach { (val id1 = id, val centerFrequencyMHz1 = centerFrequencyMHz) ->
                            DropdownMenuItem(
                                text = { Text("$id1 — ${frequencyLabel(centerFrequencyMHz1)} MHz") },
                                onClick = {
                                    selectedDabChannelId = id1
                                    dabChannelMenuExpanded = false
                                    controller.selectDabChannel(id1)
                                },
                            )
                        }
                    }
                }
                Text(
                    state.dabChannelId?.let { channel ->
                        "Selected DAB channel: $channel${state.dabEnsembleName?.let { " — $it" }.orEmpty()}"
                    } ?: "Selected channel will be tuned when you choose it above.",
                )
                Button(
                    onClick = {
                        dabServicesDialogVisible = true
                        controller.scanDabServices()
                    },
                    enabled = state.dabChannelId != null && !state.isScanningDab,
                ) {
                    Text(if (state.isScanningDab) "Discovering…" else "Discover DAB+ Services")
                }
                val selectedService = state.dabServices.firstOrNull { it.id == state.selectedDabServiceId }
                selectedService?.let { service ->
                    Text("Selected service: ${service.label}")
                }
                Box(
                    modifier = Modifier.fillMaxWidth()
                        .height(68.dp)
                        .border(1.dp, MaterialTheme.colorScheme.outline)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("DAB+ now playing", style = MaterialTheme.typography.labelLarge)
                        Text(
                            state.dabNowPlaying?.takeIf(String::isNotBlank)
                                ?: if (state.isRunning) "Waiting for programme information…" else "Playback is stopped",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            modifier = Modifier.fillMaxWidth().basicMarquee(),
                        )
                    }
                }
                if (dabServicesDialogVisible) {
                    var discoveryDelayed by remember { mutableStateOf(false) }
                    LaunchedEffect(state.isScanningDab) {
                        discoveryDelayed = false
                        if (state.isScanningDab) {
                            delay(16_000.milliseconds)
                            discoveryDelayed = true
                        }
                    }
                    val dismissPicker = {
                        dabServicesDialogVisible = false
                        if (state.isScanningDab) controller.stop()
                    }
                    AlertDialog(
                        onDismissRequest = dismissPicker,
                        title = { Text(state.dabEnsembleName ?: "DAB+ services") },
                        text = {
                            Column(
                                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (state.isScanningDab) {
                                    Text(state.statusMessage, style = MaterialTheme.typography.bodySmall)
                                    if (discoveryDelayed) {
                                        Text("The receiver is taking longer than expected. Cancel requests a stop when the driver responds. Check the last DAB: line in the terminal.")
                                    }
                                }
                                if (!state.isScanningDab && state.dabServices.isEmpty()) {
                                    Text(state.statusMessage)
                                } else {
                                    state.dabServices.forEach { (val id1 = id, val label) ->
                                        Text(
                                            text = if (id1== state.selectedDabServiceId) "▶ $label" else label,
                                            color = if (id1== state.selectedDabServiceId) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            style = MaterialTheme.typography.bodyLarge,
                                            modifier = Modifier.fillMaxWidth().clickable(enabled = !state.isScanningDab) {
                                                controller.selectDabService(id1)
                                                dabServicesDialogVisible = false
                                            }.padding(vertical = 8.dp),
                                        )
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = dismissPicker) {
                                Text(if (state.isScanningDab) "Cancel" else "Close")
                            }
                        },
                    )
                }
            }

            Button(onClick = {
                scanQueued = state.isStarting
                controller.scanFullBand()
            }, enabled = isAnalogueMode && !state.isScanningBand && !scanQueued) {
                Text(when {
                    state.isScanningBand -> "Scanning…"
                    scanQueued -> "Scan queued after startup"
                    else -> "Scan 80–240 MHz"
                })
            }
            Text("Service map and analogue power: 80–240 MHz", style = MaterialTheme.typography.titleSmall)
            Text("The cyan trace shows measured RF power across the full 80–240 MHz scan, including the DAB+ range. This is not DAB decoding.")
            val bandSpectrum = state.bandSpectrum
            val measuredPower = bandSpectrum?.powerDb?.filter(Float::isFinite).orEmpty()
            val measuredMinimum = measuredPower.minOrNull() ?: -100f
            val measuredMaximum = measuredPower.maxOrNull() ?: -60f
            val axisTop = ceil(measuredMaximum / 10f) * 10f + 10f
            val axisBottom = minOf(floor(measuredMinimum / 10f) * 10f, axisTop - 40f)
            val axisTicks = (0..((axisTop - axisBottom) / 10f).toInt()).map { axisTop - it * 10f }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.width(48.dp).height(220.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    axisTicks.forEach { level ->
                        Text(
                            "${level.toInt()} dB",
                            style = MaterialTheme.typography.labelSmall,
                            textAlign = TextAlign.End,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Canvas(modifier = Modifier.weight(1f).height(220.dp)) {
                    FREQUENCY_SERVICE_BANDS.forEach { (val startMHz, val endMHz, val colorArgb) ->
                        val start = ((startMHz - MIN_RECEIVER_FREQUENCY_MHZ) /
                            (MAX_RECEIVER_FREQUENCY_MHZ - MIN_RECEIVER_FREQUENCY_MHZ)).toFloat() * size.width
                        val end = ((endMHz - MIN_RECEIVER_FREQUENCY_MHZ) /
                            (MAX_RECEIVER_FREQUENCY_MHZ - MIN_RECEIVER_FREQUENCY_MHZ)).toFloat() * size.width
                        drawRect(Color(colorArgb).copy(alpha = 0.24f), Offset(start, 0f),
                            androidx.compose.ui.geometry.Size(end - start, size.height))
                    }
                    axisTicks.forEach { level ->
                        val y = ((axisTop - level) / (axisTop - axisBottom)) * size.height
                        drawLine(Color(0xFF3B4552), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                    }
                    val bins = bandSpectrum?.powerDb.orEmpty()
                    if (bins.size >= 2) {
                        val path = Path()
                        bins.forEachIndexed { index, power ->
                            val x = index.toFloat() / (bins.size - 1) * size.width
                            val normalized = (power.coerceIn(axisBottom, axisTop) - axisBottom) / (axisTop - axisBottom)
                            val y = size.height * (1f - normalized)
                            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(path, Color(0xFF66D9EF), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()))
                    }
                    val selectedX = ((state.frequencyMHz - MIN_RECEIVER_FREQUENCY_MHZ) /
                        (MAX_RECEIVER_FREQUENCY_MHZ - MIN_RECEIVER_FREQUENCY_MHZ)).toFloat() * size.width
                    drawLine(
                        Color(0xFFFFC857),
                        Offset(selectedX, 0f),
                        Offset(selectedX, size.height),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(frequencyLabel(MIN_RECEIVER_FREQUENCY_MHZ))
                Text(frequencyLabel(state.frequencyMHz))
                Text(frequencyLabel(MAX_RECEIVER_FREQUENCY_MHZ))
            }
            FREQUENCY_SERVICE_BANDS.forEach { (val startMHz, val endMHz, val service, val defaultModulation, val details, val colorArgb) ->
                Text(
                    "${frequencyLabel(startMHz)}–${frequencyLabel(endMHz)}: $service (${defaultModulation.label}) — $details",
                    color = Color(colorArgb),
                    style = MaterialTheme.typography.labelSmall,
                )
            }

            if (state.modulation == RadioModulation.WIDE_FM) {
                val rds = state.rds
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        if (rds == null && state.isRunning) "FM RDS · Waiting for valid data…" else "FM RDS",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    val fields = listOf(
                        "PI · Station ID" to rds?.pi,
                        "PS · Station" to rds?.station,
                        "RT · RadioText" to rds?.radioText,
                        "RT+ · Artist" to rds?.artist,
                        "RT+ · Title" to rds?.title,
                        "PTY · Programme type" to rds?.programmeType,
                        "CT · Station local time" to rds?.localTime,
                        "AF · Alternative frequencies (MHz)" to rds?.alternativeFrequencies,
                    )
                    fields.forEach { [label, value] ->
                        Text(
                            "$label: ${value?.takeIf { it.isNotBlank() } ?: "—"}",
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            modifier = Modifier.fillMaxWidth().basicMarquee(),
                        )
                    }
                }
            }
            Text("Live local RF power (dBFS)", style = MaterialTheme.typography.titleSmall)
            val spectrum = state.spectrum
            if (isDabMode) {
                Text("Local analogue spectrum is available in Wide FM, AM, and Narrow FM modes.")
            } else if (spectrum == null) {
                Text(if (state.isRunning) "Waiting for IQ samples…" else "Start the receiver to view the spectrum")
            } else {
                Canvas(modifier = Modifier.fillMaxWidth().height(170.dp)) {
                    val top = -20f
                    val bottom = -100f
                    for (level in listOf(-25f, -50f, -75f, -100f)) {
                        val y = ((top - level) / (top - bottom)) * size.height
                        drawLine(Color(0xFF3B4552), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                    }
                    val bins = spectrum.powerDb
                    if (bins.size >= 2) {
                        val path = Path()
                        bins.forEachIndexed { index, power ->
                            val x = index.toFloat() / (bins.size - 1) * size.width
                            val normalized = (power.coerceIn(bottom, top) - bottom) / (top - bottom)
                            val y = size.height * (1f - normalized)
                            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(path, Color(0xFF66D9EF), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()))
                    }
                    drawLine(
                        Color(0xFFFFC857),
                        Offset(size.width / 2f, 0f),
                        Offset(size.width / 2f, size.height),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(frequencyLabel(spectrum.centerFrequencyMHz - 1.2))
                    Text(frequencyLabel(spectrum.centerFrequencyMHz))
                    Text(frequencyLabel(spectrum.centerFrequencyMHz + 1.2))
                }
            }
            Button(
                onClick = controller::fineTune,
                enabled = isAnalogueMode && state.isRunning && !state.isScanningBand && spectrum != null,
            ) {
                Text("Fine Tune to Peak")
            }
            Text("Mono audio low-pass: ${audioBandwidthLabel(state.audioBandwidthKHz)} kHz")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = bandwidthInput,
                    onValueChange = {
                        bandwidthInput = it
                        bandwidthInputEdited = true
                    },
                    label = { Text("Exact bandwidth (kHz)") },
                    singleLine = true,
                    enabled = isAnalogueMode,
                    modifier = Modifier.weight(1f),
                )
                val enteredBandwidth = parseDecimalInput(bandwidthInput)
                Button(
                    onClick = {
                        enteredBandwidth?.let {
                            controller.setAudioBandwidth(it)
                            bandwidthInputEdited = false
                            bandwidthInput = audioBandwidthLabel(controller.state.value.audioBandwidthKHz)
                        }
                    },
                    enabled = isAnalogueMode && enteredBandwidth != null && !state.isScanningBand,
                ) {
                    Text("Apply")
                }
            }
            Text("Supported audio bandwidth: ${MIN_AUDIO_BANDWIDTH_KHZ}–${MAX_AUDIO_BANDWIDTH_KHZ} kHz")
            Text("Auto chooses a narrower filter for a narrower measured signal.")
            Button(
                onClick = controller::autoAudioBandwidth,
                enabled = isAnalogueMode && state.isRunning && !state.isScanningBand && spectrum != null,
            ) {
                Text("Auto Audio Bandwidth")
            }

            Text("Marine emergency priority — Channel 16 (156.800 MHz)", style = MaterialTheme.typography.titleSmall)
            Button(
                onClick = { controller.setEmergencyWatchEnabled(!state.emergencyWatchEnabled) },
                enabled = state.isRunning || state.emergencyWatchEnabled,
            ) {
                Text(if (state.emergencyWatchEnabled) "Disable 156.8 MHz Emergency Watch" else "Enable 156.8 MHz Emergency Watch")
            }
            Text(
                when {
                    state.emergencyChannelActive -> "Channel 16 signal detected; temporarily receiving 156.800 MHz. The previous programme will resume after silence."
                    state.emergencyWatchEnabled -> "Checking Channel 16 periodically. These checks briefly interrupt reception and can miss short calls."
                    state.emergencyWatchAvailable -> "Emergency watch is available while receiving analogue radio."
                    state.isRunning -> "Enable the watch to check 156.800 MHz; a single tuner must briefly interrupt the current programme."
                    else -> "Start radio playback to enable Channel 16 priority checks."
                },
            )

        }
    }
}

private fun frequencyLabel(frequencyMHz: Double): String {
    val milliMHz = (frequencyMHz * 1000.0).toInt()
    val wholeMHz = milliMHz / 1000
    val fractionalMHz = (milliMHz % 1000).toString().padStart(3, '0')
    return "$wholeMHz.$fractionalMHz MHz"
}

private fun audioBandwidthLabel(bandwidthKHz: Double): String =
    if (bandwidthKHz == bandwidthKHz.toInt().toDouble()) bandwidthKHz.toInt().toString() else bandwidthKHz.toString()

private fun parseDecimalInput(value: String): Double? =
    value.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
