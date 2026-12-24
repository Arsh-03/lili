# Feature 29 — `LiteRT-LM 0.19.1` Fix for Gemma 4 E2B & Compact Chip UI Fix

## Issues Reported (On-Device `build-37` Screenshots)
1. **Gemma 4 E2B failed to load (`Failed to open tflite_weights:tf_lite_embedder: No such file or directory`):**
   - Verified the user's file size (`2366.9 MB` / `2,481,831,936 bytes`) matches Hugging Face `litert-community/gemma-4-E2B-it-litert-lm` `main` exactly (not a bad download).
   - Upstream repacked `gemma-4-E2B-it.litertlm` into **LiteRT-LM format `1.9.0`** with external `TFLiteWeights` sections, which `litertlm-android:0.18.0` cannot read — requiring **`0.19.1`+**.
2. **Crushed/blank pill buttons in Settings → Persona & Voice & Chat:**
   - Material 3 `OutlinedButton`'s default `24.dp` horizontal padding squeezed compact 3–7 button rows so `"Concise"` / `"Hinglish"` / `"Speak ✓"` wrapped, Voice ID overflowed off-screen, and the 6 Speed buttons collapsed to empty ovals.
   - Tapping **Test Voice** inside Settings gave no visible error/status feedback.

## Fixes Applied
- **Upgraded `litertlm-android` `0.18.0` → `0.19.1`** ([`app/build.gradle.kts`](../app/build.gradle.kts)):
  - Verified directly from Google Maven: **zero permissions** in AAR manifest, **Java 21 bytecode (`major=65`)** compatible with AGP `8.7.3` / R8 `8.7.18` / Kotlin `2.4.0`, and identical `Engine`/`EngineConfig`/`Backend.CPU`/`ConversationConfig`/`ThinkingConfig` API.
- **Added `LiliChipButton`** ([`LiliComponents.kt`](../app/src/main/java/com/jarvis/core/ui/components/LiliComponents.kt)): compact single-line pill (`maxLines = 1, softWrap = false`, `8.dp` horizontal padding, clean active teal highlight).
- **Updated compact rows across [`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt):**
  - **Persona & Voice:** `Concise`/`Buddy`/`Hinglish`, Voice ID (`-`, `0`, `3`, `11`, `20`, `28`, `+` all visible without clipping), Speed (`0.8x`–`1.3x` in 2 clean rows of 3), live Kokoro status pill, and visible **Test Voice / Stop** feedback & error messages.
  - **Chat, Inbox, Import & Voice Ears:** Switched `Speak`/`Clear`/`Unload`, `Tasks`/`Notes`/`Memory`, `15m`/`30m`/`60m`, `Auto`/`Base`/`Small`, `Wake`/`Direct`, `DSP Clean`/`Boost`, `Whisper`/`Whistle`, and `EN`/`Auto→EN`/`Unload` to `LiliChipButton`.
