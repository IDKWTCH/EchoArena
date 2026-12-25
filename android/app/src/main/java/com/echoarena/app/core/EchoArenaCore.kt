package com.echoarena.app.core

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class EnvironmentPreset(val exponent: Double, val label: String) {
    OPEN_PARK(2.0, "Open Park"),
    INDOOR(2.85, "Indoor"),
    TIGHT_ROOMS(3.2, "Tight Walls")
}

enum class DistanceBand(val label: String, val rangeHint: String) {
    IMMEDIATE("IMMEDIATE", "< 1.5m"),
    CLOSE("CLOSE", "1.5–4m"),
    MID("MID", "4–9m"),
    FAR("FAR", "> 9m");

    companion object {
        fun fromMeters(meters: Double): DistanceBand = when {
            meters < 1.5 -> IMMEDIATE
            meters < 4.0 -> CLOSE
            meters < 9.0 -> MID
            else -> FAR
        }
    }
}

enum class ProximityTrend(val label: String) {
    APPROACHING("CLOSER"),
    STABLE("STEADY"),
    RECEDING("AWAY")
}

enum class GameMode(val label: String) {
    SUBMARINE_STEALTH("Submarine Stealth"),
    BLACKOUT_SURVIVAL("Blackout Survival"),
    GHOST_BEACON("Ghost Beacon")
}

enum class GamePhase {
    LOBBY,
    HEAD_START,
    HUNT,
    TAG_CONFIRM,
    RESULTS
}

enum class PlayerRole(val label: String) {
    HIDER("Hider"),
    HUNTER("Hunter"),
    BEACON_CARRIER("Beacon"),
    ELIMINATED("Tagged")
}

enum class WinReason(val label: String) {
    ALL_HIDERS_TAGGED("Hunters win — all hiders tagged!"),
    TIME_EXPIRED_HIDERS_WIN("Hiders win — survived the timer!"),
    BEACON_EXPLODED("Beacon detonated!")
}

data class Vec3(val x: Double, val y: Double, val z: Double) {
    fun magnitude(): Double = sqrt(x * x + y * y + z * z)
}

data class PeerEstimate(
    val playerId: Int,
    val rawRssi: Double,
    val medianRssi: Double,
    val kalmanRssi: Double,
    val rssiVelocity: Double,
    val estimatedMeters: Double,
    val band: DistanceBand,
    val trend: ProximityTrend,
    val sampleCount: Long,
    val lastSeenMs: Long
)

data class HeartbeatPattern(
    val band: DistanceBand,
    val bpm: Int,
    val silent: Boolean,
    val lubAmplitude: Int,
    val dubAmplitude: Int,
    val timingsMs: LongArray,
    val amplitudes: IntArray
) {
    companion object {
        fun forBand(band: DistanceBand, activePing: Boolean): HeartbeatPattern = when (band) {
            DistanceBand.IMMEDIATE -> build(band, 145, 255, 210, 70, 95, 65)
            DistanceBand.CLOSE -> build(band, 95, 180, 140, 60, 105, 55)
            DistanceBand.MID -> build(band, 55, 105, 78, 50, 125, 45)
            DistanceBand.FAR -> if (activePing) {
                build(band, 15, 52, 0, 45, 0, 0)
            } else {
                HeartbeatPattern(band, 0, true, 0, 0, longArrayOf(0, 1000), intArrayOf(0, 0))
            }
        }

        private fun build(
            band: DistanceBand,
            bpm: Int,
            lubAmp: Int,
            dubAmp: Int,
            lubMs: Long,
            gapMs: Long,
            dubMs: Long
        ): HeartbeatPattern {
            val cycleMs = max(60_000L / max(bpm, 1), lubMs + gapMs + dubMs + 40L)
            val restMs = max(0L, cycleMs - (lubMs + gapMs + dubMs))
            return HeartbeatPattern(
                band = band,
                bpm = bpm,
                silent = false,
                lubAmplitude = lubAmp,
                dubAmplitude = dubAmp,
                timingsMs = longArrayOf(lubMs, gapMs, dubMs, restMs),
                amplitudes = intArrayOf(lubAmp, 0, dubAmp, 0)
            )
        }
    }
}

