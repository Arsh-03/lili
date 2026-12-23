# Feature 24 — Smart Notification Inbox, `RemoteInput` Quick-Reply, VIP Reminders & Home-Screen Widget

## Goal
Replace fragile WhatsApp GUI scraping for replying to messages with Android's native `NotificationListenerService` + `RemoteInput` API — **100% offline/air-gapped (zero `INTERNET` permission)** — while protecting sensitive banking/UPI/OTP alerts with `PackageGuard` and adding a Home-Screen Quick-Reply widget + VIP unreplied reminders.

## Changes
- **Pure-Kotlin Filtering & Matching (`app/src/main/java/com/jarvis/core/notifications/MessageInboxLogic.kt`):**
  - Supports WhatsApp, WhatsApp Business, Telegram, Signal, Instagram DMs, and stock/OEM SMS apps.
  - Strictly enforces `PackageGuard.isBlocked()` plus OTP/financial alert filtering (`otp`, `verification code`, `debited`, `credited`, `upi`, `cvv`, `pin`, digit codes with code/bank context) so sensitive messages are **never** stored, drafted, or sent to any model.
  - Fuzzy VIP matching via `ContactNameMatcher` (`"Momma"` matches `"Mumma"`, `"Mars Coli"` matches `"Mars Koli"`).
  - Instant offline reply template drafts when Gemma 4 E2B isn't loaded in RAM.
- **State Store & Handle Registry (`NotificationInboxStore.kt`, `ReplyHandleRegistry.kt`):**
  - Drafts live strictly in-memory (max 20) along with live `RemoteInput` reply handles — never persisted to disk.
  - Only VIP contact names and timeout (`15 / 30 / 60 min`) persist in encrypted `JarvisApp.localStore`.
- **Notification Listener, Heads-Up Actions & VIP Alarms (`LiliNotificationListenerService.kt`, `ReplyNotificationHelper.kt`, `DraftActionReceiver.kt`):**
  - Captures incoming messages and live `RemoteInput` reply action handles cleanly.
  - Posts high-importance notifications with **`Send`**, **`Deny`**, and **`Later 15m`** buttons.
  - Opportunistically upgrades drafts with `LiteRtLmEngine.draftReplyIfLoaded()` **only** when Gemma 4 E2B is already loaded (no surprise RAM spikes).
  - Schedules doze-safe `AlarmManager.setAndAllowWhileIdle()` reminders when a VIP message goes unreplied beyond the configured timeout (`Done` / `Snooze 15m` buttons).
- **Home-Screen Widget (`QuickReplyWidgetProvider.kt`, `widget_quick_reply.xml`, `quick_reply_widget_info.xml`, `widget_bg.xml`):**
  - Lightweight `RemoteViews` widget displaying the latest pending draft, count badge, and 1-tap **`Approve & Send`** / **`Deny`** buttons.
- **UI & Wiring (`AndroidManifest.xml`, `JarvisApp.kt`, `MainActivity.kt`):**
  - Added **`Smart Inbox & Quick Reply`** card with Notification Access status/link, editable pending drafts, and VIP contact + timeout controls.

## Verification
- Added `MessageInboxLogicTest.kt` and `NotificationInboxStoreTest.kt`.
- Air-gap preserved: zero network or storage permissions added.
