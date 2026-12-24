# AGENTS.md — EchoArena Handoff Guide

## Purpose
This file gives any coding agent in a fresh conversation immediate context so you can start building **EchoArena** without re-explaining the concept.

## Key Decisions (Already Locked)
- **Concept:** 100% offline multi-phone sonar & stealth hide-and-seek game (no internet, no backend, no cameras).
- **Primary Platform:** Android first (`Kotlin` + `Jetpack Compose` + `ForegroundService`), cross-platform core in **`Rust`** via **`UniFFI`** (ready for future iOS Swift shell).
- **UI Philosophy:** Ultra-lightweight, true-black OLED radar UI (`#000000`), minimal glow in dark rooms, battery-conscious refresh rate.
- **Discovery & Transport:** Connectionless BLE Advertising + Scanning with a compact ~16–20 byte Manufacturer/Service Data payload. Do **not** build fragile multi-peer GATT mesh connections for core telemetry.
- **Distance Honesty:** Always map Kalman-smoothed RSSI to qualitative **distance bands** (`Immediate / Close / Mid / Far`) — BLE RSSI alone is not centimeter-accurate.
- **Target Hardware Notes:** Should run smoothly on mid-range Android 10+ devices. Developer also tests on Poco X7 Pro (Dimensity 8400-Ultra, OLED 120Hz, HyperOS) — include battery-optimization/background-BLE awareness for OEM skins.

## Non-Goals (For MVP)
- No cloud accounts, login, ads, analytics, or online matchmaking.
- No camera or GPS tracking.
- No mandatory ultrasonic ranging (keep `chirp_dsp.rs` strictly optional after BLE MVP works).

## Recommended First Task in a New Chat
Start **Phase 0** in [`docs/ROADMAP.md`](docs/ROADMAP.md):
1. Create `core/` Rust crate (`echoarena-core`) with `rssi_kalman.rs`, `motion_noise.rs`, `protocol.rs`, and unit tests.
2. Verify `cargo test` passes with synthetic noisy RSSI and footstep IMU traces.
3. Then scaffold `android/` with `BleArenaService` + minimal Compose OLED radar view.

## Full Docs
- [`README.md`](README.md)
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)
- [`docs/GAME_MODES.md`](docs/GAME_MODES.md)
- [`docs/ROADMAP.md`](docs/ROADMAP.md)