/**
 * Optional JNI hook to native Rust `libechoarena_core.so` when built via Android NDK.
 * Gracefully reports `isLoaded = false` when running pure-Kotlin fallback.
 */
object NativeRustCore {
    val isLoaded: Boolean = try {
        System.loadLibrary("echoarena_core")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }
}

class RssiKalmanFilter(
    private val measurementVar: Double = 25.0,
    private val processAccelVar: Double = 3.5,
    private val trendThreshold: Double = 0.75,
    private val maxVelocity: Double = 12.0
) {
    private val window = ArrayDeque<Double>(5)
    private var initialized = false
    private var xRssi = -70.0
    private var xVel = 0.0
    private var p00 = 16.0
    private var p01 = 0.0
    private var p10 = 0.0
    private var p11 = 4.0
    private var lastTsMs = 0L
    private var sampleCount = 0L

    fun update(
        playerId: Int,
        rawRssi: Double,
        txPower1m: Double,
        env: EnvironmentPreset,
        tsMs: Long
    ): PeerEstimate {
        val clamped = rawRssi.coerceIn(-115.0, -15.0)
        if (window.size == 5) window.removeFirst()
        window.addLast(clamped)
        val sorted = window.sorted()
        val median = if (sorted.size % 2 == 1) {
            sorted[sorted.size / 2]
        } else {
            0.5 * (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2])
        }
        sampleCount++

        if (!initialized) {
            initialized = true
            xRssi = median
            xVel = 0.0
            lastTsMs = tsMs
        } else {
            val dt = ((tsMs - lastTsMs).coerceAtLeast(0L) / 1000.0).coerceIn(0.05, 5.0)
            lastTsMs = tsMs

            val predRssi = xRssi + xVel * dt
            val predVel = xVel * 0.92
            val dt2 = dt * dt
            val dt3 = dt2 * dt
            val dt4 = dt3 * dt
            val np00 = p00 + dt * (p10 + p01) + dt2 * p11 + 0.25 * dt4 * processAccelVar
            val np01 = p01 + dt * p11 + 0.5 * dt3 * processAccelVar
            val np10 = p10 + dt * p11 + 0.5 * dt3 * processAccelVar
            val np11 = p11 + dt2 * processAccelVar

            val innov = median - predRssi
            val s = max(np00 + measurementVar, 1e-6)
            val k0 = np00 / s
            val k1 = np10 / s

            xRssi = (predRssi + k0 * innov).coerceIn(-115.0, -15.0)
            xVel = (predVel + k1 * innov).coerceIn(-maxVelocity, maxVelocity)
            p00 = max((1.0 - k0) * np00, 0.05)
            p01 = (1.0 - k0) * np01
            p10 = np10 - k1 * np00
            p11 = max(np11 - k1 * np01, 0.01)
        }

        val meters = 10.0.pow((txPower1m - xRssi) / (10.0 * env.exponent)).coerceIn(0.15, 120.0)
        val band = DistanceBand.fromMeters(meters)
        val trend = when {
            xVel >= trendThreshold -> ProximityTrend.APPROACHING
            xVel <= -trendThreshold -> ProximityTrend.RECEDING
            else -> ProximityTrend.STABLE
        }
        return PeerEstimate(playerId, clamped, median, xRssi, xVel, meters, band, trend, sampleCount, tsMs)
    }

    companion object {
        fun distanceToRssi(meters: Double, txPower1m: Double, env: EnvironmentPreset): Double =
            txPower1m - 10.0 * env.exponent * log10(max(meters, 0.15))
    }
}

data class NoiseSnapshot(
    val rms: Double,
    val normalized: Double,
    val quantized: Int,
    val isExposed: Boolean,
    val isDampedRotation: Boolean
)

