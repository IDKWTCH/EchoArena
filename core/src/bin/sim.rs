//! Minimal CLI simulation runner proving the EchoArena Rust core end-to-end.

use echoarena_core::engine::EchoArenaEngine;
use echoarena_core::game_fsm::{ArenaKnobs, GameMode, PlayerRole};
use echoarena_core::motion_noise::Vec3;
use echoarena_core::rssi_kalman::{distance_to_rssi, EnvironmentPreset};

fn jitter(step: u64) -> f64 {
    let x = (step.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407)) >> 33;
    ((x % 1400) as f64 / 100.0) - 7.0
}

fn main() {
    println!("EchoArena Core Simulation (PIN 4829 | Indoor n=2.85)");
    println!("-----------------------------------------------------");

    let mut knobs = ArenaKnobs::default();
    knobs.mode = GameMode::SubmarineStealth;
    knobs.head_start_ms = 0; // jump straight to hunt for quick trace
    knobs.environment = EnvironmentPreset::Indoor;

    let mut hunter = EchoArenaEngine::new("4829", 0, PlayerRole::Hunter, knobs.clone()).unwrap();
    let mut hider = EchoArenaEngine::new("4829", 1, PlayerRole::Hider, knobs).unwrap();
    hunter.fsm.start_match(0);
    hider.fsm.start_match(0);

    let mut raw_sq = 0.0;
    let mut kalman_sq = 0.0;
    let mut count = 0usize;

    for step in 0..=40u64 {
        let t_ms = step * 500;
        let true_dist = (10.5 - step as f64 * 0.24).max(0.9);
        let true_rssi = distance_to_rssi(true_dist, -59.0, EnvironmentPreset::Indoor);
        let mut raw_rssi = true_rssi + jitter(step);
        if step == 14 || step == 27 {
            raw_rssi -= 24.0; // multipath occlusion drop
        }

        // Hider sprints between steps 10..16, then freezes stealthily (feed IMU at 50 Hz)
        let mut noise = hider.push_imu_sample(Vec3::new(0.05, 0.04, 0.03), None, t_ms).0;
        for sub in 1..=25u64 {
            let imu_t = t_ms + sub * 20;
            let accel = if (10..=16).contains(&step) {
                let foot = if sub % 6 == 0 { 6.2 } else { 2.6 };
                Vec3::new(0.9, foot, 1.1)
            } else {
                Vec3::new(0.05, 0.04, 0.03)
            };
            noise = hider.push_imu_sample(accel, None, imu_t).0;
        }
        let frame = hider.build_broadcast_frame(t_ms + 500).unwrap();

        if step == 8 {
            hunter.trigger_ping(t_ms + 500);
            println!("[t={:>4.1}s] >>> SONAR PING TRIGGERED", (t_ms + 500) as f64 / 1000.0);
        }

        if let Some((est, _)) = hunter.ingest_ble_frame(&frame, raw_rssi, t_ms + 500).unwrap() {
            if step >= 4 {
                raw_sq += (raw_rssi - true_rssi).powi(2);
                kalman_sq += (est.kalman_rssi - true_rssi).powi(2);
                count += 1;
            }
            if step % 5 == 0 || step == 14 || step == 40 {
                let snap = hunter.snapshot(t_ms + 500);
                let hex: String = frame.iter().map(|b| format!("{b:02X}")).collect();
                println!(
                    "[t={:>4.1}s] true={:>4.1}m | raw={:>6.1} | kal={:>6.1} dBm | {:<9} {:<8} | noise={:>3} | {:>3} BPM | BLE {}",
                    t_ms as f64 / 1000.0,
                    true_dist,
                    raw_rssi,
                    est.kalman_rssi,
                    est.band.label(),
                    est.trend.label(),
                    noise.quantized,
                    snap.heartbeat.bpm,
                    hex
                );
            }
        }
    }

    let raw_rmse = (raw_sq / count as f64).sqrt();
    let kal_rmse = (kalman_sq / count as f64).sqrt();
    println!("-----------------------------------------------------");
    println!(
        "RSSI RMSE: raw = {:.2} dBm -> Kalman = {:.2} dBm ({:.0}% reduction)",
        raw_rmse,
        kal_rmse,
        (1.0 - kal_rmse / raw_rmse) * 100.0
    );
}
