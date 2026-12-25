package com.echoarena.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.echoarena.app.core.GamePhase
import com.echoarena.app.core.QrRoomShare
import com.echoarena.app.service.ArenaStateHolder
import com.echoarena.app.service.BleArenaService
import com.echoarena.app.ui.ActiveRadarScreen
import com.echoarena.app.ui.BatteryGuideScreen
import com.echoarena.app.ui.CalibrationScreen
import com.echoarena.app.ui.LobbyScreen
import com.echoarena.app.ui.ResultsScreen
import com.echoarena.app.ui.theme.EchoArenaTheme

class MainActivity : ComponentActivity() {
    private var permissionGrantedState = mutableStateOf(false)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permissionGrantedState.value = hasRequiredBlePermissions()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionGrantedState.value = hasRequiredBlePermissions()
        handleDeepLink(intent)

        setContent {
            EchoArenaTheme {
                val uiState by ArenaStateHolder.state.collectAsState()
                var showBatteryGuide by remember { mutableStateOf(false) }
                var showCalibration by remember { mutableStateOf(false) }

                when {
                    showBatteryGuide -> BatteryGuideScreen(
                        onRequestIgnoreBattery = { openBatteryOptimizationSettings() },
                        onBack = { showBatteryGuide = false }
                    )
                    showCalibration -> CalibrationScreen(
                        calibration = uiState.calibration,
                        onStartCalibration = { sendServiceAction(BleArenaService.ACTION_CALIBRATE) },
                        onBack = { showCalibration = false }
                    )
                    uiState.phase == GamePhase.LOBBY -> LobbyScreen(
                        config = uiState.config,
                        calibration = uiState.calibration,
                        hasBlePermissions = permissionGrantedState.value,
                        rustLoaded = uiState.rustNativeActive,
                        onConfigChange = { cfg -> ArenaStateHolder.update { it.copy(config = cfg) } },
                        onRequestPermissions = { requestBlePermissions() },
                        onShareRoomText = { text -> shareRoomUri(text) },
                        onTestPulse = { sendServiceAction(BleArenaService.ACTION_TEST_PULSE) },
                        onOpenCalibration = { showCalibration = true },
                        onOpenBatteryGuide = { showBatteryGuide = true },
                        onStartMatch = { sendServiceAction(BleArenaService.ACTION_START_MATCH, startForeground = true) }
                    )
                    uiState.phase == GamePhase.RESULTS -> ResultsScreen(
                        state = uiState,
                        onBackToLobby = { sendServiceAction(BleArenaService.ACTION_STOP_MATCH) }
                    )
                    else -> ActiveRadarScreen(
                        state = uiState,
                        onPing = { sendServiceAction(BleArenaService.ACTION_PING) },
                        onTagDown = { sendServiceAction(BleArenaService.ACTION_TAG_HOLD) },
                        onTagUp = { sendServiceAction(BleArenaService.ACTION_TAG_RELEASE) },
                        onToggleBlackout = { ArenaStateHolder.update { it.copy(blackoutActive = !it.blackoutActive) } },
                        onToggleDebug = { ArenaStateHolder.update { it.copy(showDebugOverlay = !it.showDebugOverlay) } },
                        onLeave = { sendServiceAction(BleArenaService.ACTION_STOP_MATCH) }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    private fun handleDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        val current = ArenaStateHolder.state.value.config
        val updated = QrRoomShare.parseAndroidUri(data, current) ?: return
        ArenaStateHolder.update { it.copy(config = updated.copy(demoSimulation = false)) }
    }

    private fun shareRoomUri(uriText: String) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "EchoArena Offline Room")
            putExtra(Intent.EXTRA_TEXT, uriText)
        }
        startActivity(Intent.createChooser(shareIntent, "Share EchoArena Room"))
    }

    private fun requiredPermissions(): Array<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    private fun hasRequiredBlePermissions(): Boolean =
        requiredPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

    private fun requestBlePermissions() {
        permissionLauncher.launch(requiredPermissions())
    }

    private fun sendServiceAction(action: String, startForeground: Boolean = false) {
        val intent = Intent(this, BleArenaService::class.java).apply { this.action = action }
        if (startForeground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(this, intent)
        } else {
            startService(intent)
        }
    }

    @SuppressLint("BatteryLife")
    private fun openBatteryOptimizationSettings() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Throwable) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}