data class CalibrationProfile(
    val idleRms: Double = 0.12,
    val walkRms: Double = 1.4,
    val deadzone: Double = 0.22,
    val scale: Double = 0.34
) {
    companion object {
        fun fromSamples(idleSamples: List<Vec3>, walkSamples: List<Vec3>): CalibrationProfile {
            fun rms(list: List<Vec3>): Double {
                if (list.isEmpty()) return 0.0
                return sqrt(list.sumOf { it.x * it.x + it.y * it.y + it.z * it.z } / list.size)
            }
            val idleRms = rms(idleSamples).coerceIn(0.03, 0.8)
            val walkRms = max(rms(walkSamples), idleRms + 0.4)
            val deadzone = idleRms * 1.8
            val dynamicSpan = max(walkRms - deadzone, 0.35)
            val scale = (0.42 / dynamicSpan).coerceIn(0.12, 1.25)
            return CalibrationProfile(idleRms, walkRms, deadzone, scale)
        }
    }
}

class MotionNoiseMeter(
    private var sensitivity: Double = 1.0,
    val exposeThreshold: Int = 135
) {
    private val windowCap = 25 // 500 ms at 50 Hz
    private val window = ArrayDeque<Double>(windowCap)
    private var gravity = Vec3(0.0, 0.0, 0.0)
    private var gravityInit = false
    private var bucket = 0.0
    private var lastTsMs: Long? = null
    private var calibration = CalibrationProfile()
    private val decayPerSec = 0.34

    fun setSensitivity(value: Double) {
        sensitivity = value.coerceIn(0.3, 2.5)
    }

    fun setCalibration(profile: CalibrationProfile) {
        calibration = profile
    }

    fun currentCalibration(): CalibrationProfile = calibration

    fun reset() {
        window.clear()
        bucket = 0.0
        lastTsMs = null
        gravityInit = false
    }

    fun pushLinearAccel(accel: Vec3, gyro: Vec3?, tsMs: Long): NoiseSnapshot {
        val dtS = lastTsMs?.let { ((tsMs - it).coerceAtLeast(1L) / 1000.0).coerceIn(0.001, 1.0) } ?: 0.02
        lastTsMs = tsMs

        var mag = accel.magnitude()
        val gyroMag = gyro?.magnitude() ?: 0.0
        val damped = gyroMag >= 0.85 && mag < 3.4
        if (damped) {
            val excess = (gyroMag - 0.85).coerceIn(0.0, 4.0)
            mag /= (1.0 + excess * 1.4)
        }

        if (window.size == windowCap) window.removeFirst()
        window.addLast(mag * mag)
        val rms = sqrt(window.sum() / max(window.size, 1))
        val instant = (max(0.0, rms - calibration.deadzone) * calibration.scale * sensitivity).coerceIn(0.0, 1.0)
        val decayed = max(0.0, bucket - decayPerSec * dtS)
        bucket = if (instant > decayed) {
            (decayed + (instant - decayed) * 0.72).coerceIn(0.0, 1.0)
        } else {
            decayed
        }
        val quantized = (bucket * 255.0).roundToInt().coerceIn(0, 255)
        return NoiseSnapshot(rms, bucket, quantized, quantized >= exposeThreshold, damped)
    }

    fun pushRawAccel(raw: Vec3, gyro: Vec3?, tsMs: Long): NoiseSnapshot {
        val alpha = 0.86
        gravity = if (!gravityInit) {
            gravityInit = true
            raw
        } else {
            Vec3(
                alpha * gravity.x + (1.0 - alpha) * raw.x,
                alpha * gravity.y + (1.0 - alpha) * raw.y,
                alpha * gravity.z + (1.0 - alpha) * raw.z
            )
        }
        val linear = Vec3(raw.x - gravity.x, raw.y - gravity.y, raw.z - gravity.z)
        return pushLinearAccel(linear, gyro, tsMs)
    }
}

object EchoProtocol {
    const val MANUFACTURER_ID = 0xFFFF
    const val SERVICE_UUID = "e0a7e4a0-504e-4152-9100-ec0a1e4a0001"
    const val MAGIC_VER: Byte = 0xE1.toByte()
    const val PACKET_LEN = 14

