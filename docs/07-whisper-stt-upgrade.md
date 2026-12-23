# Feature 07: Offline Whisper STT Upgrade (`sherpa-onnx` v2.0.4)

**Date:** 2026-12-23
**Status:** Implemented & Pushed (CI build verification pending)

## Goal
Add optional high-accuracy offline **Whisper** speech recognition (`whisper-base` / `whisper-base.en` / `whisper-small` int8) using the **already-bundled `sherpa-onnx` v2.0.4 AAR** (zero APK bloat, zero new dependencies, zero network/storage permissions), with seamless fallback to `whistle.cact`, Devanagari Hindi command handling, and automatic `.zip` routing.

## Verified `sherpa-onnx` v2.0.4 API
Checked directly against `k2-fsa/sherpa-onnx` `v2.0.4` `kotlin-api/OfflineRecognizer.kt` & `OfflineStream.kt`:
- `OfflineWhisperModelConfig(encoder, decoder, language, task, ...)`
- `OfflineModelConfig(whisper, tokens, numThreads, provider, ...)`
- `OfflineRecognizerConfig(modelConfig, ...)`
- `OfflineRecognizer(assetManager: AssetManager? = null, config: OfflineRecognizerConfig)`
- `stream.acceptWaveform(samples: FloatArray, sampleRate: Int)` -> `recognizer.decode(stream)` -> `recognizer.getResult(stream).getText()` -> `stream.release()`

## Changes Made
- **[`ModelPaths.kt`](../app/src/main/java/com/jarvis/core/storage/ModelPaths.kt):** Added `whisperDir(filesDir)` (`files/models/whisper/`) and `resolveWhisperFiles()` (prefers `*-encoder.int8.onnx` / `*-decoder.int8.onnx` over fp32).
- **[`ModelImporter.kt`](../app/src/main/java/com/jarvis/core/storage/ModelImporter.kt):**
  - Auto-detects Whisper `.zip` bundles (containing `*-encoder*.onnx` + `*-decoder*.onnx`) vs Kokoro `.zip` bundles and routes each into its own folder.
  - Cleans stale Whisper files when importing a new Whisper archive so encoder/decoder/tokens stay matched.
  - Routes loose `*-encoder*.onnx`, `*-decoder*.onnx`, `*-tokens.txt` files directly into `files/models/whisper/`.
  - Detects and warns clearly when a `.zip` contains a single unextracted `.tar`/`.bz2`/`.gz`/`.7z` archive.
- **[`WhisperSttEngine.kt`](../app/src/main/java/com/jarvis/core/audio/WhisperSttEngine.kt):** Lazy-loaded reflection adapter supporting:
  - **`EN` mode (`language="en"`, `task="transcribe"`):** best speed and accuracy for Indian English.
  - **`Auto→EN` mode (`language=""`, `task="translate"`):** auto-detects Hindi/regional speech and translates to English text for Needle 3.
  - Clean `release()` to reclaim RAM on demand.
- **[`VoiceForegroundService.kt`](../app/src/main/java/com/jarvis/core/service/VoiceForegroundService.kt):** Added `customTranscriber` hook + `activeEngine` readout (`WHISPER (EN)` / `WHISPER (Auto→EN)` / `WHISTLE`), falling back cleanly to `whistle.cact` whenever Whisper is absent, disabled, or fails to initialize.
- **[`DialectNormalizer.kt`](../app/src/main/java/com/jarvis/core/agent/DialectNormalizer.kt):** Fixed `EDGE_PUNCT` regex to preserve Unicode combining marks (`\p{M}`) so Devanagari vowel marks (`ो`, `ी`, `ं`, `ँ`) aren't stripped, and added core Devanagari Hindi commands and confirmations (`टॉर्च ऑन कर`, `कैमरा खोलो`, `हां`, `नहीं`, etc.).
- **[`JarvisApp.kt`](../app/src/main/java/com/jarvis/core/JarvisApp.kt) & [`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt):** Added singleton `whisperEngine`, Whisper status line in the Engine card, **Whisper / Whistle** toggle, **EN / Auto→EN** toggle, and **Unload** button in **Voice Ears**.
- **[`fetch_offline_bundle.sh`](../scripts/fetch_offline_bundle.sh):** Added optional `--with-whisper` flag downloading `sherpa-onnx-whisper-base.tar.bz2` and zipping it for 1-tap phone import.
- **Unit Tests:** Updated `ModelStorageTest.kt` (Whisper zip auto-routing, int8 preference, double-packed tar rejection) and `DialectNormalizerTest.kt` (Devanagari Hindi commands & confirmations).

## Model Download URLs (Verified HTTP 200)
- **Recommended (Multilingual — EN + Hindi):** https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.tar.bz2
- **English-only (sharper Indian EN):** https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.en.tar.bz2
- **Highest accuracy (heavier RAM ~500–800 MB):** https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-small.tar.bz2

Extract completely (`.tar.bz2` -> `.tar` -> folder), zip that folder into a `.zip`, and import via **Import Model (.cact, Kokoro/Whisper .zip)** in Lili.
