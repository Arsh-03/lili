#!/usr/bin/env bash
set -euo pipefail

# Downloads verified real .cact models (Cactus-Compute) + Kokoro-82M int8 TTS bundle (sherpa-onnx)
# and optionally Whisper-base multilingual STT (--with-whisper) for 1-tap offline import into Lili.
# Large weights stay OUT of the APK.

WITH_WHISPER=0
if [[ "${1:-}" == "--with-whisper" ]]; then
  WITH_WHISPER=1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
CACHE_DIR="${PROJECT_ROOT}/.offline_bundle"
KOKORO_TAR="${CACHE_DIR}/kokoro-int8-en-v0_19.tar.bz2"
KOKORO_ZIP="${CACHE_DIR}/kokoro-int8-en-v0_19.zip"
KOKORO_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-en-v0_19.tar.bz2"
WHISPER_TAR="${CACHE_DIR}/sherpa-onnx-whisper-base.tar.bz2"
WHISPER_ZIP="${CACHE_DIR}/sherpa-onnx-whisper-base.zip"
WHISPER_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.tar.bz2"

mkdir -p "${CACHE_DIR}"

zip_dir() {
  local folder_name="$1"
  local out_zip="$2"
  rm -f "${out_zip}"
  if command -v zip >/dev/null 2>&1; then
    (cd "${CACHE_DIR}" && zip -rq "${out_zip}" "${folder_name}")
  elif command -v python3 >/dev/null 2>&1; then
    python3 -c "import shutil; shutil.make_archive('${out_zip%.zip}', 'zip', '${CACHE_DIR}', '${folder_name}')"
  else
    echo "WARN: Neither zip nor python3 found; zip ${CACHE_DIR}/${folder_name} manually."
    return 1
  fi
  ls -lh "${out_zip}"
}

echo "[1/3] Downloading Cactus .cact models from Hugging Face..."
curl -fSL -o "${CACHE_DIR}/whistle.cact" "https://huggingface.co/Cactus-Compute/whistle/resolve/main/whistle.cact"
curl -fSL -o "${CACHE_DIR}/mirage.cact"  "https://huggingface.co/Cactus-Compute/mirage/resolve/main/mirage.cact"
curl -fSL -o "${CACHE_DIR}/needle3.cact" "https://huggingface.co/Cactus-Compute/needle3/resolve/main/needle3.cact"
ls -lh "${CACHE_DIR}"/*.cact

echo "[2/3] Downloading Kokoro-82M int8 TTS bundle (sherpa-onnx) and zipping for 1-tap import..."
curl -fSL -o "${KOKORO_TAR}" "${KOKORO_URL}"
rm -rf "${CACHE_DIR}/kokoro-int8-en-v0_19"
tar -xjf "${KOKORO_TAR}" -C "${CACHE_DIR}"
zip_dir "kokoro-int8-en-v0_19" "${KOKORO_ZIP}" || true

if [[ "${WITH_WHISPER}" -eq 1 ]]; then
  echo "[2b/3] Downloading Whisper-base multilingual STT bundle (sherpa-onnx)..."
  curl -fSL -o "${WHISPER_TAR}" "${WHISPER_URL}"
  rm -rf "${CACHE_DIR}/sherpa-onnx-whisper-base"
  tar -xjf "${WHISPER_TAR}" -C "${CACHE_DIR}"
  zip_dir "sherpa-onnx-whisper-base" "${WHISPER_ZIP}" || true
else
  echo "INFO: Pass --with-whisper to also download sherpa-onnx-whisper-base.zip for higher-accuracy STT."
fi

echo "[3/3] Pushing offline bundle to phone Downloads (/sdcard/Download) for 1-tap import..."
if command -v adb >/dev/null 2>&1 && adb get-state >/dev/null 2>&1; then
  adb push "${CACHE_DIR}/whistle.cact" "/sdcard/Download/whistle.cact"
  adb push "${CACHE_DIR}/mirage.cact"  "/sdcard/Download/mirage.cact"
  adb push "${CACHE_DIR}/needle3.cact" "/sdcard/Download/needle3.cact"
  [[ -f "${KOKORO_ZIP}" ]] && adb push "${KOKORO_ZIP}" "/sdcard/Download/kokoro-int8-en-v0_19.zip"
  [[ -f "${WHISPER_ZIP}" ]] && adb push "${WHISPER_ZIP}" "/sdcard/Download/sherpa-onnx-whisper-base.zip"
  echo "Done. Open Lili and tap 'Import Model (.cact, Kokoro/Whisper .zip)'."
else
  echo "INFO: No adb device connected. Copy the .cact and .zip files in ${CACHE_DIR} into your phone's Downloads folder and import inside Lili."
fi
