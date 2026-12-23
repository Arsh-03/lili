# 18 — Multi-Step Reliability, Smart Search, Contact Parsing & UI Polish

## Real-Device Issues Fixed (from `build-21` Screenshot & Feedback)
1. **5-step command cut off at step 4:** `"first open YouTube and then go to Reels page and then close YouTube and then open WhatsApp and message my friend Mars Koli, 'Hi'"` dropped step 5 because `MAX_STEPS` was `4`.
2. **Unsafe mid-phrase splitting on `"and"` / `"or"`:** Splitting blindly on `"and"` chopped phrases that weren't compound commands.
3. **`"click_label: Could not find visible button 'Home page'"`:**
   - Needle 3 emitted `"Home page"` instead of `"Home"`.
   - Cold-launching YouTube takes longer than `800 ms` before tabs inflate.
4. **`"message a person named Craze"` tried to launch an app called `"Craze"`:**
   - `FastCommandMatcher` didn't accept contact-only messaging or filler words (`"my friend"`, `"a person named"`).
   - Multi-word contact names (`"Mars Koli"`) failed single-word regex matching.
   - `routeWithModel` didn't tell Needle 3 which `active_app` was currently open.
5. **WhatsApp Search fallback:** Added dedicated `clickSearchControl()` scanning `text`, `contentDescription`, and `viewIdResourceName` (`menuitem_search`, `search_bar`, `Ask Meta AI or Search`).
6. **Voiceprint Lock `+` button squished:** Split **`Lock: OFF/ON`** and **`- Thr: 0.60 +`** onto separate rows in `MainActivity.kt`.

## Changes Implemented
- **[`MultiStepPlanner.kt`](../app/src/main/java/com/jarvis/core/agent/MultiStepPlanner.kt):**
  - Raised `MAX_STEPS` to `6`.
  - Verb-gated `"and"` splitting (never splits `"or"`, never splits non-command `"and"` like `"shorts and music"`, keeps message bodies intact).
  - Strips leading ordinals (`"first"`, `"second"`, `"finally"`).
  - Expands `"open YouTube shorts"` / `"open Instagram reels"` directly into 2 steps.
- **[`FastCommandMatcher.kt`](../app/src/main/java/com/jarvis/core/agent/FastCommandMatcher.kt) & [`ToolExecutor.kt`](../app/src/main/java/com/jarvis/core/agent/ToolExecutor.kt):**
  - Strips filler (`"my friend"`, `"a person named"`, etc.), parses multi-word contacts before `,`/`:`/quotes/`"saying"`, and allows empty-message `draft_message` (`"message Craze"` opens/searches the chat).
  - Strips trailing UI nouns (`page`, `tab`, `button`, `section`, `icon`, `screen`) and recognizes `"click on <label>"`.
- **[`JarvisAccessibilityService.kt`](../app/src/main/java/com/jarvis/core/service/JarvisAccessibilityService.kt) & [`AndroidToolActionHandler.kt`](../app/src/main/java/com/jarvis/core/agent/AndroidToolActionHandler.kt):**
  - Added `waitForForegroundPackage()` (polls up to `2.5s` + `350 ms` settle after `launchApp`).
  - Added `clickSearchControl()` for WhatsApp/in-app search bars, with retry expansion and contact polling up to `1.4s`.
  - Added YouTube `Reels` → `Shorts` synonym and UI-suffix stripping inside `clickNodeByLabel()`.
- **[`JarvisApp.kt`](../app/src/main/java/com/jarvis/core/JarvisApp.kt):** Includes `"active_app"` in the screen JSON passed to Needle 3 so it knows which app is already open.
- **[`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt):** Fixed crushed `+` threshold button inside **Voiceprint Lock**.

## Tests Added / Updated
- **[`MultiStepPlannerTest.kt`](../app/src/test/java/com/jarvis/core/MultiStepPlannerTest.kt)**
- **[`FastCommandMatcherTest.kt`](../app/src/test/java/com/jarvis/core/FastCommandMatcherTest.kt)**
- **[`AgentLoopControllerTest.kt`](../app/src/test/java/com/jarvis/core/AgentLoopControllerTest.kt)**

## Verification
- JVM unit tests, signed `arm64-v8a` APK build, and `aapt` air-gap permission audit run on GitHub Actions CI.
