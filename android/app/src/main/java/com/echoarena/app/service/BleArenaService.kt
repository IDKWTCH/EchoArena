package com.echoarena.app.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.echoarena.app.R
import com.echoarena.app.core.DistanceBand
import com.echoarena.app.core.EchoProtocol
import com.echoarena.app.core.EnvironmentPreset
import com.echoarena.app.core.GameMode
import com.echoarena.app.core.GamePhase
import com.echoarena.app.core.HeartbeatPattern
import com.echoarena.app.core.MotionNoiseMeter
import com.echoarena.app.core.NativeRustCore
import com.echoarena.app.core.PeerEstimate
import com.echoarena.app.core.PlayerRole
import com.echoarena.app.core.ReplayGuard
import com.echoarena.app.core.RssiKalmanFilter
import com.echoarena.app.core.WinReason
import com.echoarena.app.hardware.HapticHeartbeatEngine
import com.echoarena.app.hardware.SensorNoiseCollector
import com.echoarena.app.hardware.SonarAudioEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

data class PeerUiState(
    val playerId: Int,
    val role: PlayerRole,
    val noiseLevel: Int,
    val isPinging: Boolean,
    val isRevealed: Boolean,
    val bearingDeg: Float,
    val estimate: PeerEstimate
)

data class MatchConfig(
    val pin: String = "4829",
    val playerId: Int = 0,
    val role: PlayerRole = PlayerRole.HUNTER,
    val mode: GameMode = GameMode.SUBMARINE_STEALTH,
    val environment: EnvironmentPreset = EnvironmentPreset.INDOOR,
    val noiseSensitivity: Double = 1.0,
    val pingCooldownSec: Int = 20,
    val matchDurationSec: Int = 180,
    val demoSimulation: Boolean = true,
    val audioPingEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val forfeitText: String = "Make tea for the winner"
)

enum class CalibrationStage {
    IDLE,
    STAND_STILL,
    WALK_NORMAL,
    COMPLETE
}

data class CalibrationUiState(
    val stage: CalibrationStage = CalibrationStage.IDLE,
    val progress: Float = 0f,
    val idleRms: Double = 0.12,
    val walkRms: Double = 1.4,
    val deadzone: Double = 0.22
)

data class RadarUiState(
    val config: MatchConfig = MatchConfig(),
    val phase: GamePhase = GamePhase.LOBBY,
    val phaseRemainingMs: Long = 0L,
    val pingCooldownMs: Long = 0L,
    val pingActive: Boolean = false,
    val pingSweepProgress: Float = 0f,
    val localNoise: Int = 0,
    val localExposed: Boolean = false,
    val rotationDamped: Boolean = false,
    val tagLockProgress: Float = 0f,
    val heartbeat: HeartbeatPattern = HeartbeatPattern.forBand(DistanceBand.FAR, false),
    val closestThreat: PeerEstimate? = null,
    val peers: List<PeerUiState> = emptyList(),
    val rssiHistory: List<Pair<Double, Double>> = emptyList(),
    val lastPacketHex: String = "",
    val bleStatus: String = "Idle",
    val rustNativeActive: Boolean = NativeRustCore.isLoaded,
    val winReason: WinReason? = null,
    val blackoutActive: Boolean = false,
    val showDebugOverlay: Boolean = false,
    val calibration: CalibrationUiState = CalibrationUiState()
)

object ArenaStateHolder {
    private val _state = MutableStateFlow(RadarUiState())
    val state: StateFlow<RadarUiState> = _state.asStateFlow()

    fun update(transform: (RadarUiState) -> RadarUiState) {
        _state.value = transform(_state.value)
    }
}

