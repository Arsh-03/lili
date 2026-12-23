#!/usr/bin/env bash
set -euo pipefail

# Downloads verified real .cact models (Cactus-Compute) + Kokoro-82M int8 TTS bundle (sherpa-onnx)
# for offline import into Lili's app-private storage (files/models/).
# Large weights stay OUT of the APK.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
CACHE_DIR="${PROJECT_ROOT}/.offline_bundle"
KOKORO_TAR="${CACHE_DIR}/kokoro-int8-en-v0_19.tar.bz2"
KOKORO_ZIP="${CACHE_DIR}/kokoro-int8-en-v0_19.zip"
KOKORO_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-en-v0_19.tar.bz2"

mkdir -p "${CACHE_DIR}"

echo "[1/3] Downloading Cactus .cact models from Hugging Face..."
curl -fSL -o "${CACHE_DIR}/whistle.cact" "https://huggingface.co/Cactus-Compute/whistle/resolve/main/whistle.cact"
curl -fSL -o "${CACHE_DIR}/mirage.cact"  "https://huggingface.co/Cactus-Compute/mirage/resolve/main/mirage.cact"
curl -fSL -o "${CACHE_DIR}/needle3.cact" "https://huggingface.co/Cactus-Compute/needle3/resolve/main/needle3.cact"
ls -lh "${CACHE_DIR}"/*.cact

echo "[2/3] Downloading Kokoro-82M int8 TTS bundle (sherpa-onnx) and zipping for 1-tap import..."
curl -fSL -o "${KOKORO_TAR}" "${KOKORO_URL}"
rm -rf "${CACHE_DIR}/kokoro-int8-en-v0_19" "${KOKORO_ZIP}"
tar -xjf "${KOKORO_TAR}" -C "${CACHE_DIR}"
if command -v zip >/dev/null 2>&1; then
  (cd "${CACHE_DIR}" && zip -rq "${KOKORO_ZIP}" "kokoro-int8-en-v0_19")
  ls -lh "${KOKORO_ZIP}"
elif command -v python3 >/dev/null 2>&1; then
  python3 -c "import shutil; shutil.make_archive('${CACHE_DIR}/kokoro-int8-en-v0_19', 'zip', '${CACHE_DIR}', 'kokoro-int8-en-v0_19')"
  ls -lh "${KOKORO_ZIP}"
else
  echo "WARN: Neither zip nor python3 found; zip ${CACHE_DIR}/kokoro-int8-en-v0_19 manually for phone import."
fi

echo "[3/3] Pushing offline bundle to phone Downloads (/sdcard/Download) for 1-tap import..."
if command -v adb >/dev/null 2>&1 && adb get-state >/dev/null 2>&1; then
  adb push "${CACHE_DIR}/whistle.cact" "/sdcard/Download/whistle.cact"
  adb push "${CACHE_DIR}/mirage.cact"  "/sdcard/Download/mirage.cact"
  adb push "${CACHE_DIR}/needle3.cact" "/sdcard/Download/needle3.cact"
  if [[ -f "${KOKORO_ZIP}" ]]; then
    adb push "${KOKORO_ZIP}" "/sdcard/Download/kokoro-int8-en-v0_19.zip"
  fi
  echo "Done. Open Lili and tap 'Import Model / Kokoro (.cact, .zip, .onnx)' to import into app-private files/models/."
else
  echo "INFO: No adb device connected. Copy the .cact files and kokoro-int8-en-v0_19.zip from ${CACHE_DIR} into your phone's Downloads folder and import inside Lili."
fi
