# 15 — Adaptive `Whisper small` ↔ `base` RAM Auto-Switcher

## Goal
Use **`whisper-small`** (better Indian English & Hindi accuracy) when RAM headroom is healthy, and automatically release `small` and switch to **`whisper-base`** (or **`Whistle`** under critical memory pressure) when phone RAM tightens — without ever keeping two Whisper models loaded simultaneously.

## Changes Implemented
- **[`WhisperTierSelector.kt`](../app/src/main/java/com/jarvis/core/audio/WhisperTierSelector.kt) (new):**
  - Pure-Kotlin policy engine (`AUTO`, `SMALL`, `BASE`).
  - **400 MB hysteresis band** to prevent reloading thrash between commands:
    - Promote to `small` when `!isLowMemory && availableSystemMb >= 2200 MB`
    - Stay on `small` while `!isLowMemory && availableSystemMb >= 1800 MB`
    - Demote to `base` below `1800 MB` or on `isLowMemory`
    - If only `small` is imported and RAM is critical (`< 1200 MB` or `isLowMemory`), release Whisper and fall back cleanly to `Whistle` (`17 MB`).
- **[`ModelPaths.kt`](../app/src/main/java/com/jarvis/core/storage/ModelPaths.kt) & [`ModelImporter.kt`](../app/src/main/java/com/jarvis/core/storage/ModelImporter.kt):**
  - Added tiered `files/models/whisper/base/` and `files/models/whisper/small/` directories while staying **100% backwards-compatible** with existing flat `files/models/whisper/` imports (your existing `base` model works with zero re-import).
  - Importing `whisper-small.zip` cleans only `whisper/small/` so `whisper-base` is never overwritten.
- **[`WhisperSttEngine.kt`](../app/src/main/java/com/jarvis/core/audio/WhisperSttEngine.kt) & [`JarvisApp.kt`](../app/src/main/java/com/jarvis/core/JarvisApp.kt):**
  - Wired `availableMemoryProvider` using `MemoryMonitor.refresh()`.
  - Tracks `policy`, `activeTier`, `lastSwitchReason`, and `availableTierSummary()`, keeping strictly one recognizer loaded at a time.
- **[`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt):**
  - Displays `Whisper Tiers: base ✓ | small ✓ | Active: ... (reason)` and adds **`Auto ✓` / `Small` / `Base`** policy buttons in **Voice Ears**.

## Tests Added / Updated
- **[`WhisperTierSelectorTest.kt`](../app/src/test/java/com/jarvis/core/WhisperTierSelectorTest.kt) (new):** Covers hysteresis band, low-memory demotion, critical RAM fallback to Whistle, and manual overrides.
- **[`ModelStorageTest.kt`](../app/src/test/java/com/jarvis/core/ModelStorageTest.kt):** Verifies `whisper-base.zip` and `whisper-small.zip` coexist side by side without deleting each other.

## Verified `whisper-small` Download URL
- **Official archive (`HTTP 200`, `639,387,718` bytes compressed):**
  `https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-small.tar.bz2`
- Extract it fully first, then zip **only** these 3 files (keep it lean):
  - `small-encoder.int8.onnx`
  - `small-decoder.int8.onnx`
  - `small-tokens.txt`
- Import that `.zip` with **Import Model File** — your existing `base` stays intact.

## Verification
- Unit tests, `arm64-v8a` APK build, and `aapt` air-gap audit verified on GitHub Actions CI.