class BleArenaService : Service() {
    companion object {
        const val ACTION_START_MATCH = "com.echoarena.app.START_MATCH"
        const val ACTION_STOP_MATCH = "com.echoarena.app.STOP_MATCH"
        const val ACTION_PING = "com.echoarena.app.TRIGGER_PING"
        const val ACTION_TAG_HOLD = "com.echoarena.app.TAG_HOLD"
        const val ACTION_TAG_RELEASE = "com.echoarena.app.TAG_RELEASE"
        const val ACTION_CALIBRATE = "com.echoarena.app.START_CALIBRATION"
        const val ACTION_TEST_PULSE = "com.echoarena.app.TEST_PULSE"
        private const val CHANNEL_ID = "echoarena_match"
        private const val NOTIF_ID = 1001
        private const val PING_REVEAL_MS = 4_000L
        private const val HEAD_START_MS = 8_000L
        private const val TAG_HOLD_MS = 1_500L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tickJob: Job? = null
    private var calibrationJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var sensorCollector: SensorNoiseCollector? = null
    private lateinit var haptics: HapticHeartbeatEngine
    private val sonarAudio = SonarAudioEngine()

    private val noiseMeter = MotionNoiseMeter()
    private val replayGuard = ReplayGuard()
    private val filters = mutableMapOf<Int, RssiKalmanFilter>()
    private val peerMeta = mutableMapOf<Int, Triple<PlayerRole, Int, Long>>() // role, noise, revealUntil
    private val peerPing = mutableMapOf<Int, Boolean>()
    private val rssiHistory = ArrayDeque<Pair<Double, Double>>(48)
    private val calIdleSamples = mutableListOf<com.echoarena.app.core.Vec3>()
    private val calWalkSamples = mutableListOf<com.echoarena.app.core.Vec3>()
    private var calGravity = com.echoarena.app.core.Vec3(0.0, 0.0, 0.0)
    private var calGravityInit = false

    private var roomKey: EchoProtocol.RoomKey = EchoProtocol.deriveRoomKey("4829")
    private var seqCounter = 0
    private var pingNonce = 0
    private var lastPingMs: Long? = null
    private var activePingUntilMs = 0L
    private var phaseStartMs = 0L
    private var matchStartMs = 0L
    private var tagHoldActive = false
    private var tagHoldStartMs: Long? = null

    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    private var isAdvertising = false
    private var isScanning = false
    private var latestNoise = 0
    private var latestExposed = false
    private var latestDamped = false

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val data = result.scanRecord?.getManufacturerSpecificData(EchoProtocol.MANUFACTURER_ID) ?: return
            val pkt = EchoProtocol.decodeAndVerify(data, roomKey) ?: return
            val cfg = ArenaStateHolder.state.value.config
            if (pkt.playerId == cfg.playerId) return
            if (!replayGuard.accept(pkt.playerId, pkt.seqCounter)) return

            val now = SystemClock.elapsedRealtime()
            val role = when {
                (pkt.flags and EchoProtocol.FLAG_ELIMINATED) != 0 -> PlayerRole.ELIMINATED
                (pkt.flags and EchoProtocol.FLAG_BEACON) != 0 -> PlayerRole.BEACON_CARRIER
                (pkt.flags and EchoProtocol.FLAG_HUNTER) != 0 -> PlayerRole.HUNTER
                else -> PlayerRole.HIDER
            }
            val prevReveal = peerMeta[pkt.playerId]?.third ?: 0L
            val revealUntil = if (pkt.noiseLevel >= noiseMeter.exposeThreshold) {
                max(prevReveal, now + 3_000L)
            } else {
                prevReveal
            }
            peerMeta[pkt.playerId] = Triple(role, pkt.noiseLevel, revealUntil)
            peerPing[pkt.playerId] = (pkt.flags and EchoProtocol.FLAG_PINGING) != 0
            if (peerPing[pkt.playerId] == true) {
                activePingUntilMs = max(activePingUntilMs, now + PING_REVEAL_MS)
            }
            val filter = filters.getOrPut(pkt.playerId) { RssiKalmanFilter() }
            val est = filter.update(pkt.playerId, result.rssi.toDouble(), pkt.txPowerCal.toDouble(), cfg.environment, now)
            lastEstimateByPeer[pkt.playerId] = est
            recordHistory(est.rawRssi, est.kalmanRssi)
        }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            isAdvertising = true
        }

        override fun onStartFailure(errorCode: Int) {
            isAdvertising = false
            ArenaStateHolder.update { it.copy(bleStatus = "BLE Adv err $errorCode") }
        }
    }

    override fun onCreate() {
        super.onCreate()
        haptics = HapticHeartbeatEngine(this)
        sensorCollector = SensorNoiseCollector(this) { isLinear, accel, gyro, tsMs ->
            val calStage = ArenaStateHolder.state.value.calibration.stage
            if (calStage == CalibrationStage.STAND_STILL || calStage == CalibrationStage.WALK_NORMAL) {
                val lin = if (isLinear) accel else {
                    if (!calGravityInit) { calGravityInit = true; calGravity = accel }
                    else calGravity = com.echoarena.app.core.Vec3(
                        0.86 * calGravity.x + 0.14 * accel.x,
                        0.86 * calGravity.y + 0.14 * accel.y,
                        0.86 * calGravity.z + 0.14 * accel.z
                    )
                    com.echoarena.app.core.Vec3(accel.x - calGravity.x, accel.y - calGravity.y, accel.z - calGravity.z)
                }
                if (calStage == CalibrationStage.STAND_STILL) synchronized(calIdleSamples) { calIdleSamples.add(lin) }
                else synchronized(calWalkSamples) { calWalkSamples.add(lin) }
            }
            val snap = if (isLinear) {
                noiseMeter.pushLinearAccel(accel, gyro, tsMs)
            } else {
                noiseMeter.pushRawAccel(accel, gyro, tsMs)
            }
            latestNoise = snap.quantized
            latestExposed = snap.isExposed
            latestDamped = snap.isDampedRotation
        }
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_MATCH -> startMatch()
            ACTION_STOP_MATCH -> stopMatchAndSelf()
            ACTION_PING -> triggerPing()
            ACTION_TAG_HOLD -> {
                tagHoldActive = true
                tagHoldStartMs = SystemClock.elapsedRealtime()
            }
            ACTION_TAG_RELEASE -> {
                tagHoldActive = false
                tagHoldStartMs = null
            }
            ACTION_CALIBRATE -> runCalibration()
            ACTION_TEST_PULSE -> {
                haptics.playSonarPulse()
                if (ArenaStateHolder.state.value.config.audioPingEnabled) sonarAudio.playSubmarinePing()
            }
        }
        return START_NOT_STICKY
    }

    private fun runCalibration() {
        calibrationJob?.cancel()
        calIdleSamples.clear()
        calWalkSamples.clear()
        calGravityInit = false
        sensorCollector?.start()
        calibrationJob = scope.launch {
            // 3s standing still
            for (step in 0..30) {
                ArenaStateHolder.update {
                    it.copy(calibration = CalibrationUiState(CalibrationStage.STAND_STILL, step / 30f))
                }
                delay(100L)
            }
            haptics.playSonarPulse()
            // 3s normal walking
            for (step in 0..30) {
                ArenaStateHolder.update {
                    it.copy(calibration = CalibrationUiState(CalibrationStage.WALK_NORMAL, step / 30f))
                }
                delay(100L)
            }
            val idleCopy = synchronized(calIdleSamples) { calIdleSamples.toList() }
            val walkCopy = synchronized(calWalkSamples) { calWalkSamples.toList() }
            val profile = com.echoarena.app.core.CalibrationProfile.fromSamples(idleCopy, walkCopy)
            noiseMeter.setCalibration(profile)
            haptics.playTagConfirm()
            ArenaStateHolder.update {
                it.copy(
                    calibration = CalibrationUiState(
                        stage = CalibrationStage.COMPLETE,
                        progress = 1f,
                        idleRms = profile.idleRms,
                        walkRms = profile.walkRms,
                        deadzone = profile.deadzone
                    )
                )
            }
            if (ArenaStateHolder.state.value.phase == GamePhase.LOBBY) {
                sensorCollector?.stop()
            }
        }
    }

    private fun startMatch() {
        val cfg = ArenaStateHolder.state.value.config
        roomKey = EchoProtocol.deriveRoomKey(cfg.pin)
        noiseMeter.reset()
        noiseMeter.setSensitivity(cfg.noiseSensitivity)
        replayGuard.reset()
        filters.clear()
        peerMeta.clear()
        peerPing.clear()
        lastEstimateByPeer.clear()
        rssiHistory.clear()
        lastPingMs = null
        activePingUntilMs = 0L
        tagHoldActive = false
        tagHoldStartMs = null
        seqCounter = 0

        val now = SystemClock.elapsedRealtime()
        phaseStartMs = now
        matchStartMs = now
        val initialPhase = if (cfg.mode == GameMode.GHOST_BEACON) GamePhase.HUNT else GamePhase.HEAD_START

        startForeground(NOTIF_ID, buildNotification())
        acquireWakeLock()
        sensorCollector?.start()

        val bleState = if (cfg.demoSimulation) {
            "SIM + Local Sensor"
        } else {
            startBleScanning()
            "BLE Active (${cfg.pin})"
        }

        ArenaStateHolder.update {
            it.copy(
                phase = initialPhase,
                winReason = null,
                bleStatus = bleState,
                blackoutActive = cfg.mode == GameMode.BLACKOUT_SURVIVAL,
                peers = emptyList(),
                rssiHistory = emptyList()
            )
        }

        tickJob?.cancel()
        tickJob = scope.launch {
            var tick = 0
            while (isActive) {
                loopStep(tick++)
                delay(200L)
            }
        }
    }

    private fun loopStep(tick: Int) {
        val current = ArenaStateHolder.state.value
        val cfg = current.config
        val now = SystemClock.elapsedRealtime()

        // Advance phase
        var phase = current.phase
        var winReason = current.winReason
        if (phase == GamePhase.HEAD_START && now - phaseStartMs >= HEAD_START_MS) {
            phase = GamePhase.HUNT
            phaseStartMs = now
            matchStartMs = now
        } else if ((phase == GamePhase.HUNT || phase == GamePhase.TAG_CONFIRM) && now - matchStartMs >= cfg.matchDurationSec * 1000L) {
            phase = GamePhase.RESULTS
            winReason = if (cfg.mode == GameMode.GHOST_BEACON) WinReason.BEACON_EXPLODED else WinReason.TIME_EXPIRED_HIDERS_WIN
            releaseMatchHardware()
        }

        // Simulation injects realistic noisy BLE peers so a single phone proves the full pipeline
        if (cfg.demoSimulation && phase != GamePhase.RESULTS && tick % 2 == 0) {
            injectSimulatedPeers(cfg, now, tick)
        }

        // Refresh advertising frame ~2 Hz
        if (tick % 2 == 0 && phase != GamePhase.RESULTS) {
            val hex = refreshBroadcastFrame(cfg, now, !cfg.demoSimulation)
            ArenaStateHolder.update { it.copy(lastPacketHex = hex) }
        }

        val pingActive = now < activePingUntilMs
        val pingCooldown = lastPingMs?.let { max(0L, cfg.pingCooldownSec * 1000L - (now - it)) } ?: 0L
        val sweepProgress = if (pingActive) ((now - (activePingUntilMs - PING_REVEAL_MS)).toFloat() / PING_REVEAL_MS).coerceIn(0f, 1f) else 0f

        val peers = filters.entries.mapNotNull { (id, _) ->
            val meta = peerMeta[id] ?: return@mapNotNull null
            val lastEst = lastEstimateByPeer[id] ?: return@mapNotNull null
            if (now - lastEst.lastSeenMs > 10_000L) return@mapNotNull null
            val revealed = pingActive || now < meta.third
            val bearing = ((id * 115 + 35) % 360).toFloat()
            PeerUiState(id, meta.first, meta.second, peerPing[id] == true, revealed, bearing, lastEst)
        }.sortedBy { it.playerId }

        val threats = peers.filter {
            it.role != PlayerRole.ELIMINATED && when (cfg.role) {
                PlayerRole.HUNTER, PlayerRole.BEACON_CARRIER -> it.role == PlayerRole.HIDER
                PlayerRole.HIDER -> it.role == PlayerRole.HUNTER || it.role == PlayerRole.BEACON_CARRIER
                PlayerRole.ELIMINATED -> false
            }
        }
        val closest = threats.minByOrNull { it.estimate.estimatedMeters }?.estimate
        val heartbeat = if (phase != GamePhase.RESULTS) {
            HeartbeatPattern.forBand(closest?.band ?: DistanceBand.FAR, pingActive)
        } else {
            HeartbeatPattern.forBand(DistanceBand.FAR, false)
        }
        haptics.applyPattern(heartbeat, cfg.hapticsEnabled && phase != GamePhase.RESULTS)

        // Lock & Tag check
        var lockProgress = 0f
        if (tagHoldActive && closest != null && closest.band == DistanceBand.IMMEDIATE && phase != GamePhase.RESULTS) {
            val started = tagHoldStartMs ?: now
            lockProgress = ((now - started).toFloat() / TAG_HOLD_MS).coerceIn(0f, 1f)
            phase = GamePhase.TAG_CONFIRM
            if (lockProgress >= 1f) {
                tagHoldActive = false
                tagHoldStartMs = null
                haptics.playTagConfirm()
                val prev = peerMeta[closest.playerId]
                if (prev != null) {
                    peerMeta[closest.playerId] = Triple(
                        if (cfg.mode == GameMode.GHOST_BEACON) PlayerRole.BEACON_CARRIER else PlayerRole.ELIMINATED,
                        prev.second,
                        now + 5_000L
                    )
                }
                val hidersLeft = peerMeta.values.count { it.first == PlayerRole.HIDER }
                if (cfg.mode != GameMode.GHOST_BEACON && hidersLeft == 0) {
                    phase = GamePhase.RESULTS
                    winReason = WinReason.ALL_HIDERS_TAGGED
                    releaseMatchHardware()
                } else {
                    phase = GamePhase.HUNT
                }
            }
        } else if (phase == GamePhase.TAG_CONFIRM) {
            phase = GamePhase.HUNT
        }

        val phaseRemaining = when (phase) {
            GamePhase.HEAD_START -> max(0L, HEAD_START_MS - (now - phaseStartMs))
            GamePhase.HUNT, GamePhase.TAG_CONFIRM -> max(0L, cfg.matchDurationSec * 1000L - (now - matchStartMs))
            else -> 0L
        }

        ArenaStateHolder.update {
            it.copy(
                phase = phase,
                phaseRemainingMs = phaseRemaining,
                pingCooldownMs = pingCooldown,
                pingActive = pingActive,
                pingSweepProgress = sweepProgress,
                localNoise = latestNoise,
                localExposed = latestExposed,
                rotationDamped = latestDamped,
                tagLockProgress = lockProgress,
                heartbeat = heartbeat,
                closestThreat = closest,
                peers = peers,
                rssiHistory = rssiHistory.toList(),
                winReason = winReason
            )
        }
    }

    private val lastEstimateByPeer = mutableMapOf<Int, PeerEstimate>()

    private fun injectSimulatedPeers(cfg: MatchConfig, now: Long, tick: Int) {
        val t = tick * 0.2
        val targetSpecs = listOf(
            Triple(1, PlayerRole.HIDER, max(0.85, 6.2 - 4.8 * (0.5 + 0.5 * sin(t * 0.23)))),
            Triple(2, PlayerRole.HIDER, max(2.2, 7.8 + 2.4 * cos(t * 0.16)))
        )
        targetSpecs.forEach { (id, role, dist) ->
            val currentRole = peerMeta[id]?.first ?: role
            if (currentRole == PlayerRole.ELIMINATED) return@forEach
            val baseRssi = RssiKalmanFilter.distanceToRssi(dist, -59.0, cfg.environment)
            val spike = if (Random.nextFloat() < 0.08f) -18.0 else 0.0
            val raw = baseRssi + Random.nextDouble(-6.0, 6.0) + spike
            val noise = if (id == 1 && (tick % 30) in 12..18) 195 else 42 + Random.nextInt(30)
            val prevReveal = peerMeta[id]?.third ?: 0L
            val revealUntil = if (noise >= noiseMeter.exposeThreshold) max(prevReveal, now + 3_000L) else prevReveal
            peerMeta[id] = Triple(currentRole, noise, revealUntil)
            val est = filters.getOrPut(id) { RssiKalmanFilter() }.update(id, raw, -59.0, cfg.environment, now)
            lastEstimateByPeer[id] = est
            if (id == 1) recordHistory(est.rawRssi, est.kalmanRssi)
        }
    }

    private fun recordHistory(raw: Double, kalman: Double) {
        if (rssiHistory.size >= 48) rssiHistory.removeFirst()
        rssiHistory.addLast(raw to kalman)
    }

    private fun triggerPing() {
        val state = ArenaStateHolder.state.value
        val now = SystemClock.elapsedRealtime()
        if (state.phase != GamePhase.HUNT && state.phase != GamePhase.TAG_CONFIRM) return
        if (lastPingMs != null && now - lastPingMs!! < state.config.pingCooldownSec * 1000L) return

        lastPingMs = now
        activePingUntilMs = now + PING_REVEAL_MS
        pingNonce = (pingNonce + 1) and 0xFFFF
        haptics.playSonarPulse()
        if (state.config.audioPingEnabled) {
            sonarAudio.playSubmarinePing()
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshBroadcastFrame(cfg: MatchConfig, now: Long, transmit: Boolean): String {
        seqCounter = (seqCounter + 1) and 0xFF
        var flags = 0
        if (cfg.role == PlayerRole.HUNTER) flags = flags or EchoProtocol.FLAG_HUNTER
        if (cfg.role == PlayerRole.BEACON_CARRIER) flags = flags or EchoProtocol.FLAG_BEACON
        if (now < activePingUntilMs) flags = flags or EchoProtocol.FLAG_PINGING
        val bytes = EchoProtocol.encode(roomKey, cfg.playerId, flags, latestNoise, -59, seqCounter, pingNonce)

        if (transmit) {
            try {
                val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
                if (adapter?.isEnabled == true) {
                    advertiser = adapter.bluetoothLeAdvertiser
                    if (isAdvertising) advertiser?.stopAdvertising(advertiseCallback)
                    val settings = AdvertiseSettings.Builder()
                        .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                        .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                        .setConnectable(false)
                        .build()
                    val data = AdvertiseData.Builder()
                        .addManufacturerData(EchoProtocol.MANUFACTURER_ID, bytes)
                        .addServiceUuid(ParcelUuid(UUID.fromString(EchoProtocol.SERVICE_UUID)))
                        .setIncludeDeviceName(false)
                        .build()
                    advertiser?.startAdvertising(settings, data, advertiseCallback)
                }
            } catch (_: SecurityException) {
                ArenaStateHolder.update { it.copy(bleStatus = "Missing BLE permissions") }
            }
        }
        return EchoProtocol.toHex(bytes)
    }

    @SuppressLint("MissingPermission")
    private fun startBleScanning() {
        try {
            val adapter: BluetoothAdapter? = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            if (adapter?.isEnabled != true) {
                ArenaStateHolder.update { it.copy(bleStatus = "Bluetooth off") }
                return
            }
            scanner = adapter.bluetoothLeScanner
            val filter = ScanFilter.Builder()
                .setManufacturerData(EchoProtocol.MANUFACTURER_ID, byteArrayOf(EchoProtocol.MAGIC_VER), byteArrayOf(0xFF.toByte()))
                .build()
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            scanner?.startScan(listOf(filter), settings, scanCallback)
            isScanning = true
        } catch (_: SecurityException) {
            ArenaStateHolder.update { it.copy(bleStatus = "Missing BLE Scan permission") }
        }
    }

    @SuppressLint("MissingPermission")
    private fun releaseMatchHardware() {
        sensorCollector?.stop()
        haptics.stop()
        try {
            if (isScanning) scanner?.stopScan(scanCallback)
            if (isAdvertising) advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: SecurityException) {
        }
        isScanning = false
        isAdvertising = false
        releaseWakeLock()
    }

    private fun stopMatchAndSelf() {
        tickJob?.cancel()
        releaseMatchHardware()
        ArenaStateHolder.update {
            it.copy(phase = GamePhase.LOBBY, bleStatus = "Idle", blackoutActive = false, pingActive = false)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EchoArena::MatchWakeLock")
            .apply { acquire(10 * 60 * 1000L) }
    }

    private fun releaseWakeLock() {
        if (wakeLock?.isHeld == true) wakeLock?.release()
        wakeLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.service_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.service_notification_title))
            .setContentText(getString(R.string.service_notification_text))
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()

    override fun onDestroy() {
        tickJob?.cancel()
        releaseMatchHardware()
        scope.cancel()
        super.onDestroy()
    }
}
