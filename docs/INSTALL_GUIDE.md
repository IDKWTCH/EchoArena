# EchoArena Install & 2-Phone Field-Test Guide

## نصب روی گوشی اندروید (فارسی)
1. فایل `EchoArena-v0.1.0.apk` را از بخش **Releases** گیت‌هاب دانلود و نصب کن (در صورت درخواست اندروید، اجازه‌ی نصب از منبع ناشناس / `Install unknown apps` را فعال کن).
   - این نسخه‌ی MVP با کلید debug امضا شده تا بدون دردسر روی گوشی نصب شود (پیش از انتشار در فروشگاه‌ها با keystore اختصاصی امضا می‌شود).
2. در اولین اجرا:
   - دسترسی **Nearby devices** (`BLUETOOTH_SCAN` / `BLUETOOTH_ADVERTISE` / `BLUETOOTH_CONNECT`) و **Notifications** را بده.
   - برای گوشی‌های **Poco / Xiaomi (HyperOS / MIUI)** (مثل Poco X7 Pro):
     - وارد **BATTERY / HYPEROS GUIDE** در لابی شو.
     - مصرف باتری اپ را روی **No restrictions** بگذار، **Autostart** را روشن کن و کارت اپ را در Recents قفل کن.
3. **شروع بازی بین ۲ گوشی:**
   - گوشی اول (Host): **Single-Phone Demo Sim** را خاموش کن، PIN چهاررقمی و تنظیمات محیط/مود را انتخاب کن و روی **SHOW QR** بزن.
   - گوشی دوم: QR را با **دوربین خود گوشی** اسکن کن تا EchoArena مستقیماً با همان PIN و تنظیمات باز شود (یا PIN/URI را با دکمه‌ی **JOIN URI/PIN** وارد کن)، **Player Slot** را روی `P1` بگذار و **Single-Phone Demo Sim** را خاموش کن.
   - اختیاری: قبل از شروع، با **CALIBRATE IMU** گوشی را ۳ ثانیه ثابت نگه دار و ۳ ثانیه معمولی راه برو تا حساسیت قدم‌شمار با جیب/دستت تنظیم شود.
   - هر دو گوشی **START OFFLINE MATCH** را بزنند!

## 2-Phone Field-Test Checklist (English)
- [ ] Stand 1 m apart (line of sight): verify `IMMEDIATE (<1.5m)` & ~145 BPM heartbeat.
- [ ] Walk down a hallway (4–8 m, around a corner): verify smooth transition to `MID` / `CLOSE` without wild RSSI jumps.
- [ ] Put phone in pocket & turn screen off: confirm `ForegroundService` stays alive and heartbeat accelerates when approaching.
- [ ] Sprint for 2 s, then freeze: confirm noise meter spikes ≥ 135 (`EXPOSED`) and decays cleanly back to stealth within ~3–4 s.
- [ ] Glance at screen (wrist turn): confirm rotation damping keeps noise below exposure threshold.
- [ ] Trigger **Sonar Ping**: confirm audible ping, expanding wave, and blip reveal on radar.
- [ ] Walk into `<1.5m` and hold **HOLD: TAG** for 1.5 s: confirm vibration confirmation and round transition.

## Notes on Rust Native Core
- `core/` (`echoarena-core`) is complete with 17 passing unit tests, C-ABI shim (`core/src/ffi.rs`), and UniFFI blueprint (`core/echoarena.udl`).
- Until Android NDK + `jni` crate bundling is enabled in CI, the APK runs the exact pure-Kotlin parity mirror (`EchoArenaCore.kt`).
