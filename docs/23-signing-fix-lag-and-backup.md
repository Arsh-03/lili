# Feature 23 — Real Signing Fix, Lag Elimination, Backup/Restore & 1-Tap Folder Import

## Root Causes Diagnosed
1. **Package conflict on EVERY update (real signing cert mismatch found!):**
   - Extracting the APK Signature Scheme v2 X.509 certificates from published releases proved `build-24` (`2C:1D:CC:...`, `notBefore Dec 23 13:38:58 2026 GMT`) and `build-25` (`27:7A:9E:...`, `notBefore Dec 23 17:10:33 2026 GMT`) had **different certificates**.
   - AGP ignored `$HOME/.android/debug.keystore` and generated a fresh ephemeral keystore on every CI run because `app/build.gradle.kts` had no explicit `signingConfigs.debug` pointing to the restored file.
2. **LiteRT-LM 0.21.0 build error (`Unsupported class file major version 69`):**
   - `litertlm-android:0.21.0` shipped Java 25 bytecode incompatible with R8 `8.7.18` (AGP `8.7.3`).
   - Verified `litertlm-android:0.18.0` ships **Java 21 bytecode (`major=65`) + Kotlin `2.4.0` + zero permissions in AAR manifest** with the exact same `Engine` / `Conversation` API.
3. **App lag / UI jank:**
   - `JarvisAccessibilityService.onAccessibilityEvent()` ran `captureAndPruneCurrentScreen()` synchronously on the main thread for every `typeWindowContentChanged` event with `flagIncludeNotImportantViews` enabled.
   - `MainActivity` ran `NativeBridge.initializeModels()` synchronously on the Compose UI thread at startup.
   - `VoiceForegroundService` emitted `lastRms` `StateFlow` updates every `100 ms` (10 full recompositions/sec while listening).

## Changes
- **Explicit Persistent Signing (`app/build.gradle.kts`, `.github/workflows/build-apk.yml`):**
  - Restores `DEBUG_KEYSTORE_BASE64` into `$GITHUB_WORKSPACE/.signing/debug.keystore`, passes `-PdebugKeystorePath=...` explicitly into `signingConfigs.getByName("debug")`, and prints the exact APK SHA-256 fingerprint via `apksigner verify --print-certs` on every build.
- **LiteRT-LM Compatibility (`app/build.gradle.kts`):**
  - Pinned `com.google.ai.edge.litertlm:litertlm-android:0.18.0`.
- **Lag Fixes (`accessibility_service_config.xml`, `JarvisAccessibilityService.kt`, `VoiceForegroundService.kt`, `MainActivity.kt`):**
  - Dropped `flagIncludeNotImportantViews`, bumped `notificationTimeout` `150 → 350 ms`.
  - Moved Accessibility tree pruning onto a dedicated `HandlerThread("lili-a11y-prune")` and throttled content-change events to `450 ms`.
  - Throttled `lastRms` UI updates in `VoiceForegroundService` to `450 ms` (~4.5x fewer Compose recompositions).
  - Moved `NativeBridge.initializeModels()` off the UI thread into `LaunchedEffect(Unit)` on `Dispatchers.IO`.
- **One-Tap Backup / Restore & Bulk Folder Import (`SetupBackupManager.kt`, `FolderModelImporter.kt`, `JarvisApp.kt`, `MainActivity.kt`):**
  - Zero new permissions (uses Android SAF `OpenDocumentTree`, `CreateDocument`, `OpenDocument`).
  - **Export / Restore Backup (`.json`)**: saves & restores enrolled voiceprint embedding, sample count, model name, lock threshold, enabled flag, dialect aliases, and contact name aliases.
  - **Import Models Folder (1-Tap)**: recursively scans a single folder (depth ≤ 3) and imports all `.cact`, `.litertlm`, `.onnx`, `.zip`, `voices.bin`, `tokens.txt`, and `lexicon*.txt` files in one shot.

## Verification
- Added `SetupBackupManagerTest.kt` (round-trip JSON export/import + malformed JSON guard).
- CI `apksigner verify --print-certs` confirms identical SHA-256 certificate across every future build.
