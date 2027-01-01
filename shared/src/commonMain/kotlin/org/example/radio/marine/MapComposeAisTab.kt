package org.example.radio.marine

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.launch
import ovh.plrapps.mapcompose.api.BoundingBox
import ovh.plrapps.mapcompose.api.addLayer
import ovh.plrapps.mapcompose.api.addMarker
import ovh.plrapps.mapcompose.api.addPath
import ovh.plrapps.mapcompose.api.enableMouseWheelZoom
import ovh.plrapps.mapcompose.api.onMarkerClick
import ovh.plrapps.mapcompose.api.removeAllMarkers
import ovh.plrapps.mapcompose.api.removeAllPaths
import ovh.plrapps.mapcompose.api.removeLayer
import ovh.plrapps.mapcompose.api.scale
import ovh.plrapps.mapcompose.api.scrollTo
import ovh.plrapps.mapcompose.api.snapScrollTo
import ovh.plrapps.mapcompose.ui.MapUI
import ovh.plrapps.mapcompose.ui.state.MapState

private fun formatMapComposeCoord(value: Double): String {
    val scaled = (abs(value) * 10000.0).roundToInt()
    val whole = scaled / 10000
    val frac = (scaled % 10000).toString().padStart(4, '0')
    return "$whole.$frac"
}

