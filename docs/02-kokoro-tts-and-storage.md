# Feature 02: Offline Storage Migration & Kokoro TTS

**Date:** 2026-12-23
**Status:** Implemented (manifest + script checks passed; JVM unit test run awaits CI due to earlier Maven Central HTTP 429 on this VM)

## Goal
Move model storage off `/sdcard/JarvisModels/...` (blocked on Android 11+ scoped storage without storage permissions) into app-private `<filesDir>/models/`, add 1-tap Kokoro-82M import (`.zip` or loose files), fix `sherpa-onnx` v2.0.4 Kotlin reflection signatures, and wire spoken confirmation prompts + a **Test Kokoro Speak** button.

## Key Bugs Caught & Fixed (sherpa-onnx v2.0.4)
Verified directly against `k2-fsa/sherpa-onnx` `v2.0.4` `kotlin-api/Tts.kt`:
1. **Wrong config class name:** The previous code looked up `OfflineKokoroModelConfig`; v2.0.4 defines `OfflineTtsKokoroModelConfig`.
2. **Wrong `OfflineTts` constructor signature:** The previous code looked up `OfflineTts(Context, OfflineTtsConfig)`; v2.0.4 defines `OfflineTts(assetManager: AssetManager? = null, config: OfflineTtsConfig)`. Passing `null` tells `sherpa-onnx` to load directly from filesystem paths inside `filesDir`.
3. **Hardcoded `espeak-ng-data` check & deprecated `dataDir`:** v2.0.4 marks `dataDir` deprecated in favor of `lexicon` (or `phonemeCodepoints`), so resolution now accepts `model.int8.onnx` or `model.onnx`, plus either `espeak-ng-data/` or `lexicon-us-en.txt` / `lexicon.txt` (passing whichever exists).
4. **Silent init failures:** Exposed `lastError` and `missingItems()` so the UI reports the exact missing files or underlying exception instead of hiding it.

## Changes Made

### 1. Centralized App-Private Storage & Safe Importer
- **[`ModelPaths.kt`](../app/src/main/java/com/jarvis/core/storage/ModelPaths.kt):** Pure-Kotlin single source of truth under `<filesDir>/models/` (`kokoro/`, `fallback/`), plus `resolveKokoroFiles()` and `isFallbackCactName()`.
- **[`ModelImporter.kt`](../app/src/main/java/com/jarvis/core/storage/ModelImporter.kt):** Pure-Kotlin importer routing:
  - Resident `*.cact` -> `files/models/`
  - Fallback `*.cact` (`qwen`/`gemma`/`fallback` in filename) -> `files/models/fallback/`
  - `*.onnx`, `voices.bin`, `tokens.txt`, `lexicon*.txt` -> `files/models/kokoro/`
  - `*.zip` -> safely extracts into `files/models/kokoro/`, stripping a single wrapper folder (e.g., `kokoro-int8-en-v0_19/`) and rejecting zip-slip paths (`..` / absolute paths).

### 2. Kokoro Engine & Singleton App Wiring
- **[`KokoroTtsEngine.kt`](../app/src/main/java/com/jarvis/core/audio/KokoroTtsEngine.kt):** Switched default directory to `ModelPaths.kokoroDir(context.filesDir)`, fixed v2.0.4 reflection signatures, added thread locking around lazy init/playback/release, ensured `AudioTrack.release()` runs in `finally`, and exposed `missingItems()` + `lastError`.
- **[`FallbackLlmManager.kt`](../app/src/main/java/com/jarvis/core/agent/FallbackLlmManager.kt):** Added `FallbackConfig.defaultModelPath(filesDir)` pointing to `files/models/fallback/qwen3.5-2b-int4.cact` (keeping legacy `DEFAULT_MODEL_PATH` constant for existing JVM unit tests).
- **[`JarvisApp.kt`](../app/src/main/java/com/jarvis/core/JarvisApp.kt):** Calls `ModelPaths.ensureDirectories(filesDir)`, creates one singleton `ttsEngine`, and wires `AgentLoopController.onSpeakPrompt` to call `ttsEngine.speak(prompt)` on `agentScope` (`Dispatchers.IO`).

### 3. UI & Offline Bundle Scripts
- **[`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt):**
  - Reuses `app.ttsEngine` (avoids loading Kokoro twice).
  - Runs file/zip import asynchronously on `agentScope` so large zip extraction never blocks the UI thread.
  - Shows exact missing Kokoro files (`Kokoro missing: ...`) or `Kokoro Error: ...` when `INIT_FAILED`.
  - Renamed import button to **Import Model / Kokoro (.cact, .zip, .onnx)** and added **Test Kokoro Speak**.
  - Updated **Re-Check State** to refresh `ttsMissing`.
- **[`fetch_offline_bundle.sh`](../scripts/fetch_offline_bundle.sh) & [`fetch_offline_bundle.ps1`](../scripts/fetch_offline_bundle.ps1):** Now also download `kokoro-int8-en-v0_19.tar.bz2` from the official `k2-fsa/sherpa-onnx` `tts-models` release, repackage it as `kokoro-int8-en-v0_19.zip`, and push all files to `/sdcard/Download/` for 1-tap import inside Lili.

### 4. Unit Tests Added
- **[`ModelStorageTest.kt`](../app/src/test/java/com/jarvis/core/ModelStorageTest.kt):** 3 pure-JVM tests verifying Kokoro file resolution (`lexicon-us-en.txt` and `espeak-ng-data/`), file routing (`models/`, `fallback/`, `kokoro/`, skip invalid), wrapper-folder zip extraction, and zip-slip rejection.

## Verification
- **Manifest Check:** `PASS: zero network and zero storage permissions` (`INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `MANAGE_EXTERNAL_STORAGE` absent).
- **Bundle Script Syntax:** `bash -n scripts/fetch_offline_bundle.sh` -> `PASS`.
- **Unit Tests:** Local Gradle run was previously blocked by Maven Central `HTTP 429`; run GitHub Actions CI (`build-apk.yml`) to execute all unit tests and build the APK.

## How to Test on Device
1. Run `./scripts/fetch_offline_bundle.sh` (or `.ps1` on Windows), or download `kokoro-int8-en-v0_19.tar.bz2` from `k2-fsa/sherpa-onnx` releases and zip the extracted folder.
2. Open Lili -> tap **Import Model / Kokoro (.cact, .zip, .onnx)** -> pick `kokoro-int8-en-v0_19.zip`.
3. Confirm `Kokoro TTS: READY`, then tap **Test Kokoro Speak**.
