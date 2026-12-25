//! Unified high-level engine tying together protocol, Kalman RSSI tracker,
//! IMU noise meter, haptic heartbeat mapping, and game FSM.

use crate::game_fsm::{ArenaKnobs, GameEvent, GameFsm, GamePhase, PlayerRole};
use crate::haptics::HeartbeatPattern;
use crate::motion_noise::{CalibrationProfile, MotionNoiseMeter, NoiseConfig, NoiseSnapshot, Vec3};
use crate::protocol::{
    ArenaPacket, PacketFlags, ProtocolError, ReplayGuard, RoomKey, FLAG_BEACON, FLAG_ELIMINATED,
    FLAG_HUNTER, FLAG_PINGING, FLAG_TAGGED, PACKET_LEN,
};
use crate::rssi_kalman::{DistanceBand, EnvironmentPreset, PeerEstimate, PeerRssiTracker};

#[derive(Debug, Clone)]
pub struct PeerRadarView {
    pub player_id: u8,
    pub role: PlayerRole,
    pub noise_level: u8,
    pub is_pinging: bool,
    pub is_revealed: bool,
    pub estimate: PeerEstimate,
}

#[derive(Debug, Clone)]
pub struct RadarSnapshot {
    pub phase: GamePhase,
    pub local_player_id: u8,
    pub local_role: PlayerRole,
    pub local_noise: u8,
    pub local_exposed: bool,
    pub ping_active: bool,
    pub ping_cooldown_ms: u64,
    pub phase_remaining_ms: u64,
    pub tag_lock_progress: f32,
    pub closest_threat: Option<PeerEstimate>,
    pub heartbeat: HeartbeatPattern,
    pub peers: Vec<PeerRadarView>,
}

pub struct EchoArenaEngine {
    pub room: RoomKey,
    pub local_player_id: u8,
    pub tx_power_cal: i8,
    pub seq_counter: u8,
    pub tracker: PeerRssiTracker,
    pub noise_meter: MotionNoiseMeter,
    pub replay_guard: ReplayGuard,
    pub fsm: GameFsm,
    last_noise: NoiseSnapshot,
}

impl EchoArenaEngine {
    pub fn new(pin: &str, local_player_id: u8, local_role: PlayerRole, knobs: ArenaKnobs) -> Result<Self, ProtocolError> {
        let room = RoomKey::from_pin_str(pin)?;
        let env = knobs.environment;
        let mut noise_cfg = NoiseConfig::default();
        noise_cfg.sensitivity = knobs.noise_sensitivity;
        let mut fsm = GameFsm::new(knobs);
        fsm.upsert_player(local_player_id, format!("P{local_player_id}"), local_role, 0);

        Ok(Self {
            room,
            local_player_id,
            tx_power_cal: -59,
            seq_counter: 0,
            tracker: PeerRssiTracker::new(env),
            noise_meter: MotionNoiseMeter::new(noise_cfg),
            replay_guard: ReplayGuard::default(),
            fsm,
            last_noise: NoiseSnapshot {
                rms_m_s2: 0.0,
                raw_level: 0.0,
                quantized: 0,
                is_exposed: false,
                is_damped_rotation: false,
            },
        })
    }

    pub fn set_environment(&mut self, env: EnvironmentPreset) {
        self.fsm.knobs.environment = env;
        self.tracker.set_environment(env);
    }

    pub fn apply_calibration(&mut self, idle: &[Vec3], walk: &[Vec3]) -> CalibrationProfile {
        let profile = CalibrationProfile::from_samples(idle, walk);
        self.noise_meter.set_calibration(profile);
        profile
    }

    pub fn push_imu_sample(
        &mut self,
        linear_accel: Vec3,
        gyro_rad_s: Option<Vec3>,
        ts_ms: u64,
    ) -> (NoiseSnapshot, Option<GameEvent>) {
        let snap = self.noise_meter.push_linear_accel(linear_accel, gyro_rad_s, ts_ms);
        self.last_noise = snap;
        let ev = self.fsm.record_noise(
            self.local_player_id,
            snap.quantized,
            self.noise_meter.expose_threshold(),
            ts_ms,
        );
        (snap, ev)
    }

