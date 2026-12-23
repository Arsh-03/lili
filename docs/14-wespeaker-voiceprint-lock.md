# 14 — WeSpeaker Voiceprint Lock (Only My Voice Executes Commands)

## Goal
Prevent third parties from triggering phone actions (e.g. `"Hey Lili, turn on flashlight"` or confirming sensitive actions) by verifying each spoken command against an **encrypted on-device voiceprint** using the already-bundled `sherpa-onnx` v2.0.4 AAR (`SpeakerEmbeddingExtractor`).

## Changes Implemented
- **[`VoiceprintMath.kt`](../app/src/main/java/com/jarvis/core/audio/VoiceprintMath.kt) (new):** Pure-Kotlin L2 normalization, cosine similarity, centroid averaging across multiple enrollment clips, and compact serialization.
- **[`VoiceprintStore.kt`](../app/src/main/java/com/jarvis/core/audio/VoiceprintStore.kt) (new):** Persists the voiceprint centroid, enrolled sample count, model signature, lock toggle, and match threshold (`0.40..0.85`, default `0.60`) inside encrypted `JarvisApp.localStore` via `AliasKeyValueBackend`.
- **[`SpeakerVerifierEngine.kt`](../app/src/main/java/com/jarvis/core/audio/SpeakerVerifierEngine.kt) (new):**
  - Uses `javap`-verified `sherpa-onnx-2.0.4.aar` signatures:
    - `SpeakerEmbeddingExtractorConfig(String model, int numThreads, boolean debug, String provider)` (4-arg constructor — `model` has no setter)
    - `SpeakerEmbeddingExtractor(AssetManager?, SpeakerEmbeddingExtractorConfig)`
    - `createStream()` → `acceptWaveform(float[], 16000)` → `inputFinished()` → `isReady()` → `compute()` → `release()`
  - 3-clip enrollment state machine (averages normalized embeddings into a centroid and auto-enables Lock).
  - **Fail-closed** verification when Lock is ON (blocks if missing model, model changed, clip too short, extraction error, or cosine score below threshold).
- **[`ModelPaths.kt`](../app/src/main/java/com/jarvis/core/storage/ModelPaths.kt) & [`ModelImporter.kt`](../app/src/main/java/com/jarvis/core/storage/ModelImporter.kt):**
  - Added app-private `files/models/speaker/` directory, `resolveSpeakerModelFile()`, and `isSpeakerFileName()`.
  - Routes `wespeaker*`, `3dspeaker*`, `eres2net*`, `titanet*`, `campplus*`, and `*speaker*.onnx` files straight into `speaker/`.
- **[`VoiceForegroundService.kt`](../app/src/main/java/com/jarvis/core/service/VoiceForegroundService.kt) & [`JarvisApp.kt`](../app/src/main/java/com/jarvis/core/JarvisApp.kt):**
  - During enrollment, captures clips directly into `speakerVerifier.consumeEnrollmentClip()` without running Whisper.
  - On normal commands, runs speaker verification right after `WakePhraseGate` passes and **before** `onTranscript` executes (zero wasted CPU on ignored background chatter).
  - Added live `speakerStatus`, `speakerLockEnabled`, and `speakerEnrollRemaining` to `VoiceServiceState`.
- **[`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt):**
  - Added **`Voiceprint Lock (Only My Voice)`** card with model status, enrollment progress, **`Enroll (3 clips)`**, **`Clear`**, **`Lock: ON ✓ / OFF`**, and threshold **`-` / `+`** controls.

## Tests Added / Updated
- **[`VoiceprintTest.kt`](../app/src/test/java/com/jarvis/core/VoiceprintTest.kt) (new):** Verifies owner vs stranger cosine similarity, centroid averaging, persistence, threshold clamping, toggle, and clear.
- **[`ModelStorageTest.kt`](../app/src/test/java/com/jarvis/core/ModelStorageTest.kt):** Verifies `wespeaker_en_voxceleb_resnet34_LM.onnx` imports into `speaker/` and resolves cleanly.

## Verified Offline Speaker Models (Import Directly — No Zip Needed)
- **Recommended (25.3 MB, 256-dim):**
  `https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/wespeaker_en_voxceleb_resnet34_LM.onnx`
- **Optional multilingual alternative (68.1 MB, 192-dim, Apache-2.0):**
  `https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2netv2_sv_zh-cn_16k-common.onnx`

*(Note: upstream GitHub release tag is spelled `speaker-recongition-models`.)*

## Verification
- API signatures verified against `sherpa-onnx-2.0.4.aar` via `javap`; tests, APK build, and `aapt` air-gap audit run on GitHub Actions CI.
