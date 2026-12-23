# Feature 19 — Natural Speech, `mumma hi` Split Fix & Fuzzy Contact Matching

## Problem
On-device feedback on `build-24` revealed three concrete friction points:
1. Speaking naturally/fast failed — the user had to speak slowly and over-enunciate.
2. WhatsApp search treated the message body as part of the contact name on 2-word commands (e.g., `"open whatsapp and message mumma hi"` searched `"momma hi"` in WhatsApp).
3. Whisper misspellings of Indian names (e.g., `"mumma"` → `"momma"`, `"mars coli"` → `"Mars Koli"`) failed exact substring matching in WhatsApp search results.

## Root Causes & Changes
1. **Contact vs message split (`FastCommandMatcher.kt`):**
   - Previously, branch #2 (`words.size in 1..2`) ran before message splitting, turning every `"message <contact> <1-word-message>"` into a 2-word contact-only lookup.
   - Now tracks explicit contact-only phrasing (`"a person named"`, `"contact named"`, `"named"`) vs plain commands, and splits 2-word commands when the 2nd word is a greeting/message starter (`hi`, `hey`, `hello`, `yo`, `ok`, `thanks`, `bye`, `gm`, `gn`, `haan`, `nahi`, `kya`, `call`, `come`, etc.).
   - Explicit `"message a person named Mars Koli"` remains contact-only (`message=""`).
2. **Phonetic/fuzzy name matching & offline Contact Alias memory (`ContactNameMatcher.kt`, `JarvisAccessibilityService.kt`, `AndroidToolActionHandler.kt`, `JarvisApp.kt`):**
   - Added pure-Kotlin `ContactNameMatcher` normalizing Indian-English spelling variations (`o/u/a`, `c/k`, `v/w`, `ee/i`, `oo/u`, digraphs `ph/bh/dh/th/kh/gh/sh`, doubled letters, trailing silent `h`) plus Levenshtein distance scoring (`"momma"` → `"Mumma"` scores `90`).
   - Added `fuzzyContact = true` mode to `JarvisAccessibilityService.clickNodeByLabel()` (used for WhatsApp chats while keeping strict matching for UI buttons).
   - Added offline `ContactAliasResolver` persisted via `PrefixedAliasStore(kvBackend, "contact_alias::")` — **zero `READ_CONTACTS` permission**.
   - Added fallback split retry in `draftMessage()`: if a 2-word search with blank message returns no chat row, retries searching only the 1st word and moves the 2nd word into `message`.
   - Added 15-second auto-learn hook on `AccessibilityEvent.TYPE_VIEW_CLICKED` in WhatsApp: tapping the right chat after an unmatched search saves `spoken → tapped` offline.
   - Added inline **Contact Name Aliases** editor inside **Deep Brain & Dialect Memory** in `MainActivity.kt`.
3. **Natural conversational speech pipeline (`VoiceForegroundService.kt`, `SileroVadEngine.kt`, `VadChunker.kt`, `AudioPreprocess.kt`, `WhisperSttEngine.kt`):**
   - Added **`Mic DSP: Clean / Boost`** toggle (default **Clean**): stops stacking Android `NoiseSuppressor` + `AGC` + `AEC` on top of `AudioSource.VOICE_RECOGNITION` (which slurred fast consonants). Users in very loud outdoor areas can switch to **Boost** anytime.
   - Relaxed Silero VAD defaults (`threshold 0.50 → 0.40`, `minSilenceDurationSec 0.35 → 0.60`, `minSpeechDurationSec 0.20 → 0.15`) and RMS `VadChunker` defaults (`speechThresholdRms 450 → 380`, `silenceHangoverMs 400 → 550`, `preRollMs 300 → 400`) so natural pauses and softer syllables aren't clipped.
   - Added pure-Kotlin `AudioPreprocess.prepareForWhisper()`: prepends `100 ms` + appends `300 ms` silence margin and applies gentle clamped peak gain normalization (`targetPeak = 0.72f`, `maxGain = 3.5f`, skips noise below `0.04f`).
   - Scaled Whisper `numThreads` to `availableProcessors().coerceIn(2, 4)` for snappier decoding without extra RAM.

## Verification
- Unit tests added/updated:
  - `ContactNameMatcherTest.kt` (phonetic/fuzzy matching + alias persistence)
  - `AudioPreprocessTest.kt` (padding, quiet speech gain cap, hiss floor, hard cap)
  - `FastCommandMatcherTest.kt` (`"message mumma hi"`, `"message rahul hello"`, `"message a person named Mars Koli"`)
- Air-gap preserved: zero network, storage, or contacts permissions added.
