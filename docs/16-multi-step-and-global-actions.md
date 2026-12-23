# 16 — Multi-Step Execution, Global Navigation & Draft Messaging

## Goal
Support compound voice/text commands (e.g. `"close YouTube and open WhatsApp and message Rahul hi and bye"`, `"open YouTube then go to Shorts"`), Android global navigation (`home`, `back`, `recents`, `app_drawer`, `notifications`, `quick_settings`), and zero-overhead Reels/Shorts voice navigation (`next`/`previous`) — with **`~0 MB` extra RAM**, **`~0%` idle CPU**, and **zero new dependencies**.

*(Air/Hand Gestures via MediaPipe Hands were intentionally dropped to avoid 150–300 MB extra RAM, camera contention, and continuous battery drain.)*

## Changes Implemented
- **[`MultiStepPlanner.kt`](../app/src/main/java/com/jarvis/core/agent/MultiStepPlanner.kt) (new):**
  - Splits compound commands on `", then "`, `" and then "`, `" after that "`, `", and "`, `" then "`, `"; "`, and `" and "` (capped at `MAX_STEPS = 4`).
  - Preserves single commands like `"turn on do not disturb"` and never splits `"and"` inside a message body after `"message <contact> ..."`.
- **[`ToolRegistry.kt`](../app/src/main/java/com/jarvis/core/agent/ToolRegistry.kt) & [`ToolExecutor.kt`](../app/src/main/java/com/jarvis/core/agent/ToolExecutor.kt):**
  - Added `global_action` (`home`, `back`, `recents`, `app_drawer`, `notifications`, `quick_settings`), `click_label` (`label`), and `draft_message` (`contact`, `message`).
  - Added safe default methods on `ToolActionHandler` so existing test fakes stay minimal.
- **[`JarvisAccessibilityService.kt`](../app/src/main/java/com/jarvis/core/service/JarvisAccessibilityService.kt):**
  - Added `performGlobalNavAction()` (note: `app_drawer` goes home then swipes up).
  - Added `clickNodeByLabel()` (exact > prefix > contains, walks up to clickable parent, respects `PackageGuard`).
  - Added `inputTextIntoFirstEditable()` (prefers focused editable, respects `PackageGuard`).
- **[`AndroidToolActionHandler.kt`](../app/src/main/java/com/jarvis/core/agent/AndroidToolActionHandler.kt):**
  - Implemented `globalAction()` (honestly notes Android blocks force-stopping other apps on `home`).
  - Implemented `clickLabel()`.
  - Implemented `draftMessage()` (opens WhatsApp if needed → Search → contact → opens chat → types draft; **never auto-taps Send**).
- **[`FastCommandMatcher.kt`](../app/src/main/java/com/jarvis/core/agent/FastCommandMatcher.kt):**
  - Added reflex phrases for `go home` / `close <app>`, `go back`, `switch app` / `recents`, `app drawer`, `notifications`, `quick settings`, `next`/`previous` reel/short/video, `go to <tab>` / `take me to shorts`, and `message <contact> <text>`.
- **[`ConfidenceRouter.kt`](../app/src/main/java/com/jarvis/core/agent/ConfidenceRouter.kt):**
  - Added `click_label` and `draft_message` to `UI_INTERACTION_TOOLS` (`PackageGuard` always blocks them in sensitive apps).
  - Added `isRiskyLabel()` so tapping sensitive buttons (`send`, `pay`, `buy`, `delete`, `transfer`, `confirm`, `uninstall`, etc.) **always requires Yes/No confirmation** even at `1.00` confidence.
- **[`AgentLoopController.kt`](../app/src/main/java/com/jarvis/core/agent/AgentLoopController.kt) & [`JarvisApp.kt`](../app/src/main/java/com/jarvis/core/JarvisApp.kt):**
  - Runs multi-step plans sequentially with UI settle delays (`launch_app: 800 ms`, `global_action: 300 ms`, `click_label/click_node: 450 ms`, `scroll_screen: 250 ms`), stopping early on failure, `BLOCKED`, `CONFIRM`, or `FALLBACK`.
  - Enforces `PackageGuard` and risky-label confirmation even on the reflex path (`GUARDED_REFLEX_TOOLS`).

## Tests Added / Updated
- **[`MultiStepPlannerTest.kt`](../app/src/test/java/com/jarvis/core/MultiStepPlannerTest.kt) (new)**
- **[`FastCommandMatcherTest.kt`](../app/src/test/java/com/jarvis/core/FastCommandMatcherTest.kt)**
- **[`ConfidenceRouterTest.kt`](../app/src/test/java/com/jarvis/core/ConfidenceRouterTest.kt)**
- **[`AgentLoopControllerTest.kt`](../app/src/test/java/com/jarvis/core/AgentLoopControllerTest.kt)**

## Verification
- JVM unit tests, signed `arm64-v8a` APK build, and `aapt` air-gap permission audit run on GitHub Actions CI.
