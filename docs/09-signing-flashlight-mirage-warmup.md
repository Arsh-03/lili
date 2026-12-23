# Feature 09: Persistent CI Signing, Flashlight Hardening & Mirage AE Warm-Up

**Date:** 2026-12-23
**Status:** Implemented & Pushed (CI build verification pending)

## Issues Reported
1. **Package conflict on update (`App not installed`):** Every GitHub Actions `ubuntu-latest` runner generated a new ephemeral `~/.android/debug.keystore`, so Android blocked updating `build-11` over `build-10` (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`).
2. **Flashlight still did not toggle on voice command:** Primarily because `build-11` failed to install (so the phone was still on `build-10`, which rejected `"error_code": null` in `NeedleResponseParser`). Also hardened `toggleFlashlight()` against `CAMERA_IN_USE` and non-standard camera list layouts.
3. **Mirage one-shot detection returned 0 objects:** Primarily because `build-11` hadn't installed yet (`invalid options: sections has an unknown name description` on `build-10`). Also fixed dark/underexposed startup frames on fresh CameraX opens, lowered detection threshold (`conf: 0.20`), broadened JSON key parsing, and added a `Raw Mirage:` readout.

## Changes Made
- **Persistent debug signing ([`.github/workflows/build-apk.yml`](../.github/workflows/build-apk.yml) & [`app/build.gradle.kts`](../app/build.gradle.kts)):**
  - Stored a deterministic debug keystore in GitHub Actions Secret `DEBUG_KEYSTORE_BASE64` (never committed to git).
  - Decoded it into `~/.android/debug.keystore` before every CI build and passed `-PversionCode=${{ github.run_number }}` / `-PversionName="0.1.${{ github.run_number }}"`.
  - After a single one-time uninstall of the old ephemeral-key `build-10`, all future APKs (`build-12`, `build-13`, ...) will update cleanly in place without losing imported models.
- **Flashlight hardening ([`AndroidToolActionHandler.kt`](../app/src/main/java/com/jarvis/core/agent/AndroidToolActionHandler.kt) & [`JarvisApp.kt`](../app/src/main/java/com/jarvis/core/JarvisApp.kt)):**
  - Added `onBeforeTorchToggle` hook to close active CameraX live vision before calling `CameraManager.setTorchMode()`.
  - Added fallback lookup for any camera exposing `FLASH_INFO_AVAILABLE`.
- **Mirage AE warm-up & diagnostics ([`MirageController.kt`](../app/src/main/java/com/jarvis/core/vision/MirageController.kt), [`RgbaFrameUtils.kt`](../app/src/main/java/com/jarvis/core/vision/RgbaFrameUtils.kt), [`jarvis_jni.cpp`](../app/src/main/cpp/jarvis_jni.cpp), [`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt)):**
  - Skips the first 3 startup frames (up to 900 ms) and waits if mean sampled luma `< 8.0` (up to 1,800 ms) when `inspectOnce()` opens CameraX fresh.
  - Lowered `kDefaultMirageOptions` to `"conf":0.20,"text_conf":0.35,"max_objects":12`.
  - Added `scene`, `detections`, `items`, `entity`, `class`, and `category` fallback keys in `summarizeMirageJson()`.
  - Added compact `Raw Mirage:` readout in the **Vision Eyes** card.
- **Unit tests:** Added `estimatesMeanLumaAndHandlesExtendedMirageKeys` to [`RgbaFrameUtilsTest.kt`](../app/src/test/java/com/jarvis/core/RgbaFrameUtilsTest.kt).
