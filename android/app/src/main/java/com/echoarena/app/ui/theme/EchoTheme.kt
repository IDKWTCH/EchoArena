package com.echoarena.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object EchoColors {
    val TrueBlack = Color(0xFF000000)
    val SurfaceDim = Color(0xFF0B1012)
    val SurfaceBorder = Color(0xFF1A2A30)
    val SonarCyan = Color(0xFF1FE4D4)
    val SonarCyanDim = Color(0xFF0E5E59)
    val WarnAmber = Color(0xFFF2A93B)
    val ThreatRed = Color(0xFFFF4B5C)
    val StealthGreen = Color(0xFF39D98A)
    val TextPrimary = Color(0xFFD8F3F0)
    val TextMuted = Color(0xFF6B8A8E)
}

private val EchoDarkScheme = darkColorScheme(
    primary = EchoColors.SonarCyan,
    onPrimary = EchoColors.TrueBlack,
    secondary = EchoColors.WarnAmber,
    background = EchoColors.TrueBlack,
    surface = EchoColors.SurfaceDim,
    onBackground = EchoColors.TextPrimary,
    onSurface = EchoColors.TextPrimary,
    error = EchoColors.ThreatRed
)

@Composable
fun EchoArenaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = EchoDarkScheme,
        content = content
    )
}
