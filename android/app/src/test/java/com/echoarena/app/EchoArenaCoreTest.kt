package com.echoarena.app

import com.echoarena.app.core.CalibrationProfile
import com.echoarena.app.core.DistanceBand
import com.echoarena.app.core.EchoProtocol
import com.echoarena.app.core.EnvironmentPreset
import com.echoarena.app.core.GameMode
import com.echoarena.app.core.HeartbeatPattern
import com.echoarena.app.core.QrRoomShare
import com.echoarena.app.core.ReplayGuard
import com.echoarena.app.core.RssiKalmanFilter
import com.echoarena.app.core.Vec3
import com.echoarena.app.service.MatchConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EchoArenaCoreTest {
    @Test
    fun protocolRoundtripAndTamperRejection() {
        val room = EchoProtocol.deriveRoomKey("4829")
        val other = EchoProtocol.deriveRoomKey("1111")
        val frame = EchoProtocol.encode(room, 3, EchoProtocol.FLAG_HUNTER or EchoProtocol.FLAG_PINGING, 180, -59, 42, 0x1234)
        assertEquals(EchoProtocol.PACKET_LEN, frame.size)

        val decoded = EchoProtocol.decodeAndVerify(frame, room)
        assertNotNull(decoded)
        assertEquals(3, decoded!!.playerId)
        assertEquals(-59, decoded.txPowerCal)
        assertNull(EchoProtocol.decodeAndVerify(frame, other))

        val tampered = frame.copyOf()
        tampered[5] = (tampered[5].toInt() xor 0x02).toByte()
        assertNull(EchoProtocol.decodeAndVerify(tampered, room))
    }

    @Test
    fun kalmanFilterSmoothsMultipathDrops() {
        val filter = RssiKalmanFilter()
        val truth = RssiKalmanFilter.distanceToRssi(3.0, -59.0, EnvironmentPreset.INDOOR)
        var last = filter.update(1, truth, -59.0, EnvironmentPreset.INDOOR, 0L)
        for (i in 1..20) {
            val spike = if (i == 12) -26.0 else 0.0
            last = filter.update(1, truth + spike, -59.0, EnvironmentPreset.INDOOR, i * 250L)
        }
        assertEquals(DistanceBand.CLOSE, last.band)
    }

    @Test
    fun replayGuardAndHeartbeatThresholds() {
        val guard = ReplayGuard()
        assertTrue(guard.accept(1, 254))
        assertFalse(guard.accept(1, 254))
        assertTrue(guard.accept(1, 0))
        assertEquals(145, HeartbeatPattern.forBand(DistanceBand.IMMEDIATE, false).bpm)
        assertEquals(95, HeartbeatPattern.forBand(DistanceBand.CLOSE, false).bpm)
        assertEquals(55, HeartbeatPattern.forBand(DistanceBand.MID, false).bpm)
        assertTrue(HeartbeatPattern.forBand(DistanceBand.FAR, false).silent)
    }

    @Test
    fun qrRoomUriRoundtripAndPlainPin() {
        val original = MatchConfig(
            pin = "7314",
            environment = EnvironmentPreset.OPEN_PARK,
            mode = GameMode.GHOST_BEACON,
            noiseSensitivity = 1.4,
            pingCooldownSec = 10,
            matchDurationSec = 300,
            audioPingEnabled = false,
            forfeitText = "Buy coffee"
        )
        val uri = QrRoomShare.buildRoomUri(original)
        val parsed = QrRoomShare.parseRoomInput(uri, MatchConfig())
        assertNotNull(parsed)
        assertEquals("7314", parsed!!.pin)
        assertEquals(EnvironmentPreset.OPEN_PARK, parsed.environment)
        assertEquals(GameMode.GHOST_BEACON, parsed.mode)
        assertEquals(1.4, parsed.noiseSensitivity, 0.001)
        assertEquals(10, parsed.pingCooldownSec)
        assertEquals(300, parsed.matchDurationSec)
        assertFalse(parsed.audioPingEnabled)
        assertEquals("Buy coffee", parsed.forfeitText)

        assertEquals("1234", QrRoomShare.parseRoomInput("1234", MatchConfig())?.pin)
        assertNull(QrRoomShare.parseRoomInput("invalid", MatchConfig()))
    }

    @Test
    fun calibrationProfileAdaptsThresholds() {
        val idle = List(40) { Vec3(0.06, 0.05, 0.04) }
        val walk = List(40) { Vec3(0.5, 2.4, 0.6) }
        val profile = CalibrationProfile.fromSamples(idle, walk)
        assertTrue(profile.walkRms > profile.idleRms)
        assertTrue(profile.deadzone > profile.idleRms)
        assertTrue(profile.scale > 0.0)
    }
}
