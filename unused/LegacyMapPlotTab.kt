package org.example.radio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Archived legacy custom coastline radar Map Plot tab (replaced by GoogleMapsAisTab).
 */
@Composable
fun LegacyMapPlotTab(aisVessels: Map<Long, AisVessel>) {
    val textMeasurer = rememberTextMeasurer()
    val positionedVessels = remember(aisVessels) {
        aisVessels.values.filter { it.latitude != 0.0 || it.longitude != 0.0 }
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
        CopenhagenCoastlineData.LANDMASSES.forEach { landmass ->
            if (landmass.points.size >= 3) {
                val polyPath = Path()
                landmass.points.forEachIndexed { idx, pt ->
                    val px = ((pt.lon - lonMin) / lonSpan).toFloat() * size.width
                    val py = (1.0f - ((pt.lat - latMin) / latSpan).toFloat()) * size.height
                    if (idx == 0) polyPath.moveTo(px, py) else polyPath.lineTo(px, py)
                }
                polyPath.close()
                drawPath(polyPath, Color(0xFF1B2430))
                drawPath(polyPath, Color(0xFF384D66), style = Stroke(width = 1.2.dp.toPx()))
            }
        }

        val pKastrup = Offset(((12.65 - lonMin) / lonSpan).toFloat() * size.width, (1.0f - ((55.62 - latMin) / latSpan).toFloat()) * size.height)
        val pPeberholm = Offset(((12.74 - lonMin) / lonSpan).toFloat() * size.width, (1.0f - ((55.59 - latMin) / latSpan).toFloat()) * size.height)
        val pMalmo = Offset(((12.93 - lonMin) / lonSpan).toFloat() * size.width, (1.0f - ((55.58 - latMin) / latSpan).toFloat()) * size.height)
        drawLine(Color(0xFF5A728D), pKastrup, pPeberholm, strokeWidth = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
        drawLine(Color(0xFF6E8CAE), pPeberholm, pMalmo, strokeWidth = 2.dp.toPx())

        val radarCenter = Offset(size.width / 2f, size.height / 2f)
        drawCircle(Color(0xFF243345), radius = size.height * 0.45f, center = radarCenter, style = Stroke(width = 1.dp.toPx()))
        drawCircle(Color(0xFF243345), radius = size.height * 0.25f, center = radarCenter, style = Stroke(width = 1.dp.toPx()))
        drawLine(Color(0xFF243345), Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), strokeWidth = 1.dp.toPx())
        drawLine(Color(0xFF243345), Offset(size.width / 2f, 0f), Offset(size.width / 2f, size.height), strokeWidth = 1.dp.toPx())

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
                drawLine(color = Color(0xFF66D9EF), start = pos, end = vectorEnd, strokeWidth = 2.dp.toPx())
            }

            drawCircle(color = Color(0xFFFFC857), radius = 6.dp.toPx(), center = pos)
            drawCircle(color = Color(0xFF0D131A), radius = 2.5.dp.toPx(), center = pos)

            val labelText = vessel.vesselName?.takeIf { it.isNotBlank() } ?: "MMSI ${vessel.mmsi}"
            val textLayoutResult = textMeasurer.measure(
                text = labelText,
                style = TextStyle(color = Color(0xFFFFFFFF), fontSize = 11.sp),
            )
            drawText(
                textLayoutResult = textLayoutResult,
                topLeft = Offset(x + 10.dp.toPx(), y - (textLayoutResult.size.height / 2f)),
            )
        }
    }
}
