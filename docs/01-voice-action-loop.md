# Feature 01: Core Voice -> Action Loop (Needle 3 -> Hands)

**Date:** 2026-12-23
**Status:** Implemented (manifest audit passed; JVM unit test run blocked locally by Maven Central HTTP 429 — ready for CI)

## Goal
Connect the existing speech capture (`VoiceForegroundService`), dialect normalizer (`DialectNormalizer`), safety router (`ConfidenceRouter`), and accessibility service (`JarvisAccessibilityService`) into a working offline voice/text -> Needle 3 -> action execution loop. Also fix a node-ID alignment bug in the accessibility tree pruner and add an interactive test harness card in `MainActivity`.

## Changes Made

### 1. Fixed Accessibility Node-ID Alignment Bug & Thread Safety
- **[`NodePruner.kt`](../app/src/main/java/com/jarvis/core/service/NodePruner.kt):** Added `sourceIndex: Int = -1` to `PrunedNode` and populated it with each node's original index in `rawNodes`.
- **[`JarvisAccessibilityService.kt`](../app/src/main/java/com/jarvis/core/service/JarvisAccessibilityService.kt):** Rebuilt `nodeMap` using `prunedNode.sourceIndex` instead of the compacted loop index `i`, preventing `clickNode(id)` and `inputText(id, text)` from targeting the wrong UI element whenever empty or non-interactive container nodes are pruned. Guarded `nodeMap` reads/writes with `nodeLock` so main-thread accessibility events and IO-thread agent commands cannot race.

### 2. Added Pure-Kotlin Needle 3 Response Parser
- **[`NeedleResponseParser.kt`](../app/src/main/java/com/jarvis/core/agent/NeedleResponseParser.kt):** Added a zero-dependency JSON parser/serializer (`MiniJson`) and `NeedleResponseParser` so response parsing stays 100% JVM unit-testable without `org.json` mocking or external libraries.
  - Handles `function_calls` / `tool_calls`, `arguments` / `args` (object or stringified JSON), and `confidence` / `score`.
  - Missing confidence defaults safely to `0.50` (confirmation gate, never blind auto-execute).
  - Native `error_code`, `ok: false`, empty, or malformed outputs return an empty call list with `0.0` confidence.

### 3. Added Tool Execution Layer
- **[`ToolExecutor.kt`](../app/src/main/java/com/jarvis/core/agent/ToolExecutor.kt):** Pure-Kotlin `ToolActionHandler` interface, `ToolExecutionResult`, and `ToolExecutor` validator/dispatcher for all 7 `ToolRegistry` primitives (`launch_app`, `click_node`, `click_xy`, `input_text`, `scroll_screen`, `inspect_camera`, `toggle_system`).
- **[`AndroidToolActionHandler.kt`](../app/src/main/java/com/jarvis/core/agent/AndroidToolActionHandler.kt):** Offline Android backend:
  - `launch_app`: uses `PackageManager.getLaunchIntentForPackage()` with fallback intents for `settings` and `camera`.
  - `click_node`, `click_xy`, `input_text`, `scroll_screen`: enforces `PackageGuard` and delegates to `JarvisAccessibilityService.instance`.
  - `toggle_system`: toggles rear flashlight via `CameraManager.setTorchMode()`, and opens the corresponding Android Settings panel for `wifi`, `bluetooth`, and `dnd` (respecting modern Android restrictions).
  - `inspect_camera`: exposes an `onInspectCamera` callback hook (reports honestly until the Vision feature wires `MirageController`).
- **[`AndroidManifest.xml`](../app/src/main/AndroidManifest.xml):** Added a `<queries>` entry for `MAIN`/`LAUNCHER` intents so `launch_app` has package visibility on Android 11+ (`targetSdk = 35`) with **zero network permissions**.

### 4. Added Agent Loop Orchestrator & App Wiring
- **[`AgentLoopController.kt`](../app/src/main/java/com/jarvis/core/agent/AgentLoopController.kt):** Thread-safe controller exposing `StateFlow<AgentLoopState>` (last command, decision, raw route output, pending confirmation prompt, action result, and rolling 10-entry history).
  - Resolves pending `yes/no` confirmations (including Belgaum Hindi/Marathi/Kannada responses via `DialectNormalizer`) before routing new commands.
  - Exposes `confirmPending()` and `cancelPending()` helpers for tap-based confirmation before Kokoro TTS is enabled.
- **[`JarvisApp.kt`](../app/src/main/java/com/jarvis/core/JarvisApp.kt):** Instantiates `agentController` with fresh screen snapshots from `JarvisAccessibilityService`, wires `VoiceForegroundService.dialectNormalizer`, and assigns `VoiceForegroundService.onTranscript` to run on `agentScope` (`Dispatchers.IO`) so microphone capture stays non-blocking.
- **[`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt):**
  - Displays `Normalized:` under `Last Transcript:` whenever `DialectNormalizer` rewrites an utterance.
  - Added an **Agent Loop (Needle 3 -> Hands)** card with a command test input box, **Run Command** button, **Confirm (Yes)** / **Cancel (No)** buttons when pending, decision/result readouts, and recent action log.

### 5. Unit Tests Added/Updated
- Updated **[`NodePrunerTest.kt`](../app/src/test/java/com/jarvis/core/NodePrunerTest.kt)** to verify `sourceIndex` tracking.
- Added **[`NeedleResponseParserTest.kt`](../app/src/test/java/com/jarvis/core/NeedleResponseParserTest.kt)** (3 tests).
- Added **[`ToolExecutorTest.kt`](../app/src/test/java/com/jarvis/core/ToolExecutorTest.kt)** (2 tests).
- Added **[`AgentLoopControllerTest.kt`](../app/src/test/java/com/jarvis/core/AgentLoopControllerTest.kt)** (3 tests).

## Verification
- **Manifest Air-Gap Check:** `PASS: zero network permissions` (`INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` absent).
- **Local Gradle Unit Tests:** `gradle :app:testDebugUnitTest` exited during first-time dependency resolution with Maven Central `HTTP 429 Too Many Requests` (`jsr305-3.0.2.pom`). Run via GitHub Actions CI (`build-apk.yml`) to execute unit tests and produce the updated `arm64-v8a` APK.

## Air-Gap & Safety Check
- Zero network permissions (`INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`) added.
- `PackageGuard` enforced both in `ConfidenceRouter` and again inside `AndroidToolActionHandler` / `JarvisAccessibilityService`.
- Unrecognized or malformed Needle 3 responses never execute blindly.
- Missing confidence scores require explicit confirmation (`0.50`).

## Remaining / Follow-Up Hooks
- `onSpeakPrompt` in `AgentLoopController` is ready to connect to `KokoroTtsEngine.speak()` (Feature 02).
- `onInspectCamera` in `AndroidToolActionHandler` is ready to connect to `MirageController` (Feature 03).
- `FallbackToLlm` branch is ready to connect to `FallbackLlmManager` + encrypted `AliasStore` persistence (Feature 04).
