# 11 — App-Name Launcher, Camera Shutter & Short Confirm Fix

## Issues Observed on Device (`build-13`)
1. **`"Open the camera"` worked via reflex (`REFLEX_EXECUTE (1.00) | OK launch_app: Opened camera.`),** confirming the new instant reflex path works live on the phone.
2. **`"Open WhatsApp"` failed:**
   - Needle 3 correctly returned `launch_app({"package_name":"WhatsApp"})`, but with confidence `0.22` (`< 0.35`), triggering `FALLBACK`.
   - Even at high confidence, `AndroidToolActionHandler.launchApp` only checked `getLaunchIntentForPackage("WhatsApp")` plus hardcoded `"settings"` / `"camera"`, so display names like `"WhatsApp"` could never resolve to `com.whatsapp`.
3. **`"Click a photo"` failed:**
   - Needle 3 suppressed `click_node({"id":1})` (`function_calls: []`, `confidence: 0.06`).
   - `JarvisAccessibilityService.collectNodes` used `node.text?.toString() ?: node.contentDescription?.toString()`, so buttons with empty non-null `text=""` dropped their `contentDescription` (such as `"Shutter"` / `"Take photo"`).
4. **Noisy missing-fallback message:** When no fallback `.cact` model is imported, `FallbackLlmManager` printed `FALLBACK_LOAD_FAILED: Could not load fallback model at .../qwen3.5-2b-int4.cact.`.
5. **Short spoken confirmations:** `VoiceForegroundService.isNoiseHallucination` dropped all transcripts with length `<= 2`, which would discard `"no"`, `"ok"`, `"ha"`, `"ho"`, and `"ji"`.

## Changes Implemented
- **[`AppLaunchMatcher.kt`](../app/src/main/java/com/jarvis/core/agent/AppLaunchMatcher.kt) (new):** Pure-Kotlin offline matcher resolving spoken app names to installed launcher apps (exact package → exact label → compact no-space label → shortest prefix → shortest substring → package segment).
- **[`AndroidToolActionHandler.kt`](../app/src/main/java/com/jarvis/core/agent/AndroidToolActionHandler.kt):** Queries offline launcher apps via `PackageManager.queryIntentActivities` (already permitted by `<queries>` in `AndroidManifest.xml`, zero extra permissions) using `AppLaunchMatcher`, and implements `capturePhoto()` via `JarvisAccessibilityService.clickShutterButton()`.
- **[`JarvisAccessibilityService.kt`](../app/src/main/java/com/jarvis/core/service/JarvisAccessibilityService.kt):**
  - Fixed blank-text hiding `contentDescription` in `collectNodes` (`text.ifEmpty { desc }`).
  - Added `clickShutterButton()` respecting `PackageGuard`, matching shutter/take-photo/capture labels and resource IDs (excluding video/mode/flash/gallery/settings controls), with a camera-package-only centered-bottom fallback for unlabeled OEM shutter buttons.
- **[`ToolRegistry.kt`](../app/src/main/java/com/jarvis/core/agent/ToolRegistry.kt) & [`ToolExecutor.kt`](../app/src/main/java/com/jarvis/core/agent/ToolExecutor.kt):** Added `capture_photo` tool with default `ToolActionHandler.capturePhoto()` and dispatch.
- **[`FastCommandMatcher.kt`](../app/src/main/java/com/jarvis/core/agent/FastCommandMatcher.kt):**
  - Added `<1 ms` reflex matching for camera shutter phrases (`"click a photo"`, `"take a photo"`, `"capture photo"`, `"take a selfie"`, `"photo khicho"`, etc.).
  - Added safe `<1 ms` reflex matching for `"open/launch/start <app>"` (1–3 words, rejecting negations, compound phrases with `and`/`then`/etc., and ambiguous UI words like `menu`/`it`).
- **[`ConfidenceRouter.kt`](../app/src/main/java/com/jarvis/core/agent/ConfidenceRouter.kt) & [`AgentLoopController.kt`](../app/src/main/java/com/jarvis/core/agent/AgentLoopController.kt):** Guarded `capture_photo` under `PackageGuard` (including on the reflex path) and allowed auto-execution at `>= 0.35`.
- **[`FallbackLlmManager.kt`](../app/src/main/java/com/jarvis/core/agent/FallbackLlmManager.kt):** Emits a clear `NO_FALLBACK_MODEL` message when the fallback `.cact` file has not been imported yet.
- **[`VoiceForegroundService.kt`](../app/src/main/java/com/jarvis/core/service/VoiceForegroundService.kt):** Allows short length `<= 2` transcripts when recognized by `DialectNormalizer` as affirmative/negative replies.

## Tests Added / Updated
- **[`AppLaunchMatcherTest.kt`](../app/src/test/java/com/jarvis/core/AppLaunchMatcherTest.kt) (new)**
- **[`FastCommandMatcherTest.kt`](../app/src/test/java/com/jarvis/core/FastCommandMatcherTest.kt)**
- **[`ConfidenceRouterTest.kt`](../app/src/test/java/com/jarvis/core/ConfidenceRouterTest.kt)**
- **[`ToolExecutorTest.kt`](../app/src/test/java/com/jarvis/core/ToolExecutorTest.kt)**
- **[`AgentLoopControllerTest.kt`](../app/src/test/java/com/jarvis/core/AgentLoopControllerTest.kt)**

## Verification
- Verified via GitHub Actions CI (`.github/workflows/build-apk.yml`), running all JVM unit tests, building the signed `arm64-v8a` APK, and auditing zero network/storage permissions with `aapt`.
