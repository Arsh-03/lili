# Feature 06: STT & Vision Quality Upgrades + Raw Needle Fix

**Date:** 2026-12-23
**Status:** Implemented & Pushed (CI build verification pending)

## Issues Reported After `build-8` Testing
1. **`Raw Needle:` showed `FALLBACK_LOAD_FAILED` instead of Needle 3's actual output:** `AgentLoopController.kt` overwrote `routeRaw = fallbackResult ?: rawRoute` whenever fallback ran, hiding what Needle 3 returned for `"turn on flashlight"`.
2. **Poor object detection quality (`mirage.cact`):**
   - Full high-res rectangular camera frames were passed without resizing to Mirage's native **`512 x 512`** conv stem.
   - Default `cactus_describe()` options included noisy low-confidence boxes and bulky segmentation masks.
   - `summarizeMirageJson()` hid detection scores and OCR text lines.
3. **Poor STT quality (`whistle.cact`):**
   - `VadChunker` had **no pre-roll buffer** (clipping the first 100 ms of commands like `"t-orch"`, `"s-croll"`, `"o-pen"`) and used a fixed `450.0` RMS threshold without ambient noise tracking.
   - `cactus_transcribe()` passed `nullptr` for `keywords` instead of biasing toward Lili's command vocabulary.

## Changes Made
- **[`AgentLoopController.kt`](../app/src/main/java/com/jarvis/core/agent/AgentLoopController.kt):** Preserved `routeRaw = rawRoute` on `FallbackToLlm` so `Raw Needle:` always reveals Needle 3's real JSON output (including `reasoning`, `suppressed_calls`, `confidence`, or native errors).
- **[`VadChunker.kt`](../app/src/main/java/com/jarvis/core/audio/VadChunker.kt):** Added a **300 ms pre-roll ring buffer** and an **adaptive ambient noise floor** (EMA on non-speech frames, clamped between `450.0` and `1800.0`).
- **[`jarvis_jni.cpp`](../app/src/main/cpp/jarvis_jni.cpp):**
  - Passed command keyword bias list (`flashlight`, `torch`, `wifi`, `bluetooth`, `settings`, `camera`, `scroll`, `open`, `click`, `stop`, `yes`, `no`, `haan`, `nahi`, `nako`, `kholo`, `band`, `chalu`) to `cactus_transcribe()`.
  - Passed filtered default JSON options (`sections: [description, objects, text]`, `fields: [bbox, score]`, `conf: 0.35`, `text_conf: 0.45`, `max_objects: 10`, `max_text_lines: 8`) to `cactus_describe()`.
- **[`RgbaFrameUtils.kt`](../app/src/main/java/com/jarvis/core/vision/RgbaFrameUtils.kt) & [`MirageController.kt`](../app/src/main/java/com/jarvis/core/vision/MirageController.kt):** Added bilinear square center-crop resize to **`512 x 512`** (`MIRAGE_INPUT_SIZE`) matching Mirage's native conv stem, and updated `summarizeMirageJson()` to display description + objects with `%` scores + OCR text lines.
- **Unit Tests:** Updated `RgbaFrameUtilsTest.kt`, `VadChunkerTest.kt`, and `AgentLoopControllerTest.kt`.

## Honest Model Limits (Next Upgrade Path If Needed)
- **`mirage.cact`** is only **21.6 MB (51.3M params, 2-bit)** — even Cactus's own VQAv2 benchmark scores ~31/100. For strong offline object detection/OCR, consider adding a dedicated lightweight detector (e.g., YOLOv8/YOLO11 ONNX via `onnxruntime`) or offline OCR (ML Kit Text Recognition).
- **`whistle.cact`** is only **16.9 MB** and trained on `en, de, fr, es, it, nl, pl` (not Hindi/Kannada/Marathi or Indian-English code-mixing). Since `sherpa-onnx` v2.0.4 is already bundled in the APK, upgrading STT to an offline **`sherpa-onnx` Whisper int8** (`whisper-base` / `whisper-small`) or **SenseVoice** model is the highest-impact accuracy jump available.
