# Lili — Roadmap & Detailed Build Checklist (`todo.md`)

Offline-first Android Kotlin + Jetpack Compose + C++ JNI AI agent (`arm64-v8a`, `CACTUS_TELEMETRY=0`, 8 GB RAM target).

> **Current baseline:** **Features `01`–`27` implemented.**
> - **Final 100% air-gapped release (zero `INTERNET` permission):** **`build-33`** (Feature 26, commit `aba5764`).
> - **Single-app Online MCP release (default `OFF`, approval-gated HTTPS):** **Feature 27** (latest `main`).
> - **Persistent signing SHA-256:** `5d830bdc9109466ab24a394b3c787ce74807e602b07c65f2ef548499e034bef2`
>
> See [`docs/summary.md`](docs/summary.md) for the complete changelog of Features `01`–`27`. *(Air/hand gestures via MediaPipe Hands intentionally dropped to avoid 150–300 MB extra RAM and continuous battery/camera overhead.)*

---

## Privacy & Architecture Constraints
- **Air-Gap / Offline-First:** Features `01`–`26` (`build-33`) have zero `INTERNET`, `ACCESS_NETWORK_STATE`, or `ACCESS_WIFI_STATE`. Feature `27` adds **only** `android.permission.INTERNET`, gated behind Master **`Online Mode: OFF/ON`** (default **`OFF`**) + mandatory per-call **Approve / Deny** using pure JDK `HttpURLConnection` (HTTPS-only, SSRF-blocked, zero OkHttp/Retrofit/analytics SDKs).
- **Documentation per feature:** Every feature has `docs/<NN>-<slug>.md` and an index row in [`docs/summary.md`](docs/summary.md).
- **Secrets stay out of git:** Keystores remain in GitHub Actions Secrets (`DEBUG_KEYSTORE_BASE64`). Large model weights stay out of git and the APK (imported into app-private `files/models/`).
- **8 GB RAM discipline:** Never keep two heavy models resident simultaneously; auto-unload on `onTrimMemory` and manual unload buttons.

---

## Phase 0 — On-Device Verification (Manual Testing)

Run these on your phone once you install the latest APK (`build-33` for 100% air-gapped, or Feature 27 build for single-app with default-OFF Online Mode):

- [ ] **Install in place** over previous persistent-signed build (confirm no package conflict & models stay intact).
- [ ] **App Health Card:** Verify Accessibility, Notification Access, Overlay, Microphone, and Battery Survival (`Unrestricted`) are all green.
- [ ] **Voice Ears — Wake Gate, DSP & Voiceprint Lock**
  - [ ] Confirm `"turn on flashlight"` without `"Lili"` is ignored; `"Hey Lili, turn on flashlight"` runs instantly.
  - [ ] Enroll WeSpeaker voiceprint (3 clips), verify own voice `MATCH` and second voice `REJECTED`.
  - [ ] Confirm **Adaptive Whisper** detects `base` / `small` tiers correctly.
- [ ] **Smart Notification Inbox & Widget (Feature 24)**
  - [ ] Receive a WhatsApp/Telegram/SMS message → confirm heads-up `Send`/`Deny`/`Later 15m` banner and Home-Screen widget update.
  - [ ] Confirm banking/UPI/OTP notifications are skipped cleanly.
  - [ ] Add a VIP contact (e.g. `Mumma`) + timeout (`15/30/60m`) and verify unreplied reminder fires.
- [ ] **Dictate & Clean + Persona + Kokoro TTS + Bubble (Feature 25)**
  - [ ] Tap `⌨` on the floating bubble (or **Open Dictate & Clean**) → use Gboard offline EN-IN/Hindi mic → **Clean & Interpret** → **Run Intent / Save Note / Remind**.
  - [ ] Test Kokoro `sid`/speed picker, Persona presets (`Concise` / `Buddy` / `Hinglish`), mic mute while speaking, and bubble tap barge-in.
  - [ ] Drag bubble to bottom `✕` to dismiss and confirm position persists on reopen.