    const val FLAG_HUNTER = 0x01
    const val FLAG_PINGING = 0x02
    const val FLAG_ELIMINATED = 0x04
    const val FLAG_TAGGED = 0x08
    const val FLAG_BEACON = 0x10

    data class RoomKey(val pin: String, val secret: ByteArray, val roomHash: Int)

    data class Packet(
        val roomHash: Int,
        val playerId: Int,
        val flags: Int,
        val noiseLevel: Int,
        val txPowerCal: Int,
        val seqCounter: Int,
        val pingNonce: Int,
        val macTag: ByteArray
    )

    fun deriveRoomKey(pin: String): RoomKey {
        val clean = pin.filter { it.isDigit() }.padStart(4, '0').takeLast(4)
        val sha = MessageDigest.getInstance("SHA-256")
        val secret = sha.digest("EchoArena:RoomKey:v1:${clean.toInt()}".toByteArray())
        sha.reset()
        sha.update("room-hash:".toByteArray())
        val hash = sha.digest(secret)
        val roomHash = ((hash[0].toInt() and 0xFF) shl 8) or (hash[1].toInt() and 0xFF)
        return RoomKey(clean, secret, roomHash)
    }

    private fun mac4(secret: ByteArray, header10: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        val digest = mac.doFinal(header10)
        return digest.copyOfRange(0, 4)
    }

    fun encode(
        room: RoomKey,
        playerId: Int,
        flags: Int,
        noiseLevel: Int,
        txPowerCal: Int,
        seqCounter: Int,
        pingNonce: Int
    ): ByteArray {
        val hdr = ByteArray(10)
        hdr[0] = MAGIC_VER
        hdr[1] = ((room.roomHash ushr 8) and 0xFF).toByte()
        hdr[2] = (room.roomHash and 0xFF).toByte()
        hdr[3] = (playerId and 0x0F).toByte()
        hdr[4] = (flags and 0xFF).toByte()
        hdr[5] = (noiseLevel and 0xFF).toByte()
        hdr[6] = (txPowerCal and 0xFF).toByte()
        hdr[7] = (seqCounter and 0xFF).toByte()
        hdr[8] = ((pingNonce ushr 8) and 0xFF).toByte()
        hdr[9] = (pingNonce and 0xFF).toByte()
        val tag = mac4(room.secret, hdr)
        return hdr + tag
    }

    fun decodeAndVerify(raw: ByteArray, room: RoomKey): Packet? {
        if (raw.size != PACKET_LEN || raw[0] != MAGIC_VER) return null
        val rh = ((raw[1].toInt() and 0xFF) shl 8) or (raw[2].toInt() and 0xFF)
        if (rh != room.roomHash) return null
        val playerId = raw[3].toInt() and 0xFF
        if (playerId > 15) return null
        val hdr = raw.copyOfRange(0, 10)
        val expected = mac4(room.secret, hdr)
        val actual = raw.copyOfRange(10, 14)
        var diff = 0
        for (i in 0 until 4) diff = diff or (expected[i].toInt() xor actual[i].toInt())
        if (diff != 0) return null
        return Packet(
            roomHash = rh,
            playerId = playerId,
            flags = raw[4].toInt() and 0xFF,
            noiseLevel = raw[5].toInt() and 0xFF,
            txPowerCal = raw[6].toInt(), // signed byte preserved
            seqCounter = raw[7].toInt() and 0xFF,
            pingNonce = ((raw[8].toInt() and 0xFF) shl 8) or (raw[9].toInt() and 0xFF),
            macTag = actual
        )
    }

    fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02X".format(it) }
}

class ReplayGuard {
    private val lastSeq = mutableMapOf<Int, Int>()

    fun accept(playerId: Int, seq: Int): Boolean {
        val prev = lastSeq[playerId]
        if (prev == null) {
            lastSeq[playerId] = seq and 0xFF
            return true
        }
        val delta = (seq - prev) and 0xFF
        return if (delta in 1..127) {
            lastSeq[playerId] = seq and 0xFF
            true
        } else {
            false
        }
    }

    fun reset() = lastSeq.clear()
}
