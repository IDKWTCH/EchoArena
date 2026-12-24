# EchoArena Architecture

## 1. Signal & Sensor Pipeline

### 1.1 BLE Discovery & Broadcast Protocol
Players do **not** require a persistent GATT connection (which fails reliably around 6–8 peers and stalls in background). Instead, every device broadcasts compact **connectionless BLE Advertising packets** using a shared 128-bit Service UUID (plus Manufacturer Data payload for minimal bytes).

**Proposed Compact Payload (~16–20 bytes inside Manufacturer Data):**
| Field | Size | Description |
|---|---|---|
| `magic_ver` | 1 byte | Protocol nibble + version nibble |
| `room_hash` | 2 bytes | Truncated hash of room PIN (prevents cross-game collisions) |
| `player_id` | 1 byte | Short ephemeral slot ID (0–15) |
| `flags` | 1 byte | Bitfield: `is_hunter`, `is_pinging`, `is_eliminated`, `is_tagged` |
| `noise_level` | 1 byte | Quantized IMU noise score `0..255` |
| `tx_power_cal` | 1 byte | Signed calibrated RSSI at 1m (for device normalization) |
| `seq_counter` | 1 byte | Rolling counter for freshness & replay filtering |
| `ping_nonce` | 2 bytes | Active radar sweep identifier |
| `mac_tag` | 4 bytes | Lightweight truncated HMAC (room secret) preventing casual spoofing |

> **Important Android/iOS constraint:** Legacy BLE advertising caps payload at 31 bytes total (including headers). Keep the Service Data / Manufacturer Data ultra-tight, or use Extended Advertising only as an optional fallback.

### 1.2 Distance Estimation (`core/src/rssi_kalman.rs`)
Raw BLE `RSSI` swings wildly (±10–15 dBm from body occlusion, walls, and multipath).

Pipeline per peer:
1. **Sliding median pre-filter** (last 5 packets) to strip isolated multipath spikes.
2. **1D Kalman filter** per `player_id` maintaining state `[rssi_est, velocity]`.
3. **Log-distance path-loss model** normalized by sender's `tx_power_cal`:
   ```text
   d = 10 ^ ((tx_power_1m - rssi_est) / (10 * n))
   ```
   where environmental exponent `n` is selectable per arena preset: `open_park ≈ 2.0`, `indoor_rooms ≈ 2.7–3.2`.
4. **Qualitative Distance Bands (UX honesty!):** Show **bands** (Immediate `<1.5m`, Close `1.5–4m`, Mid `4–9m`, Far `>9m`) rather than pretending BLE gives centimeter accuracy.

### 1.3 IMU Noise Signature (`core/src/motion_noise.rs`)
Measures how "loudly" a player is moving — works even with the screen off in a pocket:
1. Sample `TYPE_LINEAR_ACCELERATION` (or high-pass filtered `ACCELEROMETER` + `GYROSCOPE`) at `50 Hz`.
2. Compute sliding RMS magnitude over a `500 ms` window.
3. Apply a **leaky bucket integrator** ("noise stamina / sound meter"):
   - Fast footstep bursts spike `noise_level` immediately and decay smoothly over 2–4 seconds.
   - Phone rotation in hand alone gets damped below step-impact threshold so players aren't falsely exposed just looking at the screen.
4. Optional **Auto-Calibration step** before match start: 3s standing still → 3s normal walking to adapt sensitivity per phone/pocket.

### 1.4 Optional Acoustic Chirp Ping (`core/src/chirp_dsp.rs`)
Purely optional enhancement for rooms/parks where phones can hear each other:
- **Audible Sonar Mode:** Atmospheric submarine "ping" (coolest vibe in pitch-dark hide-and-seek!).
- **Near-Ultrasonic Mode (`17–19 kHz`):** Linear FM chirp detected via matched filter (cross-correlation). Can trigger a **Tag confirmation** burst or confirm true line-of-sight proximity when BLE RSSI looks suspiciously strong through a thin wall.
- Note: Speaker/mic roll-off varies heavily by phone model; keep ultrasonic strictly additive, never mandatory for core gameplay.

## 2. Haptic Heartbeat Engine

Maps closest unmasked enemy distance band to realistic dual-beat ("lub-dub") tactile patterns:
- `>9m`: Silent (or subtle faint thump every 4s during active Ping)
- `4–9m`: ~55 BPM, soft amplitude
- `1.5–4m`: ~95 BPM, medium amplitude
- `<1.5m`: ~145 BPM, strong crisp pulse (Tag range!)

Implementation:
- Android: `VibrationEffect.createWaveform()` (or `PrimitiveComposition` `TICK`/`CLICK` where supported).
- iOS: `CoreHaptics` (`CHHapticPattern`).

## 3. Room Setup & Security (Zero Internet)

- Host creates a 4-digit PIN (or shows a QR code) containing:
  - Room key (used for `room_hash` + `mac_tag`)
  - Arena preset (`n` path-loss exponent, hunter count, ping cooldown, match duration)
- Players join locally by entering the PIN or scanning the QR — no Wi-Fi hotspot or mobile data needed.

## 4. OS Background & Hardware Considerations

### Android (Primary Target)
- Use a `ForegroundService` (`connectedDevice` + `location` as required by Android API level for BLE scanning).
- Request `BLUETOOTH_SCAN` (with `neverForLocation` **only if** not deriving physical location — verify behavior across Android 12–16 devices!), `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS`.
- Acquire partial `WakeLock` only during an active match (release immediately on match end).
- Watch out for aggressive OEM battery killers (MIUI/HyperOS on Poco/Xiaomi devices, OneUI, ColorOS) — include a clean first-run battery-optimization checklist screen.
- **Target Hardware Baseline:** Must run cleanly on mid-range Android 10+ devices; OLED true-black UI with low refresh rate option (60Hz or adaptive during idle stealth, 120Hz during active radar sweep) keeps battery usage tiny.

### iOS (Future Port)
- iOS restricts arbitrary Manufacturer Data advertising in background — background mode uses 128-bit Service UUID overflow area and wake-on-discover.
- Therefore, for cross-platform Android ↔ iOS rooms, plan a future adapter layer or keep iOS screen dimmed inside app during matches (true-black OLED screen + proximity sensor lock).

## 5. Performance & Battery Budget
- **Rust core CPU:** < 2% of a single efficiency core.
- **BLE scan mode:** `SCAN_MODE_LOW_LATENCY` during active match only; pause immediately in lobby/results.
- **Memory:** < 50 MB total app RSS.
- **Battery target:** < 8–10% per 30-minute match.
