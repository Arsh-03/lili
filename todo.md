# Lili — Roadmap & Detailed Build Checklist (`todo.md`)

Air-gapped Android Kotlin + Jetpack Compose + C++ JNI AI agent (`arm64-v8a`, **NO `INTERNET` permission**, `CACTUS_TELEMETRY=0`, 8 GB RAM target).

> **Current baseline:** **`build-31`+** (Features `16`–`26` pushed; final 100% air-gapped tag). See [`docs/summary.md`](docs/summary.md) for the full changelog of completed features `01`–`26`. *(Air/hand gestures via MediaPipe Hands intentionally dropped to avoid 150–300 MB extra RAM and continuous battery/camera overhead.)*

---

## Non-Negotiable Constraints
- **100% Air-Gapped:** Zero `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, or external storage permissions in `app/src/main/AndroidManifest.xml`; zero networking dependencies in Gradle; audited by `aapt dump permissions` on every CI build.
- **Documentation per feature:** Every feature gets its own `docs/<NN>-<slug>.md` file and an index row in [`docs/summary.md`](docs/summary.md).
- **Secrets stay out of git:** Keystores remain in GitHub Actions Secrets (`DEBUG_KEYSTORE_BASE64`). Large model weights stay out of git and the APK (imported into app-private `files/models/`).
- **8 GB RAM discipline:** Never keep two heavy models (e.g. `whisper-base` + `whisper-small`, or `Mirage` camera + fallback LLM) resident at the same time.

---

## Phase 0 — Verify `build-18` On-Device (Do First)

Before adding new layers, confirm every core feature works reliably on the phone and collect any screenshots/readouts for tuning.

- [ ] **Install `build-18` in place** over `build-17` (verify models remain intact, no package conflict).
- [ ] **Voice Ears — Wake Gate & Hardware DSP**
  - [ ] Confirm `DSP:` shows hardware effects (`NS+AGC+AEC` or device-supported subset).
  - [ ] Say `"turn on flashlight"` **without** `"Lili"` → confirm `(ignored — say "Lili" first)` and flashlight stays off.
  - [ ] Say `"Hey Lili, turn on flashlight"` → confirm instant `REFLEX_EXECUTE (1.00)` with no Yes/No prompt.
  - [ ] Confirm casual talk in a noisy room does not keep capture stuck past `8s`.
- [ ] **Neural Silero VAD (`silero_vad.onnx`, 629 KB)**
  - [ ] Import `silero_vad.onnx` via **Import Model File**.
  - [ ] Confirm **Voice Ears** switches to `VAD: SILERO (silero ready)`.
  - [ ] Test command detection near fan/traffic noise and at arm's length.
- [ ] **WeSpeaker Voiceprint Lock**
  - [ ] Import `wespeaker_en_voxceleb_resnet34_LM.onnx` (25.3 MB) — or multilingual `3dspeaker_speech_eres2netv2_sv_zh-cn_16k-common.onnx` (68.1 MB).
  - [ ] Start Voice → tap **Enroll (3 clips)** → speak 3 short phrases → confirm Lock turns **ON** automatically.
  - [ ] Verify your own voice shows `MATCH (score)` and executes commands.
  - [ ] Verify a second person (or playback) shows `REJECTED (score < threshold)` and is blocked.
  - [ ] Tune threshold (`Thr: 0.60`) with `-` / `+` if needed and record the sweet spot for noisy rooms.
- [ ] **Adaptive `Whisper small` ↔ `base` Auto-Switcher**
  - [ ] Confirm `Whisper Tiers:` detects existing `base ✓`.
  - [ ] (Optional) Import `small-encoder.int8.onnx` + `small-decoder.int8.onnx` + `small-tokens.txt` as a `.zip` → verify `base ✓ | small ✓` both appear without overwriting `base`.
  - [ ] Verify `Auto` promotes to `small` at `≥ 2200 MB` free RAM, holds down to `1800 MB`, and demotes to `base` below `1800 MB`.
- [ ] **App Launch & Camera Shutter (`build-14` fixes)**
  - [ ] Test `"Hey Lili, open WhatsApp"` (and 2–3 other installed apps like YouTube/Instagram/Play Store).
  - [ ] Test `"Hey Lili, open the camera"` → `"Hey Lili, click a photo"` (check OEM camera shutter detection).
- [ ] **Quick Alias Learning**
  - [ ] Tap **Fix last heard** under a misheard transcript → save correction → verify next utterance resolves in `<1 ms`.
- [ ] **Pending Checks from Earlier Builds**
  - [ ] Test **Mirage Vision** (`inspectOnce()`) on a real object/person and capture `Raw Mirage:` readout if 0 objects are returned.
  - [ ] Test **Kokoro TTS** (**Test Kokoro Speak**) and confirm clean audible playback (`PCM_16BIT`).
  - [ ] Confirm idle/active **RAM baseline** (`Native RSS`, free MB) and battery usage.

---

## Phase 1 — Lazy / Pocket Mode & Commitment / Calendar Catcher (Feature 16)

Goal: When the phone sits in a pocket or on a desk, Lili **lazy-listens quietly**:
- Ignores background noise and casual speech unless called (`"Lili"` / `"Hey Lili"`).
- Distinguishes **your voice (`ME`)** from **other speakers (`OTHER`)** using the existing `SpeakerVerifierEngine`.
- Automatically detects promises/meetings spoken by **you** (e.g., *"I'll meet you tomorrow at 5 PM"*, *"kal 6 baje call karunga"*) and queues them locally as calendar events or reminders — zero cloud, zero internet.

### Detailed Tasks
- [ ] **1.1 Speaker Attribution Mode (`SpeakerLabel`)**
  - [ ] Extend `SpeakerVerifierEngine` to return a structured label: `OWNER` (matches enrolled voiceprint), `OTHER` (speech below threshold), or `UNENROLLED` (no voiceprint saved yet).
  - [ ] Keep **command execution** strictly fail-closed (`OWNER` only when Lock is ON).
  - [ ] Allow **Lazy Commitment Detection** to run only when `OWNER` speaks (prevents a third person's promises from filling your calendar).
- [ ] **1.2 Pure-Kotlin `CommitmentDetector.kt` + Time Parser (`app/src/main/java/com/jarvis/core/agent/`)**
  - [ ] Detect commitment intent phrases in English + Roman Hinglish + basic Devanagari:
    - English: `"i will meet"`, `"i'll meet"`, `"let's meet"`, `"remind me to"`, `"i promised"`, `"call you at"`, `"send it by"`, `"schedule a meeting"`.
    - Hinglish: `"kal milte hai"`, `"kal baje"`, `"yaad dila dena"`, `"meeting hai"`, `"call karunga"`, `"bhej dunga"`.
  - [ ] Extract relative date/time offline (using injected `Clock` / `LocalDateTime` so JVM tests are deterministic):
    - `"today"`, `"tonight"`, `"tomorrow"`, `"kal"`, `"parso"`, weekdays (`"monday"`..`"sunday"`).
    - Times (`"5 pm"`, `"5:30 pm"`, `"17:00"`, `"6 baje"`, `"morning"`, `"evening"`).
    - Duration default: `30 minutes` for meetings/calls, `0` (reminder) for tasks.
  - [ ] Extract concise title (strip filler words like `"hey"`, `"i will"`, `"tomorrow at 5 pm"`).
- [ ] **1.3 Encrypted `CommitmentStore.kt` (reuse `AliasKeyValueBackend`)**
  - [ ] Data model: `DetectedCommitment(id, title, rawText, startEpochMs, endEpochMs, speaker, status: PENDING | ADDED | DISMISSED, createdAtMs)`.
  - [ ] Cap stored history (e.g. last 50 items) and persist in encrypted `JarvisApp.localStore`.
  - [ ] Expose `StateFlow<List<DetectedCommitment>>` for Compose UI.
- [ ] **1.4 Offline Calendar & Reminder Integration (`AndroidCalendarHelper.kt`)**
  - [ ] **Safe default (zero extra dangerous permissions):** Launch Android's pre-filled Calendar insert intent (`Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)`) with `TITLE`, `BEGIN_TIME`, `END_TIME`, `DESCRIPTION`.
  - [ ] **Optional direct auto-add mode (later toggle):** If user explicitly grants `WRITE_CALENDAR` / `READ_CALENDAR`, insert directly into the primary local calendar via `CalendarContract.Events` with a reminder row in `CalendarContract.Reminders` (still zero network permissions).
  - [ ] Optional local reminder notification via `AlarmManager` + `BroadcastReceiver` for quick non-calendar reminders.
- [ ] **1.5 Pocket / Lazy Mode Power & Battery Guardrails**
  - [ ] Run **Silero VAD** first; skip Whisper transcription on non-speech frames.
  - [ ] Only invoke `CommitmentDetector` on transcripts that pass `SpeakerLabel.OWNER` (and are longer than ~3 words).
  - [ ] Add a **`Pocket / Lazy Mode`** toggle and status counter (e.g. `Pending commitments: 2`) in `MainActivity`.
  - [ ] Add OEM battery-optimization tip in UI (ColorOS/OxygenOS/Realme UI: set Battery → **Unrestricted** and lock app in Recents).
- [ ] **1.6 Unit Tests & Docs**
  - [ ] `CommitmentDetectorTest.kt` (English, Hinglish, relative dates, times, non-commitment false positives).
  - [ ] `CommitmentStoreTest.kt` (add, mark added, dismiss, cap eviction, persistence).
  - [ ] Document in `docs/16-lazy-pocket-commitments.md` and update `docs/summary.md`.

---

## Phase 2 — Floating Always-On-Screen Bubble / Focus Mode (Feature 17)

Goal: Gemini-style floating overlay button visible on top of any app. Touching the bubble enters **Focus Mode** (no wake word required) for fast commands or back-and-forth conversation, then drops cleanly back to **Lazy Mode**.

### Detailed Tasks
- [ ] **2.1 Manifest & Permission Flow**
  - [ ] Add `<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />` (still **zero** network permissions).
  - [ ] Add helper button in `MainActivity` checking `Settings.canDrawOverlays(context)` and opening `Settings.ACTION_MANAGE_OVERLAY_PERMISSION`.
- [ ] **2.2 `FloatingBubbleService.kt` (`app/src/main/java/com/jarvis/core/service/`)**
  - [ ] Lightweight `Service` managing a draggable `WindowManager` overlay view (`TYPE_APPLICATION_OVERLAY`).
  - [ ] Visual states:
    - **Idle / Lazy:** Small translucent orb (snaps to nearest screen edge).
    - **Focus (Hold-to-Talk):** Pulsing active ring while finger is held down; releases when lifted.
    - **Live Speech Mode (Double-tap or Tap toggle):** Stays in Focus Mode until tapped again or idle timeout (e.g., `15s` silence).
    - **Processing / Speaking:** Distinct indicator while Whisper/Needle/Kokoro runs.
  - [ ] Optional dismiss target (`X` zone at bottom of screen) to hide the bubble cleanly.
  - [ ] Remember last X/Y edge position in `localStore`.
- [ ] **2.3 Focus Mode Wiring in `VoiceForegroundService`**
  - [ ] Add `var focusModeActive: Boolean` (with automatic expiry timer as safety net).
  - [ ] When `focusModeActive == true`:
    - **Bypass `WakePhraseGate`** (since the user physically tapped/held the bubble).
    - Keep `SpeakerVerifierEngine` optional or configurable during Focus Mode (recommend keeping Lock ON for sensitive UI actions).
    - On release (hold-to-talk), immediately flush the current VAD buffer (`vadChunker.flush()` / Silero flush) so there is zero trailing silence delay!
- [ ] **2.4 Quick Transcript / Action Feedback Pill**
  - [ ] Optional compact auto-dismissing overlay toast next to the bubble showing what was heard and the executed action (e.g., `Flashlight ON`, `Opened WhatsApp`, or `Voice rejected`).
- [ ] **2.5 Lifecycle, Safety & Docs**
  - [ ] Cleanly remove overlay view in `onDestroy()` to avoid `WindowLeaked` crashes.
  - [ ] Add Bubble ON/OFF toggle in `MainActivity`.
  - [ ] Document in `docs/17-floating-bubble-focus-mode.md` and update `docs/summary.md`.

---

## Phase 3 — Pre-Trained Indian-English / Hindi Whisper Upgrade (Feature 18)

Goal: Replace generic `whisper-base` / `whisper-small` with an existing **open-source Indian-English / Hindi Whisper model** trained on hundreds of hours of Indian speech — without risking overfitting on small unlabeled WhatsApp voice notes.

### Detailed Tasks
- [ ] **3.1 Evaluate Candidate Checkpoints**
  - [ ] Survey Hugging Face for Apache/MIT-licensed Whisper checkpoints fine-tuned on Indian English / Hindi (e.g., Common Voice IN, FLEURS, Indic / VAANI datasets).
  - [ ] Check architecture compatibility with `sherpa-onnx` v2.0.4 (`base`/`small` encoder-decoder sizes are best for 8 GB phone CPU latency).
- [ ] **3.2 Colab Conversion Script (`scripts/convert_hf_whisper_to_sherpa_onnx.ipynb` or `.py`)**
  - [ ] Download selected Hugging Face Whisper checkpoint.
  - [ ] Export encoder/decoder to ONNX (`sherpa-onnx` official export script) + apply dynamic `int8` quantization.
  - [ ] Generate matching `*-tokens.txt` and zip strictly the 3 files (`*-encoder.int8.onnx`, `*-decoder.int8.onnx`, `*-tokens.txt`).
  - [ ] Validate locally in Python with `sherpa-onnx` on 5–10 test audio clips before transferring to the phone.
- [ ] **3.3 Benchmark Against Stock `whisper-base` / `whisper-small`**
  - [ ] Test set: 20 real phone commands (English + Indian accent + Hinglish + noisy background + arm's length).
  - [ ] Compare WER/command accuracy, decode latency (ms), and peak RAM (MB).
  - [ ] Drop winner into `files/models/whisper/small/` (so `WhisperTierSelector` keeps `base` as low-RAM fallback).
- [ ] **3.4 Optional Future Personal Fine-Tune (Only If Needed)**
  - [ ] Do **not** use unlabeled WhatsApp voice notes (pseudo-labeling trap + wrong audio style).
  - [ ] Instead, record 100–200 short commands with exact transcripts, mix with public Indian-accent data to avoid overfitting, and evaluate on held-out commands before importing.
- [ ] **3.5 Docs**
  - [ ] Document chosen checkpoint, license, benchmarks, and conversion steps in `docs/18-indian-english-whisper-model.md` and update `docs/summary.md`.

---

## Phase 4 — Personality, Voice & Live Speech Mode (Feature 19)

Goal: Give Lili a distinct conversational voice and persona once Focus Mode and STT are rock-solid.

### Detailed Tasks
- [ ] **4.1 Kokoro TTS Voice & Speed Controls**
  - [ ] Expose `sid` (speaker voice ID from `voices.bin`) and `speed` (`0.8x`–`1.3x`) in `KokoroTtsEngine.kt`.
  - [ ] Add voice preview button + dropdown/chips in `MainActivity`.
  - [ ] Persist chosen voice ID and speed in `localStore`.
- [ ] **4.2 Persona & Response Style**
  - [ ] Add editable system persona prompt (e.g., concise assistant, friendly buddy, Hinglish casual) with a small preset picker.
  - [ ] Keep system prompt compact (`< 150 tokens`) to respect fallback LLM context caps.
- [ ] **4.3 Hands-Free Conversational Loop (Focus Mode)**
  - [ ] Pause/mute microphone capture (or rely on AEC) while `KokoroTtsEngine.speak()` is playing so Lili doesn't hear herself and trigger loops.
  - [ ] Support simple barge-in when the user taps the floating bubble mid-speech (`ttsEngine.stop()`).
  - [ ] Add short spoken acknowledgments for reflex actions (optional toggle: silent vs chime vs voice).
- [ ] **4.4 Docs**
  - [ ] Document in `docs/19-persona-voice-and-speech-mode.md` and update `docs/summary.md`.

---

## Phase 5 — Optional Heavy Engine: `LiteRT-LM` (`Gemma 4 E2B`) (Feature 20)

Goal: Add Google AI Edge Eloquent's underlying runtime (`LiteRT-LM` + `gemma-4-E2B-it.litertlm`, ~2.58 GB) as an **optional, lazy-loaded** engine for:
- High-accuracy Indian-English/Hinglish **dictation & filler cleanup**
- Filling the **Deep Brain fallback** slot (solving `NO_FALLBACK_MODEL`)

### Detailed Tasks
- [ ] Check latest `LiteRT-LM` Android AAR compatibility and **verify zero `INTERNET` permission** via `aapt dump permissions`.
- [ ] Add `litert/` model subdir in `ModelPaths.kt` + importer support for `.litertlm`.
- [ ] Enforce strict RAM headroom gating (load only when free RAM allows; auto-unload after 60s idle or `onTrimMemory`).
- [ ] Keep `Silero VAD + Whisper base/small + WeSpeaker + <1 ms reflex` as the primary fast command path.
- [ ] Document in `docs/20-optional-litert-lm-gemma4.md` and update `docs/summary.md`.

---

## Phase 6 — Stability, Cleanup & Hardening (Ongoing)

- [ ] **Mirage Vision Tuning:** Once `Raw Mirage:` output is shared from the phone, tune confidence threshold / frame resize / prompt formatting if objects are still missed.
- [ ] **Alias Management UI:** Add delete button per saved alias in **Deep Brain & Dialect Memory** card (+ optional JSON export/import).
- [ ] **CI Workflow Maintenance:** Upgrade GitHub Actions pinned to Node 20 (`actions/checkout@v4`, `actions/setup-java@v4` → `v5`, `upload-artifact@v4`, `setup-gradle@v4`, `action-gh-release@v2`).
- [ ] **End-to-End Airplane Mode & Soak Test (`plan.md`):**
  - [ ] Full voice → Whisper → Needle/Reflex → Action / Mirage → Kokoro test with Wi-Fi and mobile data OFF.
  - [ ] `PackageGuard` safety verification inside banking/UPI/password manager apps.
  - [ ] 30-minute Pocket Mode battery & RAM soak test (`Native RSS` stable, no leaks, no kills).

---

## Completed Baseline (`build-1` → `build-18`)

| # | Feature | Doc |
| :--- | :--- | :--- |
| 01 | Core Voice → Action Loop (Needle 3 → Hands) | [`docs/01-voice-action-loop.md`](docs/01-voice-action-loop.md) |
| 02 | Offline Storage Migration & Kokoro TTS | [`docs/02-kokoro-tts-and-storage.md`](docs/02-kokoro-tts-and-storage.md) |
| 03 | Camera / Mirage Vision Integration | [`docs/03-mirage-vision.md`](docs/03-mirage-vision.md) |
| 04 | Deep Brain Fallback & Persistent Dialect Memory | [`docs/04-fallback-and-dialect-memory.md`](docs/04-fallback-and-dialect-memory.md) |
| 05 | On-Device Fixes (Mirage Buffer, Needle 3 Schema & Hinglish) | [`docs/05-on-device-fixes-needle-mirage.md`](docs/05-on-device-fixes-needle-mirage.md) |
| 06 | STT & Vision Quality + Raw Needle Fix | [`docs/06-stt-and-vision-quality.md`](docs/06-stt-and-vision-quality.md) |
| 07 | Offline Whisper STT Upgrade (`sherpa-onnx`) | [`docs/07-whisper-stt-upgrade.md`](docs/07-whisper-stt-upgrade.md) |
| 08 | Real-Device Fixes Round 2 (Needle, Kokoro, Mirage) | [`docs/08-real-device-fixes-round2.md`](docs/08-real-device-fixes-round2.md) |
| 09 | Persistent CI Signing, Flashlight & Mirage AE Warm-Up | [`docs/09-signing-flashlight-mirage-warmup.md`](docs/09-signing-flashlight-mirage-warmup.md) |
| 10 | Instant Reflex Path & Lower Voice Latency | [`docs/10-instant-reflex-and-latency.md`](docs/10-instant-reflex-and-latency.md) |
| 11 | App-Name Launcher, Camera Shutter & Short Confirm Fix | [`docs/11-app-launch-and-camera-shutter.md`](docs/11-app-launch-and-camera-shutter.md) |
| 12 | Wake Phrase Gate, Hardware DSP & Noise-Safe VAD | [`docs/12-wake-gate-dsp-and-noise-vad.md`](docs/12-wake-gate-dsp-and-noise-vad.md) |
| 13 | Neural Silero VAD & One-Tap `"Fix last heard"` UI | [`docs/13-silero-vad-and-quick-alias.md`](docs/13-silero-vad-and-quick-alias.md) |
| 14 | WeSpeaker Voiceprint Lock (Only My Voice) | [`docs/14-wespeaker-voiceprint-lock.md`](docs/14-wespeaker-voiceprint-lock.md) |
| 15 | Adaptive `Whisper small` ↔ `base` RAM Auto-Switcher | [`docs/15-adaptive-whisper-switcher.md`](docs/15-adaptive-whisper-switcher.md) |
| 16 | Multi-Step Execution, Global Actions & Draft Messaging | [`docs/16-multi-step-and-global-actions.md`](docs/16-multi-step-and-global-actions.md) |
| 17 | Heads-Up Yes / No Confirmation Notification | [`docs/17-confirmation-notification.md`](docs/17-confirmation-notification.md) |
| 18 | Multi-Step Fixes, Smart Search & Contact Parsing | [`docs/18-multistep-fixes-and-search.md`](docs/18-multistep-fixes-and-search.md) |
| 19 | Natural Speech, `mumma hi` Split Fix & Fuzzy Contact Matching | [`docs/19-natural-speech-and-contact-matching.md`](docs/19-natural-speech-and-contact-matching.md) |
| 20 | Floating Always-On-Screen Bubble (Focus Mode) | [`docs/20-floating-focus-bubble.md`](docs/20-floating-focus-bubble.md) |
| 21 | WhatsApp DP-Skip, Composer Paste Fallback & Group Chat Routing | [`docs/21-whatsapp-dp-composer-and-group-chat.md`](docs/21-whatsapp-dp-composer-and-group-chat.md) |
| 22 | Offline Deep Brain via `LiteRT-LM` (`Gemma 4 E2B`) + Chat & Cleanup | [`docs/22-litert-lm-deep-brain-chat.md`](docs/22-litert-lm-deep-brain-chat.md) |
| 23 | Real Signing Fix, Lag Elimination, Backup/Restore & 1-Tap Folder Import | [`docs/23-signing-fix-lag-and-backup.md`](docs/23-signing-fix-lag-and-backup.md) |
| 24 | Smart Notification Inbox, `RemoteInput` Quick-Reply, VIP Reminders & Widget | [`docs/24-smart-notification-inbox-and-widget.md`](docs/24-smart-notification-inbox-and-widget.md) |
