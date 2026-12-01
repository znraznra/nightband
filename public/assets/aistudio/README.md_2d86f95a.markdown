<div align="center">

# Unblock!

**A minimalist, 100% offline 6×6 sliding-block unblocking puzzle game for Android.**

[![Platform](https://img.shields.io/badge/Platform-Android%20(API%2024%2B)-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/znraznra/unblock)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](https://github.com/znraznra/unblock)
[![RAM Budget](https://img.shields.io/badge/RAM%20Footprint-%3C%20512MB%20Devices-0EA5E9?style=flat-square)](#low-memory-architecture)
[![Offline](https://img.shields.io/badge/Network-100%25%20Offline-22C55E?style=flat-square)](#privacy--zero-permissions)
[![License: MIT](https://img.shields.io/badge/License-MIT-F59E0B?style=flat-square)](LICENSE)

</div>

---

## Official Download Notice

> **Important:** **GitHub Releases** (`https://github.com/znraznra/unblock/releases`) is the **sole official download source** for **Unblock!**.
> There is **no other official place** (no third-party APK mirrors, app stores, or external sites) authorized to distribute **Unblock!**. Always verify releases come directly from `znraznra/unblock`.

---

## About

**Unblock!** is a tactile, distraction-free 6×6 sliding-block logic puzzle built by **znraznra**. Slide horizontal and vertical blocker bars out of the way to guide the glowing coral target block cleanly through the Row 2 exit notch.

Engineered from the ground up with an allocation-light primitive Breadth-First Search (BFS) solver and procedural PCM audio, **Unblock!** loads instantaneously and runs smoothly even on **512 MB RAM** Android devices—with **zero ads, zero analytics, zero accounts, and zero permissions required to play**.

---

## Features

- **Solver-Verified Deterministic Puzzles:** Every level is verified by a packed 64-bit integer BFS solver that guarantees solvability and computes exact **par (minimum) moves**.
- **Four Progressive Tiers:**
  - **Beginner (Levels 1–15):** 6–8 pieces, optimal solutions in 4–7 moves.
  - **Intermediate (Levels 16–40):** 8–11 pieces introducing 1×3 and 3×1 heavy beams (8–13 moves).
  - **Expert (Levels 41–75):** 11–13 tightly interlocking pieces (14–20 moves).
  - **Master (Levels 76+):** Dense 12–14 piece grids requiring multi-stage chain clearances (21+ moves).
- **Tactical Controls:**
  - **Undo** (up to 5 per stage, refilled on restart or next stage).
  - **Restart Level** (resets the exact initial layout without regenerating).
  - **Ghost Hint** (once per stage; solves from the **current board state** and highlights the optimal block, ghost target silhouette, and directional arrow).
- **Daily Challenge & Streaks:** One deterministic seeded board per calendar date, persisted locally in Room with consecutive-day streak tracking.
- **Zero-Text Level 1 Onboarding:** Lightweight animated gesture overlay instead of walls of text.
- **Procedural PCM Audio (`SoundManager`):** Synthesized at runtime using `AudioTrack.MODE_STATIC` (~37 KB total RAM, zero audio asset files) paired with zero-permission tactile haptics.
- **Lifecycle-Aware Solve Timer:** Subtle tabular timer that pauses automatically when leaving the board, saving best times per level and per difficulty tier.
- **Themes & Colorblind Accessibility:** Switch or randomize between **Minimalist Slate**, **Warm Wood**, **Midnight Neon**, and **Pastel Paper**, with directional target chevrons and H/V grain lines.
- **Adaptive Layout:** Responsive `WindowSizeClass` / container layout supporting phones, foldables, and tablets (`NavigationBar` ↔ `NavigationRail` + two-pane game view).

---

## How to Play

1. **Slide Blocks Along Their Axis:** Horizontal bars move left/right; vertical bars move up/down.
2. **Count Moves Fairly:** Each distinct drag-and-release gesture that changes a block's grid cell counts as **1 move** (sliding 1 cell or 4 cells in a single drag counts as 1 move).
3. **Reach the Exit Notch:** Slide the coral Target Block unobstructed to the right-edge exit on Row 2 (`col = 4`) to clear the stage and earn up to 3 stars.

---

## Privacy & Zero Permissions

- **Zero gameplay permissions:** No internet, storage, location, camera, or contacts permissions are required to install and play.
- **100% local persistence:** Progress, best times, and streaks live exclusively on-device in Room SQLite and DataStore.
- **Optional P2P permissions:** Nearby Wi-Fi / Bluetooth permissions are only requested if you explicitly open **Settings → Direct Bluetooth / Local Wi-Fi** to transfer progress to another device.

---

## Offline Progress Transfer

**Settings** includes three completely offline ways to back up or move your progress:

1. **Android OS Auto Backup:** Configured via `android:allowBackup="true"` with `backup_rules.xml` and `data_extraction_rules.xml` covering Room and DataStore.
2. **JSON Backup & Import (Zero Permissions):**
   - Tap **Backup** to export `unblock-backup.json` via the Android Share Sheet.
   - Tap **Import Backup** to pick a `.json` file, inspect the confirmation summary (completed levels, stars, daily clears, best streak), and atomically replace your local Room database inside a `@Transaction`.
3. **Direct Bluetooth / Local Wi-Fi Transfer:** Optional peer-to-peer sheet using Local Wi-Fi (NSD + TCP socket) or paired Bluetooth RFCOMM—permissions are requested only when explicitly opened.

---

## Low-Memory Architecture

| Component | Implementation | Memory Strategy |
| :--- | :--- | :--- |
| **BFS Solver** | Packed 64-bit `Long` states + primitive `LongArray` hash set | Zero boxed objects, < 1 MB transient search space |
| **Audio** | Procedural 22 kHz 16-bit mono PCM via `AudioTrack.MODE_STATIC` | ~37 KB total across all 7 tactile cues |
| **JSON Serialization** | Built-in `org.json` | Zero third-party reflection/codegen dependencies |
| **Celebration** | Compose `Canvas` primitive particle burst | Zero bitmap allocations |

---

## Build from Source

### Prerequisites
- JDK 17+
- Android SDK (compileSdk 36, minSdk 24)

### Commands

```bash
# Clone the official repository
git clone https://github.com/znraznra/unblock.git
cd unblock

# Run JVM & Robolectric unit tests
./gradlew :app:testDebugUnitTest

# Build debug APK
./gradlew :app:assembleDebug
```

On Windows:

```bat
gradlew.bat :app:testDebugUnitTest
gradlew.bat :app:assembleDebug
```

---

## License

Licensed under the [MIT License](LICENSE) © 2026 **znraznra**.
