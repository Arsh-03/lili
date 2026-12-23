# Feature 08: Real-Device Fixes Round 2 (All 3 Engines Live!)

**Date:** 2026-12-23
**Status:** Implemented & Pushed (CI build verification pending)

## Verified Live on Device (`build-10`)
- `whistle.cact`, `mirage.cact`, `needle3.cact`: all `file=true, loaded=true`
- `Whisper STT (sherpa): READY (base)` — transcribed **`"turn on flashlight"`** live!
- `Kokoro TTS: READY`
- **Needle 3 schema worked 100%!** Returned:
  `{"type":"call","success":true,"error":null,"error_code":null,"reason":null,"function_calls":[{"name":"toggle_system","arguments":{"setting":"flashlight","state":"on"}}],...}`

## Exact 3 Bugs Exposed & Fixed
1. **`NeedleResponseParser.kt` rejected valid Needle 3 output:**
   - Cause: Needle 3's success envelope includes `"error_code": null`, and we checked `root.containsKey("error_code")` (which is `true` for `null`!).
   - Fix: Changed to `root["error_code"] != null || root["ok"] == false || root["success"] == false`.
2. **`KokoroTtsEngine.kt` showed `Invalid buffer size 0`:**
   - Cause: `AudioTrack.MODE_STATIC` with `ENCODING_PCM_FLOAT` / zero-length samples returned an invalid buffer size on the device audio HAL.
   - Fix: Explicitly reject empty `FloatArray` samples with a clear error, convert output to universal **`ENCODING_PCM_16BIT`** mono `ShortArray`, and enforce a safe minimum buffer size (`>= 100 ms`).
3. **`jarvis_jni.cpp` Mirage rejected `"description"` in `sections`:**
   - Cause: `VISION_FAILED: invalid options: sections has an unknown name description`.
   - Fix: Removed `"sections"` from `kDefaultMirageOptions` (keeping `fields`, `conf`, `text_conf`, `max_objects`, `max_text_lines`), added fallback retry with `nullptr` if Cactus ever reports `"invalid options"`, sanitized `-nan`/`NaN` tokens in `RgbaFrameUtils`, and read `entry["string"]` for OCR lines.
4. **Bonus — Whisper noise hallucination filter:**
   - Added `isNoiseHallucination()` in `VoiceForegroundService.kt` to skip bracketed/parenthesized Whisper tags (`(speaking in foreign language)`, `[BLANK_AUDIO]`, `[music]`) and 1–2 char / common noise fillers before dispatching to Needle 3.

## Unit Tests Updated
- `NeedleResponseParserTest.kt` (`parsesRealNeedle3EnvelopeWithNullErrorCode`)
- `RgbaFrameUtilsTest.kt` (`-nan` score sanitization + `"string"` OCR key)
