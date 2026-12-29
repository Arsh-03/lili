# Feature 30 — Media-Aware Focus Mode, GTCRN Neural Denoiser & Payment Safety Note

## Problem
1. When activating **Focus Mode** while watching YouTube, Reels/Shorts, or listening to music, phone speaker audio bled directly into the microphone and got mixed with the user's command.
2. Users needed an optional lightweight neural speech denoiser before Whisper/Whistle for noisy rooms.
3. Google Pay blocks payments whenever a sideloaded (non-Play-Store) app has Android `AccessibilityService` enabled.

## Changes
- **Media-Aware Focus Mode (`FocusAudioManager.kt`, `FocusTailTrimmer`)**
  - Added `MediaFocusMode` (`PAUSE` / `DUCK` / `OFF`, default **`PAUSE`**) persisted in `AssistantSettingsStore`.
  - Requests transient Android `AudioFocus` (`AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE` for `PAUSE`, `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` for `DUCK`) in `VoiceForegroundService.beginFocusCapture()`.
  - Trims the first **`120 ms` (`1,920` samples @ 16 kHz)** of residual speaker tail bleed after pausing/ducking before buffering Focus speech.
  - Safely abandons `AudioFocus` on release, 15s auto-flush, and `stopCapture()` so media resumes automatically.
- **Optional GTCRN Offline Neural Denoiser (`GtcrnDenoiserEngine.kt`)**
  - Uses already-bundled `sherpa-onnx` v2.0.4 `OfflineSpeechDenoiser` + optional `gtcrn_simple.onnx` (~530 KB, zero new dependencies, zero extra permissions).
  - Verified against `sherpa-onnx-2.0.4.aar` bytecode (`OfflineSpeechDenoiserGtcrnModelConfig(String)`, `OfflineSpeechDenoiserModelConfig`, `OfflineSpeechDenoiserConfig`, `OfflineSpeechDenoiser(AssetManager?, config)`, `run(float[], int)`).
  - Added `files/models/denoiser/` in `ModelPaths` and routing in `ModelImporter` / `FolderModelImporter`.
  - Runs on STT audio only (raw PCM stays untouched for `SpeakerVerifierEngine` embedding accuracy) and falls back cleanly when absent or toggled OFF.
- **UI & Payment Safety Guidance (`MainActivity.kt`)**
  - Added **`Denoiser`** status pill in the **Import** tab.
  - Added **`Media in Focus`** (`Pause` / `Duck` / `Off`) and **`Neural Denoiser (GTCRN): ON / OFF`** controls in **Settings → Voice Ears & Speech**.
  - Added an honest **Payment Safety (Google Pay / UPI)** notice + 1-tap **`Open Accessibility Settings`** button inside **Settings → App Health** (explaining that non-tap features continue working without Accessibility; no security bypasses).

## Tests
- Added `FocusAudioAndDenoiserTest.kt` covering `FocusTailTrimmer`, `MediaFocusMode`, `AssistantSettingsStore` persistence, PCM-16 ↔ Float conversion + clamping, and `ModelPaths` / `ModelImporter` denoiser routing.
