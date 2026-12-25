//! BLE RSSI smoothing and qualitative distance band estimation.
//!
//! Pipeline per peer:
//! 1. Sliding median pre-filter (window = 5) to reject isolated multipath spikes.
//! 2. 1D constant-velocity Kalman filter maintaining state `[rssi_est, velocity]`.
//! 3. Log-distance path-loss model normalized by sender's `tx_power_cal`.
//! 4. Honest qualitative distance bands (`Immediate`, `Close`, `Mid`, `Far`).

use std::collections::{HashMap, VecDeque};

pub const MEDIAN_WINDOW: usize = 5;

/// Environmental path-loss exponent preset (`n`).
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum EnvironmentPreset {
    OpenPark,
    Indoor,
    TightRooms,
    Custom(f64),
}

impl EnvironmentPreset {
    pub fn exponent(self) -> f64 {
        match self {
            EnvironmentPreset::OpenPark => 2.0,
            EnvironmentPreset::Indoor => 2.85,
            EnvironmentPreset::TightRooms => 3.2,
            EnvironmentPreset::Custom(n) => n.clamp(1.6, 4.5),
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            EnvironmentPreset::OpenPark => "Open Park",
            EnvironmentPreset::Indoor => "Indoor Rooms",
            EnvironmentPreset::TightRooms => "Tight Walls",
            EnvironmentPreset::Custom(_) => "Custom",
        }
    }
}

/// Honest qualitative distance bands derived from smoothed RSSI.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum DistanceBand {
    Immediate, // < 1.5 m (Tag range)
    Close,     // 1.5 - 4.0 m
    Mid,       // 4.0 - 9.0 m
    Far,       // > 9.0 m
}

impl DistanceBand {
    pub fn from_meters(meters: f64) -> Self {
        if meters < 1.5 {
            DistanceBand::Immediate
        } else if meters < 4.0 {
            DistanceBand::Close
        } else if meters < 9.0 {
            DistanceBand::Mid
        } else {
            DistanceBand::Far
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            DistanceBand::Immediate => "IMMEDIATE",
            DistanceBand::Close => "CLOSE",
            DistanceBand::Mid => "MID",
            DistanceBand::Far => "FAR",
        }
    }

    pub fn range_hint(self) -> &'static str {
        match self {
            DistanceBand::Immediate => "< 1.5m",
            DistanceBand::Close => "1.5–4m",
            DistanceBand::Mid => "4–9m",
            DistanceBand::Far => "> 9m",
        }
    }

    pub fn as_u8(self) -> u8 {
        match self {
            DistanceBand::Immediate => 0,
            DistanceBand::Close => 1,
            DistanceBand::Mid => 2,
            DistanceBand::Far => 3,
        }
    }
}

/// Approximate motion trend based on smoothed RSSI velocity (dBm/sec).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProximityTrend {
    Approaching,
    Stable,
    Receding,
}

impl ProximityTrend {
    pub fn label(self) -> &'static str {
        match self {
            ProximityTrend::Approaching => "CLOSER",
            ProximityTrend::Stable => "STEADY",
            ProximityTrend::Receding => "AWAY",
        }
    }
}

/// Output snapshot for a single tracked peer.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PeerEstimate {
    pub player_id: u8,
    pub raw_rssi: f64,
    pub median_rssi: f64,
    pub kalman_rssi: f64,
    pub rssi_velocity: f64,
    pub estimated_meters: f64,
    pub band: DistanceBand,
    pub trend: ProximityTrend,
    pub sample_count: u64,
    pub last_seen_ms: u64,
}

/// Configuration for the median + 1D Kalman pipeline.
#[derive(Debug, Clone, Copy)]
pub struct KalmanConfig {
    /// Measurement noise variance (dBm^2). BLE RSSI typically swings ±6–12 dBm.
    pub measurement_var: f64,
    /// Acceleration process noise spectral density.
    pub process_accel_var: f64,
    /// Threshold in dBm/s before reporting approaching/receding.
    pub trend_velocity_threshold: f64,
    /// Clamp max velocity magnitude (dBm/s) to avoid runaway extrapolation.
    pub max_velocity: f64,
}

