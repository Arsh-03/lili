# 10 — Instant Reflex Path & Lower Voice Latency

## Problem Reported (On-Device `build-12`)
> "The flashlight is working, but it is taking a time to run and it's always asking me to toggle yes or no. I have to click a manual button there. So, it should be fast, right? So, there is a time delay of one to two seconds. So, fix that."

## Root Causes
1. **Unnecessary Yes/No Confirmation Prompt:**
   - Needle 3's success JSON often omits `confidence` (defaulting to `0.50` in `NeedleResponseParser`) or returns triggered-call confidence `<= 0.75`.
   - `ConfidenceRouter` required `confidence > 0.75` for **every** tool, so harmless, reversible actions like `toggle_system(flashlight=on)` fell into `RequestConfirmation` and paused for a manual Yes/No click or spoken reply.
2. **1–2s Command Latency:**
   - `VadChunker` waited **`700 ms`** of trailing silence before closing an utterance chunk.
   - Even exact commands like `"turn on flashlight"` triggered a full Accessibility node dump (`getScreenSnapshot()`) plus Needle 3 inference (`cactus_init` + `cactus_complete`, ~0.6–1.0s on CPU).

## Changes Implemented
- **[`FastCommandMatcher.kt`](../app/src/main/java/com/jarvis/core/agent/FastCommandMatcher.kt) (new):**
  - Pure-Kotlin `<1 ms` reflex matcher for unambiguous, reversible device commands:
    - Flashlight / torch on & off
    - Wi-Fi, Bluetooth, and Do Not Disturb (DND) on & off
    - Scroll / swipe (`up`, `down`, `left`, `right`)
    - `open settings` / `open camera`
    - `inspect camera ...` (emitted by `DialectNormalizer`)
  - Normalizes real Whisper filler before matching (`wi-fi` → `wifi`, polite prefixes like `"hey lili please"`, trailing `"please"`, standalone `"the"`).
  - Normalizes `"do not disturb"` → `"dnd"` **before** checking negation (`don't`, `dont`, `do not`, `never`, `not`), so `"turn on do not disturb"` works while `"don't turn on flashlight"` and `"please do not turn on do not disturb"` are rejected and sent to Needle 3.
  - App-specific launches (e.g. `"open whatsapp"`) and UI mutations (`"click ..."`, `"type ..."`) return `null` and continue through Needle 3.
- **[`AgentLoopController.kt`](../app/src/main/java/com/jarvis/core/agent/AgentLoopController.kt):**
  - Runs `FastCommandMatcher.match(normalized)` right after normalization.
  - On hit, skips `routeWithModel(...)` and Accessibility tree dumps entirely, recording `lastDecision = "REFLEX_EXECUTE (1.00)"`.
  - Still runs `PackageGuard` via `ConfidenceRouter` before executing `scroll_screen` inside sensitive apps.
- **[`ConfidenceRouter.kt`](../app/src/main/java/com/jarvis/core/agent/ConfidenceRouter.kt):**
  - Added `LOW_RISK_AUTO_TOOLS = setOf(TOGGLE_SYSTEM, SCROLL_SCREEN, LAUNCH_APP, INSPECT_CAMERA)` which auto-execute when `confidence >= confirmThreshold` (`0.35`).
  - Mutating UI actions (`click_node`, `click_xy`, `input_text`) still require `> 0.75` to auto-execute and ask confirmation in `0.35..0.75`.
  - `PackageGuard` continues to block sensitive packages unconditionally before any confidence check.
- **[`VadChunker.kt`](../app/src/main/java/com/jarvis/core/audio/VadChunker.kt):**
  - Lowered default `silenceHangoverMs` from `700` to `400` ms (saving `300 ms` on every spoken command while keeping the `300 ms` pre-roll buffer and adaptive noise floor).

## Tests Added / Updated
- **[`FastCommandMatcherTest.kt`](../app/src/test/java/com/jarvis/core/FastCommandMatcherTest.kt) (new):** Verifies flashlight/torch + Whisper filler phrasing, Wi-Fi/Bluetooth/DND/scroll/app/inspect matching, and rejection of negations, app-specific requests, and UI mutations.
- **[`ConfidenceRouterTest.kt`](../app/src/test/java/com/jarvis/core/ConfidenceRouterTest.kt):** Verifies low-risk tools auto-execute at `0.50`, fall back below `0.35`, respect `PackageGuard` on `scroll_screen`, and keep confirmation required for `click_node` at `0.50`.
- **[`AgentLoopControllerTest.kt`](../app/src/test/java/com/jarvis/core/AgentLoopControllerTest.kt):** Verifies `"torch on kar"` takes `REFLEX_EXECUTE (1.00)` with zero model or screen-snapshot calls, adds `highConfidenceModelCallStillAutoExecutes` and `reflexScrollStillRespectsPackageGuard`, and updates the dialect confirmation test to use `click_node` at `0.55`.

## Safety & Air-Gap Preserved
- Zero network or storage permissions added (`AndroidManifest.xml` unchanged).
- High-risk UI taps/typing remain gated behind `> 0.75` confidence or confirmation.
- `PackageGuard` remains enforced on all UI interaction tools, including reflex `scroll_screen`.

## Verification
- JVM unit tests and `arm64-v8a` APK build run in GitHub Actions CI (`.github/workflows/build-apk.yml`), since local Maven Central downloads remain rate-limited (`HTTP 429`) and NDK/CMake are not installed in this VM.
