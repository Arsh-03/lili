# Feature 21 — WhatsApp DP-Skip, Composer Paste Fallback & Group Chat Routing

## Problems Fixed
1. **Clicking group chat opened the group DP instead of the chat:**
   - In WhatsApp chat rows, the profile picture `ImageView` (`contact_photo` / clickable icon) often carries the chat name in `contentDescription` and is directly clickable, whereas the chat name `TextView` (`conversations_row_contact_name`) requires climbing to the parent row container.
2. **Failed to type the drafted message:**
   - `draftMessage()` previously slept `500 ms` blindly and called `inputTextIntoFirstEditable()`, which could hit the wrong node (or fail silently while transitioning from search) and had no clipboard-paste fallback.
3. **`"open a group chat named game"` wasn't recognized as a chat lookup:**
   - `FastCommandMatcher` only recognized `message`/`text`/`dm`/`whatsapp`, not `open a group chat named ...` / `open chat with ...`.
4. **Unprefixed Indic Whisper ONNX compatibility:**
   - Community Indic/Hinglish Whisper packs like `ippocode/indic-asr-onnx` (`whisper-small-hi`) use plain `encoder.int8.onnx` / `decoder.int8.onnx` / `tokens.txt` without a prefix.

## Changes
- [`JarvisAccessibilityService.kt`](../app/src/main/java/com/jarvis/core/service/JarvisAccessibilityService.kt):
  - In `clickNodeByLabel(..., fuzzyContact = true)` inside WhatsApp: hard-skips `contact_photo` / `profile_pic` / `avatar` / `photo` / `picture` / `ImageView` / `ImageButton` nodes (both during matching and while walking parents to the clickable row container), prefers visible `text` over `contentDescription`, and boosts `conversations_row_contact_name` / `row_contact_name` / `contact_name` matches by `+30`.
  - Added `inputMessageIntoChatBox(text)` targeting WhatsApp's composer (`entry`, `conversation_entry`, hint/desc `"message"`), explicitly skipping search bars (`search`, `ask meta ai`).
  - Added `setTextWithPasteFallback()` performing `ACTION_CLICK` + `ACTION_FOCUS` + `ACTION_SET_TEXT`, falling back to `ClipboardManager` + `ACTION_PASTE` if `ACTION_SET_TEXT` fails.
- [`AndroidToolActionHandler.kt`](../app/src/main/java/com/jarvis/core/agent/AndroidToolActionHandler.kt):
  - Polls up to `1.8 s` calling `svc.inputMessageIntoChatBox(targetMessage)` after opening a chat (still strictly draft-only — never auto-sends).
- [`FastCommandMatcher.kt`](../app/src/main/java/com/jarvis/core/agent/FastCommandMatcher.kt):
  - Added `"open (a) group chat (named|called|with) <name>"`, `"open (a) chat (named|called|with) <name>"`, and `"open group (named|called) <name>"` routing to `draft_message(contact, "")`.
- [`ModelPaths.kt`](../app/src/main/java/com/jarvis/core/storage/ModelPaths.kt):
  - Added unprefixed `encoder.int8.onnx` / `encoder.onnx` / `decoder.int8.onnx` / `decoder.onnx` resolution.

## Verification
- Added group chat test cases to `FastCommandMatcherTest.kt`.
- Verified zero new permissions added.