impl Default for KalmanConfig {
    fn default() -> Self {
        Self {
            measurement_var: 25.0,
            process_accel_var: 3.5,
            trend_velocity_threshold: 0.75,
            max_velocity: 12.0,
        }
    }
}

/// Per-peer sliding median + 2-state 1D Kalman filter `[rssi_est, rssi_vel]`.
#[derive(Debug, Clone)]
pub struct RssiKalmanFilter {
    window: VecDeque<f64>,
    config: KalmanConfig,
    initialized: bool,
    x_rssi: f64,
    x_vel: f64,
    // 2x2 covariance matrix P = [[p00, p01], [p10, p11]]
    p00: f64,
    p01: f64,
    p10: f64,
    p11: f64,
    last_ts_ms: u64,
    sample_count: u64,
}

impl RssiKalmanFilter {
    pub fn new(config: KalmanConfig) -> Self {
        Self {
            window: VecDeque::with_capacity(MEDIAN_WINDOW),
            config,
            initialized: false,
            x_rssi: -70.0,
            x_vel: 0.0,
            p00: 16.0,
            p01: 0.0,
            p10: 0.0,
            p11: 4.0,
            last_ts_ms: 0,
            sample_count: 0,
        }
    }

    pub fn with_defaults() -> Self {
        Self::new(KalmanConfig::default())
    }

    pub fn update(
        &mut self,
        player_id: u8,
        raw_rssi: f64,
        tx_power_1m: f64,
        env: EnvironmentPreset,
        ts_ms: u64,
    ) -> PeerEstimate {
        let clamped_raw = raw_rssi.clamp(-115.0, -15.0);

        if self.window.len() == MEDIAN_WINDOW {
            self.window.pop_front();
        }
        self.window.push_back(clamped_raw);
        let median_rssi = compute_median(&self.window);
        self.sample_count += 1;

        if !self.initialized {
            self.initialized = true;
            self.x_rssi = median_rssi;
            self.x_vel = 0.0;
            self.last_ts_ms = ts_ms;
        } else {
            let dt = (ts_ms.saturating_sub(self.last_ts_ms) as f64 / 1000.0).clamp(0.05, 5.0);
            self.last_ts_ms = ts_ms;

            // Predict step: x = F x
            let pred_rssi = self.x_rssi + self.x_vel * dt;
            let pred_vel = self.x_vel * 0.92; // gentle velocity damping during gaps

            // Process noise Q for constant-velocity model
            let dt2 = dt * dt;
            let dt3 = dt2 * dt;
            let dt4 = dt3 * dt;
            let q = self.config.process_accel_var;
            let q00 = 0.25 * dt4 * q;
            let q01 = 0.5 * dt3 * q;
            let q11 = dt2 * q;

            // P = F P F^T + Q
            let p00 = self.p00 + dt * (self.p10 + self.p01) + dt2 * self.p11 + q00;
            let p01 = self.p01 + dt * self.p11 + q01;
            let p10 = self.p10 + dt * self.p11 + q01;
            let p11 = self.p11 + q11;

            // Update step using median-filtered observation z
            let innovation = median_rssi - pred_rssi;
            let s = (p00 + self.config.measurement_var).max(1e-6);
            let k0 = p00 / s;
            let k1 = p10 / s;

            self.x_rssi = (pred_rssi + k0 * innovation).clamp(-115.0, -15.0);
            self.x_vel =
                (pred_vel + k1 * innovation).clamp(-self.config.max_velocity, self.config.max_velocity);

            // Joseph-safe covariance update: P = (I - K H) P
            self.p00 = ((1.0 - k0) * p00).max(0.05);
            self.p01 = (1.0 - k0) * p01;
            self.p10 = p10 - k1 * p00;
            self.p11 = (p11 - k1 * p01).max(0.01);
        }

        let estimated_meters = rssi_to_distance(self.x_rssi, tx_power_1m, env);
        let band = DistanceBand::from_meters(estimated_meters);
        let trend = if self.x_vel >= self.config.trend_velocity_threshold {
            ProximityTrend::Approaching
        } else if self.x_vel <= -self.config.trend_velocity_threshold {
            ProximityTrend::Receding
        } else {
            ProximityTrend::Stable
        };

        PeerEstimate {
            player_id,
            raw_rssi: clamped_raw,
            median_rssi,
            kalman_rssi: self.x_rssi,
            rssi_velocity: self.x_vel,
            estimated_meters,
            band,
            trend,
            sample_count: self.sample_count,
            last_seen_ms: ts_ms,
        }
    }
}

