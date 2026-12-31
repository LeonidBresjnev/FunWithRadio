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
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    var audioBandwidthInput by remember { mutableStateOf(audioBandwidthLabel(state.audioBandwidthKHz)) }
    var audioBandwidthInputEdited by remember { mutableStateOf(false) }
    var audioBandwidthSliderValue by remember { mutableStateOf(state.audioBandwidthKHz.toFloat()) }

    var rfBandwidthInput by remember { mutableStateOf(audioBandwidthLabel(state.rfBandwidthKHz)) }
    var rfBandwidthInputEdited by remember { mutableStateOf(false) }
    var rfBandwidthSliderValue by remember { mutableStateOf(state.rfBandwidthKHz.toFloat()) }

    var deviationInput by remember { mutableStateOf(audioBandwidthLabel(state.frequencyDeviationKHz)) }
    var deviationInputEdited by remember { mutableStateOf(false) }
    var deviationSliderValue by remember { mutableStateOf(state.frequencyDeviationKHz.toFloat()) }

    var volumeSliderValue by remember { mutableStateOf(state.volume.toFloat()) }
    var tunerGainSliderValue by remember { mutableStateOf(state.tunerGainDb.toFloat()) }
    var frequencySliderValue by remember { mutableStateOf(state.frequencyMHz.toFloat()) }
    var dabChannelMenuExpanded by remember { mutableStateOf(false) }
    var serviceBandMenuExpanded by remember { mutableStateOf(false) }
    var dabServicesDialogVisible by remember { mutableStateOf(false) }
    var aisVesselsDialogVisible by remember { mutableStateOf(false) }
    var selectedDabChannelId by remember { mutableStateOf(state.dabChannelId ?: "11C") }

    LaunchedEffect(state.frequencyMHz) {
        if (!frequencyInputEdited) frequencyInput = state.frequencyMHz.toString()
    }

    LaunchedEffect(state.tunerGainDb) {
        tunerGainSliderValue = state.tunerGainDb.toFloat()
    }

    LaunchedEffect(state.audioBandwidthKHz) {
        if (!audioBandwidthInputEdited) audioBandwidthInput = audioBandwidthLabel(state.audioBandwidthKHz)
        audioBandwidthSliderValue = state.audioBandwidthKHz.toFloat()
    }

    LaunchedEffect(state.rfBandwidthKHz) {
        if (!rfBandwidthInputEdited) rfBandwidthInput = audioBandwidthLabel(state.rfBandwidthKHz)
        rfBandwidthSliderValue = state.rfBandwidthKHz.toFloat()
    }

    LaunchedEffect(state.frequencyDeviationKHz) {
        if (!deviationInputEdited) deviationInput = audioBandwidthLabel(state.frequencyDeviationKHz)
        deviationSliderValue = state.frequencyDeviationKHz.toFloat()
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
                Column(modifier = Modifier.weight(1f)) {
                    Text("RF Tuner Gain: ${audioBandwidthLabel(tunerGainSliderValue.toDouble())} dB")
                    Slider(
                        value = tunerGainSliderValue,
                        onValueChange = { tunerGainSliderValue = it },
                        onValueChangeFinished = { controller.setTunerGain(tunerGainSliderValue.toDouble()) },
                        valueRange = 0f..50f,
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("RTL-SDR Sampling Mode", style = MaterialTheme.typography.titleSmall)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        listOf(
                            0 to "Quadrature (Standard Tuner - AIS/FM)",
                            1 to "Direct Sampling (I-Branch HF)",
                            2 to "Direct Sampling (Q-Branch HF)",
                        ).forEach { [modeCode, modeLabel] ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.clickable { controller.setDirectSamplingMode(modeCode) },
                            ) {
                                RadioButton(
                                    selected = state.directSamplingMode == modeCode,
                                    onClick = { controller.setDirectSamplingMode(modeCode) },
                                )
                                Text(modeLabel, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }

            Text(scanProgress?.let { "Scanning 80–${MAX_RECEIVER_FREQUENCY_MHZ.toInt()} MHz: $it% complete; Stop to cancel" } ?: state.statusMessage)
            if (startDelayed) {
                Text("Waiting for the receiver. Check the last VHF: line in the terminal. Stop takes effect when the driver returns.")
            }

            Spacer(Modifier.height(8.dp))
            Text("Tuned Frequency: ${frequencyLabel(state.frequencyMHz)} (Mode: ${state.modulation.label})", style = MaterialTheme.typography.titleMedium)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val enteredFrequency = parseDecimalInput(frequencyInput)
                val submitFrequency = {
                    enteredFrequency?.let {
                        controller.tuneFrequency(it)
                        frequencyInputEdited = false
                        frequencyInput = controller.state.value.frequencyMHz.toString()
                    }
                }
                OutlinedTextField(
                    value = frequencyInput,
                    onValueChange = {
                        frequencyInput = it
                        frequencyInputEdited = true
                    },
                    label = { Text("Exact frequency (MHz)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { submitFrequency() }
                    ),
                    modifier = Modifier.weight(1f).onKeyEvent { keyEvent ->
                        if (keyEvent.type == KeyEventType.KeyUp && (keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter)) {
                            submitFrequency()
                            true
                        } else {
                            false
                        }
                    },
                )
                Button(
                    onClick = { submitFrequency() },
                    enabled = enteredFrequency != null && !state.isScanningBand,
                ) {
                    Text("Tune")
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

            val displayMinMHz = state.scanMinMHz
            val displayMaxMHz = state.scanMaxMHz
            val displaySpanMHz = (displayMaxMHz - displayMinMHz).coerceAtLeast(0.5)

            val defaultStep = remember(displayMinMHz, displayMaxMHz) { calculateNiceStep(displaySpanMHz) }
            var customStepInput by remember(defaultStep) { mutableStateOf(audioBandwidthLabel(defaultStep)) }
            var customStepInputEdited by remember(defaultStep) { mutableStateOf(false) }

            LaunchedEffect(defaultStep) {
                if (!customStepInputEdited) customStepInput = audioBandwidthLabel(defaultStep)
            }

            val currentStepMHz = parseDecimalInput(customStepInput) ?: defaultStep

            Text("Service Map & Analogue Power Spectrogram", style = MaterialTheme.typography.titleSmall)
            Text("Select a service band to adjust the spectrogram range and scan only that interval, or choose Full Interval (20–240 MHz).")

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    Button(onClick = { serviceBandMenuExpanded = true }, enabled = !state.isScanningBand) {
                        Text(state.selectedSpectrumBandName?.let { "Band: $it" } ?: "Full Interval (20.0–240.0 MHz)")
                    }
                    DropdownMenu(
                        expanded = serviceBandMenuExpanded,
                        onDismissRequest = { serviceBandMenuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Full Interval (20.0 – 240.0 MHz)") },
                            onClick = {
                                serviceBandMenuExpanded = false
                                controller.resetSpectrumRangeToFull()
                            },
                        )
                        FREQUENCY_SERVICE_BANDS.forEach { band ->
                            DropdownMenuItem(
                                text = { Text("${frequencyLabel(band.startMHz)}–${frequencyLabel(band.endMHz)}: ${band.service}") },
                                onClick = {
                                    serviceBandMenuExpanded = false
                                    controller.selectServiceBandForSpectrum(band)
                                },
                            )
                        }
                    }
                }
                if (state.selectedSpectrumBandName != null) {
                    Button(
                        onClick = controller::resetSpectrumRangeToFull,
                        enabled = !state.isScanningBand,
                    ) {
                        Text("Reset to Full Interval (20–240 MHz)")
                    }
                }
            }

            Button(onClick = {
                scanQueued = state.isStarting
                controller.scanFullBand()
            }, enabled = !state.isScanningBand && !scanQueued) {
                Text(when {
                    state.isScanningBand -> "Scanning ${displayMinMHz.toInt()}–${displayMaxMHz.toInt()} MHz…"
                    scanQueued -> "Scan queued after startup"
                    else -> "Scan ${displayMinMHz.toInt()}–${displayMaxMHz.toInt()} MHz"
                })
            }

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
                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        .height(220.dp)
                        .pointerInput(displayMinMHz, displayMaxMHz, currentStepMHz) {
                            detectTapGestures { offset ->
                                val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                val rawFreq = displayMinMHz + fraction * displaySpanMHz
                                controller.tuneFrequency(roundToStep(rawFreq, currentStepMHz))
                            }
                        }
                        .pointerInput(displayMinMHz, displayMaxMHz, currentStepMHz) {
                            detectDragGestures { change, _ ->
                                val fraction = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                val rawFreq = displayMinMHz + fraction * displaySpanMHz
                                controller.tuneFrequency(roundToStep(rawFreq, currentStepMHz))
                            }
                        },
                ) {
                    FREQUENCY_SERVICE_BANDS.forEach { (val startMHz, val endMHz, val colorArgb) ->
                        val relStart = ((startMHz.coerceIn(displayMinMHz, displayMaxMHz) - displayMinMHz) / displaySpanMHz).toFloat() * size.width
                        val relEnd = ((endMHz.coerceIn(displayMinMHz, displayMaxMHz) - displayMinMHz) / displaySpanMHz).toFloat() * size.width
                        if (relEnd > relStart) {
                            drawRect(Color(colorArgb).copy(alpha = 0.24f), Offset(relStart, 0f),
                                androidx.compose.ui.geometry.Size(relEnd - relStart, size.height))
                        }
                    }
                    axisTicks.forEach { level ->
                        val y = ((axisTop - level) / (axisTop - axisBottom)) * size.height
                        drawLine(Color(0xFF3B4552), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                    }
                    val bins = bandSpectrum?.powerDb.orEmpty()
                    val specStartMHz = bandSpectrum?.startFrequencyMHz ?: MIN_RECEIVER_FREQUENCY_MHZ
                    val specEndMHz = bandSpectrum?.endFrequencyMHz ?: MAX_RECEIVER_FREQUENCY_MHZ
                    val specSpanMHz = (specEndMHz - specStartMHz).coerceAtLeast(0.5)

                    if (bins.size >= 2) {
                        val path = Path()
                        bins.forEachIndexed { index, power ->
                            val binFreqMHz = specStartMHz + index.toDouble() / (bins.size - 1) * specSpanMHz
                            val x = ((binFreqMHz - displayMinMHz) / displaySpanMHz).toFloat() * size.width
                            val normalized = (power.coerceIn(axisBottom, axisTop) - axisBottom) / (axisTop - axisBottom)
                            val y = size.height * (1f - normalized)
                            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(path, Color(0xFF66D9EF), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()))
                    }
                    if (state.frequencyMHz in displayMinMHz..displayMaxMHz) {
                        val selectedX = ((state.frequencyMHz - displayMinMHz) / displaySpanMHz).toFloat() * size.width
                        drawLine(
                            Color(0xFFFFC857),
                            Offset(selectedX, 0f),
                            Offset(selectedX, size.height),
                            strokeWidth = 2.5.dp.toPx(),
                        )
                        drawCircle(
                            color = Color(0xFFFFC857),
                            radius = 7.dp.toPx(),
                            center = Offset(selectedX, 10.dp.toPx()),
                        )
                        drawCircle(
                            color = Color(0xFF1E242B),
                            radius = 3.dp.toPx(),
                            center = Offset(selectedX, 10.dp.toPx()),
                        )
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(frequencyLabel(displayMinMHz))
                Text(
                    "\u25BC Tuned: ${frequencyLabel(state.frequencyMHz)}",
                    color = Color(0xFFFFC857),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(frequencyLabel(displayMaxMHz))
            }

            // --- Spectrogram Step Tuning Controls ---
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Spectrogram Step Tuning Controls", style = MaterialTheme.typography.titleSmall)
                    Text("Selected Carrier Frequency: ${frequencyLabel(state.frequencyMHz)} — Drag the yellow indicator on the diagram or use step buttons.")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { controller.tuneFrequency(state.frequencyMHz - currentStepMHz) },
                            enabled = !state.isScanningBand,
                        ) {
                            Text("\u2212 ${audioBandwidthLabel(currentStepMHz)} MHz")
                        }
                        Button(
                            onClick = { controller.tuneFrequency(state.frequencyMHz + currentStepMHz) },
                            enabled = !state.isScanningBand,
                        ) {
                            Text("+ ${audioBandwidthLabel(currentStepMHz)} MHz")
                        }
                        val submitStep = {
                            parseDecimalInput(customStepInput)?.let {
                                customStepInput = audioBandwidthLabel(it)
                                customStepInputEdited = true
                            }
                        }
                        OutlinedTextField(
                            value = customStepInput,
                            onValueChange = {
                                customStepInput = it
                                customStepInputEdited = true
                            },
                            label = { Text("Step size (MHz)") },
                            singleLine = true,
                            enabled = isAnalogueMode,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = { submitStep() }
                            ),
                            modifier = Modifier.weight(1f).onKeyEvent { keyEvent ->
                                if (keyEvent.type == KeyEventType.KeyUp && (keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter)) {
                                    submitStep()
                                    true
                                } else {
                                    false
                                }
                            },
                        )
                        if (customStepInputEdited) {
                            Button(
                                onClick = {
                                    customStepInput = audioBandwidthLabel(defaultStep)
                                    customStepInputEdited = false
                                },
                                enabled = isAnalogueMode,
                            ) {
                                Text("Default (${audioBandwidthLabel(defaultStep)})")
                            }
                        }
                    }
                }
            }
            FREQUENCY_SERVICE_BANDS.forEach { (val startMHz, val endMHz, val service, val defaultModulation, val details, val colorArgb) ->
                Text(
                    "${frequencyLabel(startMHz)}–${frequencyLabel(endMHz)}: $service (${defaultModulation.label}) — $details",
                    color = Color(colorArgb),
                    style = MaterialTheme.typography.labelSmall,
                )
            }

            if (isDabMode) {
                Text("DAB+ Band III Digital Service Selection", style = MaterialTheme.typography.titleSmall)
                Text("Choose a DAB channel, discover its ensemble, then select an audio service.")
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

            val isAisBand = state.frequencyMHz in 156.0..162.025 || state.modulation == RadioModulation.NARROW_FM
            if (isAisBand || state.aisMessage != null) {
                val ais = state.aisMessage
                Box(
                    modifier = Modifier.fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (ais == null && state.isRunning) "AIS Digital Vessel Tracking (161.975 / 162.025 MHz) · Listening for packets…" else "AIS Digital Vessel Messages",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = controller::applyAisPreset,
                                ) {
                                    Text("Apply AIS Presets")
                                }
                                Button(
                                    onClick = controller::fineTune,
                                    enabled = state.isRunning && state.spectrum != null,
                                ) {
                                    Text("Fine Tune Peak")
                                }
                                Button(
                                    onClick = { controller.tuneFrequency(state.frequencyMHz - 0.001) },
                                    enabled = !state.isScanningBand,
                                ) {
                                    Text("\u2212 1 kHz")
                                }
                                Button(
                                    onClick = { controller.tuneFrequency(state.frequencyMHz + 0.001) },
                                    enabled = !state.isScanningBand,
                                ) {
                                    Text("+ 1 kHz")
                                }
                                Button(
                                    onClick = { aisVesselsDialogVisible = true },
                                ) {
                                    Text("Vessels List (${state.aisVessels.size})")
                                }
                            }
                        }
                        Text(
                            ais ?: if (state.isRunning) "Monitoring GMSK 9600 baud HDLC frames on Marine Channels 87B & 88B…" else "Playback is stopped",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            modifier = Modifier.fillMaxWidth().basicMarquee(),
                        )
                    }
                }
                if (aisVesselsDialogVisible) {
                    var selectedAisTab by remember { mutableStateOf(0) }
                    val textMeasurer = rememberTextMeasurer()

                    AlertDialog(
                        onDismissRequest = { aisVesselsDialogVisible = false },
                        title = { Text("Discovered Maritime Vessels (${state.aisVessels.size})") },
                        text = {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                SecondaryTabRow(selectedTabIndex = selectedAisTab) {
                                    Tab(
                                        selected = selectedAisTab == 0,
                                        onClick = { selectedAisTab = 0 },
                                        text = { Text("Vessels List (${state.aisVessels.size})") },
                                    )
                                    Tab(
                                        selected = selectedAisTab == 1,
                                        onClick = { selectedAisTab = 1 },
                                        text = { Text("Map Plot") },
                                    )
                                }

                                if (selectedAisTab == 0) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (state.aisVessels.isEmpty()) {
                                            Text("No AIS vessels discovered yet. Tune to 161.975 MHz or 162.025 MHz in Narrow FM mode to receive vessel position and static reports.")
                                        } else {
                                            state.aisVessels.values.forEach { vessel ->
                                                Card(modifier = Modifier.fillMaxWidth()) {
                                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                        Text(
                                                            vessel.vesselName?.let { "$it (MMSI ${vessel.mmsi})" } ?: "MMSI: ${vessel.mmsi}",
                                                            style = MaterialTheme.typography.titleMedium,
                                                            color = MaterialTheme.colorScheme.primary,
                                                        )
                                                        if (vessel.imoNumber > 0L || vessel.callSign != null) {
                                                            Text(
                                                                "IMO: ${if (vessel.imoNumber > 0L) vessel.imoNumber else "—"}${vessel.callSign?.let { " | Call: $it" }.orEmpty()}",
                                                                style = MaterialTheme.typography.bodyMedium,
                                                            )
                                                        }
                                                        if (vessel.shipType > 0) {
                                                            Text(
                                                                "Ship Type: ${getShipTypeDescription(vessel.shipType)} (Code ${vessel.shipType})",
                                                                style = MaterialTheme.typography.bodyMedium,
                                                            )
                                                        }
                                                        if (vessel.dimensionString != null) {
                                                            Text("Dimensions (Bow x Stern x Port x Stbd): ${vessel.dimensionString}", style = MaterialTheme.typography.bodyMedium)
                                                        }
                                                        if (vessel.destination != null || vessel.etaString != null) {
                                                            Text(
                                                                "Destination: ${vessel.destination ?: "—"}${vessel.etaString?.let { " (ETA: $it)" }.orEmpty()}${if (vessel.draughtMeters > 0.0) " | Draught: ${vessel.draughtMeters}m" else ""}",
                                                                style = MaterialTheme.typography.bodyMedium,
                                                            )
                                                        }
                                                        if (vessel.latitude != 0.0 || vessel.longitude != 0.0) {
                                                            Text(
                                                                "Position: ${frequencyLabel(kotlin.math.abs(vessel.latitude))}°${if (vessel.latitude >= 0) "N" else "S"}, ${frequencyLabel(kotlin.math.abs(vessel.longitude))}°${if (vessel.longitude >= 0) "E" else "W"}",
                                                                style = MaterialTheme.typography.bodyMedium,
                                                            )
                                                            Text(
                                                                "Speed: ${vessel.speedKnots} kts | Course: ${vessel.courseDegrees}° | Msg Type ${vessel.msgType}",
                                                                style = MaterialTheme.typography.bodySmall,
                                                            )
                                                        } else {
                                                            Text("Msg Type ${vessel.msgType} (Static data report)", style = MaterialTheme.typography.bodySmall)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    val positionedVessels = remember(state.aisVessels) {
                                        state.aisVessels.values.filter { it.latitude != 0.0 || it.longitude != 0.0 }
                                    }
                                    val cphLat = CopenhagenCoastlineData.COPENHAGEN_CENTER_LAT
                                    val cphLon = CopenhagenCoastlineData.COPENHAGEN_CENTER_LON

                                    val minLat = if (positionedVessels.isNotEmpty()) minOf(positionedVessels.minOf { it.latitude }, cphLat - 0.3) else cphLat - 0.45
                                    val maxLat = if (positionedVessels.isNotEmpty()) maxOf(positionedVessels.maxOf { it.latitude }, cphLat + 0.3) else cphLat + 0.45
                                    val minLon = if (positionedVessels.isNotEmpty()) minOf(positionedVessels.minOf { it.longitude }, cphLon - 0.5) else cphLon - 0.8
                                    val maxLon = if (positionedVessels.isNotEmpty()) maxOf(positionedVessels.maxOf { it.longitude }, cphLon + 0.5) else cphLon + 0.8

                                    val rawLatSpan = (maxLat - minLat).coerceAtLeast(0.4)
                                    val rawLonSpan = (maxLon - minLon).coerceAtLeast(0.7)
                                    val centerLat = (minLat + maxLat) / 2.0
                                    val centerLon = (minLon + maxLon) / 2.0

                                    val latMin = centerLat - rawLatSpan * 0.55
                                    val latMax = centerLat + rawLatSpan * 0.55
                                    val lonMin = centerLon - rawLonSpan * 0.55
                                    val lonMax = centerLon + rawLonSpan * 0.55
                                    val latSpan = latMax - latMin
                                    val lonSpan = lonMax - lonMin

                                    Canvas(
                                        modifier = Modifier.fillMaxWidth().height(360.dp).background(Color(0xFF0D1622)),
                                    ) {
                                        // 1. Render Copenhagen Area Coastline Polygons (Zealand, Amager, Skåne, Saltholm, Ven, Peberholm)
                                        CopenhagenCoastlineData.LANDMASSES.forEach { landmass ->
                                            if (landmass.points.size >= 3) {
                                                val polyPath = Path()
                                                landmass.points.forEachIndexed { idx, pt ->
                                                    val px = ((pt.lon - lonMin) / lonSpan).toFloat() * size.width
                                                    val py = (1.0f - ((pt.lat - latMin) / latSpan).toFloat()) * size.height
                                                    if (idx == 0) polyPath.moveTo(px, py) else polyPath.lineTo(px, py)
                                                }
                                                polyPath.close()
                                                drawPath(polyPath, Color(0xFF1B2430)) // Landmass fill
                                                drawPath(polyPath, Color(0xFF384D66), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.2.dp.toPx())) // Coastline border
                                            }
                                        }

                                        // 2. Render Öresund Link (Tunnel & Bridge)
                                        val pKastrup = Offset(((12.65 - lonMin) / lonSpan).toFloat() * size.width, (1.0f - ((55.62 - latMin) / latSpan).toFloat()) * size.height)
                                        val pPeberholm = Offset(((12.74 - lonMin) / lonSpan).toFloat() * size.width, (1.0f - ((55.59 - latMin) / latSpan).toFloat()) * size.height)
                                        val pMalmo = Offset(((12.93 - lonMin) / lonSpan).toFloat() * size.width, (1.0f - ((55.58 - latMin) / latSpan).toFloat()) * size.height)
                                        drawLine(Color(0xFF5A728D), pKastrup, pPeberholm, strokeWidth = 1.5.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
                                        drawLine(Color(0xFF6E8CAE), pPeberholm, pMalmo, strokeWidth = 2.dp.toPx())

                                        // 3. Render Radar Range Rings
                                        val radarCenter = Offset(size.width / 2f, size.height / 2f)
                                        drawCircle(Color(0xFF243345), radius = size.height * 0.45f, center = radarCenter, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()))
                                        drawCircle(Color(0xFF243345), radius = size.height * 0.25f, center = radarCenter, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()))
                                        drawLine(Color(0xFF243345), Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), strokeWidth = 1.dp.toPx())
                                        drawLine(Color(0xFF243345), Offset(size.width / 2f, 0f), Offset(size.width / 2f, size.height), strokeWidth = 1.dp.toPx())

                                        // 4. Render Live AIS Vessels & Names
                                        positionedVessels.forEach { vessel ->
                                            val x = ((vessel.longitude - lonMin) / lonSpan).toFloat() * size.width
                                            val y = (1.0f - ((vessel.latitude - latMin) / latSpan).toFloat()) * size.height
                                            val pos = Offset(x, y)

                                            if (vessel.speedKnots > 0.1) {
                                                val rad = (vessel.courseDegrees - 90.0) * (kotlin.math.PI / 180.0)
                                                val vectorLen = (vessel.speedKnots.toFloat() * 2.5f).coerceIn(12f, 40f)
                                                val vectorEnd = Offset(
                                                    x + vectorLen * kotlin.math.cos(rad).toFloat(),
                                                    y + vectorLen * kotlin.math.sin(rad).toFloat(),
                                                )
                                                drawLine(
                                                    color = Color(0xFF66D9EF),
                                                    start = pos,
                                                    end = vectorEnd,
                                                    strokeWidth = 2.dp.toPx(),
                                                )
                                            }

                                            drawCircle(
                                                color = Color(0xFFFFC857),
                                                radius = 6.dp.toPx(),
                                                center = pos,
                                            )
                                            drawCircle(
                                                color = Color(0xFF0D131A),
                                                radius = 2.5.dp.toPx(),
                                                center = pos,
                                            )

                                            val labelText = vessel.vesselName?.takeIf { it.isNotBlank() } ?: "MMSI ${vessel.mmsi}"
                                            val textLayoutResult = textMeasurer.measure(
                                                text = labelText,
                                                style = TextStyle(
                                                    color = Color(0xFFFFFFFF),
                                                    fontSize = 11.sp,
                                                ),
                                            )
                                            drawText(
                                                textLayoutResult = textLayoutResult,
                                                topLeft = Offset(
                                                    x + 10.dp.toPx(),
                                                    y - (textLayoutResult.size.height / 2f),
                                                ),
                                            )
                                        }
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { aisVesselsDialogVisible = false }) {
                                Text("Close")
                            }
                        },
                    )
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
            Text("Filter & Bandwidth Controls", style = MaterialTheme.typography.titleSmall)

            // --- 1. Audio Bandwidth (Post-Demodulation LPF) ---
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Audio Low-Pass Filter (Chebyshev)", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Bypass Audio Filter (Raw Audio / Digital Data Mode)", style = MaterialTheme.typography.labelLarge)
                            Text("Turn off the 4th-order Chebyshev LPF to prevent phase distortion on digital GMSK/AIS packets.", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = state.isAudioFilterBypassed,
                            onCheckedChange = { controller.setAudioFilterBypassed(it) },
                            enabled = isAnalogueMode,
                        )
                    }
                    Text(if (state.isAudioFilterBypassed) "Current Audio Bandwidth: Bypassed (Raw 48 kHz Audio Pass-Through)" else "Current Audio Bandwidth: ${audioBandwidthLabel(state.audioBandwidthKHz)} kHz")
                    Slider(
                        value = audioBandwidthSliderValue.coerceIn(MIN_AUDIO_BANDWIDTH_KHZ.toFloat(), MAX_AUDIO_BANDWIDTH_KHZ.toFloat()),
                        onValueChange = { audioBandwidthSliderValue = it },
                        onValueChangeFinished = { controller.setAudioBandwidth(audioBandwidthSliderValue.toDouble()) },
                        valueRange = MIN_AUDIO_BANDWIDTH_KHZ.toFloat()..MAX_AUDIO_BANDWIDTH_KHZ.toFloat(),
                        enabled = isAnalogueMode && !state.isAudioFilterBypassed,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val enteredAudioBw = parseDecimalInput(audioBandwidthInput)
                        val submitAudioBw = {
                            enteredAudioBw?.let {
                                controller.setAudioBandwidth(it)
                                audioBandwidthInputEdited = false
                                audioBandwidthInput = audioBandwidthLabel(controller.state.value.audioBandwidthKHz)
                            }
                        }
                        OutlinedTextField(
                            value = audioBandwidthInput,
                            onValueChange = {
                                audioBandwidthInput = it
                                audioBandwidthInputEdited = true
                            },
                            label = { Text("Audio cutoff (kHz)") },
                            singleLine = true,
                            enabled = isAnalogueMode && !state.isAudioFilterBypassed,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = { submitAudioBw() }
                            ),
                            modifier = Modifier.weight(1f).onKeyEvent { keyEvent ->
                                if (keyEvent.type == KeyEventType.KeyUp && (keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter)) {
                                    submitAudioBw()
                                    true
                                } else {
                                    false
                                }
                            },
                        )
                        Button(
                            onClick = { submitAudioBw() },
                            enabled = isAnalogueMode && enteredAudioBw != null && !state.isScanningBand,
                        ) {
                            Text("Apply")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { controller.setAudioBandwidth(3.0) }, enabled = isAnalogueMode) {
                            Text("3 kHz (NFM)")
                        }
                        Button(onClick = { controller.setAudioBandwidth(5.0) }, enabled = isAnalogueMode) {
                            Text("5 kHz (AM)")
                        }
                        Button(onClick = { controller.setAudioBandwidth(15.0) }, enabled = isAnalogueMode) {
                            Text("15 kHz (WFM)")
                        }
                        Button(
                            onClick = controller::autoAudioBandwidth,
                            enabled = isAnalogueMode && state.isRunning && !state.isScanningBand && spectrum != null,
                        ) {
                            Text("Auto")
                        }
                    }
                }
            }

            // --- 2. RF / IF Bandwidth (Pre-Demodulation Window) ---
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("RF / IF Pre-Demodulation Bandwidth", style = MaterialTheme.typography.titleMedium)
                    Text("Filters raw IQ samples at 2.4 MHz before atan2 demodulation to reject adjacent channel noise.")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Band Recommended: ${audioBandwidthLabel(defaultRfBandwidthForFrequency(state.frequencyMHz))} kHz")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Auto Switch ", style = MaterialTheme.typography.bodySmall)
                            Switch(
                                checked = state.isAutoRfBandwidthEnabled,
                                onCheckedChange = { controller.setAutoRfBandwidthEnabled(it) },
                                enabled = isAnalogueMode,
                            )
                        }
                    }
                    Text("Current RF Bandwidth: ${if (state.rfBandwidthKHz <= 0.0) "Auto (Carson's Rule)" else "${audioBandwidthLabel(state.rfBandwidthKHz)} kHz"}")
                    Slider(
                        value = (if (rfBandwidthSliderValue <= 0f) 200f else rfBandwidthSliderValue).coerceIn(MIN_RF_BANDWIDTH_KHZ.toFloat(), MAX_RF_BANDWIDTH_KHZ.toFloat()),
                        onValueChange = { rfBandwidthSliderValue = it },
                        onValueChangeFinished = { controller.setRfBandwidth(rfBandwidthSliderValue.toDouble()) },
                        valueRange = MIN_RF_BANDWIDTH_KHZ.toFloat()..MAX_RF_BANDWIDTH_KHZ.toFloat(),
                        enabled = isAnalogueMode,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val enteredRfBw = parseDecimalInput(rfBandwidthInput)
                        val submitRfBw = {
                            enteredRfBw?.let {
                                controller.setRfBandwidth(it)
                                rfBandwidthInputEdited = false
                                rfBandwidthInput = audioBandwidthLabel(controller.state.value.rfBandwidthKHz)
                            }
                        }
                        OutlinedTextField(
                            value = rfBandwidthInput,
                            onValueChange = {
                                rfBandwidthInput = it
                                rfBandwidthInputEdited = true
                            },
                            label = { Text("RF window (kHz)") },
                            singleLine = true,
                            enabled = isAnalogueMode,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = { submitRfBw() }
                            ),
                            modifier = Modifier.weight(1f).onKeyEvent { keyEvent ->
                                if (keyEvent.type == KeyEventType.KeyUp && (keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter)) {
                                    submitRfBw()
                                    true
                                } else {
                                    false
                                }
                            },
                        )
                        Button(
                            onClick = { submitRfBw() },
                            enabled = isAnalogueMode && enteredRfBw != null && !state.isScanningBand,
                        ) {
                            Text("Apply")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = controller::applyRecommendedRfBandwidth, enabled = isAnalogueMode) {
                            Text("Set Band Recommended (${audioBandwidthLabel(defaultRfBandwidthForFrequency(state.frequencyMHz))} kHz)")
                        }
                        Button(onClick = { controller.setRfBandwidth(0.0) }, enabled = isAnalogueMode) {
                            Text("Auto (Carson)")
                        }
                    }
                }
            }

            // --- 3. FM Frequency Deviation (Delta f) ---
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Frequency Deviation (\u0394f)", style = MaterialTheme.typography.titleMedium)
                    Text("Maximum carrier frequency swing. Sets FM discriminator gain and calibrates audio volume.")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Band Recommended: ${audioBandwidthLabel(defaultFrequencyDeviationForFrequency(state.frequencyMHz))} kHz")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Auto Switch ", style = MaterialTheme.typography.bodySmall)
                            Switch(
                                checked = state.isAutoDeviationEnabled,
                                onCheckedChange = { controller.setAutoDeviationEnabled(it) },
                                enabled = isAnalogueMode && state.modulation != RadioModulation.AM,
                            )
                        }
                    }
                    Text("Current Frequency Deviation: ${audioBandwidthLabel(state.frequencyDeviationKHz)} kHz")
                    Slider(
                        value = deviationSliderValue.coerceIn(MIN_FREQUENCY_DEVIATION_KHZ.toFloat(), MAX_FREQUENCY_DEVIATION_KHZ.toFloat()),
                        onValueChange = { deviationSliderValue = it },
                        onValueChangeFinished = { controller.setFrequencyDeviation(deviationSliderValue.toDouble()) },
                        valueRange = MIN_FREQUENCY_DEVIATION_KHZ.toFloat()..MAX_FREQUENCY_DEVIATION_KHZ.toFloat(),
                        enabled = isAnalogueMode && state.modulation != RadioModulation.AM,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val enteredDev = parseDecimalInput(deviationInput)
                        val submitDev = {
                            enteredDev?.let {
                                controller.setFrequencyDeviation(it)
                                deviationInputEdited = false
                                deviationInput = audioBandwidthLabel(controller.state.value.frequencyDeviationKHz)
                            }
                        }
                        OutlinedTextField(
                            value = deviationInput,
                            onValueChange = {
                                deviationInput = it
                                deviationInputEdited = true
                            },
                            label = { Text("Deviation (\u0394f kHz)") },
                            singleLine = true,
                            enabled = isAnalogueMode && state.modulation != RadioModulation.AM,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = { submitDev() }
                            ),
                            modifier = Modifier.weight(1f).onKeyEvent { keyEvent ->
                                if (keyEvent.type == KeyEventType.KeyUp && (keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter)) {
                                    submitDev()
                                    true
                                } else {
                                    false
                                }
                            },
                        )
                        Button(
                            onClick = { submitDev() },
                            enabled = isAnalogueMode && state.modulation != RadioModulation.AM && enteredDev != null && !state.isScanningBand,
                        ) {
                            Text("Apply")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = controller::applyRecommendedDeviation, enabled = isAnalogueMode && state.modulation != RadioModulation.AM) {
                            Text("Set Band Recommended (${audioBandwidthLabel(defaultFrequencyDeviationForFrequency(state.frequencyMHz))} kHz)")
                        }
                    }
                }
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

private fun calculateNiceStep(spanMHz: Double): Double {
    val raw = spanMHz / 200.0
    val niceSteps = doubleArrayOf(0.001, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.0, 5.0)
    return niceSteps.minByOrNull { kotlin.math.abs(it - raw) } ?: 0.1
}

private fun roundToStep(frequencyMHz: Double, stepMHz: Double): Double {
    if (stepMHz <= 0.0) return frequencyMHz
    val steps = kotlin.math.round(frequencyMHz / stepMHz)
    return (steps * stepMHz).coerceIn(MIN_RECEIVER_FREQUENCY_MHZ, MAX_RECEIVER_FREQUENCY_MHZ)
}
