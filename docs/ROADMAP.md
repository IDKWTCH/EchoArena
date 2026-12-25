# EchoArena Roadmap

## Phase 0 — Workspace & Core Crate Scaffold
- [x] Initialize Rust crate `core/` (`echoarena-core`) with unit tests.
- [x] Implement `rssi_kalman.rs` (median pre-filter + 1D Kalman + path-loss bands).
- [x] Implement `motion_noise.rs` (sliding RMS + leaky-bucket noise score + calibration).
- [x] Implement `protocol.rs` (encode/decode compact BLE payload + truncated room HMAC).
- [x] Add UniFFI UDL blueprint (`core/echoarena.udl`), C-ABI shim (`core/src/ffi.rs`), and Android Gradle project (`android/`).

## Phase 1 — 2-Phone Hardware MVP (Proves the Core Magic!)
- [x] Create Android `BleArenaService` (`ForegroundService` for simultaneous advertise + scan, with single-phone simulation toggle).
- [x] Wire live IMU `50 Hz` sampling into `MotionNoiseMeter`.
- [x] Implement true-black OLED screen showing raw vs. Kalman-filtered RSSI + distance band + noise meter.
- [x] Add `VibrationEffect` dual-beat ("lub-dub") heartbeat tied to distance band.
- [ ] Field-test on 2 physical Android phones across rooms, hallway, and pocket occlusion.

## Phase 2 — Radar UI & Active Sonar Ping
- [x] Complete `game_fsm.rs` (Lobby → Head Start → Hunt → Tag → Results).
- [x] Host room creation via 4-digit PIN & offline QR code (`echoarena://room?...` deep link + ZXing bitmap, zero camera permission).
- [x] Add active **Sonar Ping** button with sweep animation, cooldown, and audible submarine ping SFX.
- [x] Add **Lock & Tag** proximity confirmation mechanic.
- [x] Add OEM battery-optimization guidance screen (important for HyperOS/MIUI/OneUI).
- [x] Add pre-match 3s still / 3s walk IMU auto-calibration flow and customizable arena knobs.

## Phase 3 — Multiplayer Scale & Acoustic Chirp
- [ ] Stress-test 4–10 simultaneous advertising phones for packet drop & collision rate.
- [ ] Add optional `chirp_dsp.rs` near-ultrasonic verification burst for line-of-sight Tag confirmation.
- [ ] Implement **Blackout Survival** & **Ghost Beacon** modes.
- [ ] Optimize refresh rate & wake-lock handling; verify `< 10%` battery per 30-minute match.

## Phase 4 — Cross-Platform iOS Port
- [ ] Wrap `echoarena-core` via `UniFFI` Swift bindings.
- [ ] Build `CoreBluetooth` + `CoreHaptics` + dimmed-OLED SwiftUI shell.
- [ ] Cross-test Android ↔ iOS interoperability.
