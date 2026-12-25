//! IMU acoustic noise signature ("stealth meter") for EchoArena.
//!
//! Pipeline:
//! 1. Sample `TYPE_LINEAR_ACCELERATION` (or high-pass filtered raw accelerometer) + optional gyroscope at ~50 Hz.
//! 2. Compute sliding RMS magnitude over a 500 ms window.
//! 3. Damp pure phone-rotation gestures so checking the radar doesn't falsely expose players.
//! 4. Integrate through a leaky bucket with fast footstep attack and 2–4 s smooth decay.

use std::collections::VecDeque;

#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct Vec3 {
    pub x: f64,
    pub y: f64,
    pub z: f64,
}

impl Vec3 {
    pub const fn new(x: f64, y: f64, z: f64) -> Self {
        Self { x, y, z }
    }

    pub fn magnitude(self) -> f64 {
        (self.x * self.x + self.y * self.y + self.z * self.z).sqrt()
    }
}

#[derive(Debug, Clone, Copy)]
pub struct NoiseConfig {
    /// Expected sensor sampling rate (Hz).
    pub sample_rate_hz: f64,
    /// Sliding RMS window duration (ms).
    pub window_ms: u64,
    /// User-configurable sensitivity multiplier (e.g. carpet vs gravel).
    pub sensitivity: f64,
    /// Noise meter value (0..255) above which a hider is exposed on Hunter radar.
    pub expose_threshold: u8,
    /// Leaky bucket decay per second (0..1 scale; ~0.32 decays full spike in ~3s).
    pub decay_per_sec: f64,
    /// Angular speed (rad/s) where pure wrist-turn damping starts engaging.
    pub gyro_damp_start_rad_s: f64,
    /// High linear acceleration threshold (m/s^2) that overrides gyro damping (real impacts/running).
    pub impact_override_m_s2: f64,
}

impl Default for NoiseConfig {
    fn default() -> Self {
        Self {
            sample_rate_hz: 50.0,
            window_ms: 500,
            sensitivity: 1.0,
            expose_threshold: 135,
            decay_per_sec: 0.34,
            gyro_damp_start_rad_s: 0.85,
            impact_override_m_s2: 3.4,
        }
    }
}

/// Optional pre-match calibration derived from 3s standing still + 3s normal walking.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CalibrationProfile {
    pub idle_rms: f64,
    pub walk_rms: f64,
    pub deadzone: f64,
    pub scale: f64,
}

impl Default for CalibrationProfile {
    fn default() -> Self {
        Self {
            idle_rms: 0.12,
            walk_rms: 1.4,
            deadzone: 0.22,
            scale: 0.34,
        }
    }
}

