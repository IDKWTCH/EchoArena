package com.echoarena.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.echoarena.app.core.DistanceBand
import com.echoarena.app.core.EnvironmentPreset
import com.echoarena.app.core.GameMode
import com.echoarena.app.core.GamePhase
import com.echoarena.app.core.PlayerRole
import com.echoarena.app.core.QrRoomShare
import com.echoarena.app.service.CalibrationStage
import com.echoarena.app.service.CalibrationUiState
import com.echoarena.app.service.MatchConfig
import com.echoarena.app.service.RadarUiState
import com.echoarena.app.ui.theme.EchoColors

@Composable
fun LobbyScreen(
    config: MatchConfig,
    calibration: CalibrationUiState,
    hasBlePermissions: Boolean,
    rustLoaded: Boolean,
    onConfigChange: (MatchConfig) -> Unit,
    onRequestPermissions: () -> Unit,
    onShareRoomText: (String) -> Unit,
    onTestPulse: () -> Unit,
    onOpenCalibration: () -> Unit,
    onOpenBatteryGuide: () -> Unit,
    onStartMatch: () -> Unit
) {
    var showQrModal by remember { mutableStateOf(false) }
    var showJoinModal by remember { mutableStateOf(false) }
    var joinInput by remember { mutableStateOf("") }
    var joinError by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EchoColors.TrueBlack)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "ECHOARENA",
            color = EchoColors.SonarCyan,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 4.sp
        )
        Text(
            text = "Offline BLE Sonar & Stealth • Core: ${if (rustLoaded) "Rust Native" else "Kotlin Parity"}",
            color = EchoColors.TextMuted,
            fontSize = 12.sp
        )

        SectionCard("ROOM PIN, SLOT & QR SHARE") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = config.pin,
                    onValueChange = { v ->
                        val digits = v.filter { it.isDigit() }.take(4)
                        onConfigChange(config.copy(pin = digits))
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    label = { Text("4-Digit PIN") }
                )
                OutlinedButton(onClick = {
                    val randPin = (1000..9999).random().toString()
                    onConfigChange(config.copy(pin = randPin))
                }) {
                    Text("NEW", color = EchoColors.SonarCyan)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { showQrModal = true },
                    modifier = Modifier.weight(1f),
                    enabled = config.pin.length == 4
                ) {
                    Text("SHOW QR", color = EchoColors.SonarCyan, fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = {
                        joinInput = ""
                        joinError = false
                        showJoinModal = true
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("JOIN URI/PIN", color = EchoColors.TextPrimary, fontSize = 11.sp)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Player Slot (0–15)", color = EchoColors.TextMuted, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SelectableChip("−", false, Modifier.size(width = 38.dp, height = 34.dp)) {
                        onConfigChange(config.copy(playerId = (config.playerId - 1).coerceAtLeast(0)))
                    }
                    Text(
                        text = "P${config.playerId}",
                        color = EchoColors.SonarCyan,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    SelectableChip("+", false, Modifier.size(width = 38.dp, height = 34.dp)) {
                        onConfigChange(config.copy(playerId = (config.playerId + 1).coerceAtMost(15)))
                    }
                }
            }
        }

        SectionCard("ROLE & GAME MODE") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(PlayerRole.HUNTER, PlayerRole.HIDER, PlayerRole.BEACON_CARRIER).forEach { role ->
                    SelectableChip(
                        label = role.label,
                        selected = config.role == role,
                        modifier = Modifier.weight(1f),
                        onClick = { onConfigChange(config.copy(role = role)) }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GameMode.entries.forEach { mode ->
                    SelectableChip(
                        label = mode.label.substringBefore(" "),
                        selected = config.mode == mode,
                        modifier = Modifier.weight(1f),
                        onClick = { onConfigChange(config.copy(mode = mode)) }
                    )
                }
            }
        }

        SectionCard("ARENA KNOBS (ENVIRONMENT & BALANCE)") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EnvironmentPreset.entries.forEach { preset ->
                    SelectableChip(
                        label = preset.label,
                        selected = config.environment == preset,
                        modifier = Modifier.weight(1f),
                        onClick = { onConfigChange(config.copy(environment = preset)) }
                    )
                }
            }
            Text("Noise Sensitivity", color = EchoColors.TextMuted, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Low" to 0.7, "Med" to 1.0, "High" to 1.4).forEach { (label, valDouble) ->
                    SelectableChip(
                        label = label,
                        selected = config.noiseSensitivity == valDouble,
                        modifier = Modifier.weight(1f),
                        onClick = { onConfigChange(config.copy(noiseSensitivity = valDouble)) }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Ping Cooldown", color = EchoColors.TextMuted, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(10, 20, 30).forEach { sec ->
                            SelectableChip("${sec}s", config.pingCooldownSec == sec, Modifier.weight(1f)) {
                                onConfigChange(config.copy(pingCooldownSec = sec))
                            }
                        }
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Match Timer", color = EchoColors.TextMuted, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(180 to "3m", 300 to "5m", 600 to "10m").forEach { (sec, lbl) ->
                            SelectableChip(lbl, config.matchDurationSec == sec, Modifier.weight(1f)) {
                                onConfigChange(config.copy(matchDurationSec = sec))
                            }
                        }
                    }
                }
            }
            OutlinedTextField(
                value = config.forfeitText,
                onValueChange = { onConfigChange(config.copy(forfeitText = it.take(80))) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Optional Hangout Forfeit") }
            )
        }

        SectionCard("HARDWARE, CALIBRATION & TEST") {
            ToggleRow("Single-Phone Demo Sim", config.demoSimulation) {
                onConfigChange(config.copy(demoSimulation = it))
            }
            ToggleRow("Audible Submarine Ping", config.audioPingEnabled) {
                onConfigChange(config.copy(audioPingEnabled = it))
            }
            ToggleRow("Heartbeat Haptics", config.hapticsEnabled) {
                onConfigChange(config.copy(hapticsEnabled = it))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenCalibration, modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (calibration.stage == CalibrationStage.COMPLETE) "RE-CALIBRATE IMU" else "CALIBRATE IMU",
                        color = EchoColors.StealthGreen,
                        fontSize = 11.sp
                    )
                }
                OutlinedButton(onClick = onTestPulse, modifier = Modifier.weight(1f)) {
                    Text("TEST PING/VIBE", color = EchoColors.SonarCyan, fontSize = 11.sp)
                }
            }
            if (!config.demoSimulation && !hasBlePermissions) {
                OutlinedButton(onClick = onRequestPermissions, modifier = Modifier.fillMaxWidth()) {
                    Text("GRANT BLE PERMISSIONS", color = EchoColors.WarnAmber)
                }
            }
            OutlinedButton(onClick = onOpenBatteryGuide, modifier = Modifier.fillMaxWidth()) {
                Text("BATTERY / HYPEROS GUIDE", color = EchoColors.TextMuted)
            }
        }

        Button(
            onClick = onStartMatch,
            enabled = config.pin.length == 4,
            colors = ButtonDefaults.buttonColors(containerColor = EchoColors.SonarCyan),
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
        ) {
            Text(
                text = if (config.demoSimulation) "LAUNCH RADAR (SIM)" else "START OFFLINE MATCH",
                color = EchoColors.TrueBlack,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.5.sp
            )
        }
    }

    if (showQrModal) {
        val roomUri = remember(config) { QrRoomShare.buildRoomUri(config) }
        val qrBitmap = remember(roomUri) { QrRoomShare.generateQrBitmap(roomUri, 512) }
        Dialog(onDismissRequest = { showQrModal = false }) {
            Column(
                modifier = Modifier
                    .background(EchoColors.SurfaceDim, RoundedCornerShape(16.dp))
                    .border(1.dp, EchoColors.SonarCyanDim, RoundedCornerShape(16.dp))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("ROOM ${config.pin} QR", color = EchoColors.SonarCyan, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                if (qrBitmap != null) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "EchoArena room QR code",
                        modifier = Modifier
                            .size(220.dp)
                            .border(1.dp, EchoColors.SurfaceBorder, RoundedCornerShape(12.dp))
                    )
                }
                Text(
                    "Scan with any phone's camera app to open EchoArena directly with PIN + Arena Knobs (zero camera permission inside app).",
                    color = EchoColors.TextMuted,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { onShareRoomText(roomUri) }, modifier = Modifier.weight(1f)) {
                        Text("SHARE", color = EchoColors.SonarCyan)
                    }
                    Button(
                        onClick = { showQrModal = false },
                        colors = ButtonDefaults.buttonColors(containerColor = EchoColors.SonarCyan),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("CLOSE", color = EchoColors.TrueBlack, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showJoinModal) {
        Dialog(onDismissRequest = { showJoinModal = false }) {
            Column(
                modifier = Modifier
                    .background(EchoColors.SurfaceDim, RoundedCornerShape(16.dp))
                    .border(1.dp, EchoColors.SurfaceBorder, RoundedCornerShape(16.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("JOIN BY PIN OR URI", color = EchoColors.SonarCyan, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = joinInput,
                    onValueChange = { joinInput = it; joinError = false },
                    label = { Text("4829 or echoarena://room?...") },
                    modifier = Modifier.fillMaxWidth(),
                    isError = joinError
                )
                if (joinError) {
                    Text("Invalid PIN or EchoArena room URI.", color = EchoColors.ThreatRed, fontSize = 11.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { showJoinModal = false }, modifier = Modifier.weight(1f)) {
                        Text("CANCEL", color = EchoColors.TextMuted)
                    }
                    Button(
                        onClick = {
                            val parsed = QrRoomShare.parseRoomInput(joinInput, config)
                            if (parsed != null) {
                                onConfigChange(parsed)
                                showJoinModal = false
                            } else {
                                joinError = true
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = EchoColors.SonarCyan),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("APPLY", color = EchoColors.TrueBlack, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun CalibrationScreen(
    calibration: CalibrationUiState,
    onStartCalibration: () -> Unit,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EchoColors.TrueBlack)
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("IMU AUTO-CALIBRATION", color = EchoColors.StealthGreen, fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
        Spacer(Modifier.height(10.dp))
        val msg = when (calibration.stage) {
            CalibrationStage.IDLE -> "Adapts footstep sensitivity to your phone & pocket: 3s standing still, then 3s normal walking."
            CalibrationStage.STAND_STILL -> "STEP 1/2: Stand still with phone in pocket/hand…"
            CalibrationStage.WALK_NORMAL -> "STEP 2/2: Walk normally at steady pace…"
            CalibrationStage.COMPLETE -> "Calibration locked! Deadzone %.2f m/s² (idle %.2f, walk %.2f).".format(
                calibration.deadzone,
                calibration.idleRms,
                calibration.walkRms
            )
        }
        Text(msg, color = EchoColors.TextPrimary, fontSize = 14.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        LinearProgressIndicator(
            progress = { calibration.progress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp),
            color = if (calibration.stage == CalibrationStage.WALK_NORMAL) EchoColors.WarnAmber else EchoColors.StealthGreen,
            trackColor = EchoColors.SurfaceBorder
        )
        Spacer(Modifier.height(24.dp))
        val busy = calibration.stage == CalibrationStage.STAND_STILL || calibration.stage == CalibrationStage.WALK_NORMAL
        Button(
            onClick = onStartCalibration,
            enabled = !busy,
            colors = ButtonDefaults.buttonColors(containerColor = EchoColors.StealthGreen),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                if (busy) "CALIBRATING…" else "START 6-SECOND CALIBRATION",
                color = EchoColors.TrueBlack,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
            Text("BACK TO LOBBY", color = EchoColors.SonarCyan)
        }
    }
}

@Composable
fun ActiveRadarScreen(
    state: RadarUiState,
    onPing: () -> Unit,
    onTagDown: () -> Unit,
    onTagUp: () -> Unit,
    onToggleBlackout: () -> Unit,
    onToggleDebug: () -> Unit,
    onLeave: () -> Unit
) {
    if (state.blackoutActive) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(EchoColors.TrueBlack)
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { onToggleBlackout() })
                },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (state.heartbeat.silent) "·" else "${state.heartbeat.bpm} BPM",
                color = Color(0xFF142426),
                fontSize = 18.sp,
                fontFamily = FontFamily.Monospace
            )
        }
        return
    }

    val threat = state.closestThreat
    val bandColor = when (threat?.band) {
        DistanceBand.IMMEDIATE -> EchoColors.ThreatRed
        DistanceBand.CLOSE -> EchoColors.WarnAmber
        DistanceBand.MID -> EchoColors.SonarCyan
        else -> EchoColors.TextMuted
    }
    val secsLeft = (state.phaseRemainingMs / 1000L).coerceAtLeast(0L)
    val pingCdSec = ((state.pingCooldownMs + 999L) / 1000L).coerceAtLeast(0L)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EchoColors.TrueBlack)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "${state.phase.name} • ${state.config.role.label.uppercase()} P${state.config.playerId}",
                    color = EchoColors.SonarCyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp
                )
                Text(
                    text = state.bleStatus,
                    color = EchoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
            Text(
                text = "%d:%02d".format(secsLeft / 60, secsLeft % 60),
                color = EchoColors.TextPrimary,
                fontSize = 20.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .border(1.dp, EchoColors.SurfaceBorder, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            SonarRadarCanvas(
                peers = state.peers,
                pingActive = state.pingActive,
                sweepProgress = state.pingSweepProgress,
                heartbeatBpm = state.heartbeat.bpm,
                modifier = Modifier.fillMaxSize()
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(EchoColors.SurfaceDim, RoundedCornerShape(12.dp))
                .border(1.dp, EchoColors.SurfaceBorder, RoundedCornerShape(12.dp))
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("CLOSEST SIGNAL", color = EchoColors.TextMuted, fontSize = 10.sp)
                Text(
                    text = threat?.let { "${it.band.label} (${it.band.rangeHint}) • ${it.trend.label}" } ?: "NO SIGNAL",
                    color = bandColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("HEARTBEAT", color = EchoColors.TextMuted, fontSize = 10.sp)
                Text(
                    text = if (state.heartbeat.silent) "SILENT" else "${state.heartbeat.bpm} BPM",
                    color = bandColor,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = if (state.localExposed) "NOISE EXPOSED!" else if (state.rotationDamped) "ROTATION DAMPED" else "STEALTH NOISE",
                    color = if (state.localExposed) EchoColors.ThreatRed else EchoColors.StealthGreen,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${state.localNoise}/255",
                    color = EchoColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }
            LinearProgressIndicator(
                progress = { (state.localNoise / 255f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp),
                color = if (state.localExposed) EchoColors.ThreatRed else EchoColors.StealthGreen,
                trackColor = EchoColors.SurfaceBorder
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = onPing,
                enabled = state.phase == GamePhase.HUNT && state.pingCooldownMs == 0L,
                colors = ButtonDefaults.buttonColors(containerColor = EchoColors.SonarCyan),
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp)
            ) {
                Text(
                    text = if (pingCdSec > 0) "PING (${pingCdSec}s)" else "SONAR PING",
                    color = EchoColors.TrueBlack,
                    fontWeight = FontWeight.Bold
                )
            }

            val canTag = threat?.band == DistanceBand.IMMEDIATE
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp)
                    .background(
                        if (canTag) EchoColors.ThreatRed else EchoColors.SurfaceDim,
                        RoundedCornerShape(25.dp)
                    )
                    .border(1.dp, if (canTag) EchoColors.ThreatRed else EchoColors.SurfaceBorder, RoundedCornerShape(25.dp))
                    .pointerInput(canTag) {
                        if (canTag) {
                            detectTapGestures(
                                onPress = {
                                    onTagDown()
                                    tryAwaitRelease()
                                    onTagUp()
                                }
                            )
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (state.tagLockProgress > 0f) "LOCK ${(state.tagLockProgress * 100).toInt()}%" else "HOLD: TAG",
                    color = if (canTag) EchoColors.TrueBlack else EchoColors.TextMuted,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
            }
        }

        if (state.showDebugOverlay) {
            SectionCard("RAW (AMBER) vs KALMAN (CYAN) RSSI") {
                RssiSparkline(state.rssiHistory)
                Text(
                    text = "BLE 14B: ${state.lastPacketHex.ifEmpty { "—" }}",
                    color = EchoColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (state.showDebugOverlay) "HIDE RSSI DEBUG" else "SHOW RSSI DEBUG",
                color = EchoColors.TextMuted,
                fontSize = 11.sp,
                modifier = Modifier.clickable { onToggleDebug() }
            )
            Text(
                text = "BLACKOUT (2× TAP)",
                color = EchoColors.TextMuted,
                fontSize = 11.sp,
                modifier = Modifier.clickable { onToggleBlackout() }
            )
            Text(
                text = "EXIT",
                color = EchoColors.ThreatRed,
                fontSize = 11.sp,
                modifier = Modifier.clickable { onLeave() }
            )
        }
    }
}

@Composable
fun BatteryGuideScreen(
    onRequestIgnoreBattery: () -> Unit,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EchoColors.TrueBlack)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("OEM BATTERY CHECKLIST", color = EchoColors.WarnAmber, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(
            "BLE scanning and IMU motion tracking must stay alive when your phone is locked inside a pocket.",
            color = EchoColors.TextMuted,
            fontSize = 13.sp
        )
        SectionCard("POCO / XIAOMI (HYPEROS / MIUI)") {
            Text("• Set Battery Saver to 'No restrictions' for EchoArena.", color = EchoColors.TextPrimary, fontSize = 13.sp)
            Text("• Enable Autostart if the OS suspends ForegroundServices.", color = EchoColors.TextPrimary, fontSize = 13.sp)
            Text("• Lock the app card in Recents during active matches.", color = EchoColors.TextPrimary, fontSize = 13.sp)
        }
        SectionCard("SAMSUNG ONEUI / COLOROS") {
            Text("• Exclude EchoArena from 'Sleeping' / 'Deep sleeping' apps.", color = EchoColors.TextPrimary, fontSize = 13.sp)
            Text("• Allow Nearby Devices (BLE Scan & Advertise) always.", color = EchoColors.TextPrimary, fontSize = 13.sp)
        }
        Button(
            onClick = onRequestIgnoreBattery,
            colors = ButtonDefaults.buttonColors(containerColor = EchoColors.WarnAmber),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("OPEN SYSTEM EXEMPTION", color = EchoColors.TrueBlack, fontWeight = FontWeight.Bold)
        }
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
            Text("BACK TO LOBBY", color = EchoColors.SonarCyan)
        }
    }
}

@Composable
fun ResultsScreen(state: RadarUiState, onBackToLobby: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EchoColors.TrueBlack)
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("MATCH COMPLETE", color = EchoColors.SonarCyan, fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
        Spacer(Modifier.height(10.dp))
        Text(
            text = state.winReason?.label ?: "Round Ended",
            color = EchoColors.TextPrimary,
            fontSize = 16.sp
        )
        if (state.config.forfeitText.isNotBlank()) {
            Spacer(Modifier.height(16.dp))
            SectionCard("OPTIONAL HANGOUT FORFEIT") {
                Text(state.config.forfeitText, color = EchoColors.WarnAmber, fontSize = 14.sp)
            }
        }
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onBackToLobby,
            colors = ButtonDefaults.buttonColors(containerColor = EchoColors.SonarCyan),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("PLAY AGAIN", color = EchoColors.TrueBlack, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(EchoColors.SurfaceDim, RoundedCornerShape(12.dp))
            .border(1.dp, EchoColors.SurfaceBorder, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(title, color = EchoColors.TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        content()
    }
}

@Composable
private fun SelectableChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .background(if (selected) EchoColors.SonarCyan else EchoColors.TrueBlack, RoundedCornerShape(10.dp))
            .border(1.dp, if (selected) EchoColors.SonarCyan else EchoColors.SurfaceBorder, RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(vertical = 10.dp, horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) EchoColors.TrueBlack else EchoColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = EchoColors.TextPrimary, fontSize = 13.sp)
        Switch(checked = checked, onCheckedChange = onToggle)
    }
}
