# EchoArena

> Offline multi-phone submarine sonar & stealth hide-and-seek game — zero internet, zero servers, zero cameras.

## خلاصه پروژه (فارسی)

**EchoArena** یک بازی قایم‌موشک و تعقیب‌وگریزِ **کاملاً آفلاین** در دنیای واقعی (خونه، پارک شب، کمپ یا محیط تاریک) است که گوشی هر بازیکن را به یک **رادار و سونار زیردریایی** تبدیل می‌کند:

- اگر تند راه بروی یا بدوی، شتاب‌سنج گوشی «امضای نویز حرکتی» تو را بالا می‌برد و روی رادار بقیه لو می‌روی.
- با زدن دکمه‌ی **Ping**، یک موج راداری (از طریق `BLE` + پالس صوتی کوتاه) پخش می‌شود تا فاصله‌ی نزدیک‌ترین بازیکن با **ویبره‌ی ضربان قلب** (هر چه نزدیک‌تر، تندتر!) مشخص شود.
- بدون نیاز به اینترنت، روتر، دوربین یا سرور مرکزی — مناسب دورهمی‌های ۳ تا ۱۰ نفره.

---

## Core Pillars

- **100% Offline & Local** — Runs solely over Bluetooth Low Energy (`BLE`) + optional short near-ultrasonic/audible acoustic chirps.
- **Physics-Driven Stealth** — Real IMU motion variance becomes your acoustic footprint ("noise signature"). Ninja-walk to stay invisible.
- **Haptic Heartbeat Proximity** — Play completely eyes-free in the dark with your phone in your pocket or palm.
- **OLED-First Minimal UI** — Pitch-black (`#000000`) radar HUD for maximum stealth (minimal screen glow in dark rooms) and battery savings.

## Chosen Tech Stack

| Layer | Technology | Why |
|---|---|---|
| **Core Engine** | **Rust** (shared via `UniFFI`) | Deterministic Kalman filter for noisy BLE `RSSI`, IMU noise scoring, acoustic chirp matched filter, and authoritative game state machine with zero GC pauses. |
| **Android (Primary)** | **Kotlin** + **Jetpack Compose** + **Foreground Service** | Reliable background `BLE` advertising/scanning with screen off, low-latency audio (`Oboe`/AudioTrack), and custom `VibrationEffect` waveform haptics. |
| **iOS (Planned)** | **Swift** + **SwiftUI** + **CoreBluetooth** / **CoreHaptics** | Reuses the exact same Rust core via `UniFFI`. |

## Architecture Overview

```mermaid
flowchart LR
    subgraph Device["Player Phone"]
        BLE["BLE Advertise / Scan"]
        IMU["Accelerometer / Gyro"]
        MIC["Mic / Speaker (Chirp Ping)"]
        RUST["Rust Core Engine (UniFFI)"]
        UI["OLED Radar HUD (Compose / SwiftUI)"]
        HAP["Haptic Heartbeat Engine"]
    end

    BLE -->|"Raw RSSI + Packet"| RUST
    IMU -->|"Motion samples"| RUST
    MIC -->|"Optional TOF chirp"| RUST
    RUST -->|"Smoothed distance & noise"| UI
    RUST -->|"BPM & pulse pattern"| HAP
    RUST -->|"Broadcast frame"| BLE
```

## Documentation Index

- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — Signal processing, Kalman RSSI smoothing, BLE packet layout, IMU noise scoring, acoustic chirp ranging, OS background constraints, and performance targets.
- [`docs/GAME_MODES.md`](docs/GAME_MODES.md) — Classic Submarine Stealth, Blackout Hunter, Hot-Potato Sonar, and balancing knobs.
- [`docs/ROADMAP.md`](docs/ROADMAP.md) — Phased roadmap from 2-phone MVP to full 10-player polish.
- [`docs/INSTALL_GUIDE.md`](docs/INSTALL_GUIDE.md) — APK sideloading, HyperOS/MIUI battery setup, and 2-phone field-test checklist.
- [`AGENTS.md`](AGENTS.md) — Quick-start context file for continuing development in future chats.

## Planned Repository Structure

```text
EchoArena/
├── core/                  # Rust crate (echoarena-core): Kalman, IMU noise, protocol, FSM
│   ├── src/
│   │   ├── rssi_kalman.rs
│   │   ├── motion_noise.rs
│   │   ├── chirp_dsp.rs
│   │   ├── protocol.rs
│   │   └── game_fsm.rs
│   └── Cargo.toml
├── android/               # Kotlin + Jetpack Compose + BLE Foreground Service
├── ios/                   # Future Swift + SwiftUI shell
└── docs/
    ├── ARCHITECTURE.md
    ├── GAME_MODES.md
    ├── ROADMAP.md
    └── INSTALL_GUIDE.md
```

## Quick Status

- **Current Stage:** `v0.1.0` MVP built — Rust core passing 17 tests, Android Compose/BLE app with offline QR room sharing, arena knobs, 3s/3s IMU calibration, and installable release APK.
- **Next Concrete Milestone:** Field-test `EchoArena-v0.1.0.apk` on 2 physical Android phones and wire NDK/JNI `libechoarena_core.so` bundling in CI.
