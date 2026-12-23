# Feature 04: Deep Brain Fallback & Persistent Dialect Learning

**Date:** 2026-12-23
**Status:** Implemented (manifest check passed; JVM unit test run awaits CI due to earlier Maven Central HTTP 429 on this VM)

## Goal
Connect the low-confidence / empty-call branch of `AgentLoopController` to `FallbackLlmManager` (with Sequential Camera Handoff and RAM headroom gating), make sure unloading the fallback model restores resident Cactus models cleanly, and persist user-taught Belgaum Hindi / Dakhni / Marathi / Kannada dialect aliases inside Lili's encrypted local store.

## Key Native Discovery (`cactus.h` 4.2.2)
Verified directly against `Cactus-Compute/cactus` release `4.2.2/android-arm64/cactus.h`:
- There is **no** `cactus_unload()` function — only `cactus_load()` and `cactus_reset()`.
- Loading a fallback `.cact` model replaces the `CACTUS_TEXT` slot previously occupied by `needle3.cact`.
- Previously `unloadFallbackModel()` called `cactus_reset()` and returned `JNI_TRUE` without restoring `needle3.cact` (or checking `whistle.cact` / `mirage.cact`).
- **Fix:** `jarvis_jni.cpp` now records `g_models_dir` in `initModels()`, and `unloadFallbackModel()` reloads `needle3.cact` (plus any resident model whose bit is unset in `cactus_models()`) after `cactus_reset()`.

## Changes Made

### 1. Native Fallback Unload / Resident Restore Fix
- **[`jarvis_jni.cpp`](../app/src/main/cpp/jarvis_jni.cpp):** Tracks `g_models_dir` and restores `needle3.cact` (and `whistle.cact` / `mirage.cact` if cleared) after `cactus_reset()` inside `unloadFallbackModel()`.

### 2. Persistent Encrypted Dialect Alias Store
- **[`PrefixedAliasStore.kt`](../app/src/main/java/com/jarvis/core/agent/PrefixedAliasStore.kt):** Pure-Kotlin `PrefixedAliasStore` (`dialect_alias::` key prefix) + `AliasKeyValueBackend` interface + `SharedPrefsKeyValueBackend` wired to `JarvisApp.localStore` (`EncryptedSharedPreferences`). Keeps unrelated preferences untouched and stays 100% JVM unit-testable.
- **[`DialectNormalizer.kt`](../app/src/main/java/com/jarvis/core/agent/DialectNormalizer.kt):** Added `listAliases()` returning a sorted immutable snapshot for UI display.

### 3. Fallback Loop Wiring & UI Controls
- **[`AgentLoopController.kt`](../app/src/main/java/com/jarvis/core/agent/AgentLoopController.kt):** Added optional `onFallback` callback invoked on `RouteDecision.FallbackToLlm`, plus `formatFallbackOutput()` (using `MiniJson`) to display clean text replies or structured errors (`LOW_MEMORY_HEADROOM`, `FALLBACK_LOAD_FAILED`).
- **[`JarvisApp.kt`](../app/src/main/java/com/jarvis/core/JarvisApp.kt):**
  - Wires `PrefixedAliasStore` into singleton `dialectNormalizer`.
  - Instantiates singleton `fallbackManager` using `mirageController` (Sequential Camera Handoff), `memoryMonitor.refresh().canLoadFallbackModel()`, `resolveFallbackModelPath()` (prefers `qwen3.5-2b-int4.cact` or first `.cact` in `files/models/fallback/`), and `agentScope`.
  - Connects `AgentLoopController.onFallback` to `fallbackManager.generate(normalized)`.
- **[`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt):** Added **Deep Brain & Dialect Memory** card showing fallback file presence, loaded/idle status, **Unload Fallback & Restore Needle 3** button, learned alias count, **Spoken phrase** + **English command** inputs, **Save Alias Offline** button, and saved alias list with **Del** buttons.

### 4. Unit Tests Added/Updated
- Added **[`DialectPersistenceTest.kt`](../app/src/test/java/com/jarvis/core/DialectPersistenceTest.kt):** Verifies alias persistence across simulated restarts, override priority over built-in phrases, `forgetAlias()`, and isolation from unrelated preference keys.
- Updated **[`AgentLoopControllerTest.kt`](../app/src/test/java/com/jarvis/core/AgentLoopControllerTest.kt):** Added `invokesFallbackCallbackAndFormatsResult` covering both text responses and `LOW_MEMORY_HEADROOM` errors.

## Verification
- **Manifest Check:** `PASS: zero network and zero storage permissions`.
- **Unit Tests:** Local Gradle run was previously blocked by Maven Central `HTTP 429`; run GitHub Actions CI (`build-apk.yml`) to execute all unit tests and build the APK.

## Notes
- Importing a fallback `.cact` named `qwen3.5-2b-int4.cact` works immediately without restarting the app; switching to another filename (e.g., `gemma4-e2b-int4.cact`) takes effect on the next app launch.
- Because `unloadFallbackModel()` reloads `needle3.cact` cleanly, future commands continue routing on the tiny resident tier once the 60-second idle timer unloads the fallback LLM.