/// Log-distance path-loss model: `d = 10 ^ ((tx_power_1m - rssi_est) / (10 * n))`.
pub fn rssi_to_distance(rssi_est: f64, tx_power_1m: f64, env: EnvironmentPreset) -> f64 {
    let n = env.exponent();
    let exponent = (tx_power_1m - rssi_est) / (10.0 * n);
    10_f64.powf(exponent).clamp(0.15, 120.0)
}

/// Inverse helper for simulation/tests: expected RSSI at a true distance.
pub fn distance_to_rssi(distance_m: f64, tx_power_1m: f64, env: EnvironmentPreset) -> f64 {
    let d = distance_m.max(0.15);
    tx_power_1m - 10.0 * env.exponent() * d.log10()
}

fn compute_median(values: &VecDeque<f64>) -> f64 {
    let mut buf = [0.0_f64; MEDIAN_WINDOW];
    let len = values.len();
    for (i, &v) in values.iter().enumerate() {
        buf[i] = v;
    }
    let slice = &mut buf[..len];
    slice.sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));
    if len == 0 {
        -70.0
    } else if len % 2 == 1 {
        slice[len / 2]
    } else {
        0.5 * (slice[len / 2 - 1] + slice[len / 2])
    }
}

/// Tracks smoothed RSSI estimates across all peers in the room.
#[derive(Debug, Default)]
pub struct PeerRssiTracker {
    filters: HashMap<u8, RssiKalmanFilter>,
    estimates: HashMap<u8, PeerEstimate>,
    env: EnvironmentPreset,
    config: KalmanConfig,
}

impl Default for EnvironmentPreset {
    fn default() -> Self {
        EnvironmentPreset::Indoor
    }
}

impl PeerRssiTracker {
    pub fn new(env: EnvironmentPreset) -> Self {
        Self {
            filters: HashMap::new(),
            estimates: HashMap::new(),
            env,
            config: KalmanConfig::default(),
        }
    }

    pub fn set_environment(&mut self, env: EnvironmentPreset) {
        self.env = env;
    }

    pub fn environment(&self) -> EnvironmentPreset {
        self.env
    }

    pub fn ingest(
        &mut self,
        player_id: u8,
        raw_rssi: f64,
        tx_power_1m: f64,
        ts_ms: u64,
    ) -> PeerEstimate {
        let cfg = self.config;
        let filter = self
            .filters
            .entry(player_id)
            .or_insert_with(|| RssiKalmanFilter::new(cfg));
        let est = filter.update(player_id, raw_rssi, tx_power_1m, self.env, ts_ms);
        self.estimates.insert(player_id, est);
        est
    }

    pub fn get(&self, player_id: u8) -> Option<&PeerEstimate> {
        self.estimates.get(&player_id)
    }

    pub fn all_estimates(&self) -> Vec<PeerEstimate> {
        let mut out: Vec<PeerEstimate> = self.estimates.values().copied().collect();
        out.sort_by(|a, b| a.player_id.cmp(&b.player_id));
        out
    }

    pub fn closest_peer(&self, allowed_ids: Option<&[u8]>) -> Option<PeerEstimate> {
        self.estimates
            .values()
            .filter(|e| match allowed_ids {
                Some(ids) => ids.contains(&e.player_id),
                None => true,
            })
            .min_by(|a, b| {
                a.estimated_meters
                    .partial_cmp(&b.estimated_meters)
                    .unwrap_or(std::cmp::Ordering::Equal)
            })
            .copied()
    }

