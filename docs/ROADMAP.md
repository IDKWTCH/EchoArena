# EchoArena Roadmap

## Phase 0 — Workspace & Core Crate Scaffold
- [ ] Initialize Rust crate `core/` (`echoarena-core`) with unit tests.
- [ ] Implement `rssi_kalman.rs` (median pre-filter + 1D Kalman + path-loss bands).
- [ ] Implement `motion_noise.rs` (sliding RMS + leaky-bucket noise score + calibration).
- [ ] Implement `protocol.rs` (encode/decode compact BLE payload + truncated room HMAC).
- [ ] Set up `UniFFI` bindings and Android Gradle project skeleton (`android/`).

## Phase 1 — 2-Phone Hardware MVP (Proves the Core Magic!)
- [ ] Create Android `BleArenaService` (`ForegroundService` for simultaneous advertise + scan).
- [ ] Wire live IMU `50 Hz` sampling into Rust `motion_noise`.
- [ ] Implement true-black OLED screen showing raw vs. Kalman-filtered RSSI + distance band + noise meter.
- [ ] Add `VibrationEffect` dual-beat ("lub-dub") heartbeat tied to distance band.
- [ ] Field-test on 2 physical Android phones across rooms, hallway, and pocket occlusion.

## Phase 2 — Radar UI & Active Sonar Ping
- [ ] Complete `game_fsm.rs` (Lobby → Head Start → Hunt → Tag → Results).
- [ ] Host room creation via 4-digit PIN & QR code.
- [ ] Add active **Sonar Ping** button with sweep animation, cooldown, and audible submarine ping SFX.
- [ ] Add **Lock & Tag** proximity confirmation mechanic.
- [ ] Add OEM battery-optimization guidance screen (important for HyperOS/MIUI/OneUI).

## Phase 3 — Multiplayer Scale & Acoustic Chirp
- [ ] Stress-test 4–10 simultaneous advertising phones for packet drop & collision rate.
- [ ] Add optional `chirp_dsp.rs` near-ultrasonic verification burst for line-of-sight Tag confirmation.
- [ ] Implement **Blackout Survival** & **Ghost Beacon** modes.
- [ ] Optimize refresh rate & wake-lock handling; verify `< 10%` battery per 30-minute match.

## Phase 4 — Cross-Platform iOS Port
- [ ] Wrap `echoarena-core` via `UniFFI` Swift bindings.
- [ ] Build `CoreBluetooth` + `CoreHaptics` + dimmed-OLED SwiftUI shell.
- [ ] Cross-test Android ↔ iOS interoperability.
