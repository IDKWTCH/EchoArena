package com.echoarena.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.echoarena.app.core.DistanceBand
import com.echoarena.app.service.PeerUiState
import com.echoarena.app.ui.theme.EchoColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@Composable
fun SonarRadarCanvas(
    peers: List<PeerUiState>,
    pingActive: Boolean,
    sweepProgress: Float,
    heartbeatBpm: Int,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val radius = min(size.width, size.height) * 0.46f
        val center = Offset(size.width / 2f, size.height / 2f)

        // Concentric qualitative band rings: Immediate / Close / Mid / Far
        val ringFractions = listOf(0.24f, 0.48f, 0.74f, 1.0f)
        ringFractions.forEachIndexed { idx, frac ->
            val r = radius * frac
            val strokeColor = if (idx == 0 && heartbeatBpm >= 145) {
                EchoColors.ThreatRed.copy(alpha = 0.55f)
            } else {
                EchoColors.SonarCyanDim.copy(alpha = 0.55f - idx * 0.08f)
            }
            drawCircle(
                color = strokeColor,
                radius = r,
                center = center,
                style = Stroke(width = if (idx == 0) 2.5f else 1.5f)
            )
        }

        // Crosshair axes
        drawLine(
            color = EchoColors.SonarCyanDim.copy(alpha = 0.3f),
            start = Offset(center.x - radius, center.y),
            end = Offset(center.x + radius, center.y),
            strokeWidth = 1f
        )
        drawLine(
            color = EchoColors.SonarCyanDim.copy(alpha = 0.3f),
            start = Offset(center.x, center.y - radius),
            end = Offset(center.x, center.y + radius),
            strokeWidth = 1f
        )

        // Active expanding sonar ping wave
        if (pingActive) {
            val waveR = radius * sweepProgress
            val waveAlpha = (1f - sweepProgress).coerceIn(0f, 1f)
            drawCircle(
                color = EchoColors.SonarCyan.copy(alpha = waveAlpha * 0.75f),
                radius = waveR,
                center = center,
                style = Stroke(width = 4f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.Transparent,
                        EchoColors.SonarCyan.copy(alpha = waveAlpha * 0.16f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = (waveR + 18f).coerceAtLeast(1f)
                ),
                radius = waveR,
                center = center
            )
        }

        // Center player node
        drawCircle(
            color = EchoColors.SonarCyan,
            radius = 7f,
            center = center
        )

        // Exposed peer blips mapped to their distance band ring
        peers.forEach { peer ->
            if (!peer.isRevealed && !peer.isPinging) return@forEach
            val distFrac = when (peer.estimate.band) {
                DistanceBand.IMMEDIATE -> 0.17f
                DistanceBand.CLOSE -> 0.37f
                DistanceBand.MID -> 0.62f
                DistanceBand.FAR -> 0.87f
            }
            val angleRad = (peer.bearingDeg - 90f) * PI / 180.0
            val bx = center.x + (radius * distFrac * cos(angleRad)).toFloat()
            val by = center.y + (radius * distFrac * sin(angleRad)).toFloat()
            val blipColor = when (peer.estimate.band) {
                DistanceBand.IMMEDIATE -> EchoColors.ThreatRed
                DistanceBand.CLOSE -> EchoColors.WarnAmber
                else -> EchoColors.SonarCyan
            }
            if (peer.noiseLevel >= 135) {
                drawCircle(
                    color = blipColor.copy(alpha = 0.25f),
                    radius = 24f,
                    center = Offset(bx, by)
                )
            }
            drawCircle(
                color = blipColor,
                radius = 9f,
                center = Offset(bx, by)
            )
        }
    }
}

@Composable
fun RssiSparkline(history: List<Pair<Double, Double>>) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
    ) {
        if (history.size < 2) return@Canvas
        val minDbm = -105.0
        val maxDbm = -40.0
        val stepX = size.width / (history.size - 1).coerceAtLeast(1)

        val rawPath = Path()
        val kalmanPath = Path()
        history.forEachIndexed { idx, (raw, kal) ->
            val x = idx * stepX
            val yr = size.height * (1f - ((raw - minDbm) / (maxDbm - minDbm)).toFloat().coerceIn(0f, 1f))
            val yk = size.height * (1f - ((kal - minDbm) / (maxDbm - minDbm)).toFloat().coerceIn(0f, 1f))
            if (idx == 0) {
                rawPath.moveTo(x, yr)
                kalmanPath.moveTo(x, yk)
            } else {
                rawPath.lineTo(x, yr)
                kalmanPath.lineTo(x, yk)
            }
        }
        drawPath(rawPath, color = EchoColors.WarnAmber.copy(alpha = 0.55f), style = Stroke(width = 2f))
        drawPath(kalmanPath, color = EchoColors.SonarCyan, style = Stroke(width = 3.5f))
    }
}
