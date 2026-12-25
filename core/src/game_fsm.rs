//! Authoritative match state machine for EchoArena modes:
//! - Submarine Stealth (classic hide-and-seek)
//! - Blackout Survival (haptics-only dark mode)
//! - Ghost Beacon (hot-potato tag)

use std::collections::HashMap;

use crate::rssi_kalman::{DistanceBand, EnvironmentPreset, PeerEstimate};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GameMode {
    SubmarineStealth,
    BlackoutSurvival,
    GhostBeacon,
}

impl GameMode {
    pub fn label(self) -> &'static str {
        match self {
            GameMode::SubmarineStealth => "Submarine Stealth",
            GameMode::BlackoutSurvival => "Blackout Survival",
            GameMode::GhostBeacon => "Ghost Beacon",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GamePhase {
    Lobby,
    HeadStart,
    Hunt,
    TagConfirm,
    Results,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PlayerRole {
    Hider,
    Hunter,
    BeaconCarrier,
    Eliminated,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WinReason {
    AllHidersTagged,
    TimeExpiredHidersWin,
    BeaconExploded,
}

#[derive(Debug, Clone)]
pub struct ArenaKnobs {
    pub mode: GameMode,
    pub environment: EnvironmentPreset,
    pub noise_sensitivity: f64,
    pub ping_cooldown_ms: u64,
    pub ping_reveal_ms: u64,
    pub noise_reveal_ms: u64,
    pub head_start_ms: u64,
    pub match_duration_ms: u64,
    pub tag_hold_ms: u64,
    pub acoustic_ping_enabled: bool,
    pub forfeit_text: String,
}

impl Default for ArenaKnobs {
    fn default() -> Self {
        Self {
            mode: GameMode::SubmarineStealth,
            environment: EnvironmentPreset::Indoor,
            noise_sensitivity: 1.0,
            ping_cooldown_ms: 20_000,
            ping_reveal_ms: 4_000,
            noise_reveal_ms: 3_000,
            head_start_ms: 30_000,
            match_duration_ms: 300_000,
            tag_hold_ms: 1_500,
            acoustic_ping_enabled: true,
            forfeit_text: String::new(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PlayerState {
    pub player_id: u8,
    pub name: String,
    pub role: PlayerRole,
    pub noise_level: u8,
    pub is_pinging: bool,
    pub revealed_until_ms: u64,
    pub last_seen_ms: u64,
    pub tags_scored: u32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum GameEvent {
    PhaseChanged(GamePhase),
    PingTriggered { by_player: u8, nonce: u16 },
    NoiseExposed { player_id: u8, noise_level: u8 },
    TagLockStarted { hunter_id: u8, target_id: u8 },
    TagLockCancelled,
    PlayerTagged { hunter_id: u8, target_id: u8 },
    BeaconPassed { from_id: u8, to_id: u8 },
    MatchEnded { reason: WinReason },
}

#[derive(Debug, Clone)]
pub struct GameFsm {
    pub knobs: ArenaKnobs,
    pub phase: GamePhase,
    pub players: HashMap<u8, PlayerState>,
    pub phase_started_ms: u64,
    pub match_started_ms: u64,
    pub ping_nonce: u16,
    pub last_ping_ms: Option<u64>,
    pub active_ping_until_ms: u64,
    pub tag_lock: Option<(u8, u8, u64)>, // (hunter_id, target_id, started_ms)
    pub win_reason: Option<WinReason>,
}

impl GameFsm {
    pub fn new(knobs: ArenaKnobs) -> Self {
        Self {
            knobs,
            phase: GamePhase::Lobby,
            players: HashMap::new(),
            phase_started_ms: 0,
            match_started_ms: 0,
            ping_nonce: 0,
            last_ping_ms: None,
            active_ping_until_ms: 0,
            tag_lock: None,
            win_reason: None,
        }
    }

    pub fn upsert_player(&mut self, player_id: u8, name: impl Into<String>, role: PlayerRole, now_ms: u64) {
        self.players
            .entry(player_id)
            .and_modify(|p| {
                p.last_seen_ms = now_ms;
            })
            .or_insert_with(|| PlayerState {
                player_id,
                name: name.into(),
                role,
                noise_level: 0,
                is_pinging: false,
                revealed_until_ms: 0,
                last_seen_ms: now_ms,
                tags_scored: 0,
            });
    }

    pub fn set_role(&mut self, player_id: u8, role: PlayerRole) {
        if let Some(p) = self.players.get_mut(&player_id) {
            p.role = role;
        }
    }

    pub fn start_match(&mut self, now_ms: u64) -> Vec<GameEvent> {
        self.win_reason = None;
        self.tag_lock = None;
        self.last_ping_ms = None;
        self.active_ping_until_ms = 0;
        self.match_started_ms = now_ms;
        self.phase_started_ms = now_ms;

        // GhostBeacon skips long head-start for fast 5-minute hot-potato rounds
        let next = if self.knobs.mode == GameMode::GhostBeacon || self.knobs.head_start_ms == 0 {
            GamePhase::Hunt
        } else {
            GamePhase::HeadStart
        };
        self.phase = next;
        vec![GameEvent::PhaseChanged(next)]
    }

    pub fn reset_to_lobby(&mut self, now_ms: u64) -> Vec<GameEvent> {
        self.phase = GamePhase::Lobby;
        self.phase_started_ms = now_ms;
        self.tag_lock = None;
        self.win_reason = None;
        self.last_ping_ms = None;
        self.active_ping_until_ms = 0;
        for p in self.players.values_mut() {
            if p.role == PlayerRole::Eliminated {
                p.role = PlayerRole::Hider;
            }
            p.revealed_until_ms = 0;
            p.is_pinging = false;
            p.noise_level = 0;
        }
        vec![GameEvent::PhaseChanged(GamePhase::Lobby)]
    }

    pub fn remaining_ping_cooldown_ms(&self, now_ms: u64) -> u64 {
        match self.last_ping_ms {
            None => 0,
            Some(prev) => {
                let elapsed = now_ms.saturating_sub(prev);
                self.knobs.ping_cooldown_ms.saturating_sub(elapsed)
            }
        }
    }

    pub fn remaining_phase_ms(&self, now_ms: u64) -> u64 {
        match self.phase {
            GamePhase::HeadStart => {
                let elapsed = now_ms.saturating_sub(self.phase_started_ms);
                self.knobs.head_start_ms.saturating_sub(elapsed)
            }
            GamePhase::Hunt | GamePhase::TagConfirm => {
                let elapsed = now_ms.saturating_sub(self.match_started_ms);
                self.knobs.match_duration_ms.saturating_sub(elapsed)
            }
            _ => 0,
        }
    }

    pub fn is_ping_active(&self, now_ms: u64) -> bool {
        now_ms < self.active_ping_until_ms
    }

    /// Triggers an active Sonar Ping if cooldown has elapsed.
    /// Exposes all active players within range for `ping_reveal_ms`, AND broadcasts the pinger.
    pub fn trigger_ping(&mut self, by_player: u8, now_ms: u64) -> Option<GameEvent> {
        if self.phase != GamePhase::Hunt && self.phase != GamePhase::TagConfirm {
            return None;
        }
        if self.remaining_ping_cooldown_ms(now_ms) > 0 {
            return None;
        }
        self.last_ping_ms = Some(now_ms);
        self.active_ping_until_ms = now_ms + self.knobs.ping_reveal_ms;
        self.ping_nonce = self.ping_nonce.wrapping_add(1);

        for p in self.players.values_mut() {
            if p.role != PlayerRole::Eliminated {
                p.revealed_until_ms = p.revealed_until_ms.max(self.active_ping_until_ms);
            }
            p.is_pinging = p.player_id == by_player;
        }

        Some(GameEvent::PingTriggered {
            by_player,
            nonce: self.ping_nonce,
        })
    }

    /// Records a player's latest IMU noise level and exposes them if over threshold.
    pub fn record_noise(
        &mut self,
        player_id: u8,
        noise_level: u8,
        expose_threshold: u8,
        now_ms: u64,
    ) -> Option<GameEvent> {
        let reveal_until = now_ms + self.knobs.noise_reveal_ms;
        let p = self.players.get_mut(&player_id)?;
        p.noise_level = noise_level;
        p.last_seen_ms = now_ms;

        if noise_level >= expose_threshold && p.role != PlayerRole::Eliminated {
            let was_hidden = now_ms >= p.revealed_until_ms;
            p.revealed_until_ms = p.revealed_until_ms.max(reveal_until);
            if was_hidden {
                return Some(GameEvent::NoiseExposed {
                    player_id,
                    noise_level,
                });
            }
        }
        None
    }

    /// Begins or continues a Lock & Tag hold check (must remain in `Immediate` band).
    pub fn update_tag_attempt(
        &mut self,
        hunter_id: u8,
        target: Option<&PeerEstimate>,
        holding_tag: bool,
        now_ms: u64,
    ) -> Vec<GameEvent> {
        let mut events = Vec::new();
        if self.phase != GamePhase::Hunt && self.phase != GamePhase::TagConfirm {
            return events;
        }

        let valid_target = target.filter(|t| t.band == DistanceBand::Immediate);
        if !holding_tag || valid_target.is_none() {
            if self.tag_lock.take().is_some() && self.phase == GamePhase::TagConfirm {
                self.phase = GamePhase::Hunt;
                events.push(GameEvent::TagLockCancelled);
                events.push(GameEvent::PhaseChanged(GamePhase::Hunt));
            }
            return events;
        }

        let target_est = valid_target.unwrap();
        let target_id = target_est.player_id;

        match self.tag_lock {
            None => {
                self.tag_lock = Some((hunter_id, target_id, now_ms));
                self.phase = GamePhase::TagConfirm;
                events.push(GameEvent::TagLockStarted {
                    hunter_id,
                    target_id,
                });
                events.push(GameEvent::PhaseChanged(GamePhase::TagConfirm));
            }
            Some((h, t, started)) if h == hunter_id && t == target_id => {
                if now_ms.saturating_sub(started) >= self.knobs.tag_hold_ms {
                    self.tag_lock = None;
                    if self.knobs.mode == GameMode::GhostBeacon {
                        self.set_role(hunter_id, PlayerRole::Hider);
                        self.set_role(target_id, PlayerRole::BeaconCarrier);
                        self.phase = GamePhase::Hunt;
                        events.push(GameEvent::BeaconPassed {
                            from_id: hunter_id,
                            to_id: target_id,
                        });
                        events.push(GameEvent::PhaseChanged(GamePhase::Hunt));
                    } else {
                        self.set_role(target_id, PlayerRole::Eliminated);
                        if let Some(hunter) = self.players.get_mut(&hunter_id) {
                            hunter.tags_scored += 1;
                        }
                        events.push(GameEvent::PlayerTagged {
                            hunter_id,
                            target_id,
                        });
                        let hiders_left = self
                            .players
                            .values()
                            .filter(|p| p.role == PlayerRole::Hider)
                            .count();
                        if hiders_left == 0 {
                            self.phase = GamePhase::Results;
                            self.win_reason = Some(WinReason::AllHidersTagged);
                            events.push(GameEvent::MatchEnded {
                                reason: WinReason::AllHidersTagged,
                            });
                            events.push(GameEvent::PhaseChanged(GamePhase::Results));
                        } else {
                            self.phase = GamePhase::Hunt;
                            events.push(GameEvent::PhaseChanged(GamePhase::Hunt));
                        }
                    }
                }
            }
            Some(_) => {
                self.tag_lock = Some((hunter_id, target_id, now_ms));
            }
        }
        events
    }

    pub fn tick(&mut self, now_ms: u64) -> Vec<GameEvent> {
        let mut events = Vec::new();
        if now_ms >= self.active_ping_until_ms {
            for p in self.players.values_mut() {
                p.is_pinging = false;
            }
        }

        match self.phase {
            GamePhase::HeadStart => {
                if now_ms.saturating_sub(self.phase_started_ms) >= self.knobs.head_start_ms {
                    self.phase = GamePhase::Hunt;
                    self.phase_started_ms = now_ms;
                    self.match_started_ms = now_ms;
                    events.push(GameEvent::PhaseChanged(GamePhase::Hunt));
                }
            }
            GamePhase::Hunt | GamePhase::TagConfirm => {
                if now_ms.saturating_sub(self.match_started_ms) >= self.knobs.match_duration_ms {
                    let reason = if self.knobs.mode == GameMode::GhostBeacon {
                        WinReason::BeaconExploded
                    } else {
                        WinReason::TimeExpiredHidersWin
                    };
                    self.phase = GamePhase::Results;
                    self.win_reason = Some(reason);
                    self.tag_lock = None;
                    events.push(GameEvent::MatchEnded { reason });
                    events.push(GameEvent::PhaseChanged(GamePhase::Results));
                }
            }
            _ => {}
        }
        events
    }

    pub fn is_player_revealed(&self, player_id: u8, now_ms: u64) -> bool {
        self.players
            .get(&player_id)
            .map(|p| now_ms < p.revealed_until_ms)
            .unwrap_or(false)
    }

    pub fn tag_lock_progress(&self, now_ms: u64) -> f32 {
        match self.tag_lock {
            Some((_, _, started)) => {
                (now_ms.saturating_sub(started) as f32 / self.knobs.tag_hold_ms.max(1) as f32)
                    .clamp(0.0, 1.0)
            }
            None => 0.0,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::rssi_kalman::ProximityTrend;

    fn immediate_est(id: u8) -> PeerEstimate {
        PeerEstimate {
            player_id: id,
            raw_rssi: -52.0,
            median_rssi: -52.0,
            kalman_rssi: -52.0,
            rssi_velocity: 1.5,
            estimated_meters: 0.9,
            band: DistanceBand::Immediate,
            trend: ProximityTrend::Approaching,
            sample_count: 10,
            last_seen_ms: 0,
        }
    }

    #[test]
    fn stealth_match_lifecycle_to_all_tagged() {
        let mut knobs = ArenaKnobs::default();
        knobs.head_start_ms = 5_000;
        knobs.tag_hold_ms = 1_500;
        let mut fsm = GameFsm::new(knobs);
        fsm.upsert_player(0, "Hunter", PlayerRole::Hunter, 0);
        fsm.upsert_player(1, "Hider", PlayerRole::Hider, 0);

        let ev = fsm.start_match(0);
        assert_eq!(ev, vec![GameEvent::PhaseChanged(GamePhase::HeadStart)]);

        let ev = fsm.tick(5_000);
        assert_eq!(ev, vec![GameEvent::PhaseChanged(GamePhase::Hunt)]);

        // Trigger sonar ping
        let ping = fsm.trigger_ping(0, 6_000);
        assert!(matches!(ping, Some(GameEvent::PingTriggered { by_player: 0, nonce: 1 })));
        assert!(fsm.trigger_ping(0, 7_000).is_none()); // cooldown active
        assert!(fsm.is_player_revealed(1, 8_000));

        // Lock & Tag target
        let est = immediate_est(1);
        let ev1 = fsm.update_tag_attempt(0, Some(&est), true, 10_000);
        assert!(ev1.iter().any(|e| matches!(e, GameEvent::TagLockStarted { .. })));

        let ev2 = fsm.update_tag_attempt(0, Some(&est), true, 11_600);
        assert!(ev2.iter().any(|e| matches!(e, GameEvent::PlayerTagged { hunter_id: 0, target_id: 1 })));
        assert_eq!(fsm.phase, GamePhase::Results);
        assert_eq!(fsm.win_reason, Some(WinReason::AllHidersTagged));
    }

    #[test]
    fn ghost_beacon_passes_role_instead_of_eliminating() {
        let mut knobs = ArenaKnobs::default();
        knobs.mode = GameMode::GhostBeacon;
        knobs.tag_hold_ms = 1_000;
        let mut fsm = GameFsm::new(knobs);
        fsm.upsert_player(0, "A", PlayerRole::BeaconCarrier, 0);
        fsm.upsert_player(1, "B", PlayerRole::Hider, 0);
        fsm.start_match(0);
        assert_eq!(fsm.phase, GamePhase::Hunt);

        let est = immediate_est(1);
        fsm.update_tag_attempt(0, Some(&est), true, 1_000);
        let ev = fsm.update_tag_attempt(0, Some(&est), true, 2_100);
        assert!(ev.iter().any(|e| matches!(e, GameEvent::BeaconPassed { from_id: 0, to_id: 1 })));
        assert_eq!(fsm.players[&0].role, PlayerRole::Hider);
        assert_eq!(fsm.players[&1].role, PlayerRole::BeaconCarrier);
    }
}
