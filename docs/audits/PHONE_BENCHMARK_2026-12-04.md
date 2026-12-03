# BookMT — Baseline Performance Report (Release)

**Commit:** `e476190` (`main`)  
**Build:** `assembleRelease` (`isMinifyEnabled = true`, `isShrinkResources = true`, signed with local debug keystore for device install)  
**Device:** Xiaomi `22021211RG` (POCO F4), Android 15 (SDK 35), `arm64-v8a`, ~7.8 GB RAM (`7822644 kB`), `1080×2400 @ 440 dpi`, **120 Hz** display (`8.33 ms` frame budget, `presDeadline 13.33 ms`)  
**ART Dexopt state at test time:** `arm64: [status=verify] [reason=install]` (fresh install, no `speed-profile` precompilation)

---

## 1. APK & Binary Footprint

Total `app-release-signed.apk` size: **275,924,091 bytes (~263.14 MB)**

| Component | Files | Uncompressed | Compressed | Notes |
|---|---:|---:|---:|---|
| `assets/` | 15 | 138.91 MB | 138.61 MB | Bundled TTS ONNX models (`noCompress` for `.onnx`, `.bin`) |
| `lib/x86` | 6 | 35.58 MB | 35.58 MB | Emulator 32-bit ABI |
| `lib/x86_64` | 6 | 34.49 MB | 34.49 MB | Emulator 64-bit ABI |
| `lib/arm64-v8a` | 6 | 30.46 MB | 30.46 MB | Device ABI (`sherpa-onnx`, `onnxruntime`, `datastore`, `graphics.path`) |
| `lib/armeabi-v7a` | 6 | 21.25 MB | 21.25 MB | Legacy 32-bit ARM ABI |
| `dex` | 1 | 3.90 MB | 1.89 MB | Single DEX (R8 minified) |
| `res/` | 258 | 0.19 MB | 0.13 MB | Shrunk resources |
| `other` | 120 | 0.64 MB | 0.51 MB | Manifest, Kotlin/META-INF, profiles |

> [!TIP]
> Splitting ABIs (AAB or `abiFilters "arm64-v8a"`) would reduce universal APK size by **~91.3 MB** (`x86` + `x86_64` + `armeabi-v7a`).

---

## 2. App Launch Latency (Cold & Warm Start)

Measured via `adb shell am start -W` (`MainActivity`).

| Metric | Run 1 | Run 2 | Run 3 | Run 4 | Run 5 | Run 6 | Run 7 | Median | Mean | Min / Max |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **Cold Start (`TotalTime`)** | 281 ms | 202 ms | 208 ms | 198 ms | 218 ms | 205 ms | 203 ms | **205 ms** | **216.4 ms** | 198 / 281 ms |
| **Cold Start (`WaitTime`)** | 286 ms | 206 ms | 211 ms | 202 ms | 224 ms | 209 ms | 205 ms | **209 ms** | **220.4 ms** | 202 / 286 ms |
| **Warm Start (`TotalTime`)** | 42 ms | 43 ms | 41 ms | 52 ms | 42 ms | — | — | **42 ms** | **44.0 ms** | 41 / 52 ms |
| **Warm Start (`WaitTime`)** | 45 ms | 45 ms | 44 ms | 56 ms | 45 ms | — | — | **45 ms** | **47.0 ms** | 44 / 56 ms |

