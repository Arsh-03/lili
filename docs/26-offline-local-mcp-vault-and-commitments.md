# Feature 26 — Offline Local MCP Vault (Memory, Notes, Commitments & Calendar/Alarms)

## Goal
Give Lili a strictly offline, encrypted personal memory layer and commitment tracker — exposing Notes, Memory, Commitments, Calendar/Alarms, and Smart Inbox replies through one unified local MCP JSON tool registry, plus Pocket/Lazy Mode guarded by `SpeakerLabel`.

## Air-Gap Milestone
This release is the **final 100% air-gapped build** (`NO android.permission.INTERNET`, `ACCESS_NETWORK_STATE`, or `ACCESS_WIFI_STATE`). Feature 27 adds `INTERNET` strictly behind an opt-in Master `Online Mode: OFF/ON` toggle (default `OFF`).

## Changes Made
1. **Encrypted Vault Stores** ([`VaultStores.kt`](../app/src/main/java/com/jarvis/core/vault/VaultStores.kt))
   - `NotesStore` (cap 100), `MemoryStore` (`FACT` / `PREFERENCE` / `PERSON`, cap 100, keyword relevance `buildPromptContext()`), and `CommitmentStore` (cap 50, `PENDING` / `ADDED` / `DISMISSED`, duplicate suppression).
   - Reuses encrypted `AliasKeyValueBackend` + pure-Kotlin `MiniJson` (zero `org.json` dependency).
2. **English + Hinglish Commitment Detector** ([`CommitmentDetector.kt`](../app/src/main/java/com/jarvis/core/vault/CommitmentDetector.kt))
   - Detects promises & reminders (`I will`, `let's meet`, `call karunga`, `bhej dunga`, `milte hai`, `yaad dila`, etc.), ignores `<= 3` word utterances.
   - Deterministic `java.time.Clock`-injected relative date/time parser (`today`/`aaj`, `tonight`/`aaj raat`, `tomorrow`/`kal`, `parso`, weekdays, `5:30 pm`, `17:00`, `6 baje`, `subah`/`shaam`/`raat`).
3. **Zero-Permission Calendar & Alarm Intents** ([`AndroidCalendarHelper.kt`](../app/src/main/java/com/jarvis/core/vault/AndroidCalendarHelper.kt))
   - Pre-filled `Intent.ACTION_INSERT` (`CalendarContract.Events.CONTENT_URI`), `AlarmClock.ACTION_SET_ALARM`, and `AlarmClock.ACTION_SET_TIMER`.
4. **Unified Local MCP Tool Registry** ([`LocalMcpRegistry.kt`](../app/src/main/java/com/jarvis/core/vault/LocalMcpRegistry.kt))
   - Exposes 16 local JSON tools (`notes_*`, `memory_*`, `commitments_*`, `calendar_create_event`, `alarm_set`, `timer_set`, `inbox_list`, `inbox_reply`).
   - Wired `memoryStore.buildPromptContext(query, notesStore)` into `LiteRtLmEngine.chat()` and `cleanAndInterpret()`.
   - Wired `DictateActivity`'s **Save Note** and **Add Reminder** buttons directly into `NotesStore` and `CommitmentStore`.
5. **Pocket / Lazy Mode + `SpeakerLabel`** ([`SpeakerVerifierEngine.kt`](../app/src/main/java/com/jarvis/core/audio/SpeakerVerifierEngine.kt), [`VoiceForegroundService.kt`](../app/src/main/java/com/jarvis/core/service/VoiceForegroundService.kt))
   - Added `SpeakerLabel` (`OWNER` / `OTHER` / `UNENROLLED`) and `classifyLabel()`.
   - When **Pocket / Lazy Mode** is enabled, ambient non-wake speech is only passed to `CommitmentDetector` when `SpeakerLabel == OWNER`.
6. **Backup & Restore v2** ([`SetupBackupManager.kt`](../app/src/main/java/com/jarvis/core/storage/SetupBackupManager.kt))
   - Upgraded to `BACKUP_VERSION = 2` (backwards-compatible with v1), adding VIP list + timeout, notes, memory, commitments, persona preset/custom prompt, and Kokoro `speaker_id`/speed.
7. **UI Updates** ([`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt))
   - Added **Local MCP Vault (Offline)** card with **Tasks** (1-tap **Add to Calendar** / **Dismiss**), **Notes**, and **Memory** tabs.
   - Added **Pocket / Lazy Mode** toggle in **Voice Ears**.

## Tests Added / Updated
- [`CommitmentDetectorTest.kt`](../app/src/test/java/com/jarvis/core/vault/CommitmentDetectorTest.kt)
- [`VaultStoresTest.kt`](../app/src/test/java/com/jarvis/core/vault/VaultStoresTest.kt)
- [`LocalMcpRegistryTest.kt`](../app/src/test/java/com/jarvis/core/vault/LocalMcpRegistryTest.kt)
- Extended [`SetupBackupManagerTest.kt`](../app/src/test/java/com/jarvis/core/SetupBackupManagerTest.kt)