impl CalibrationProfile {
    /// Computes an adaptive profile from 3s idle and 3s normal-walk linear acceleration samples.
    pub fn from_samples(idle_samples: &[Vec3], walk_samples: &[Vec3]) -> Self {
        let idle_rms = rms_of_vecs(idle_samples).clamp(0.03, 0.8);
        let walk_rms = rms_of_vecs(walk_samples).max(idle_rms + 0.4);
        let deadzone = idle_rms * 1.8;
        // Map normal walking RMS to ~0.42 normalized noise (below sprint/run exposure threshold ~0.53)
        let dynamic_span = (walk_rms - deadzone).max(0.35);
        let scale = 0.42 / dynamic_span;
        Self {
            idle_rms,
            walk_rms,
            deadzone,
            scale: scale.clamp(0.12, 1.25),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct NoiseSnapshot {
    pub rms_m_s2: f64,
    pub raw_level: f64,
    pub quantized: u8,
    pub is_exposed: bool,
    pub is_damped_rotation: bool,
}

/// Stateful IMU stealth noise scorer.
#[derive(Debug, Clone)]
pub struct MotionNoiseMeter {
    config: NoiseConfig,
    calibration: CalibrationProfile,
    window: VecDeque<f64>,
    window_cap: usize,
    gravity: Vec3,
    gravity_initialized: bool,
    bucket: f64,
    last_ts_ms: Option<u64>,
}

impl MotionNoiseMeter {
    pub fn new(config: NoiseConfig) -> Self {
        let window_cap = ((config.sample_rate_hz * config.window_ms as f64) / 1000.0)
            .round()
            .clamp(5.0, 200.0) as usize;
        Self {
            config,
            calibration: CalibrationProfile::default(),
            window: VecDeque::with_capacity(window_cap),
            window_cap,
            gravity: Vec3::default(),
            gravity_initialized: false,
            bucket: 0.0,
            last_ts_ms: None,
        }
    }

    pub fn with_defaults() -> Self {
        Self::new(NoiseConfig::default())
    }

    pub fn set_calibration(&mut self, profile: CalibrationProfile) {
        self.calibration = profile;
    }

    pub fn calibration(&self) -> CalibrationProfile {
        self.calibration
    }

    pub fn set_sensitivity(&mut self, sensitivity: f64) {
        self.config.sensitivity = sensitivity.clamp(0.3, 2.5);
    }

    pub fn expose_threshold(&self) -> u8 {
        self.config.expose_threshold
    }

    pub fn reset(&mut self) {
        self.window.clear();
        self.bucket = 0.0;
        self.last_ts_ms = None;
        self.gravity = Vec3::default();
        self.gravity_initialized = false;
    }

    /// Feeds a gravity-free linear acceleration sample (`TYPE_LINEAR_ACCELERATION`)
    /// plus an optional gyroscope reading (rad/s) for rotation damping.
    pub fn push_linear_accel(
        &mut self,
        linear_accel: Vec3,
        gyro_rad_s: Option<Vec3>,
        ts_ms: u64,
    ) -> NoiseSnapshot {
        let dt_s = match self.last_ts_ms {
            Some(prev) => (ts_ms.saturating_sub(prev) as f64 / 1000.0).clamp(0.001, 1.0),
            None => 1.0 / self.config.sample_rate_hz.max(1.0),
        };
        self.last_ts_ms = Some(ts_ms);

        let mut mag = linear_accel.magnitude();
        let gyro_mag = gyro_rad_s.map(Vec3::magnitude).unwrap_or(0.0);

        // Damp gentle wrist rotation when holding the phone to peek at the radar.
        let is_damped_rotation =
            gyro_mag >= self.config.gyro_damp_start_rad_s && mag < self.config.impact_override_m_s2;
        if is_damped_rotation {
            let excess_rot = (gyro_mag - self.config.gyro_damp_start_rad_s).clamp(0.0, 4.0);
            let damp = 1.0 / (1.0 + excess_rot * 1.4);
            mag *= damp;
        }

        if self.window.len() == self.window_cap {
            self.window.pop_front();
        }
        self.window.push_back(mag * mag);

        let mean_sq = self.window.iter().sum::<f64>() / self.window.len().max(1) as f64;
        let rms = mean_sq.sqrt();

        // Normalize via calibration profile + sensitivity knob
        let active = (rms - self.calibration.deadzone).max(0.0);
        let instant = (active * self.calibration.scale * self.config.sensitivity).clamp(0.0, 1.0);

        // Leaky bucket: rapid attack for sudden footsteps/sprints, smooth 2–4 s decay
        let decayed = (self.bucket - self.config.decay_per_sec * dt_s).max(0.0);
        if instant > decayed {
            let attack = 0.72;
            self.bucket = decayed + (instant - decayed) * attack;
        } else {
            self.bucket = decayed;
        }
        self.bucket = self.bucket.clamp(0.0, 1.0);

        let quantized = (self.bucket * 255.0).round().clamp(0.0, 255.0) as u8;
        NoiseSnapshot {
            rms_m_s2: rms,
            raw_level: self.bucket,
            quantized,
            is_exposed: quantized >= self.config.expose_threshold,
            is_damped_rotation,
        }
    }

    /// Fallback for devices lacking `TYPE_LINEAR_ACCELERATION`: applies a first-order
    /// low-pass gravity estimate and feeds the high-pass residual into `push_linear_accel`.
    pub fn push_raw_accel(
        &mut self,
        raw_accel: Vec3,
        gyro_rad_s: Option<Vec3>,
        ts_ms: u64,
    ) -> NoiseSnapshot {
        let alpha = 0.86;
        if !self.gravity_initialized {
            self.gravity = raw_accel;
            self.gravity_initialized = true;
        } else {
            self.gravity.x = alpha * self.gravity.x + (1.0 - alpha) * raw_accel.x;
            self.gravity.y = alpha * self.gravity.y + (1.0 - alpha) * raw_accel.y;
            self.gravity.z = alpha * self.gravity.z + (1.0 - alpha) * raw_accel.z;
        }
        let linear = Vec3::new(
            raw_accel.x - self.gravity.x,
            raw_accel.y - self.gravity.y,
            raw_accel.z - self.gravity.z,
        );
        self.push_linear_accel(linear, gyro_rad_s, ts_ms)
    }

    pub fn current_quantized(&self) -> u8 {
        (self.bucket * 255.0).round().clamp(0.0, 255.0) as u8
    }
}

fn rms_of_vecs(samples: &[Vec3]) -> f64 {
    if samples.is_empty() {
        return 0.0;
    }
    let sum_sq: f64 = samples
        .iter()
        .map(|v| v.x * v.x + v.y * v.y + v.z * v.z)
        .sum();
    (sum_sq / samples.len() as f64).sqrt()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn standing_still_stays_stealthy() {
        let mut meter = MotionNoiseMeter::with_defaults();
        let mut last = None;
        for i in 0..100 {
            let jitter = ((i % 5) as f64 - 2.0) * 0.03;
            last = Some(meter.push_linear_accel(Vec3::new(jitter, -jitter * 0.5, 0.04), None, i * 20));
        }
        let snap = last.unwrap();
        assert!(snap.quantized < 10, "expected near-zero noise while still, got {}", snap.quantized);
        assert!(!snap.is_exposed);
    }

    #[test]
    fn wrist_rotation_is_damped_below_exposure() {
        let mut meter = MotionNoiseMeter::with_defaults();
        let mut max_noise = 0;
        for i in 0..75 {
            // Player glances at phone screen: moderate wrist accel + strong gyro rotation
            let a = Vec3::new(0.8 * ((i as f64 * 0.3).sin()), 0.5, 0.4);
            let g = Vec3::new(0.0, 2.2, 0.4);
            let snap = meter.push_linear_accel(a, Some(g), i * 20);
            assert!(snap.is_damped_rotation);
            max_noise = max_noise.max(snap.quantized);
        }
        assert!(
            max_noise < meter.expose_threshold(),
            "rotation should not expose player: max_noise={max_noise}"
        );
    }

    #[test]
    fn sprint_spikes_and_decays_over_2_to_4_seconds() {
        let mut meter = MotionNoiseMeter::with_defaults();
        let mut peak = 0;
        let mut t = 0u64;

        // 1.5s sprint burst
        for i in 0..75 {
            t = i * 20;
            let impact = if i % 6 == 0 { 6.5 } else { 2.8 };
            let snap = meter.push_linear_accel(Vec3::new(0.8, impact, 1.2), Some(Vec3::new(0.4, 0.2, 0.2)), t);
            peak = peak.max(snap.quantized);
        }
        assert!(peak >= meter.expose_threshold(), "sprint must expose player (peak={peak})");

        // Stop completely and wait 3.5 seconds
        let mut after_decay = peak;
        for i in 1..=175 {
            t += 20;
            let snap = meter.push_linear_accel(Vec3::new(0.02, 0.01, 0.01), None, t);
            if i == 175 {
                after_decay = snap.quantized;
            }
        }
        assert!(
            after_decay < 30,
            "expected leaky bucket to decay after 3.5s silence, got {after_decay}"
        );
    }

    #[test]
    fn calibration_adapts_to_soft_and_loud_pockets() {
        let idle: Vec<Vec3> = (0..50).map(|_| Vec3::new(0.08, 0.05, 0.05)).collect();
        let walk: Vec<Vec3> = (0..50)
            .map(|i| Vec3::new(0.5, (i as f64 * 0.4).sin().abs() * 3.0 + 1.0, 0.5))
            .collect();
        let profile = CalibrationProfile::from_samples(&idle, &walk);
        assert!(profile.walk_rms > profile.idle_rms);
        assert!(profile.deadzone > profile.idle_rms);
        assert!(profile.scale > 0.0);
    }
}