- [ ] **Offline Local MCP Vault & Pocket Mode (Feature 26)**
  - [ ] Enable **Pocket / Lazy Mode**, say a commitment (e.g. `"I will call Rahul tomorrow at 5 pm"`), verify it lands in **Tasks** and opens pre-filled Calendar on 1-tap.
  - [ ] Test **Export Backup** (v2) → includes voiceprint, aliases, VIP, Vault, persona, and Kokoro voice/speed.
- [ ] **Online MCP Mode (Feature 27, if installed)**
  - [ ] Confirm **Online Mode** starts **OFF** and blocks requests until toggled **ON**.
  - [ ] Run a Web Search → verify exact URL/no-private-data confirmation card appears → test **Deny** and **Approve**.
- [ ] **Pending Earlier Checks**
  - [ ] Share `Raw Mirage:` readout if vision still misses objects on real camera scenes.
  - [ ] Full Airplane Mode smoke test & 30-minute Pocket Mode battery/RAM soak.

---

## Phase 1 — Lazy / Pocket Mode & Commitment / Calendar Catcher (Implemented in Feature 26)
- [x] **1.1 Speaker Attribution Mode (`SpeakerLabel`)** — `OWNER` / `OTHER` / `UNENROLLED` + `classifyLabel()` in `SpeakerVerifierEngine.kt`.
- [x] **1.2 Pure-Kotlin `CommitmentDetector.kt`** — English + Hinglish trigger phrases + deterministic `Clock`-injected relative date/time parser.
- [x] **1.3 Encrypted `CommitmentStore.kt` (+ `NotesStore`, `MemoryStore`)** — `AliasKeyValueBackend` + `MiniJson`, capped history, `StateFlow`, v2 backup.
- [x] **1.4 Offline Calendar & Alarm Integration (`AndroidCalendarHelper.kt`)** — Zero-permission pre-filled `CalendarContract` insert + `AlarmClock` alarm/timer intents.
- [x] **1.5 Pocket / Lazy Mode Controls** — Toggle in **Voice Ears** + App Health battery optimization check; runs `CommitmentDetector` only on `OWNER` speech (`> 3` words).
- [x] **1.6 Unit Tests & Docs** — `CommitmentDetectorTest.kt`, `VaultStoresTest.kt`, `LocalMcpRegistryTest.kt`, `docs/26-offline-local-mcp-vault-and-commitments.md`.

---

## Phase 2 — Floating Always-On-Screen Bubble / Focus Mode (Implemented in Features 20 & 25)
- [x] **2.1 Manifest & Permission Flow** — `SYSTEM_ALERT_WINDOW` + 1-tap Overlay settings check in App Health card.
- [x] **2.2 `FloatingBubbleService.kt`** — Idle/Listening/Recording/Speaking states, hold-to-talk, tap toggle, edge snap, persisted X/Y position, bottom `✕` drag-to-dismiss target, and `⌨` dictate badge.
- [x] **2.3 Focus Mode Wiring in `VoiceForegroundService`** — Single-mic 15s buffer bypassing wake gate & VAD cutoffs with instant decode on release.
- [x] **2.4 Quick Action Feedback Pill** — Auto-dismissing `FloatingBubbleService.showFeedbackPill(text)`.
- [x] **2.5 Lifecycle, Safety & Docs** — Clean view teardown in `onDestroy()`, `docs/20-floating-focus-bubble.md`, `docs/25-dictation-persona-tts-and-bubble-polish.md`.

---

## Phase 3 — Pre-Trained Indian-English / Hindi Whisper Upgrade
- [x] **App-Side Support:** Unprefixed `encoder/decoder.int8.onnx` Whisper support (`ModelPaths`, Feature 21) + adaptive `base` ↔ `small` RAM switcher (Feature 15) + Gboard offline EN-IN/Hindi dictation pipeline (Feature 25).
- [ ] **Optional External Benchmark (User/Colab):** Download/benchmark `ippocode/indic-asr-onnx` (`whisper-small-hi`) vs stock `whisper-base`/`small` on 20 real phone commands. *(Skipped heavy Python conversion scripts per plan.)*