    pub fn prune_stale(&mut self, now_ms: u64, max_age_ms: u64) {
        self.estimates
            .retain(|_, e| now_ms.saturating_sub(e.last_seen_ms) <= max_age_ms);
        self.filters
            .retain(|id, _| self.estimates.contains_key(id));
    }

    pub fn reset(&mut self) {
        self.filters.clear();
        self.estimates.clear();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn synthetic_noise(idx: usize) -> f64 {
        // Deterministic pseudo-random multipath jitter in [-9, +9] dBm
        let x = ((idx as u64).wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407))
            >> 33;
        ((x % 1900) as f64 / 100.0) - 9.5
    }

    #[test]
    fn median_and_kalman_reject_multipath_spike_and_lower_error() {
        let env = EnvironmentPreset::Indoor;
        let tx = -59.0;
        let true_dist = 3.2;
        let true_rssi = distance_to_rssi(true_dist, tx, env);

        let mut filter = RssiKalmanFilter::with_defaults();
        let mut raw_sq_err = 0.0;
        let mut kalman_sq_err = 0.0;
        let count = 60;

        for i in 0..count {
            let mut raw = true_rssi + synthetic_noise(i);
            if i == 20 || i == 42 {
                raw -= 28.0; // sudden body-occlusion drop spike
            }
            let est = filter.update(1, raw, tx, env, (i as u64) * 200);
            if i >= 5 {
                raw_sq_err += (raw - true_rssi).powi(2);
                kalman_sq_err += (est.kalman_rssi - true_rssi).powi(2);
            }
        }

        let raw_rmse = (raw_sq_err / (count - 5) as f64).sqrt();
        let kalman_rmse = (kalman_sq_err / (count - 5) as f64).sqrt();
        assert!(
            kalman_rmse < raw_rmse * 0.45,
            "expected Kalman RMSE ({kalman_rmse:.2}) < 45% of raw RMSE ({raw_rmse:.2})"
        );
    }

    #[test]
    fn approaching_trace_reports_approaching_trend_and_band_transitions() {
        let env = EnvironmentPreset::OpenPark;
        let tx = -59.0;
        let mut tracker = PeerRssiTracker::new(env);
        let mut last = None;

        // Walk from 12m toward 1.0m over 22 seconds and stay close for 1.5s so median window settles
        for step in 0..=48 {
            let t_ms = step * 500;
            let dist = (12.0 - (step as f64) * 0.25).max(0.95);
            let rssi = distance_to_rssi(dist, tx, env) + synthetic_noise(step as usize) * 0.2;
            last = Some(tracker.ingest(2, rssi, tx, t_ms));
        }

        let final_est = last.unwrap();
        assert_eq!(final_est.band, DistanceBand::Immediate);
        assert_eq!(final_est.trend, ProximityTrend::Approaching);
        assert!(final_est.estimated_meters < 1.5);
    }

    #[test]
    fn distance_bands_match_architecture_spec() {
        assert_eq!(DistanceBand::from_meters(0.8), DistanceBand::Immediate);
        assert_eq!(DistanceBand::from_meters(1.49), DistanceBand::Immediate);
        assert_eq!(DistanceBand::from_meters(1.5), DistanceBand::Close);
        assert_eq!(DistanceBand::from_meters(3.9), DistanceBand::Close);
        assert_eq!(DistanceBand::from_meters(4.0), DistanceBand::Mid);
        assert_eq!(DistanceBand::from_meters(8.9), DistanceBand::Mid);
        assert_eq!(DistanceBand::from_meters(9.1), DistanceBand::Far);
    }

    #[test]
    fn prune_stale_removes_silent_peers() {
        let mut tracker = PeerRssiTracker::new(EnvironmentPreset::Indoor);
        tracker.ingest(1, -65.0, -59.0, 1_000);
        tracker.ingest(2, -72.0, -59.0, 6_000);
        tracker.prune_stale(8_000, 3_000);
        assert!(tracker.get(1).is_none());
        assert!(tracker.get(2).is_some());
    }
}
