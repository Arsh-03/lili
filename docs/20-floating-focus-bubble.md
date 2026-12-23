# Feature 20 — Floating Always-On-Screen Bubble (Focus Mode)

## Goal
Let the user speak naturally at normal conversational speed from **any app** without fighting background VAD silence cutoffs or saying the `"Lili"` wake phrase first — with ~0 extra model RAM.

## Changes
1. **Overlay Permission & Service Registration (`AndroidManifest.xml`):**
   - Added `android.permission.SYSTEM_ALERT_WINDOW` and registered non-exported `.service.FloatingBubbleService`.
   - Zero network, storage, or contacts permissions added (`aapt` audit stays strictly air-gapped).
2. **`FloatingBubbleService.kt`:**
   - Lightweight native Android `TextView` orb (`58 dp`, `GradientDrawable` oval — no Compose overhead inside overlay service).
   - **Hold-to-talk** (`>= 180 ms` press without dragging): starts Focus Mode recording (orb turns coral-red `●` with subtle haptic feedback); **release** immediately stops and transcribes with zero silence-hangover wait.
   - **Quick tap** (`< 180 ms`): toggles Focus Mode recording on/off (tap once, speak naturally with pauses, tap again to execute).
   - **Drag & edge-snap**: drags cleanly anywhere vertically/horizontally (touch-slop guarded so drags never trigger mic) and snaps neatly to the left/right screen edge on release.
   - Auto-starts `VoiceForegroundService` if it isn't already running when pressed.
3. **Single-Mic Focus Capture (`VoiceForegroundService.kt`):**
   - Reuses the **existing single `AudioRecord` loop** (no dual-mic conflict on Android).
   - Buffers PCM continuously up to `15s` ignoring VAD silence cutoffs while `focusRecording == true`.
   - On release/stop, dispatches the exact captured clip immediately with `forceBypassWake = true` (bypasses `"Lili"` wake gate while preserving noise filtering and optional Voiceprint Lock).
4. **MainActivity Controls (`MainActivity.kt`):**
   - Added **`Floating Bubble (Focus Mode)`** card showing overlay permission status, bubble visibility, and live `Focus Mic: RECORDING ● / READY` state.
   - One-tap **Grant Overlay** (+ **Refresh** button after returning from system settings) and **Show Bubble / Hide Bubble** toggle.

## How to Test On-Device
1. Open Lili → **Floating Bubble (Focus Mode)** → tap **Grant Overlay** → enable → return & tap **Refresh**.
2. Tap **Show Bubble** → drag orb to either edge of your screen.
3. Open WhatsApp / YouTube / home screen → **hold** the orb, speak `"message mumma hi"` at normal speed, **release** → immediate transcription & draft without wake word or VAD pauses.
4. Or **tap** the orb once, speak a longer multi-step command with natural pauses, **tap** again to run.
