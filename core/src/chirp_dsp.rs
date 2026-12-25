//! Optional acoustic chirp generator & matched-filter peak detector.
//!
//! Strictly additive enhancement (never required for core BLE gameplay):
//! - Audible submarine ping mode (`880 -> 1480 Hz` damped harmonic ping).
//! - Near-ultrasonic linear FM chirp (`17–19 kHz`) for optional line-of-sight
//!   Tag confirmation via normalized cross-correlation (matched filter).

use std::f32::consts::TAU;

pub const SPEED_OF_SOUND_M_S: f32 = 343.0;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ChirpDetection {
    pub sample_index: usize,
    pub correlation: i32, // milli-units (0..1000) to avoid extra float formatting noise
    pub peak_ratio: u32,  // normalized 0..1000
}

/// Generates a windowed linear FM chirp (e.g. `17_000.0..19_000.0 Hz` at `48_000 Hz`).
pub fn generate_lfm_chirp(
    sample_rate_hz: f32,
    start_hz: f32,
    end_hz: f32,
    duration_ms: f32,
) -> Vec<f32> {
    let n = ((sample_rate_hz * duration_ms) / 1000.0).round().max(16.0) as usize;
    let total_s = n as f32 / sample_rate_hz;
    let k = (end_hz - start_hz) / total_s.max(1e-6);

    let mut out = Vec::with_capacity(n);
    for i in 0..n {
        let t = i as f32 / sample_rate_hz;
        let phase = TAU * (start_hz * t + 0.5 * k * t * t);
        // Hann window minimizes audible speaker clicks on near-ultrasonic start/stop
        let win = 0.5 * (1.0 - (TAU * i as f32 / (n - 1).max(1) as f32).cos());
        out.push(phase.sin() * win);
    }
    out
}

/// Generates an atmospheric submarine sonar ping (audible mode).
pub fn generate_submarine_ping(sample_rate_hz: f32, base_hz: f32, duration_ms: f32) -> Vec<f32> {
    let n = ((sample_rate_hz * duration_ms) / 1000.0).round().max(64.0) as usize;
    let mut out = Vec::with_capacity(n);
    for i in 0..n {
        let t = i as f32 / sample_rate_hz;
        let attack = (t / 0.006).min(1.0);
        let decay = (-t * 4.5).exp();
        let env = attack * decay;
        let tone = (TAU * base_hz * t).sin() + 0.25 * (TAU * (base_hz * 1.995) * t).sin();
        out.push((tone * 0.7 * env).clamp(-1.0, 1.0));
    }
    out
}

/// Normalized matched filter (cross-correlation) to detect a reference chirp in `signal`.
pub fn detect_chirp(signal: &[f32], reference: &[f32], min_peak: f32) -> Option<usize> {
    if reference.is_empty() || signal.len() < reference.len() {
        return None;
    }
    let ref_energy: f32 = reference.iter().map(|s| s * s).sum();
    if ref_energy <= 1e-6 {
        return None;
    }

    let max_offset = signal.len() - reference.len();
    let mut best_idx = 0usize;
    let mut best_score = 0.0_f32;

    for offset in 0..=max_offset {
        let mut dot = 0.0_f32;
        let mut sig_energy = 0.0_f32;
        for (j, &r) in reference.iter().enumerate() {
            let s = signal[offset + j];
            dot += s * r;
            sig_energy += s * s;
        }
        let denom = (ref_energy * sig_energy).sqrt();
        if denom > 1e-5 {
            let score = (dot / denom).abs();
            if score > best_score {
                best_score = score;
                best_idx = offset;
            }
        }
    }

    if best_score >= min_peak {
        Some(best_idx)
    } else {
        None
    }
}

/// Converts a round-trip or one-way acoustic sample delay to meters.
pub fn delay_samples_to_meters(delay_samples: usize, sample_rate_hz: f32, round_trip: bool) -> f32 {
    let dt = delay_samples as f32 / sample_rate_hz.max(1.0);
    let dist = dt * SPEED_OF_SOUND_M_S;
    if round_trip { dist * 0.5 } else { dist }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matched_filter_finds_embedded_ultrasonic_chirp() {
        let sr = 48_000.0;
        let chirp = generate_lfm_chirp(sr, 17_000.0, 19_000.0, 8.0);
        let target_offset = 240;
        let mut buf = vec![0.0_f32; 960];

        // Add subtle deterministic background noise
        for (i, sample) in buf.iter_mut().enumerate() {
            *sample = ((i as f32 * 1.73).sin()) * 0.08;
        }
        for (j, &c) in chirp.iter().enumerate() {
            buf[target_offset + j] += c * 0.85;
        }

        let detected = detect_chirp(&buf, &chirp, 0.72).expect("chirp should be detected");
        assert!(
            detected.abs_diff(target_offset) <= 1,
            "expected offset {target_offset}, got {detected}"
        );
    }

    #[test]
    fn submarine_ping_stays_normalized() {
        let ping = generate_submarine_ping(48_000.0, 1180.0, 400.0);
        assert!(ping.len() > 10_000);
        assert!(ping.iter().all(|s| s.abs() <= 1.0));
    }
}
