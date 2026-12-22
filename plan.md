# Project Plan: JarvisCore (100% Air-Gapped Android AI Agent)

## 1. Mission & Non-Negotiable Constraints
Build a native Android Kotlin + C++ (JNI) application (`JarvisCore`) that provides vision, speech, and autonomous device control ("hands") with zero cloud dependency.

- **Air-Gap Security:** **DO NOT** declare `<uses-permission android:name="android.permission.INTERNET" />` in `AndroidManifest.xml`. Disable all telemetry flags (`CACTUS_TELEMETRY=0`). Zero outbound network sockets permitted.
- **Target Hardware Budget:** 8 GB physical RAM (+8 GB extendable virtual RAM treated as unusable for active weights) and 64 GB free storage.
  - **Safe Active AI RAM Ceiling:** ~3.5 GB max.
  - **Always-On Tier Target:** < 200 MB RAM resident continuously.
  - **Deep Reasoning Tier:** Lazy-loaded only on demand, unloaded after 45–60s idle, `use_mmap = true`, `use_mlock = false`, max context 2,048 tokens.
- **Primary ABI:** `arm64-v8a` only (keeps APK tiny and avoids bundling unused architectures).

## 2. Architecture Stack
| Layer | Component | Residency | Purpose |
| :--- | :--- | :--- | :--- |
| **Native Runtime** | Cactus v4 (`libcactus.a` + `cactus.h`) | Resident | Single native C++ engine via JNI |
| **Ears (Wake + STT)** | `openWakeWord` + **Whistle** (~17 MB) | Resident | 16 kHz mono PCM transcription with VAD chunking (<30s) |
| **Hands (Router)** | **Needle 3** (20L, ~29 MB) | Resident | Typed JSON tool-calling with calibrated confidence score |
| **Eyes (Vision)** | **Mirage** (~22 MB, 2-bit) | Resident | Object boxes, spatial relations, UI grounding, Latin OCR |
| **Mouth (TTS)** | **Kokoro-82M** (via `sherpa-onnx` JNI) | Resident | Offline neural speech synthesis |
| **Deep Brain (Optional)** | **Qwen 3.5-2B int4** or **Gemma 4 E2B int4** | Lazy-loaded | General Q&A & complex vision only when Needle returns `[]` |

## 3. Repository Structure
```text
JarvisCore/
├── app/src/main/
│   ├── AndroidManifest.xml                  # NO INTERNET permission; Accessibility + Foreground Service
│   ├── cpp/
│   │   ├── CMakeLists.txt                   # Links libcactus.a & libsherpa-onnx-jni.so for arm64-v8a
│   │   └── jarvis_jni.cpp                   # Thread-safe JNI wrapper (Whistle, Mirage, Needle 3)
│   ├── java/com/jarvis/core/
│   │   ├── JarvisApp.kt                     # Initializes encrypted local store & memory monitor
│   │   ├── service/
│   │   │   ├── VoiceForegroundService.kt    # AudioRecord (16kHz) + VAD + Whistle + Kokoro TTS
│   │   │   └── JarvisAccessibilityService.kt # Node pruner (<1024 tok) + safe gesture executor
│   │   ├── agent/
│   │   │   ├── ToolRegistry.kt              # Narrow JSON tool schemas for Needle 3
│   │   │   ├── ConfidenceRouter.kt          # >0.75 auto, 0.35-0.75 confirm, <0.35 fallback
│   │   │   └── FallbackLlmManager.kt        # Lazy mmap loader + 60s idle unloader + camera lock
│   │   ├── vision/
│   │   │   └── MirageController.kt          # CameraX / screenshot -> Mirage scene graph
│   │   └── security/
│   │       └── PackageGuard.kt              # Hardcoded denylist (banking, UPI, password managers)
│   └── res/xml/accessibility_service_config.xml
├── scripts/
│   └── fetch_offline_bundle.sh              # Downloads android-arm64 weights on PC & pushes via adb
└── plan.md
```

## 4. Phased Implementation Roadmap

