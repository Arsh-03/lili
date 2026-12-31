# Feature 32 — Voice Understanding Focus, Gemma 4 E2B Streaming Fix & Kokoro TTS Fix

## Problems Diagnosed from On-Device Screenshots
1. **Gemma 4 E2B (`LOADED`, sent `"hi"`, no reply bubble):**
   - `ensureLoadedOnOwnerThread()` overwrote `isBusy = true / status = "THINKING"` with `readDiskState()` (`isBusy = false / status = "LOADED"`), hiding live generation progress.
   - `ChatTabContent` masked `ERROR`/`THINKING` behind `LOADED` whenever `isLoaded == true`.
   - Synchronous `sendMessage()` gave no token feedback on slow CPU prefill and had no `Stop` button or timeout.
2. **Kokoro TTS (`"Kokoro generated 0 audio samples."`):**
   - `FolderModelImporter` skipped `espeak-ng-data/` subdirectories (`phontab`, `phonindex`, dicts) completely when importing a folder instead of a `.zip`.
   - `KokoroTtsEngine` didn't verify `phontab`, clamp `speakerId` to `numSpeakers()`, retry alternate `dataDir`/`lexicon`/`lang` configs, or reset cached failure state on re-import.
3. **Voice Understanding (`"Open and tick gravity."` instead of `"Open Antigravity"`):**
   - `FastCommandMatcher` rejected `"open and tick gravity"` because `"and"` was unconditionally in `LAUNCH_STOP_WORDS`.
   - `AppLaunchMatcher` lacked joined-word phonetic + Levenshtein fuzzy matching for Whisper syllable splits.

## Changes
- **Gemma 4 E2B Streaming & Diagnostics (`LiteRtLmEngine.kt`, `MainActivity.kt`):**
  - Re-asserts `THINKING` after model load so UI stays honest.
  - Streams live tokens via `sendMessageAsync()` with a `"Thinking..."` placeholder bubble, `90s` timeout, **`Stop`** button (`cancelGeneration()`), non-thought `Message.channels` fallback, one-shot fallback without `thinkingConfig`, lower default `maxNumTokens = 1024`, and error bubbles directly in chat.
  - Shows real `status` (`LOADING`, `THINKING`, `CLEANING`, `ERROR`, `LOADED`, `READY`, `NO MODEL`) in the Chat status pill.
- **Kokoro TTS & `espeak-ng-data/` Preservation (`FolderModelImporter.kt`, `ModelPaths.kt`, `KokoroTtsEngine.kt`):**
  - `FolderModelImporter` preserves full `espeak-ng-data/...` directory trees during 1-tap SAF folder import.
  - `KokoroResolvedFiles` validates `espeak-ng-data/phontab`.
  - `KokoroTtsEngine` switches to proper Kotlin setters, adds `KokoroTextSanitizer`, clamps `speakerId` to `numSpeakers()`, retries `espeak`, `espeak+en-us`, `espeak+lexicon`, and `lexicon+en-us` configs on `0` samples, resets cache on re-import, and reports actionable diagnostics if still failing.
- **Voice-First Understanding Upgrade (`AppLaunchMatcher.kt`, `FastCommandMatcher.kt`, `AndroidToolActionHandler.kt`, `MainActivity.kt`):**
  - Added joined-word phonetic + Levenshtein fuzzy app matching (`AppMatch` with score & reason): `"and tick gravity"` → **`Antigravity`**, `"auntie gravity"` → **`Antigravity`**, `"whats up"` → **`WhatsApp`**, `"spot if i"` → **`Spotify`**.
  - Updated `FastCommandMatcher` to allow up to 4 words in `open <app>` and only reject `"and"` when followed by a command verb (`open youtube and message ...` stays blocked).
  - `AndroidToolActionHandler` reports honest match reasons (`matched 'and tick gravity' via fuzzy phonetic, 84%`).
  - Added **Voice Ears Quick Controls** (`Wake "Lili"/Direct`, `Whisper/Whistle`, `EN/Auto→EN`), **`Heard → Understood`** trace, **`Re-Run`**, and **`Fix & Teach Lili` → `Save & Run`** right on **Home**.

## Tests
- Extended `AppLaunchMatcherTest.kt` and `FastCommandMatcherTest.kt`.
- Added `KokoroDiagnosticsTest.kt`.
