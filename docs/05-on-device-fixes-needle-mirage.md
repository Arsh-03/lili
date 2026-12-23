# Feature 05: On-Device Fixes (Mirage Buffer, Needle 3 Schema & Hinglish Variants)

**Date:** 2026-12-23
**Status:** Implemented & Pushed (CI build verification pending)

## Issues Found on Device (`build-7`)
1. **Mirage Vision failed with buffer overflow:** `VISION_FAILED: output buffer is too small: 9067 bytes needed` because `jarvis_jni.cpp` used stack `char out[4096]` (4 KB) buffers.
2. **Needle 3 returned `NO_FUNCTION_CALL (0.00)` for `"torch on"` and `"torch on krr"`:**
   - `ToolRegistry.kt` used a custom non-standard schema (`{"name":"...","args":{...}}`) instead of Cactus 4 / Needle 3 JSON Schema (`name`, `description`, `triggers`, `parameters` with `type`, `properties`, `enum`, `required`).
   - `jarvis_jni.cpp` passed prose instructions to `cactus_init(...)` instead of environment facts (`device: phone; screen_nodes: ...`) and did not check `cactus_init()`'s return code.
   - `DialectNormalizer.kt` did not handle bare `"torch on"` / `"torch off"` or Hinglish spelling variants like `"krr"` / `"kr"` / `"karo"` / `"kro"`.
3. **Diagnostic visibility:** `AgentLoop` card did not show the raw Needle 3 JSON output (`function_calls`, `reasoning`, `suppressed_calls`, `confidence`, or native errors).

## Changes Made
- **[`jarvis_jni.cpp`](../app/src/main/cpp/jarvis_jni.cpp):**
  - Replaced `char out[4096]` with 64 KB `std::vector<char>` heap buffers (auto-retrying once at 256 KB when Cactus reports `"too small"`) across `transcribeAudio`, `analyzeFrame`, `routeCommand`, and `generateFallback`.
  - Passed `nullptr` to `cactus_describe()` options when the UI query is plain text (not JSON), matching the native `cactus.h` signature.
  - Checked `cactus_init()` return codes in `routeCommand` and `generateFallback` and switched the Needle 3 system turn to clean facts (`device: phone; screen_nodes: ...`).
- **[`ToolRegistry.kt`](../app/src/main/java/com/jarvis/core/agent/ToolRegistry.kt):** Upgraded all 7 tools to proper Cactus 4 / Needle 3 JSON Schema with plain action descriptions, enums, `required` arrays, and regex `triggers` (including `torch` -> `flashlight`).
- **[`DialectNormalizer.kt`](../app/src/main/java/com/jarvis/core/agent/DialectNormalizer.kt):** Added `"torch on"`, `"torch off"`, `"torch chalu"`, `"torch band"`, and Hinglish variants (`krr`, `kr`, `karo`, `kro`).
- **[`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt):** Added compact `Raw Needle:` readout (first 220 chars) inside the **Agent Loop** card.
- **[`AgentLoopControllerTest.kt`](../app/src/test/java/com/jarvis/core/AgentLoopControllerTest.kt):** Added `dialectHandlesTorchAndHinglishVariants`.

## Also Observed on Device
- **Accessibility / Hands:** Connected and pruning live UI cleanly (`Pruned Nodes: 25 (~299 / 1024 tok)`, `Blocked by Guard: false`).
- **System RAM:** `2737 MB free / 7538 MB total`.
- **Native RSS:** `305.4 MB` while running all 3 models + live CameraX ISP (above the `< 200 MB` idle target; worth re-measuring with camera stopped).
