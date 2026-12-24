# EchoArena Game Modes

## 1. Submarine Stealth (Classic Hide-and-Seek)
- **Players:** 3–10 (1–2 Hunters vs. Hiders)
- **Setting:** House, apartment, courtyard, or park at dusk/night.
- **Rules:**
  - Hiders get a 30s head start to hide with dimmed/locked OLED screens.
  - Moving too fast raises `noise_level`; above threshold, your blip **flashes briefly on every Hunter's radar** with distance band + approximate trend ("getting closer / moving away").
  - Hunters have a **Sonar Ping** (e.g. 20s cooldown) that forces a brief pulse revealing everyone within range — **tradeoff:** pinging also plays a sonar sound and exposes the Hunter's proximity heartbeat to Hiders!
  - **Tagging:** Walk into `<1.5m` range (confirmed by sustained strong RSSI + tap/optional acoustic chirp) and press **Lock & Tag**.

## 2. Blackout Survival (No Radar — Haptics Only)
- Screen stays pure black (`OLED off` look) for maximum darkness & battery.
- Everything plays purely through **heartbeat vibrations** in your pocket/hand + occasional submarine sonar audio through a single earbud or low speaker volume.
- Eliminated players switch to spectator radar.

## 3. Ghost Beacon (Hot-Potato Tag)
- One player secretly carries the "Active Beacon."
- Their phone emits quiet periodic pings; they must sneak close enough to **pass the beacon** to someone else before the timer hits zero!
- Great for fast 5-minute rounds at hangouts or camps.

## 4. Customizable Arena Knobs
| Knob | Default | Purpose |
|---|---|---|
| Environment Preset | Indoor / Open Park | Adjusts path-loss exponent `n` |
| Noise Sensitivity | Medium | Adapts to soft carpet vs. gravel/running |
| Ping Cooldown | 20 s | Controls hunter vs. hider tension |
| Acoustic Ping | On (Low Volume) | Submarine atmosphere vs. silent mode |
| Penalty Mode | Fun Custom Text | Optional hangout forfeit shown on end screen |
