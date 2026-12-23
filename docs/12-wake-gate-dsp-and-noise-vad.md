# 12 — Wake Phrase Gate, Hardware Audio DSP & Noise-Safe VAD

## User-Reported Issues
1. **Accidental triggers during normal conversation:** Speaking to someone else (e.g. mentioning `"turn on flashlight"`) executed commands immediately because continuous listening had no wake word enabled.
2. **Stuck listening in noisy places:** Background noise (fan, traffic, chatter) kept `VadChunker` active up to `29.5s` (`maxClipMs = 29_500`), preventing commands from registering until the noise stopped.
3. **Weak audio from a distance:** `VoiceForegroundService` did not attach Android's hardware `NoiseSuppressor`, `AutomaticGainControl`, or `AcousticEchoCanceler`.
4. **Whisper spacing typos:** Phrases like `"flash light"`, `"wi fi"`, `"blue tooth"` missed exact reflex rules.

## Changes Implemented
- **[`WakePhraseGate.kt`](../app/src/main/java/com/jarvis/core/agent/WakePhraseGate.kt) (new):**
  - Pure-Kotlin wake gate requiring `"Lili"` / `"Hey Lili"` / `"OK Lili"` (including common Whisper spellings `lily`, `lilly`, `leeli`, `lilee`, `lilli`, and Devanagari `लीली`/`लिली`) before executing commands.
  - Default **ON** during continuous listening; bypassed automatically while answering a pending Yes/No confirmation or typing commands manually.
- **[`VoiceForegroundService.kt`](../app/src/main/java/com/jarvis/core/service/VoiceForegroundService.kt):**
  - Attached hardware `NoiseSuppressor` (NS), `AutomaticGainControl` (AGC), and `AcousticEchoCanceler` (AEC) to `AudioRecord.audioSessionId` (when supported by device hardware) and released them cleanly on stop.
  - Lowered voice-service `VadChunker` `maxClipMs` from `29_500 ms` to **`8_000 ms`** so noisy rooms never trap capture for half a minute.
  - Routed both Whisper and Whistle transcripts through `dispatchRecognizedText()` applying `WakePhraseGate` and showing `(ignored — say "Lili" first)` in `Normalized:` when blocked.
  - Added `dspStatus` and `wakeRequired` to `VoiceServiceState` plus `setWakeRequired(Boolean)`.
- **[`VadChunker.kt`](../app/src/main/java/com/jarvis/core/audio/VadChunker.kt):**
  - Slowly adapts `noiseFloorRms` upward during sustained steady energy (`> 3s`, `< 5x` current floor) so constant background hum naturally drops below threshold.
- **[`FastCommandMatcher.kt`](../app/src/main/java/com/jarvis/core/agent/FastCommandMatcher.kt):**
  - Collapsed Whisper spacing typos: `"wi fi"` → `"wifi"`, `"flash light"` → `"flashlight"`, `"blue tooth"` → `"bluetooth"`.
- **[`JarvisApp.kt`](../app/src/main/java/com/jarvis/core/JarvisApp.kt) & [`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt):**
  - Wired `isConfirmationPending` bypass callback and enabled wake gate by default.
  - Added `DSP:` + `Mode:` readout and **`Wake: "Lili" ✓`** / **`Direct`** toggle buttons in the **Voice Ears** card.

## Tests Added / Updated
- **[`WakePhraseGateTest.kt`](../app/src/test/java/com/jarvis/core/WakePhraseGateTest.kt) (new):** Verifies wake variants, Devanagari, wake-only detection, and rejection of casual conversation.
- **[`VadChunkerTest.kt`](../app/src/test/java/com/jarvis/core/VadChunkerTest.kt):** Verifies sustained steady background noise flushes within the `8s` cap.

## Next Recommended Upgrades (Requires Small Offline Models)
- **Speaker Verification (Voiceprint Lock):** Enroll 3–5 short clips locally via `sherpa-onnx` `SpeakerEmbeddingExtractor` (e.g., `wespeaker_en_voxceleb_resnet34_LM.onnx`, ~25 MB, or multilingual 3D-Speaker ERes2NetV2) so only your voice can execute commands.
- **Neural VAD (`silero_vad.onnx`, ~0.6 MB):** Replace RMS energy gating with speech-vs-noise neural detection via `sherpa-onnx` for noisy environments.
- **Indian-Accent / Hindi Accuracy:** Upgrade to `whisper-small` int8 (~244 MB, heavier RAM/CPU) or a GPU-fine-tuned Indic Whisper checkpoint converted to ONNX; add in-app custom alias learning for recurring mishears.