@Composable
internal fun MapComposeAisTab(
    vessels: Collection<AisVessel>,
) {
    val locodeLoadedVersion by AisDestinationResolver.loadedVersion
    val positionedVessels = remember(vessels) {
        vessels.filter { it.latitude != 0.0 || it.longitude != 0.0 }
    }

    val scope = rememberCoroutineScope()
    var useDirectionArrows by remember { mutableStateOf(false) }
    var showSeaMarks by remember { mutableStateOf(true) }
    var selectedVesselMmsi by remember { mutableStateOf<Long?>(null) }
    var seaMarkLayerId by remember { mutableStateOf<String?>(null) }
    var hasInitializedCamera by remember { mutableStateOf(false) }

    val mapState = remember {
        MapState(
            levelCount = MAPCOMPOSE_LEVEL_COUNT,
            fullWidth = MAPCOMPOSE_FULL_SIZE,
            fullHeight = MAPCOMPOSE_FULL_SIZE,
            tileSize = MAPCOMPOSE_TILE_SIZE,
            workerCount = 16,
        ).apply {
            enableMouseWheelZoom()
            addLayer(createOpenStreetMapTileProvider())
            onMarkerClick { id, _, _ ->
                selectedVesselMmsi = id.removePrefix("vessel-").toLongOrNull()
            }
        }
    }

    // Toggle OpenSeaMap nautical seamarks overlay layer
    LaunchedEffect(showSeaMarks) {
        if (showSeaMarks) {
            if (seaMarkLayerId == null) {
                seaMarkLayerId = mapState.addLayer(createOpenSeaMapTileProvider(), initialOpacity = 0.9f)
            }
        } else {
            seaMarkLayerId?.let { id ->
                mapState.removeLayer(id)
                seaMarkLayerId = null
            }
        }
    }

    // Initial camera placement (center on discovered vessels or Copenhagen)
    LaunchedEffect(Unit) {
        if (!hasInitializedCamera) {
            val cam = computeAutoFitCamera(positionedVessels)
            mapState.scale = osmZoomToScale(cam.zoom)
            mapState.snapScrollTo(
                x = lonToNormalizedX(cam.centerLon),
                y = latToNormalizedY(cam.centerLat),
            )
            hasInitializedCamera = true
        }
    }

    // Sync vessel tracks and markers whenever vessels, arrow mode, or selection changes
    LaunchedEffect(positionedVessels, useDirectionArrows, selectedVesselMmsi) {
        mapState.removeAllPaths()
        mapState.removeAllMarkers()

        for (vessel in positionedVessels) {
            val vesselColor = NavigationalStatus.colorForCode(vessel.navStatus)
            val isSelected = vessel.mmsi == selectedVesselMmsi

            if (vessel.track.size >= 2) {
                mapState.addPath(
                    id = "track-casing-${vessel.mmsi}",
                    width = if (isSelected) 4.5.dp else 3.5.dp,
                    color = Color(0xB3FFFFFF),
                    zIndex = if (isSelected) 1.5f else 0.5f,
                ) {
                    addPoints(vessel.track.map { Pair(lonToNormalizedX(it.lon), latToNormalizedY(it.lat)) })
                }
                mapState.addPath(
                    id = "track-${vessel.mmsi}",
                    width = if (isSelected) 2.5.dp else 2.dp,
                    color = if (isSelected) Color(0xFF00B0FF) else vesselColor.copy(alpha = 0.85f),
                    zIndex = if (isSelected) 2.0f else 1.0f,
                ) {
                    addPoints(vessel.track.map { Pair(lonToNormalizedX(it.lon), latToNormalizedY(it.lat)) })
                }
            }

            val nx = lonToNormalizedX(vessel.longitude)
            val ny = latToNormalizedY(vessel.latitude)
            val isMoving = vessel.speedKnots > 0.1
            val name = vessel.vesselName?.takeIf { it.isNotBlank() } ?: "MMSI ${vessel.mmsi}"
            val labelText = if (isMoving) "$name (${vessel.speedKnots} kt)" else name

            mapState.addMarker(
                id = "vessel-${vessel.mmsi}",
                x = nx,
                y = ny,
                relativeOffset = Offset(-0.12f, -0.5f),
                zIndex = if (isSelected) 10f else 5f,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Canvas(modifier = Modifier.size(24.dp)) {
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val center = Offset(cx, cy)
                        if (isSelected) {
                            drawCircle(
                                color = Color(0xFFFFD54F),
                                radius = 11.dp.toPx(),
                                center = center,
                                style = Stroke(width = 2.5.dp.toPx()),
                            )
                        }
                        if (useDirectionArrows && isMoving) {
                            val rad = (vessel.courseDegrees - 90.0) * (PI / 180.0)
                            val fx = cos(rad).toFloat()
                            val fy = sin(rad).toFloat()
                            val px = -fy
                            val py = fx

                            val tipLen = 9.dp.toPx()
                            val wingBack = 6.5.dp.toPx()
                            val wingHalf = 5.5.dp.toPx()
                            val notchBack = 2.5.dp.toPx()

                            val arrowPath = Path().apply {
                                moveTo(cx + fx * tipLen, cy + fy * tipLen)
                                lineTo(cx - fx * wingBack + px * wingHalf, cy - fy * wingBack + py * wingHalf)
                                lineTo(cx - fx * notchBack, cy - fy * notchBack)
                                lineTo(cx - fx * wingBack - px * wingHalf, cy - fy * wingBack - py * wingHalf)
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
                            drawCircle(color = Color.White, radius = 6.5.dp.toPx(), center = center)
                            drawCircle(color = vesselColor, radius = 4.5.dp.toPx(), center = center)
                        }
                    }
                    Text(
                        text = labelText,
                        color = Color.White,
                        fontSize = 10.sp,
                        modifier = Modifier
                            .background(Color(0xCC111822), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }

    val selectedVessel = remember(positionedVessels, selectedVesselMmsi) {
        positionedVessels.firstOrNull { it.mmsi == selectedVesselMmsi }
    }

    val approxZoom = remember(mapState.scale) {
        val s = mapState.scale.coerceAtLeast(1e-9)
        (MAPCOMPOSE_LEVEL_COUNT - 1 + ln(s) / ln(2.0)).roundToInt().coerceIn(0, 18)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Controls Row 1: Zoom / Fit + OpenSeaMap seamark overlay toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("OpenSeaMap seamarks", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = showSeaMarks,
                    onCheckedChange = { showSeaMarks = it },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = {
                        mapState.scale = (mapState.scale * 0.5).coerceAtLeast(osmZoomToScale(2))
                    },
                ) {
                    Text("\u2212")
                }
                OutlinedButton(
                    onClick = {
                        mapState.scale = (mapState.scale * 2.0).coerceAtMost(1.0)
                    },
                ) {
                    Text("+")
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            if (positionedVessels.size >= 2) {
                                val minX = positionedVessels.minOf { lonToNormalizedX(it.longitude) }
                                val maxX = positionedVessels.maxOf { lonToNormalizedX(it.longitude) }
                                val minY = positionedVessels.minOf { latToNormalizedY(it.latitude) }
                                val maxY = positionedVessels.maxOf { latToNormalizedY(it.latitude) }
                                mapState.scrollTo(
                                    area = BoundingBox(
                                        xLeft = minX,
                                        yTop = minY,
                                        xRight = maxX,
                                        yBottom = maxY,
                                    ),
                                    padding = Offset(0.15f, 0.15f),
                                )
                            } else {
                                val cam = computeAutoFitCamera(positionedVessels)
                                mapState.scrollTo(
                                    x = lonToNormalizedX(cam.centerLon),
                                    y = latToNormalizedY(cam.centerLat),
                                    destScale = osmZoomToScale(cam.zoom),
                                )
                            }
                        }
                    },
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

        // Interactive MapComposeMP Viewport (native pan, fling, pinch/mousewheel zoom)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(GOOGLE_STATIC_MAP_WIDTH_PX.toFloat() / GOOGLE_STATIC_MAP_HEIGHT_PX.toFloat())
                .clip(RoundedCornerShape(6.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                .background(Color(0xFF101923)),
        ) {
            MapUI(
                modifier = Modifier.fillMaxSize(),
                state = mapState,
            )
        }

        Text(
            "MapComposeMP (OpenStreetMap + OpenSeaMap) · Zoom ~$approxZoom · ${positionedVessels.size} vessel(s) · " +
                "Green=Motor · Teal=Sail · Orange=Anchor · Grey=Moored · Purple=Fishing · Red=Alert · Blue=Other",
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
                        "Pos: ${formatMapComposeCoord(selectedVessel.latitude)}°${if (selectedVessel.latitude >= 0) "N" else "S"}, " +
                            "${formatMapComposeCoord(selectedVessel.longitude)}°${if (selectedVessel.longitude >= 0) "E" else "W"} | " +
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
