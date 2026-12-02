<div align="center">

<img src="public/assets/aistudio/gemini-svg_33558e60.svg" width="96" height="96" alt="Nightband App Icon" />

# Nightband

**A minimalist, ultra-low-RAM internet radio streaming app for Android.**

[![Platform](https://img.shields.io/badge/Platform-Android%20(API%2024%2B)-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/znraznra/nightband)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](https://github.com/znraznra/nightband)
[![RAM Budget](https://img.shields.io/badge/RAM%20Footprint-128MB%20Baseline-0EA5E9?style=flat-square)](#low-memory-architecture)
[![Audio Engine](https://img.shields.io/badge/Audio-Media3%20ExoPlayer-E2A03F?style=flat-square)](#features)
[![License: MIT](https://img.shields.io/badge/License-MIT-F59E0B?style=flat-square)](LICENSE)

</div>

---

## Official Download Notice

> **Important:** **GitHub Releases** (`https://github.com/znraznra/nightband/releases`) is the **sole official download source** for **Nightband**.
> There is **no other official place** (no third-party APK mirrors, app stores, or external sites) authorized to distribute **Nightband**. Always verify releases come directly from `znraznra/nightband`.

---

## About

**Nightband** is a distraction-free, dark-mode internet radio tuner built by **znraznra** for late-night listening and long-hours continuous playback. Designed with an obsidian canvas (`#0B0D11`), slate surfaces (`#13171D`), and warm gold accents (`#E2A03F`), it connects directly to the public Radio Browser directory without accounts, ads, or background bloat.

Engineered strictly for a **128 MB RAM baseline**, **Nightband** pairs a single shared **Media3 ExoPlayer** instance with batch-paged Room SQLite persistence, strict post-render query cache cleanup, and a zero-allocation 30 FPS visualizer—delivering reliable overnight playback even on constrained devices.

---

## Features

- **Custom Stream URLs:** Add your own `http://` or `https://` internet radio streams (MP3, AAC, OGG, Opus, FLAC, HLS `.m3u8`) via **Add URL**, with one-tap Save & Play, automatic favorites pinning, and long-press deletion.
- **Radio Browser API & Multi-Mirror Failover:** Automatic failover across `de1`, `nl1`, `at1`, and `all` Radio Browser mirrors with compact station normalization and broken-stream filtering (`hidebroken=true`).
- **On-Demand 500-Item Batch Sync:** Synchronize **1,500**, **2,500**, or **4,000** verified stations in 500-item HTTP + Room SQLite transactions while preserving saved favorites and listening history.
- **Debounced Search & Quick Context Menu:**
  - **300ms Debounced Search (`distinctUntilChanged`):** Searches local Room SQLite via one-shot cursors with live Radio Browser API discovery and quick genre filter chips (`Ambient`, `Jazz`, `Lo-Fi`, `Classical`, `Chillout`, `Electronic`, `News`).
  - **Long-Press Context Menu:** Hold any station item to quickly **Add/Remove Favorites**, **Share Station URL**, **Copy Stream URL**, **Play Station**, or delete custom URLs without navigating away.
- **Single Shared Media3 ExoPlayer & Lock-Screen Controls:**
  - Single shared `ExoPlayer` instance (`SharedPlayerManager`) bound to `MediaSessionService` (`RadioPlayerService`).
  - Native media player widget in the **notification drawer** (`IMPORTANCE_HIGH`) and **lock screen** with `onPlaybackResumption` and hardware/Bluetooth key routing (`MediaButtonReceiver`).
  - `DefaultBandwidthMeter`, `DefaultLoadControl` (2 MB buffer cap), and automatic fallback URL retry.
- **Uninterrupted Long-Hours Background Playback:**
  - `START_STICKY` service recovery, `android:stopWithTask="false"`, and `C.WAKE_MODE_NETWORK` CPU/Wi-Fi wake locks.
  - `ConnectivityManager.NetworkCallback` auto-pause on connection drop and seamless auto-resume when network returns, plus exponential-backoff stream reconnection.
  - **Resilient Playback (BETA, Status screen toggle, on by default):** RadioDroid-style screen-off hardening. Uses the high-performance Wi-Fi lock (the low-latency lock is inactive with the screen off), retries failed stream loads in place for about 2 minutes (3 while offline) instead of tearing the player down, and auto-resumes after a short permanent audio focus loss once no other app is playing music. Turn it off to compare against the previous behavior. Applies on the next playback start.
- **Compact Home Screen Widget (`NightbandWidgetProvider`):** Lightweight `RemoteViews` widget displaying the current station name, live playback status, real-time battery drain rate (`mA` / `W` / `%/h`), and a one-tap Play/Pause toggle.
- **Sleep Timer & 30 FPS Visualizer:**
  - `SleepTimerManager` fades ExoPlayer output volume smoothly over the final 30 seconds before stopping playback.
  - `AudioVisualizerView` renders a zero-allocation Canvas frequency bar animation strictly throttled to **30 FPS (33ms interval)**.
- **Real-Time Telemetry & Strict Cache Trimming:**
  - `BatteryMonitor` tracks charge level, charging status, temperature, real-time drain rate, and Dalvik/native heap usage against the 128 MB baseline.
  - `ComponentCallbacks2` and lifecycle-aware cleanup execute `PRAGMA shrink_memory` and OkHttp connection eviction immediately after search results render and when backgrounded.

---

## How to Use

1. **Tune or Search:** Browse the starter stations, tap a quick genre chip, type in the search bar (300ms debounced), or tap **Add URL** to add your own direct radio stream.
2. **Tap to Play, Hold for Actions:** Tap any station card to start streaming in the foreground service; **long-press** any station card to favorite, copy, or share its stream URL.
3. **Sleep & Monitor:** Tap the mini-player to open the 30 FPS visualizer and **Sleep Timer** (`15m`–`60m` with 30s fade-out), or add the **Nightband Home Screen Widget** to monitor playback and battery drain without opening the app.

---

## Privacy & Permissions

- **Minimal network & playback permissions only:**
  - `INTERNET` & `ACCESS_NETWORK_STATE`: Stream live audio, sync station directories, and pause/resume on network changes.
  - `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `WAKE_LOCK`: Keep audio streaming reliably with the screen off.
  - `POST_NOTIFICATIONS` (Android 13+): Optional runtime permission for persistent notification drawer and lock-screen media controls.
- **Zero tracking & zero personal permissions:** No storage, location, camera, contacts, ads, or analytics SDKs. Favorites, listening history, and synced stations stay locally on-device in Room SQLite and `SharedPreferences`.

---

## Low-Memory Architecture

| Component | Implementation | Memory Strategy |
| :--- | :--- | :--- |
| **Audio Engine** | Single shared `ExoPlayer` (`SharedPlayerManager`) | One decoder instance; `DefaultLoadControl` capped at 2 MB buffer |
| **Room & Search** | Indexed `StationEntity` + one-shot SQLite `Cursor` search | Windowed pagination (60 items) + immediate `PRAGMA shrink_memory` post-render |
| **Network Sync** | 500-item paginated HTTP batches + cached Retrofit mirrors | Bounded `ConnectionPool(2)` + no body logging |
| **Visualizer** | Compose `Canvas` (`AudioVisualizerView`) | Pre-allocated `FloatArray` buffers; zero per-frame allocations at 30 FPS |
| **Home Widget** | Native XML `RemoteViews` (`NightbandWidgetProvider`) | Zero Compose/Glance overhead; passive updates only when active |
| **Lifecycle Trim** | `ComponentCallbacks2` + `DefaultLifecycleObserver` | Collapses UI lists & trims Room/OkHttp caches on `ON_STOP` / low memory |

---

## Build from Source

### Prerequisites
- JDK 11+
- Android SDK (`compileSdk 36`, `minSdk 24`)

### Commands

```bash
# Clone the official repository
git clone https://github.com/znraznra/nightband.git
cd nightband

# Run JVM unit tests
./gradlew :app:testDebugUnitTest

# Build debug APK
./gradlew :app:assembleDebug

# Build signed release APK (requires a keystore with alias "upload")
export KEYSTORE_PATH=/path/to/my-upload-key.jks   # defaults to ./my-upload-key.jks
export STORE_PASSWORD=your_store_password
export KEY_PASSWORD=your_key_password
./gradlew :app:assembleRelease
```

On Windows:

```bat
gradlew.bat :app:testDebugUnitTest
gradlew.bat :app:assembleDebug
```

---

## License

Licensed under the [MIT License](LICENSE) © 2026 **znraznra**.