### Phase 1: Project Skeleton & Air-Gap Baseline
- [ ] Scaffold a clean Kotlin + Jetpack Compose Android project (`minSdk = 28`, `targetSdk = 35`, `abiFilters "arm64-v8a"`).
- [ ] Verify `AndroidManifest.xml` contains **zero** `INTERNET` or `ACCESS_NETWORK_STATE` permissions.
- [ ] Configure `CMakeLists.txt` with NDK support for `arm64-v8a`.
- [ ] Create `scripts/fetch_offline_bundle.sh` to download Cactus `android-arm64` runtime + `.cact` models (`whistle`, `mirage`, `needle3`) into `/sdcard/JarvisModels/` via `adb push` (keep large weights out of the APK).

### Phase 2: Native JNI Bridge & Reflex Core
- [ ] Implement `jarvis_jni.cpp` exposing clean Kotlin calls: `initModels(dir)`, `transcribeAudio(pcmShortArray)`, `analyzeFrame(bitmapOrBytes)`, `routeCommand(transcript, screenJson, toolsJson)`.
- [ ] Verify Whistle, Mirage, and Needle 3 initialize and return `peak_ram_mb` < 200 MB combined.
- [ ] Integrate `sherpa-onnx` with Kokoro-82M for local voice output.

### Phase 3: The "Ears" & Continuous Voice Loop
- [ ] Build `VoiceForegroundService` (`foregroundServiceType="microphone|camera"`).
- [ ] Capture 16 kHz mono PCM via `AudioRecord`.
- [ ] Add lightweight VAD to split speech on natural pauses (strictly enforcing Whistle's <30s clip ceiling).
- [ ] Wire transcript output into `ConfidenceRouter`.

### Phase 4: The "Hands" (`AccessibilityService` + Safety Gates)
- [ ] Implement `JarvisAccessibilityService` with `canRetrieveWindowContent="true"` and `canPerformGestures="true"`.
- [ ] Write a **Node Pruner** that strips non-interactive containers and emits a compact JSON array `[id, label, role, cx, cy]` strictly under **1,024 tokens** (Needle 3 context limit).
- [ ] Expose narrow primitives in `ToolRegistry.kt`:
  - `launch_app(package_name)`
  - `click_node(id)` / `click_xy(x, y)`
  - `input_text(id, text)`
  - `scroll_screen(direction)`
  - `inspect_camera(query)`
  - `toggle_system(setting, state)`
- [ ] Implement `ConfidenceRouter.kt`:
  - Confidence `> 0.75`: Execute immediately (unless blocked by `PackageGuard`).
  - Confidence `0.35 – 0.75`: Speak confirmation prompt via Kokoro TTS and wait for "yes/no".
  - Confidence `< 0.35` or `function_calls: []`: Route to `FallbackLlmManager`.
- [ ] Enforce `PackageGuard.kt` denylist (never read nodes or inject taps in banking, UPI, or password-manager apps).

### Phase 5: The "Eyes" (`MirageController`)
- [ ] Bind CameraX image analysis to Mirage (22 MB) for live bounding boxes, spatial relations, and Latin OCR.
- [ ] Enforce **Sequential Camera Handoff**: always close the CameraX session before invoking `FallbackLlmManager` so the camera ISP (400–700 MB) and fallback LLM never overlap in RAM.

### Phase 6: Deep Brain Fallback (8 GB RAM Safe)
- [ ] Implement `FallbackLlmManager.kt` to lazy-load an `int4` quantized model (start with Qwen 3.5-2B int4 for headroom; optionally test Gemma 4 E2B int4).
- [ ] Set `use_mmap = true`, `use_mlock = false`, and cap context at `2048` tokens.
- [ ] Add an idle coroutine timer to automatically unload the fallback model after 60 seconds and trigger GC.

## 5. Verification Checklist
- [ ] **Airplane Mode Test:** Complete full voice -> vision -> UI tap loop with Wi-Fi and Mobile Data off.
- [ ] **APK Permission Audit:** Run `aapt dump permissions app-debug.apk` to verify zero network permissions exist.
- [ ] **Memory Stability Test:** Monitor `adb shell dumpsys meminfo <package>` during 15 minutes of continuous operation; confirm Android `lmkd` never kills the foreground service.
- [ ] **Safety Gate Test:** Verify `PackageGuard` blocks reads/taps inside a test sensitive package.