    pub fn push_raw_accel_sample(
        &mut self,
        raw_accel: Vec3,
        gyro_rad_s: Option<Vec3>,
        ts_ms: u64,
    ) -> (NoiseSnapshot, Option<GameEvent>) {
        let snap = self.noise_meter.push_raw_accel(raw_accel, gyro_rad_s, ts_ms);
        self.last_noise = snap;
        let ev = self.fsm.record_noise(
            self.local_player_id,
            snap.quantized,
            self.noise_meter.expose_threshold(),
            ts_ms,
        );
        (snap, ev)
    }

    /// Encodes the next signed 14-byte BLE Manufacturer Data advertising frame.
    pub fn build_broadcast_frame(&mut self, now_ms: u64) -> Result<[u8; PACKET_LEN], ProtocolError> {
        self.seq_counter = self.seq_counter.wrapping_add(1);
        let role = self
            .fsm
            .players
            .get(&self.local_player_id)
            .map(|p| p.role)
            .unwrap_or(PlayerRole::Hider);
        let flags = PacketFlags::empty()
            .with(FLAG_HUNTER, role == PlayerRole::Hunter)
            .with(FLAG_PINGING, self.fsm.is_ping_active(now_ms))
            .with(FLAG_ELIMINATED, role == PlayerRole::Eliminated)
            .with(FLAG_TAGGED, role == PlayerRole::Eliminated)
            .with(FLAG_BEACON, role == PlayerRole::BeaconCarrier);

        let pkt = ArenaPacket::build(
            &self.room,
            self.local_player_id,
            flags,
            self.last_noise.quantized,
            self.tx_power_cal,
            self.seq_counter,
            self.fsm.ping_nonce,
        )?;
        Ok(pkt.encode())
    }

    /// Validates, replay-checks, Kalman-smooths, and updates game state from a scanned BLE frame.
    pub fn ingest_ble_frame(
        &mut self,
        payload: &[u8],
        raw_rssi: f64,
        ts_ms: u64,
    ) -> Result<Option<(PeerEstimate, Option<GameEvent>)>, ProtocolError> {
        let pkt = ArenaPacket::decode_and_verify(payload, &self.room)?;
        if pkt.player_id == self.local_player_id {
            return Ok(None);
        }
        if !self.replay_guard.accept(pkt.player_id, pkt.seq_counter) {
            return Ok(None);
        }

        let role = if pkt.flags.is_eliminated() || pkt.flags.is_tagged() {
            PlayerRole::Eliminated
        } else if pkt.flags.has_beacon() {
            PlayerRole::BeaconCarrier
        } else if pkt.flags.is_hunter() {
            PlayerRole::Hunter
        } else {
            PlayerRole::Hider
        };

        self.fsm
            .upsert_player(pkt.player_id, format!("P{}", pkt.player_id), role, ts_ms);
        self.fsm.set_role(pkt.player_id, role);
        let noise_ev = self.fsm.record_noise(
            pkt.player_id,
            pkt.noise_level,
            self.noise_meter.expose_threshold(),
            ts_ms,
        );
        if let Some(p) = self.fsm.players.get_mut(&pkt.player_id) {
            p.is_pinging = pkt.flags.is_pinging();
        }
        if pkt.flags.is_pinging() {
            self.fsm.active_ping_until_ms = self
                .fsm
                .active_ping_until_ms
                .max(ts_ms + self.fsm.knobs.ping_reveal_ms);
        }

        let est = self
            .tracker
            .ingest(pkt.player_id, raw_rssi, pkt.tx_power_cal as f64, ts_ms);
        Ok(Some((est, noise_ev)))
    }

    pub fn trigger_ping(&mut self, now_ms: u64) -> Option<GameEvent> {
        self.fsm.trigger_ping(self.local_player_id, now_ms)
    }

