# 17 — Heads-Up Yes / No Confirmation Notification

## Goal
Let the user approve (`Yes (Run)`) or cancel (`No (Cancel)`) sensitive or medium-confidence actions **directly from a heads-up notification banner** over any app — without opening Lili or relying only on voice confirmation in noisy places.

## Changes Implemented
- **[`ConfirmNotificationHelper.kt`](../app/src/main/java/com/jarvis/core/service/ConfirmNotificationHelper.kt) (new):**
  - High-importance notification channel (`jarvis_confirm_channel` — `"Lili Action Confirmations"`) with vibration and `PRIORITY_HIGH` so it pops up over any app.
  - `Yes (Run)` and `No (Cancel)` buttons using `PendingIntent.FLAG_IMMUTABLE`.
  - Safely checks `POST_NOTIFICATIONS` on Android 13+.
  - `dismiss()` cancels the banner automatically once resolved.
- **[`ConfirmActionReceiver.kt`](../app/src/main/java/com/jarvis/core/service/ConfirmActionReceiver.kt) (new):**
  - Non-exported `BroadcastReceiver` handling `ACTION_CONFIRM_YES` / `ACTION_CONFIRM_NO` off the main thread via `goAsync()` + `JarvisApp.agentScope`.
  - Dismisses the notification immediately and calls `agentController.confirmPending()` / `cancelPending()`.
- **[`AndroidManifest.xml`](../app/src/main/AndroidManifest.xml):**
  - Registered `<receiver android:name=".service.ConfirmActionReceiver" android:exported="false" />` (zero new permissions; air-gap preserved).
- **[`AgentLoopController.kt`](../app/src/main/java/com/jarvis/core/agent/AgentLoopController.kt) & [`JarvisApp.kt`](../app/src/main/java/com/jarvis/core/JarvisApp.kt):**
  - Added `onConfirmationChanged: ((String?) -> Unit)?` invoked via `publishState()` on every transition.
  - Shows/updates the heads-up notification when `pendingPrompt != null`, and auto-dismisses it when resolved via **notification button**, **in-app button**, **or spoken `"yes"`/`"no"`**.

## Tests Added / Updated
- **[`AgentLoopControllerTest.kt`](../app/src/test/java/com/jarvis/core/AgentLoopControllerTest.kt):** Verifies `onConfirmationChanged` emits the prompt on `CONFIRM` and `null` on both `cancelPending()` and `confirmPending()`.

## Verification
- JVM unit tests, signed `arm64-v8a` APK build, and `aapt` air-gap permission audit run on GitHub Actions CI.
