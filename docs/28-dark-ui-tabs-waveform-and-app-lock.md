# Feature 28 — Dark UI Redesign, 5-Tab Navigation, Live Voice Waveform & App/Device Lock

## Goal
Replace the long single-scroll default Material screen with a cohesive **dark obsidian theme**, **5 clean bottom-navigation tabs** (`Home`, `Inbox`, `Chat`, `Import`, `Settings`), a **live animated Voice Waveform Visualizer** reacting in real time to your speech, and **App Lock (PIN / Device Credential) + `"lock phone"` voice command**.

## Changes Made
1. **App Lock & Device Lock** ([`AppLockStore.kt`](../app/src/main/java/com/jarvis/core/security/AppLockStore.kt), [`FastCommandMatcher.kt`](../app/src/main/java/com/jarvis/core/agent/FastCommandMatcher.kt), [`JarvisAccessibilityService.kt`](../app/src/main/java/com/jarvis/core/service/JarvisAccessibilityService.kt))
   - Encrypted 4–6 digit PIN stored as a **salted SHA-256 hash** (never plaintext), constant-time verification (`MessageDigest.isEqual`), 5-attempt lockout cooldown (`30s`), optional **auto-lock on background**, and Android **Device Credential / Biometric** unlock fallback (`KeyguardManager.createConfirmDeviceCredentialIntent`).
   - Added `LiliPinLockOverlay` numeric keypad + top-bar **Lock** button.
   - Added `global_action: "lock_screen"` using `AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN` (Android 9+ / API 28+), matched instantaneously by `"lock phone"`, `"lock screen"`, `"phone lock kar"`, `"screen band kar"`, plus a 1-tap **Lock Phone** button on Home & Settings. *(Unlocking the OS itself remains protected by Android's lock screen.)*
2. **Dark Obsidian Theme** ([`LiliTheme.kt`](../app/src/main/java/com/jarvis/core/ui/theme/LiliTheme.kt), [`themes.xml`](../app/src/main/res/values/themes.xml))
   - Deep obsidian background (`#0A0E17`), charcoal cards (`#121826`), crisp borders (`#243149`), teal-cyan accent (`#2DD4BF`), electric blue speaking (`#60A5FA`), coral-red recording (`#F87171`), emerald healthy (`#34D399`), amber warnings (`#FBBF24`).
   - Applied across `MainActivity` and `DictateActivity`, plus matching dark status/navigation bars.
3. **Animated Live Voice Waveform Visualizer** ([`VoiceWaveformVisualizer.kt`](../app/src/main/java/com/jarvis/core/ui/components/VoiceWaveformVisualizer.kt), [`VoiceForegroundService.kt`](../app/src/main/java/com/jarvis/core/service/VoiceForegroundService.kt))
   - Added lightweight `VoiceForegroundService.liveRms` flow (~10 Hz primitive `Double`) consumed exclusively by the Home visualizer so the UI stays lag-free.
   - Renders dual oscillating sine wave lines + 23 RMS-reactive equalizer bars with ambient glow, color-coded for **Stopped**, **Listening**, **Focus Recording**, **Kokoro Speaking**, and **Pocket Mode**.
   - Tapping the visualizer starts voice, toggles Focus Mode recording, or interrupts speech (barge-in).
4. **5-Tab Bottom Navigation Architecture** ([`MainActivity.kt`](../app/src/main/java/com/jarvis/core/MainActivity.kt), [`LiliComponents.kt`](../app/src/main/java/com/jarvis/core/ui/components/LiliComponents.kt))
   - **Home:** Animated waveform centerpiece, Start/Stop Voice, Dictate, Bubble, Lock Phone, Last Heard + Fix, Quick Command & Confirmation card.
   - **Inbox:** Smart Notification Inbox (`Send`/`Deny`, VIP reminders) + Local MCP Vault (`Tasks` / `Notes` / `Memory`).
   - **Chat:** Deep Brain (`Gemma 4 E2B`) styled chat bubbles + Online MCP (default OFF, approval-gated).
   - **Import:** Dedicated 1-tap Folder Import, single-file picker, live 8-model inventory pills, Whisper tier switcher, Backup/Restore v2, Kokoro Test Speak, and Mirage Vision test card.
   - **Settings:** App Lock & Device Lock, App Health (5 checks + Fix), Persona & Kokoro voice/speed, Voice Ears (Wake/Direct/Pocket/DSP/STT), Voiceprint Lock, Floating Bubble, Dialect & Contact Aliases, and System/RAM diagnostics.

## Tests Added
- [`AppLockStoreTest.kt`](../app/src/test/java/com/jarvis/core/security/AppLockStoreTest.kt)