    pub fn update_tag_hold(&mut self, holding: bool, now_ms: u64) -> Vec<GameEvent> {
        let local_role = self.local_role();
        let valid_ids: Vec<u8> = self
            .fsm
            .players
            .values()
            .filter(|p| p.player_id != self.local_player_id && p.role != PlayerRole::Eliminated)
            .filter(|p| match local_role {
                PlayerRole::Hunter => p.role == PlayerRole::Hider,
                PlayerRole::BeaconCarrier => p.role == PlayerRole::Hider,
                _ => false,
            })
            .map(|p| p.player_id)
            .collect();
        let closest = self.tracker.closest_peer(Some(&valid_ids));
        self.fsm
            .update_tag_attempt(self.local_player_id, closest.as_ref(), holding, now_ms)
    }

    pub fn local_role(&self) -> PlayerRole {
        self.fsm
            .players
            .get(&self.local_player_id)
            .map(|p| p.role)
            .unwrap_or(PlayerRole::Hider)
    }

    pub fn snapshot(&mut self, now_ms: u64) -> RadarSnapshot {
        self.tracker.prune_stale(now_ms, 10_000);
        let local_role = self.local_role();
        let ping_active = self.fsm.is_ping_active(now_ms);

        let mut peers = Vec::new();
        let mut threat_ids = Vec::new();
        for est in self.tracker.all_estimates() {
            let state = self.fsm.players.get(&est.player_id);
            let role = state.map(|s| s.role).unwrap_or(PlayerRole::Hider);
            let is_threat = match local_role {
                PlayerRole::Hunter => role == PlayerRole::Hider,
                PlayerRole::BeaconCarrier => role == PlayerRole::Hider,
                PlayerRole::Hider => role == PlayerRole::Hunter || role == PlayerRole::BeaconCarrier,
                PlayerRole::Eliminated => false,
            };
            if is_threat {
                threat_ids.push(est.player_id);
            }
            peers.push(PeerRadarView {
                player_id: est.player_id,
                role,
                noise_level: state.map(|s| s.noise_level).unwrap_or(0),
                is_pinging: state.map(|s| s.is_pinging).unwrap_or(false),
                is_revealed: self.fsm.is_player_revealed(est.player_id, now_ms),
                estimate: est,
            });
        }

        let closest_threat = self.tracker.closest_peer(Some(&threat_ids));
        let heartbeat = match closest_threat {
            Some(est) => HeartbeatPattern::for_band(est.band, ping_active),
            None => HeartbeatPattern::for_band(DistanceBand::Far, ping_active),
        };

        RadarSnapshot {
            phase: self.fsm.phase,
            local_player_id: self.local_player_id,
            local_role,
            local_noise: self.last_noise.quantized,
            local_exposed: self.last_noise.is_exposed,
            ping_active,
            ping_cooldown_ms: self.fsm.remaining_ping_cooldown_ms(now_ms),
            phase_remaining_ms: self.fsm.remaining_phase_ms(now_ms),
            tag_lock_progress: self.fsm.tag_lock_progress(now_ms),
            closest_threat,
            heartbeat,
            peers,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::rssi_kalman::distance_to_rssi;

    #[test]
    fn two_engines_exchange_signed_ble_packets_and_heartbeat_accelerates() {
        let mut hider = EchoArenaEngine::new("7314", 1, PlayerRole::Hider, ArenaKnobs::default()).unwrap();
        let mut hunter = EchoArenaEngine::new("7314", 0, PlayerRole::Hunter, ArenaKnobs::default()).unwrap();
        hider.fsm.start_match(0);
        hunter.fsm.start_match(0);

        // Hider sprints, raising noise score
        for i in 0..40 {
            hider.push_imu_sample(Vec3::new(1.0, 5.8, 1.5), None, 31_000 + i * 20);
        }
        let frame = hider.build_broadcast_frame(31_800).unwrap();

        // Hunter receives packet as hider approaches from 1.2m
        let rssi = distance_to_rssi(1.1, -59.0, EnvironmentPreset::Indoor);
        let res = hunter.ingest_ble_frame(&frame, rssi, 31_850).unwrap().unwrap();
        assert_eq!(res.0.band, DistanceBand::Immediate);

        let snap = hunter.snapshot(31_850);
        assert_eq!(snap.heartbeat.bpm, 145);
        assert_eq!(snap.peers.len(), 1);
        assert!(snap.peers[0].is_revealed);
    }
}
