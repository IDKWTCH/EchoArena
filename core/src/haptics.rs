//! Dual-beat ("lub-dub") haptic heartbeat mapping for eyes-free stealth play.

use crate::rssi_kalman::DistanceBand;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct HeartbeatPattern {
    pub band: DistanceBand,
    pub bpm: u16,
    pub silent: bool,
    pub lub_amplitude: u8,
    pub dub_amplitude: u8,
    /// Waveform durations `[lub_on_ms, inter_beat_gap_ms, dub_on_ms, rest_gap_ms]`.
    pub timings_ms: [u64; 4],
    /// Waveform amplitudes `[lub_amp, 0, dub_amp, 0]`.
    pub amplitudes: [u8; 4],
}

impl HeartbeatPattern {
    /// Generates the dual-beat tactile waveform for the closest threat band.
    /// When `active_ping` is true and target is `Far`, emits a subtle faint ping thump every 4s.
    pub fn for_band(band: DistanceBand, active_ping: bool) -> Self {
        match band {
            DistanceBand::Immediate => Self::build(band, 145, 255, 210, 70, 95, 65),
            DistanceBand::Close => Self::build(band, 95, 180, 140, 60, 105, 55),
            DistanceBand::Mid => Self::build(band, 55, 105, 78, 50, 125, 45),
            DistanceBand::Far if active_ping => Self::build(band, 15, 52, 0, 45, 0, 0),
            DistanceBand::Far => Self {
                band,
                bpm: 0,
                silent: true,
                lub_amplitude: 0,
                dub_amplitude: 0,
                timings_ms: [0, 0, 0, 1000],
                amplitudes: [0, 0, 0, 0],
            },
        }
    }

    pub fn silent() -> Self {
        Self::for_band(DistanceBand::Far, false)
    }

    fn build(
        band: DistanceBand,
        bpm: u16,
        lub_amp: u8,
        dub_amp: u8,
        lub_ms: u64,
        gap_ms: u64,
        dub_ms: u64,
    ) -> Self {
        let cycle_ms = (60_000 / bpm.max(1) as u64).max(lub_ms + gap_ms + dub_ms + 40);
        let rest_ms = cycle_ms.saturating_sub(lub_ms + gap_ms + dub_ms);
        Self {
            band,
            bpm,
            silent: false,
            lub_amplitude: lub_amp,
            dub_amplitude: dub_amp,
            timings_ms: [lub_ms, gap_ms, dub_ms, rest_ms],
            amplitudes: [lub_amp, 0, dub_amp, 0],
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn heartbeat_speeds_up_as_distance_decreases() {
        let far = HeartbeatPattern::for_band(DistanceBand::Far, false);
        let far_ping = HeartbeatPattern::for_band(DistanceBand::Far, true);
        let mid = HeartbeatPattern::for_band(DistanceBand::Mid, false);
        let close = HeartbeatPattern::for_band(DistanceBand::Close, false);
        let imm = HeartbeatPattern::for_band(DistanceBand::Immediate, false);

        assert!(far.silent);
        assert!(!far_ping.silent);
        assert_eq!(mid.bpm, 55);
        assert_eq!(close.bpm, 95);
        assert_eq!(imm.bpm, 145);
        assert!(imm.lub_amplitude > close.lub_amplitude);
        assert!(close.lub_amplitude > mid.lub_amplitude);
    }
}
