# Lili Implementation Summary

Living changelog of features implemented on top of the initial air-gapped Cactus v4 scaffold (`NO INTERNET PERMISSION`, `arm64-v8a`, `CACTUS_TELEMETRY=0`).

## Current Device Baseline
- **Cactus v4 Engine:** Linked (`libcactus.a` 4.2.2) and reporting `READY`.
- **Resident `.cact` Models:** `whistle.cact`, `mirage.cact`, and `needle3.cact` imported and loaded (`file=true, loaded=true`).
- **Sherpa-ONNX AAR:** Bundled (`Kokoro TTS` currently reports `MISSING_KOKORO_MODEL_FILES`, awaiting model files and app-private storage migration).
- **Accessibility Service:** Connected with `PackageGuard` active.

## Implemented Features

| # | Feature | Doc | Status | Summary |
| :--- | :--- | :--- | :--- | :--- |
| 01 | Core Voice -> Action Loop (Needle 3 -> Hands) | [01-voice-action-loop.md](01-voice-action-loop.md) | Implemented | Fixed `nodeMap` alignment & thread-safety bug, added pure-Kotlin `NeedleResponseParser` + `ToolExecutor` + `AgentLoopController`, wired `VoiceForegroundService.onTranscript` and `AndroidToolActionHandler`, added interactive command card & normalized transcript display in `MainActivity`, and added 8 new JVM unit tests. |
| 02 | Offline Storage Migration & Kokoro TTS | [02-kokoro-tts-and-storage.md](02-kokoro-tts-and-storage.md) | Implemented | Migrated model storage to app-private `files/models/` via `ModelPaths`, added zip-slip-safe `ModelImporter` (`.cact`, fallback `.cact`, `.onnx`, Kokoro `.zip`), fixed 3 `sherpa-onnx` v2.0.4 reflection API bugs in `KokoroTtsEngine`, wired `AgentLoopController.onSpeakPrompt` + **Test Kokoro Speak** button, updated `fetch_offline_bundle.*`, and added 3 JVM unit tests. |
| 03 | Camera / Mirage Vision Integration | [03-mirage-vision.md](03-mirage-vision.md) | Implemented | Added pure-Kotlin `RgbaFrameUtils` (stride-safe packing, rotation, JSON summarizer), upgraded `MirageController` with throttled live mode, one-shot `inspectOnce()`, and synchronous `closeCameraSession()` handoff, wired `inspect_camera` in `JarvisApp` (+ optional Kokoro readout), added **Vision Eyes (Mirage 2-bit)** card in `MainActivity`, and added 3 JVM unit tests. |
| 04 | Deep Brain Fallback & Persistent Dialect Learning | [04-fallback-and-dialect-memory.md](04-fallback-and-dialect-memory.md) | Implemented | Fixed `unloadFallbackModel()` in `jarvis_jni.cpp` to restore `needle3.cact` (+ any cleared resident model) after `cactus_reset()`, added `PrefixedAliasStore` backed by encrypted `JarvisApp.localStore`, wired `FallbackLlmManager` into `AgentLoopController.onFallback`, added **Deep Brain & Dialect Memory** card in `MainActivity`, and added 2 JVM unit tests. |
| 05 | On-Device Fixes (Mirage Buffer, Needle 3 Schema & Hinglish) | [05-on-device-fixes-needle-mirage.md](05-on-device-fixes-needle-mirage.md) | Implemented | Upgraded JNI output buffers from 4 KB to 64 KB (256 KB auto-retry), checked `cactus_init()` return code, switched `ToolRegistry` to proper Cactus 4 / Needle 3 JSON Schema with `triggers`, passed system facts to Needle 3 and `nullptr`/JSON options to Mirage, added `torch on`/`krr` dialect variants, and added `Raw Needle:` readout in `MainActivity`. |
| 06 | STT & Vision Quality + Raw Needle Fix | [06-stt-and-vision-quality.md](06-stt-and-vision-quality.md) | Implemented | Preserved real Needle 3 JSON in `lastRouteRaw`, added 300 ms pre-roll + adaptive noise floor to `VadChunker`, added command keyword biasing to `cactus_transcribe()`, added filtered high-confidence options to `cactus_describe()`, bilinearly resized camera frames to Mirage's native `512x512` stem, and enriched object `%` score + OCR text summaries. |
| 07 | Offline Whisper STT Upgrade (`sherpa-onnx`) | [07-whisper-stt-upgrade.md](07-whisper-stt-upgrade.md) | Implemented | Added zero-bloat `WhisperSttEngine` using the already-bundled `sherpa-onnx` v2.0.4 AAR (`EN` + `Auto→EN` translate modes, lazy load, `Unload` button, seamless Whistle fallback), auto-routed Whisper vs Kokoro zips + double-packed `.tar` detection in `ModelImporter`, added Devanagari Hindi commands + `\p{M}` regex fix in `DialectNormalizer`, and updated `fetch_offline_bundle.sh --with-whisper`. |
| 08 | Real-Device Fixes Round 2 (Needle, Kokoro, Mirage) | [08-real-device-fixes-round2.md](08-real-device-fixes-round2.md) | Implemented | Fixed `NeedleResponseParser` rejecting `"error_code": null`, switched `KokoroTtsEngine` playback to universal `PCM_16BIT` with empty/min-buffer guards, removed invalid `"description"` section from Mirage options (+ `-nan` sanitizer & `string` OCR field), and added Whisper noise tag filtering in `VoiceForegroundService`. |
| 09 | Persistent CI Signing, Flashlight & Mirage AE Warm-Up | [09-signing-flashlight-mirage-warmup.md](09-signing-flashlight-mirage-warmup.md) | Implemented | Added `DEBUG_KEYSTORE_BASE64` secret signing + dynamic `versionCode` in CI (ends package conflicts after one final reinstall), released CameraX before `setTorchMode`, added AE warm-up frame skip + luma check for `inspectOnce()`, lowered Mirage `conf` to `0.20`, broadened Mirage JSON keys, and added `Raw Mirage:` readout. |

## Next Step: CI Build & On-Device Verification
All 4 planned features are implemented and documented. Commit & push to GitHub to trigger `build-apk.yml` (runs all JVM unit tests, compiles `libjarvis_jni.so` + `arm64-v8a` APK, verifies zero network permissions via `aapt`, and publishes a new Release APK), then run the on-device checks from `plan.md`:
- **Airplane Mode Test:** Voice -> Needle 3 -> action / Mirage -> Kokoro loop with Wi-Fi and mobile data off.
- **Safety Gate Test:** Verify `PackageGuard` refuses reads/taps inside sensitive packages.
- **Memory Stability Test:** Confirm resident RSS stays `< 200 MB` and fallback unloads cleanly after 60s idle.
