# Feature 25 — Keyboard-Mic Dictation, Persona & Kokoro Voice Picker, Bubble Polish & App Health

## Goal
Turn Lili into a responsive, daily-driver offline assistant by pairing any phone keyboard mic (e.g., Gboard offline Indian English/Hindi) with `Gemma 4 E2B` cleanup, adding customizable persona & Kokoro TTS voice/speed controls with mic-mute + tap barge-in, finishing Floating Bubble polish, and exposing a compact App Health card.

## Air-Gap Guarantee
- **Zero `INTERNET`, `ACCESS_NETWORK_STATE`, or `ACCESS_WIFI_STATE` permissions.**
- Zero extra dangerous permissions (`AppHealthHelper` uses `Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`).

## Changes Made
1. **Persistent Assistant Settings** ([`AssistantSettingsStore.kt`](../app/src/main/java/com/jarvis/core/storage/AssistantSettingsStore.kt))
   - Encrypted storage via `AliasKeyValueBackend` for Kokoro `speakerId` (`0..53`), `speed` (`0.8x..1.3x`), `PersonaPreset` (`CONCISE`, `BUDDY`, `HINGLISH_CASUAL`), custom persona override prompt, saved floating bubble X/Y edge position, and `pocketLazyMode` flag (ready for Feature 26).
2. **Keyboard-Mic Dictation & Cleanup Pipeline** ([`DictationPipeline.kt`](../app/src/main/java/com/jarvis/core/agent/DictationPipeline.kt), [`DictateActivity.kt`](../app/src/main/java/com/jarvis/core/DictateActivity.kt))
   - Translucent overlay dialog (`Theme.JarvisDialog` in [`themes.xml`](../app/src/main/res/values/themes.xml)) that auto-focuses the input box for immediate keyboard-mic dictation.
   - Calls `LiteRtLmEngine.cleanAndInterpret()` when a `.litertlm` model is present/loaded, falling back instantly to `DictationPipeline.offlineFallback()` (filler stripping + `DialectNormalizer`).
   - 1-tap **Run Intent**, **Save Note**, and **Add Reminder** actions (persisted via `JarvisApp.saveDictatedNote` / `addDictatedReminder`, upgraded into encrypted Vault stores in Feature 26).
   - Reachable from MainActivity's **Dictate & Clean** card, the persistent voice notification's **Dictate** button, and the Floating Bubble's **`⌨`** badge.
3. **Kokoro TTS Voice/Speed, Mic Mute & Instant Barge-In** ([`KokoroTtsEngine.kt`](../app/src/main/java/com/jarvis/core/audio/KokoroTtsEngine.kt), [`VoiceForegroundService.kt`](../app/src/main/java/com/jarvis/core/service/VoiceForegroundService.kt))
   - Added `defaultSpeakerIdProvider`, `defaultSpeedProvider`, `@Volatile isSpeaking`, `onSpeakingChanged`, and deadlock-free `stop()` backed by `CountDownLatch` + `AudioTrack.pause()/flush()/stop()`.
   - Ambient microphone capture in `VoiceForegroundService` skips frames and resets VAD chunkers while `ttsSpeaking` is true to stop self-trigger loops.
   - Added **Persona & Voice (Kokoro TTS)** card in [`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt) with **Test Voice** and **Stop Speech**.
4. **Persona Wiring in `LiteRT-LM`** ([`LiteRtPromptHelper.kt`](../app/src/main/java/com/jarvis/core/agent/LiteRtPromptHelper.kt), [`LiteRtLmEngine.kt`](../app/src/main/java/com/jarvis/core/agent/LiteRtLmEngine.kt))
   - Added `personaPromptProvider` injecting the active persona into `chat()`, `cleanAndInterpret()`, `draftReplyIfLoaded()`, and `generate()`.
   - Automatically resets `chatConversation` when the persona changes so tone updates apply on the next message.
5. **Floating Bubble Polish** ([`FloatingBubbleService.kt`](../app/src/main/java/com/jarvis/core/service/FloatingBubbleService.kt))
   - Persists snapped left/right edge X/Y coordinates across restarts.
   - Shows a bottom **`✕`** drag-to-dismiss target while dragging.
   - Adds a compact **`⌨`** dictate badge corner button launching `DictateActivity`.
   - Tapping the bubble while Kokoro speaks triggers instant barge-in (`ttsEngine.stop()`) with a blue `■` speaking indicator.
   - Adds `FloatingBubbleService.showFeedbackPill(text)` auto-dismissing overlay pill wired to Focus Mode, barge-in, confirmations, and command results.
6. **App Health & OEM Survival Card** ([`AppHealthHelper.kt`](../app/src/main/java/com/jarvis/core/ui/AppHealthHelper.kt), [`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt))
   - Displays live status + 1-tap **Fix** Settings links for Accessibility, Notification Access, Overlay, Microphone, and Battery Optimization (`Unrestricted` vs `Optimized`).

## Tests Added
- [`AssistantSettingsTest.kt`](../app/src/test/java/com/jarvis/core/storage/AssistantSettingsTest.kt)
- [`DictationPipelineTest.kt`](../app/src/test/java/com/jarvis/core/agent/DictationPipelineTest.kt)
