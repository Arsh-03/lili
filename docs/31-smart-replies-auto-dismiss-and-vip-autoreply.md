# Feature 31 — Smart Context Replies, Auto-Dismiss Pop-Ups, Multi-Notification Suggestions & VIP Auto-Reply

## Problems Fixed
1. Offline fallback replies were repetitive (`"Got your message, I'll reply properly shortly."`) instead of understanding message context.
2. Opening or clearing a WhatsApp message left Lili's quick-reply pop-up stuck on screen.
3. Receiving 5–6 messages at once could feel crowded or collide, and the Inbox only showed 5 drafts.
4. Users wanted a VIP list supporting **15m / 30m / 1h / 2h** timeouts plus optional **no-approval Auto-Reply** (both **Instant** and **Delayed Auto-Send Trigger** with a confirmation notification).

## Changes
- **Context-Aware English + Hinglish Suggestions (`MessageInboxLogic.kt`)**
  - Added `draftOfflineSuggestions(sender, text)` returning **3 distinct replies** per message across location, arrival, timing, food/chai, call/meet, files/PDFs, plans/games, sorry/late, health, urgent/help, thanks, greetings, acks, questions, and deterministic varied fallbacks.
  - Preserved strict `PackageGuard` and OTP/bank blocking on every path.
- **Auto-Dismiss on Open (`LiliNotificationListenerService.kt`)**
  - Overrode **`onNotificationRemoved(sbn)`** to immediately remove the draft, drop the `RemoteInput` handle, cancel Lili's draft notification + VIP alarm, and refresh the Home-Screen widget whenever the original message is opened or cleared.
- **Multi-Notification Support & Clearer Pop-Ups (`NotificationInboxStore.kt`, `ReplyNotificationHelper.kt`)**
  - Raised `MAX_DRAFTS` to **`25`**, displaying up to **`10`** pending drafts in the **Inbox** tab.
  - Switched notification IDs and `PendingIntent` request codes to non-colliding ranges (`20k`/`30k`/`40k`, `200k`/`300k`/`400k`/`500k`) so 5–6+ chats generate 5–6+ distinct suggestion notifications.
  - Improved `BigTextStyle` readability showing incoming message, suggested reply, and honest source badge (**`Gemma 4 E2B`** vs **`Offline Smart`**), with silent notification updates (`setOnlyAlertOnce(true)`) on AI upgrades.
- **Per-VIP Auto-Reply (Instant + 1–2 hr Delayed Trigger) (`NotificationInboxStore.kt`, `DraftActionReceiver.kt`, `SetupBackupManager.kt`)**
  - Extended `VipConfig.ALLOWED_TIMEOUTS` to **`15, 30, 60, 120`** minutes (`15m`, `30m`, `1h`, `2h`).
  - Added per-VIP `autoReplyContacts`, `instantAutoReply`, `timeoutAutoSend`, and editable `autoReplyMessage` (all default **`OFF`** for safety, persisted encrypted, and backwards-compatible with v2 backups).
  - Instant Auto-Reply deduplicates by message signature so WhatsApp re-posts never loop-send.
  - Delayed Auto-Send Trigger sends automatically via `RemoteInput` when the timeout alarm fires if unreplied, removes the draft, updates the widget, and posts a clear confirmation notification (or posts a loud manual reminder if the reply handle expired).
- **Inbox UI (`MainActivity.kt`)**
  - Added clickable **suggestion chips**, honest source pill (`Gemma 4 E2B` / `Offline Smart`), on-demand **`AI Draft`** button, **`15m / 30m / 1h / 2h`** chips, **`Instant Auto`** / **`Auto @ <timeout>`** toggles, editable trigger message, and per-VIP **`Auto: ON/OFF`** chips using `LiliChipButton`.

## Tests
- Extended `MessageInboxLogicTest.kt` for diverse English/Hinglish context replies.
- Extended `NotificationInboxStoreTest.kt` for AI upgrade metadata, `120m` timeout, per-VIP auto-reply persistence/cleanup, and `MAX_DRAFTS = 25`.
