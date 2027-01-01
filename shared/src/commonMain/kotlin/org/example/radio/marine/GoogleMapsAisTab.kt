package org.example.radio.marine

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay

private val VESSEL_TRACK_SELECTED = Color(0xFF00B0FF)

private fun formatCoord(value: Double): String {
    val scaled = (abs(value) * 10000.0).roundToInt()
    val whole = scaled / 10000
    val frac = (scaled % 10000).toString().padStart(4, '0')
    return "$whole.$frac"
}

@Composable
internal fun GoogleMapsAisTab(
    vessels: Collection<AisVessel>,
) {
    val apiKey = remember { loadGoogleMapsApiKey() }
    val locodeLoadedVersion by AisDestinationResolver.loadedVersion
    val positionedVessels = remember(vessels) {
        vessels.filter { it.latitude != 0.0 || it.longitude != 0.0 }
    }

    if (apiKey.isNullOrBlank()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Google Maps API key not found",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.error,
            )
            Text(
                "Place your Google Maps API key in the file named \"secret\" in the project root directory and reopen this dialog.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }

    var camera by remember { mutableStateOf(computeAutoFitCamera(positionedVessels)) }
    var hasAutoCenteredOnVessel by remember { mutableStateOf(positionedVessels.isNotEmpty()) }
    var mapType by remember { mutableStateOf("roadmap") }
    var useDirectionArrows by remember { mutableStateOf(false) }
    var mapBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var selectedVesselMmsi by remember { mutableStateOf<Long?>(null) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }

    val currentCamera by rememberUpdatedState(camera)
    val currentViewportSize by rememberUpdatedState(viewportSize)

    // If the dialog opened before any vessel had a position, auto-fit once the first positioned vessel arrives
    LaunchedEffect(positionedVessels.isNotEmpty()) {
        if (!hasAutoCenteredOnVessel && positionedVessels.isNotEmpty()) {
            camera = computeAutoFitCamera(positionedVessels)
            hasAutoCenteredOnVessel = true
        }
    }

    LaunchedEffect(apiKey, camera, mapType) {
        // Brief debounce when zooming/panning an already-loaded map so rapid mousewheel steps coalesce into one fetch
        if (mapBitmap != null) {
            delay(150)
        }
        isLoading = true
        errorMessage = null
        val result = fetchGoogleStaticMap(
            apiKey = apiKey,
            camera = camera,
            widthPx = GOOGLE_STATIC_MAP_WIDTH_PX,
            heightPx = GOOGLE_STATIC_MAP_HEIGHT_PX,
            mapType = mapType,
        )
        if (result.image != null) {
            mapBitmap = result.image
            errorMessage = null
        } else {
            errorMessage = result.errorMessage ?: "Failed to load Google Map."
        }
        isLoading = false
    }

    val textMeasurer = rememberTextMeasurer()
    val selectedVessel = remember(positionedVessels, selectedVesselMmsi) {
        positionedVessels.firstOrNull { it.mmsi == selectedVesselMmsi }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Controls Row 1: Map type chips + Zoom / Fit buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    "roadmap" to "Road",
                    "satellite" to "Satellite",
                    "hybrid" to "Hybrid",
                    "terrain" to "Terrain",
                ).forEach { entry ->
                    val id = entry.first
                    val label = entry.second
                    FilterChip(
                        selected = mapType == id,
                        onClick = { mapType = id },
                        label = { Text(label) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = { camera = camera.copy(zoom = (camera.zoom - 1).coerceAtLeast(3)) },
                    enabled = camera.zoom > 3,
                ) {
                    Text("\u2212")
                }
                OutlinedButton(
                    onClick = { camera = camera.copy(zoom = (camera.zoom + 1).coerceAtMost(18)) },
                    enabled = camera.zoom < 18,
                ) {
                    Text("+")
                }
                OutlinedButton(
                    onClick = { camera = computeAutoFitCamera(positionedVessels) },
                ) {
                    Text("Fit Vessels")
                }
            }
        }

        // Controls Row 2: Direction arrows switch
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Show directional arrows for moving vessels (stationary stay dots)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Switch(
                checked = useDirectionArrows,
                onCheckedChange = { useDirectionArrows = it },
            )
        }

        // Map Viewport (640:400 exact aspect ratio matching Google Static Map request)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(GOOGLE_STATIC_MAP_WIDTH_PX.toFloat() / GOOGLE_STATIC_MAP_HEIGHT_PX.toFloat())
                .clip(RoundedCornerShape(6.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                .background(Color(0xFF101923))
                .clipToBounds()
                .onSizeChanged { viewportSize = it }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type == PointerEventType.Scroll) {
                                val firstChange = event.changes.firstOrNull()
                                val deltaY = firstChange?.scrollDelta?.y ?: 0f
                                if (deltaY != 0f) {
                                    event.changes.forEach { it.consume() }
                                    val cam = currentCamera
                                    val vp = currentViewportSize
                                    val zoomDelta = if (deltaY < 0f) 1 else -1
                                    val newZoom = (cam.zoom + zoomDelta).coerceIn(3, 18)
                                    if (newZoom != cam.zoom) {
                                        if (firstChange != null && vp.width > 0 && vp.height > 0) {
                                            // Keep the geographic location under the mouse cursor fixed while zooming
                                            val u = firstChange.position.x.toDouble() / vp.width.toDouble()
                                            val v = firstChange.position.y.toDouble() / vp.height.toDouble()
                                            val wxCursor = mercatorX(cam.centerLon, cam.zoom) + (u - 0.5) * GOOGLE_STATIC_MAP_WIDTH_PX
                                            val wyCursor = mercatorY(cam.centerLat, cam.zoom) + (v - 0.5) * GOOGLE_STATIC_MAP_HEIGHT_PX
                                            val geoUnderCursor = worldToLatLon(wxCursor, wyCursor, cam.zoom)

                                            val newCenterWx = mercatorX(geoUnderCursor.lon, newZoom) - (u - 0.5) * GOOGLE_STATIC_MAP_WIDTH_PX
                                            val newCenterWy = mercatorY(geoUnderCursor.lat, newZoom) - (v - 0.5) * GOOGLE_STATIC_MAP_HEIGHT_PX
                                            val newCenter = worldToLatLon(newCenterWx, newCenterWy, newZoom)
                                            camera = GoogleMapCamera(newCenter.lat, newCenter.lon, newZoom)
                                        } else {
                                            camera = cam.copy(zoom = newZoom)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                .pointerInput(camera, viewportSize) {
                    detectDragGestures(
                        onDrag = { change, dragAmount ->
                            change.consume()
                            dragOffset += dragAmount
                        },
                        onDragEnd = {
                            if (viewportSize.width > 0 && viewportSize.height > 0 &&
                                (abs(dragOffset.x) > 2f || abs(dragOffset.y) > 2f)
                            ) {
                                val dxLogical = dragOffset.x.toDouble() * GOOGLE_STATIC_MAP_WIDTH_PX / viewportSize.width
                                val dyLogical = dragOffset.y.toDouble() * GOOGLE_STATIC_MAP_HEIGHT_PX / viewportSize.height
                                val cx = mercatorX(camera.centerLon, camera.zoom)
                                val cy = mercatorY(camera.centerLat, camera.zoom)
                                val shifted = worldToLatLon(cx - dxLogical, cy - dyLogical, camera.zoom)
                                camera = camera.copy(centerLat = shifted.lat, centerLon = shifted.lon)
                            }
                            dragOffset = Offset.Zero
                        },
                        onDragCancel = { dragOffset = Offset.Zero },
                    )
                }
                .pointerInput(positionedVessels, camera, viewportSize) {
                    detectTapGestures { tapOffset ->
                        if (viewportSize.width <= 0 || viewportSize.height <= 0) return@detectTapGestures
                        var closestMmsi: Long? = null
                        var closestDist = 24.dp.toPx()
                        for (vessel in positionedVessels) {
                            val (u, v) = projectToNormalizedMapCoords(vessel.latitude, vessel.longitude, camera)
                            val px = (u * viewportSize.width).toFloat()
                            val py = (v * viewportSize.height).toFloat()
                            val dist = hypot(tapOffset.x - px, tapOffset.y - py)
                            if (dist < closestDist) {
                                closestDist = dist
                                closestMmsi = vessel.mmsi
                            }
                        }
                        selectedVesselMmsi = closestMmsi
                    }
                },
        ) {
            val bitmap = mapBitmap
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "Google Map with AIS vessels",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Live AIS Vessels & Historical Tracks Canvas Overlay (exact Web Mercator projection)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                if (w <= 0f || h <= 0f) return@Canvas

                // Pass 1: Draw vessel tracks (breadcrumb paths) beneath all vessel markers
                for (vessel in positionedVessels) {
                    val trackPoints = vessel.track
                    if (trackPoints.size < 2) continue

                    val isSelected = vessel.mmsi == selectedVesselMmsi
                    val vesselColor = NavigationalStatus.colorForCode(vessel.navStatus)
                    val trackPath = Path()
                    val projected = ArrayList<Offset>(trackPoints.size)
                    for (idx in trackPoints.indices) {
                        val pt = trackPoints[idx]
                        val (u, v) = projectToNormalizedMapCoords(pt.lat, pt.lon, camera)
                        val px = (u * w).toFloat() + dragOffset.x
                        val py = (v * h).toFloat() + dragOffset.y
                        val offset = Offset(px, py)
                        projected.add(offset)
                        if (idx == 0) trackPath.moveTo(px, py) else trackPath.lineTo(px, py)
                    }

                    // Crisp white casing + status-colored track line for visibility on both Road & Satellite maps
                    drawPath(
                        path = trackPath,
                        color = Color(0xB3FFFFFF),
                        style = Stroke(
                            width = (if (isSelected) 4.5.dp else 3.5.dp).toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )
                    drawPath(
                        path = trackPath,
                        color = if (isSelected) VESSEL_TRACK_SELECTED else vesselColor.copy(alpha = 0.85f),
                        style = Stroke(
                            width = (if (isSelected) 2.5.dp else 2.dp).toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )

                    // Subtle breadcrumb dots at historical fixes (excluding the current position drawn in Pass 2)
                    val dotRadius = 2.dp.toPx()
                    for (idx in 0 until projected.size - 1) {
                        val pt = projected[idx]
                        if (pt.x in -10f..(w + 10f) && pt.y in -10f..(h + 10f)) {
                            drawCircle(
                                color = Color.White,
                                radius = dotRadius + 0.8.dp.toPx(),
                                center = pt,
                            )
                            drawCircle(
                                color = if (isSelected) VESSEL_TRACK_SELECTED else vesselColor,
                                radius = dotRadius,
                                center = pt,
                            )
                        }
                    }
                }

                // Pass 2: Draw current vessel markers & name labels
                for (vessel in positionedVessels) {
                    val (u, v) = projectToNormalizedMapCoords(vessel.latitude, vessel.longitude, camera)
                    val x = (u * w).toFloat() + dragOffset.x
                    val y = (v * h).toFloat() + dragOffset.y
                    if (x < -40f || x > w + 40f || y < -40f || y > h + 40f) continue

                    val pos = Offset(x, y)
                    val isSelected = vessel.mmsi == selectedVesselMmsi
                    val isMoving = vessel.speedKnots > 0.1
                    val vesselColor = NavigationalStatus.colorForCode(vessel.navStatus)

                    if (isSelected) {
                        drawCircle(
                            color = Color(0xFFFFD54F),
                            radius = 12.dp.toPx(),
                            center = pos,
                            style = Stroke(width = 2.5.dp.toPx()),
                        )
                    }

                    if (useDirectionArrows && isMoving) {
                        // Directional arrow pointing along courseDegrees (0° = North, 90° = East)
                        val rad = (vessel.courseDegrees - 90.0) * (PI / 180.0)
                        val fx = cos(rad).toFloat()
                        val fy = sin(rad).toFloat()
                        val px = -fy
                        val py = fx

                        val tipLen = 10.dp.toPx()
                        val wingBack = 7.dp.toPx()
                        val wingHalf = 6.dp.toPx()
                        val notchBack = 3.dp.toPx()

                        val arrowPath = Path().apply {
                            moveTo(x + fx * tipLen, y + fy * tipLen)
                            lineTo(x - fx * wingBack + px * wingHalf, y - fy * wingBack + py * wingHalf)
                            lineTo(x - fx * notchBack, y - fy * notchBack)
                            lineTo(x - fx * wingBack - px * wingHalf, y - fy * wingBack - py * wingHalf)
                            close()
                        }
                        drawPath(
                            path = arrowPath,
                            color = Color.White,
                            style = Stroke(width = 2.5.dp.toPx(), join = StrokeJoin.Round),
                        )
                        drawPath(
                            path = arrowPath,
                            color = vesselColor,
                        )
                    } else {
                        // Status-colored dot (for stationary vessels, or all vessels when arrows are off)
                        drawCircle(
                            color = Color.White,
                            radius = 7.dp.toPx(),
                            center = pos,
                        )
                        drawCircle(
                            color = vesselColor,
                            radius = 5.dp.toPx(),
                            center = pos,
                        )
                    }

                    // High-contrast label pill
                    val name = vessel.vesselName?.takeIf { it.isNotBlank() } ?: "MMSI ${vessel.mmsi}"
                    val labelText = if (isMoving) "$name (${vessel.speedKnots} kt)" else name
                    val layout = textMeasurer.measure(
                        text = labelText,
                        style = TextStyle(color = Color.White, fontSize = 10.sp),
                    )
                    val padH = 4.dp.toPx()
                    val padV = 2.dp.toPx()
                    val pillLeft = x + 10.dp.toPx()
                    val pillTop = y - (layout.size.height / 2f) - padV
                    drawRoundRect(
                        color = Color(0xCC111822),
                        topLeft = Offset(pillLeft, pillTop),
                        size = Size(layout.size.width + padH * 2f, layout.size.height + padV * 2f),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                    )
                    drawText(
                        textLayoutResult = layout,
                        topLeft = Offset(pillLeft + padH, pillTop + padV),
                    )
                }
            }

            if (isLoading) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .background(Color(0xBB0D131A), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                        Text("Loading…", color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            if (errorMessage != null && bitmap == null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(16.dp)
                        .background(Color(0xE6141D26), RoundedCornerShape(8.dp))
                        .padding(16.dp),
                ) {
                    Text(
                        errorMessage ?: "",
                        color = Color(0xFFFFCDD2),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        if (errorMessage != null && mapBitmap != null) {
            Text(
                errorMessage ?: "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        // Status & color legend line
        Text(
            "Zoom ${camera.zoom} · Center ${formatCoord(camera.centerLat)}°${if (camera.centerLat >= 0) "N" else "S"}, " +
                "${formatCoord(camera.centerLon)}°${if (camera.centerLon >= 0) "E" else "W"} · " +
                "${positionedVessels.size} vessel(s) · Green=Motor · Teal=Sail · Orange=Anchor · Grey=Moored · Purple=Fishing · Red=Alert · Blue=Other",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (selectedVessel != null) {
            val resolvedDestination = remember(selectedVessel.destination, locodeLoadedVersion) {
                AisDestinationResolver.resolveDestination(selectedVessel.destination)
            }
            val navStatus = NavigationalStatus.availableStatus(selectedVessel.navStatus)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        selectedVessel.vesselName?.let { "$it (MMSI ${selectedVessel.mmsi})" } ?: "MMSI ${selectedVessel.mmsi}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (navStatus != null) {
                        Text(
                            "Nav. Status: ${navStatus.labelDa}",
                            style = MaterialTheme.typography.bodySmall,
                            color = navStatus.markerColor,
                        )
                    }
                    Text(
                        "Pos: ${formatCoord(selectedVessel.latitude)}°${if (selectedVessel.latitude >= 0) "N" else "S"}, " +
                            "${formatCoord(selectedVessel.longitude)}°${if (selectedVessel.longitude >= 0) "E" else "W"} | " +
                            "Speed: ${selectedVessel.speedKnots} kts | Course: ${selectedVessel.courseDegrees}°" +
                            " | Track pts: ${selectedVessel.track.size}" +
                            selectedVessel.channel?.let { " | Ch: $it" }.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (resolvedDestination != null || selectedVessel.callSign != null) {
                        Text(
                            listOfNotNull(
                                selectedVessel.callSign?.let { "Call: $it" },
                                resolvedDestination?.let { "Dest: $it" },
                                selectedVessel.shipType.takeIf { it > 0 }?.let { getShipTypeDescription(it) },
                            ).joinToString(" | "),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}
