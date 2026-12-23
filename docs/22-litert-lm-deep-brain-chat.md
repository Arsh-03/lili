# Feature 22 — Offline Deep Brain via `LiteRT-LM` (`Gemma 4 E2B`) + Chat & Transcript Cleanup

## Why
The resident Cactus models (`needle3.cact` ~29 MB, `whistle.cact` ~17 MB) are tiny, ultra-fast specialized models — Needle 3 only emits constrained tool calls and cannot reason, explain, chat, or clean noisy conversational speech. Meanwhile, `FallbackLlmManager` expected a `.cact` chat LLM (`qwen3.5-2b-int4.cact`) that isn't generally available as a drop-in reasoning model.

## Changes
1. **Verified Dependency (`app/build.gradle.kts`):**
   - Added `com.google.ai.edge.litertlm:litertlm-android:0.21.0` (`9.4 MB` AAR, `liblitertlm_jni.so` `9.6 MB`).
   - Verified via AAR `AndroidManifest.xml` inspection: **zero permissions** (no `INTERNET`, strictly air-gapped).
2. **Storage & Import (`ModelPaths.kt`, `ModelImporter.kt`):**
   - Added `files/models/litert/` subdir (`LITERT_SUBDIR`) and `resolveLiteRtModelFile()`.
   - `ModelImporter` routes `.litertlm` files directly into `files/models/litert/`.
3. **Pure-Kotlin Prompt & Parser (`LiteRtPromptHelper.kt`):**
   - Compact `CHAT_SYSTEM_PROMPT` and `CLEAN_SYSTEM_PROMPT` tuned for Indian English / Hinglish typos.
   - `parseCleanResponse()` extracts `INTENT:` and `ANSWER:` cleanly.
4. **Offline Deep Brain Engine (`LiteRtLmEngine.kt`):**
   - Built strictly against `javap`-verified `litertlm-android:0.21.0` API (`EngineConfig(modelPath, Backend.CPU(threadCount), maxNumTokens=2048, cacheDir)`, `Engine.initialize()`, `ConversationConfig(systemInstruction, thinkingConfig=ThinkingConfig(false))`, `sendMessage`).
   - Single dedicated executor thread owns `Engine` and `Conversation` (init, inference, close).
   - Safe single-close lifecycle + RAM headroom check + manual unload + `onTrimMemory` auto-unload.
   - Three modes:
     - **Multi-turn `chat()`** (offline Q&A, deep analysis, replies spoken via Kokoro if ready).
     - **`cleanAndInterpret()`** (cleans noisy STT transcripts + current app context into `INTENT` + `ANSWER`).
     - **`FallbackRuntime` adapter** wired into `FallbackLlmManager` (prefers `.litertlm` whenever imported, otherwise keeps legacy `.cact` path).
5. **App Wiring & UI (`JarvisApp.kt`, `MainActivity.kt`):**
   - Added **`Deep Brain Chat & Analysis (LiteRT-LM)`** card: live model status/size, multi-turn chat box + **Ask**, **Clean Heard** (analyzes last STT transcript + active app), **Run Cleaned Intent**, **Speak: ON/OFF**, **Clear Chat**, **Unload**, and recent conversation view.
   - Importing a `.litertlm` file refreshes the card immediately.

## Recommended Verified Models
- **Deep Brain (Chat + Analysis + Cleanup):**
  - `gemma-4-E2B-it.litertlm` (~2.58 GB, `litert-community/gemma-4-E2B-it-litert-lm` on Hugging Face — ~0.8 GB active text weights with mmap'd embeddings).
- **Stronger Hindi/Indian Whisper STT (optional drop-in upgrade):**
  - `ippocode/indic-asr-onnx` → `models/whisper-small-hi/` (`encoder.int8.onnx`, `decoder.int8.onnx`, `tokens.txt` — zip those 3 files and import into Lili).

## Verification
- Added `LiteRtPromptHelperTest.kt` (prompt building, `INTENT:`/`ANSWER:` parsing, error/ok JSON formatting).
- CI `aapt dump permissions` enforces zero network permissions after adding `litertlm-android:0.21.0`.