- Cold start on a fresh `verify`-compiled install is **~205 ms** (very fast; well below Google's 500 ms threshold).
- Warm start from Home is **~42 ms**.

---

## 3. Memory & Process Footprint

Measured via `adb shell dumpsys meminfo com.TopMob.bookmt` and `ps`:

| Metric | Bookshelf (Idle) | Reader Open (FB2/EPUB) | Back on Bookshelf (Post-GC) | Delta (Reader vs Idle) |
|---|---:|---:|---:|---:|
| **Total PSS** | **54,930 KB** (53.6 MB) | **116,261 KB** (113.5 MB) | **102,119 KB** (99.7 MB) | +61,331 KB (+59.9 MB) |
| **Total RSS** | 184,480 KB | 243,896 KB | 230,736 KB | +59,416 KB |
| **Java Heap** | 6,716 KB | 23,984 KB | 6,328 KB | +17,268 KB (freed cleanly) |
| **Native Heap** | 10,152 KB | 19,448 KB | 20,228 KB | +9,296 KB |
| **Graphics (EGL/GL/Gfx)** | 11,888 KB | 43,856 KB | 45,424 KB | +31,968 KB |
| **Code** | 16,316 KB | 17,476 KB | — | +1,160 KB |
| **Stack** | 604 KB | 716 KB | — | +112 KB |
| **Activities / AppContexts** | 1 / 6 | 1 / 5 | 1 / 5 | No leaks |
| **Views** | 8 | 11 | — | — |
| **Threads** | 33 | 33 | 35 | Stable |

- **Java Heap** returns completely to baseline (`6,328 KB` vs `6,716 KB`) after exiting the Reader (`Explicit concurrent copying GC freed 18MB AllocSpace bytes`, pause `84us/34us`, total `50.57ms`).
- **Graphics & Native Heap** remain elevated (`~45.4 MB` Graphics, `~20.2 MB` Native) while the app stays in foreground due to HWUI/Skia glyph & RenderNode caches.
- **Process CPU:** `0.0%` at rest (`top`), `TIME+ 0:07.32` across full test run; no background polling or runaway threads.

---

## 4. Frame Pacing & Micro-freezes (`dumpsys gfxinfo`)

Display target: **120 Hz (`8.33 ms` per frame)**.

### Scenario A: Reader Active (10 horizontal page turns + 5 vertical swipes)
- **Total frames rendered:** `496`
- **Janky frames:** `11` (**2.22%**) | Legacy: `21` (4.23%)
- **CPU Frame Time Percentiles:**
  - `50th`: **5 ms**
  - `90th`: **6 ms**
  - `95th`: **8 ms**
  - `99th`: **19 ms** *(tail spike > 2× 120 Hz budget)*
- **GPU Frame Time Percentiles:**
  - `50th`: **1 ms** | `90th`: **4 ms** | `95th`: **4 ms** | `99th`: **6 ms**
- **Jank Breakdown:**
  - Slow UI thread: `11`
  - Slow issue draw commands: `7`
  - Missed Vsync: `1`
  - Slow bitmap uploads: `0`
  - Frame deadline missed: `11`

### Scenario B: Navigation + Rapid Page-Turn Stress (Search → Menu → Reader → 12 rapid swipes → Back)
- **Total frames rendered:** `205`
- **Janky frames:** `6` (**2.93%**) | Legacy: `61` (29.76%)
- **CPU Frame Time Percentiles:**
  - `50th`: **6 ms**
  - `90th`: **16 ms** *(exceeds 8.33 ms 120 Hz budget)*
  - `95th`: **18 ms**
  - `99th`: **32 ms** *(~3.8× 120 Hz budget during transitions/composition)*
- **GPU Frame Time Percentiles:**
  - `50th`: **3 ms** | `90th`: **5 ms** | `95th`: **5 ms** | `99th`: **7 ms**
- **Jank Breakdown:**
  - Slow UI thread: `5`
  - Slow issue draw commands: `4`
  - Missed Vsync: `0`
  - Slow bitmap uploads: `0`
  - Frame deadline missed: `6`

---

## 5. Stability & Logcat Audit

- **Crashes / ANRs / Exceptions:** `0`
- **StrictMode violations:** `0`
- **Choreographer `Skipped frames!` warnings:** `0`

---

## 6. Key Takeaways for Future Comparison

1. **Strengths:** Cold start (`205 ms`), warm start (`42 ms`), zero memory/activity leaks, zero bitmap upload jank, GPU rendering (`<= 7 ms` at p99), and 0% idle CPU.
2. **Primary Bottlenecks to Watch:**
   - **UI-thread / Draw-command spikes at p90–p99 (`16–32 ms`)** during screen transitions and rapid page turns on 120 Hz (`8.33 ms` budget) — GPU is fast (`<= 7 ms`), so spikes are CPU/Compose layout & text measurement (`Slow UI thread` + `Slow issue draw commands`).
   - **APK Size (`263.14 MB`):** 4 native ABIs (`121.78 MB`) + bundled ONNX TTS assets (`138.61 MB`).
   - **Graphics/Native retention (`~65 MB`)** after closing the Reader while still in foreground.
