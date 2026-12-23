# Feature 03: Camera / Mirage Vision Integration

**Date:** 2026-12-23
**Status:** Implemented (manifest check passed; JVM unit test run awaits CI due to earlier Maven Central HTTP 429 on this VM)

## Goal
Connect `MirageController` to the `inspect_camera(query)` Needle 3 tool and add live/one-shot vision controls in `MainActivity`, while fixing frame padding, orientation, CPU contention, and asynchronous teardown bugs that would otherwise corrupt Mirage OCR or violate Sequential Camera Handoff.

## Key Bugs Caught & Fixed
1. **Row-stride padding corruption:** CameraX `OUTPUT_IMAGE_FORMAT_RGBA_8888` buffers often include extra row padding (`rowStride > width * 4`). Previously `analyzeProxy()` passed raw `buffer.remaining()` bytes straight into `jarvis_jni.cpp` (which expects tightly packed `width * height * 4` pixels). Fixed with `RgbaFrameUtils.packRgbaTightly()`.
2. **Portrait rotation mismatch:** Phone camera sensors deliver rotated frames (commonly 90°). Added `RgbaFrameUtils.rotateRgba()` so Mirage receives upright pixels for OCR and spatial grounding.
3. **Unthrottled live frame spam:** Continuous mode previously invoked `NativeBridge.analyzeFrame()` on every frame (~30 fps), contending with the native `g_mutex` used by Whisper/Whistle and Needle 3. Added a `1,500 ms` minimum interval throttle in live mode.
4. **Non-blocking `closeCameraSession()`:** Previously dispatched `provider.unbindAll()` asynchronously and returned immediately before CameraX released the ISP (400–700 MB RAM). Converted to `suspendCancellableCoroutine` (with a main-thread fast path) so `closeCameraSession()` waits until `unbindAll()` finishes before `FallbackLlmManager` proceeds.

## Changes Made

### 1. Frame Preparation & Output Summarizer
- **[`RgbaFrameUtils.kt`](../app/src/main/java/com/jarvis/core/vision/RgbaFrameUtils.kt):** Pure-Kotlin utilities for stride-safe RGBA packing, 0/90/180/270° clockwise rotation, and human-readable Mirage JSON summarization (using existing `MiniJson`).

### 2. Upgraded CameraX -> Mirage Controller
- **[`MirageController.kt`](../app/src/main/java/com/jarvis/core/vision/MirageController.kt):**
  - Tracks `WeakReference<LifecycleOwner>` (`attachLifecycleOwner` / `detachLifecycleOwner`).
  - Added `inspectOnce(query, lifecycleOwner, timeoutMs)`: captures and analyzes one upright frame; if live mode was off, binds temporarily and releases CameraX immediately afterward so ISP RAM is freed right away.
  - Added `isAnalyzing`, `lastQuery`, and `lastSummary` to `CameraSessionState`.
  - Fixed `buffer.rewind()`, stride packing, upright rotation, live-mode throttling (`1,500 ms`), and synchronous `closeCameraSession()` handoff.

### 3. App & UI Wiring
- **[`JarvisApp.kt`](../app/src/main/java/com/jarvis/core/JarvisApp.kt):** Creates singleton `mirageController`, wires `AndroidToolActionHandler.onInspectCamera` to check `CAMERA` permission and call `mirageController.inspectOnce(query)`, and speaks the summary via `ttsEngine` when Kokoro TTS is `READY`.
- **[`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt):**
  - Attaches/detaches `LifecycleOwner` cleanly in `onCreate()` / `onDestroy()`.
  - Added **Vision Eyes (Mirage 2-bit)** card showing `Active` / `Analyzing` status, `Last Scene` summary, error message, editable vision query field, **Inspect Once (Auto-Release Camera)** button, and **Start Live** / **Stop Vision** buttons.

### 4. Unit Tests Added
- **[`RgbaFrameUtilsTest.kt`](../app/src/test/java/com/jarvis/core/RgbaFrameUtilsTest.kt):** 3 pure-JVM tests verifying row-stride padding removal, 90°/180° rotation + dimension swap, and Mirage JSON summarization (descriptions, object lists, and error payloads).

## Verification
- **Manifest Check:** `PASS: zero network and zero storage permissions`.
- **Unit Tests:** Local Gradle run was previously blocked by Maven Central `HTTP 429`; run GitHub Actions CI (`build-apk.yml`) to execute all unit tests and build the APK.

## How to Test on Device
1. Tap **Grant Perms** and allow Camera access.
2. In **Vision Eyes (Mirage 2-bit)**, tap **Inspect Once (Auto-Release Camera)** — confirm `Last Scene` updates and `Active` returns to `false`.
3. Alternatively, test `"kya dikh raha hai"` or `"ye kya hai"` in the **Agent Loop** card (or via voice) to trigger `inspect_camera`.