---

## Phase 4 — Personality, Voice & Live Speech Mode (Implemented in Feature 25)
- [x] **4.1 Kokoro TTS Voice & Speed Controls** — `sid` (`0..53`), speed (`0.8x..1.3x`), preview/stop buttons, persisted in `AssistantSettingsStore`.
- [x] **4.2 Persona & Response Style** — `CONCISE` / `BUDDY` / `HINGLISH_CASUAL` presets + editable custom override wired to `LiteRtLmEngine`.
- [x] **4.3 Hands-Free Loop Guards** — Ambient mic mute while `KokoroTtsEngine.isSpeaking` + instant `ttsEngine.stop()` bubble-tap barge-in.
- [x] **4.4 Docs** — `docs/25-dictation-persona-tts-and-bubble-polish.md`.

---

## Phase 5 — `LiteRT-LM` (`Gemma 4 E2B`) Deep Brain & Cleanup (Implemented in Features 22, 25 & 26)
- [x] Pinned `litertlm-android:0.18.0` (Java 21 bytecode, Kotlin `2.4.0`, zero permissions in AAR manifest).
- [x] `files/models/litert/` `.litertlm` importer routing + 1-tap Folder Import.
- [x] Strict RAM headroom gating + manual/trim unload + single-thread owner lifecycle.
- [x] Multi-turn `chat()`, `cleanAndInterpret()`, `draftReplyIfLoaded()`, persona & Vault memory context injection.
- [x] Dictate & Clean overlay (`DictateActivity`) with instant offline fallback when unloaded.

---

## Phase 6 — Stability, Cleanup & Single-App Online MCP (Implemented in Features 23, 24 & 27)
- [x] **Persistent Signing & Lag Fixes (Feature 23):** Explicit `signingConfigs.debug` + `-PdebugKeystorePath` + `apksigner` SHA-256 verification; `HandlerThread` pruning + `450 ms` throttling + async `initializeModels`.
- [x] **Alias Management & Backup/Restore v2 (Features 23 & 26):** Delete buttons per alias + SAF JSON backup/restore covering voiceprint, aliases, VIP, Vault, persona, and Kokoro voice/speed.
- [x] **Smart Notification Inbox & Widget (Feature 24):** `LiliNotificationListenerService` (`PackageGuard` + OTP filter), `RemoteInput`, heads-up banner, `AppWidgetProvider`, VIP reminders.
- [x] **Single-App Online MCP, Default OFF (Feature 27):** Master toggle (default `OFF`), per-call Approve/Deny, pure `HttpURLConnection`, HTTPS-only, SSRF host blocking, DuckDuckGo search, Web Fetch, Google Workspace OAuth Client ID scaffold (no hardcoded secrets).
- [x] **CI Workflow Maintenance (Feature 27):** Upgraded to Node 24-native actions (`checkout@v7`, `setup-java@v6`, `setup-android@v4`, `setup-gradle@v6`, `upload-artifact@v7`, `action-gh-release@v3`) + strict permission & zero-analytics dependency audit.
- [ ] **Mirage Vision Tuning (Blocked on user input):** Waiting for on-device `Raw Mirage:` readout.
- [ ] **End-to-End On-Device Soak Test:** Execute Phase 0 checklist on physical device.

---

## Completed Features Index (`01` → `27`)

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
| 25 | Keyboard-Mic Dictation, Persona & Kokoro Picker, Bubble Polish & App Health | [`docs/25-dictation-persona-tts-and-bubble-polish.md`](docs/25-dictation-persona-tts-and-bubble-polish.md) |
| 26 | Offline Local MCP Vault, Commitments, Pocket Mode & Backup v2 (**Final Air-Gapped**) | [`docs/26-offline-local-mcp-vault-and-commitments.md`](docs/26-offline-local-mcp-vault-and-commitments.md) |
| 27 | Single-App Online MCP (Default OFF, Approval-Gated) & Phase 6 Cleanup | [`docs/27-online-mcp-and-phase6-cleanup.md`](docs/27-online-mcp-and-phase6-cleanup.md) |
