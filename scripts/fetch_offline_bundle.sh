#!/usr/bin/env bash
set -euo pipefail

# Downloads verified real .cact models directly from Hugging Face (Cactus-Compute)
# and pushes them straight to /sdcard/JarvisModels/ via adb.
# Large weights stay OUT of the APK.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
CACHE_DIR="${PROJECT_ROOT}/.offline_bundle"
DEVICE_DIR="/sdcard/JarvisModels"

mkdir -p "${CACHE_DIR}"

echo "[1/2] Downloading real .cact models from Hugging Face..."
curl -fSL -o "${CACHE_DIR}/whistle.cact" "https://huggingface.co/Cactus-Compute/whistle/resolve/main/whistle.cact"
curl -fSL -o "${CACHE_DIR}/mirage.cact"  "https://huggingface.co/Cactus-Compute/mirage/resolve/main/mirage.cact"
curl -fSL -o "${CACHE_DIR}/needle3.cact" "https://huggingface.co/Cactus-Compute/needle3/resolve/main/needle3.cact"
ls -lh "${CACHE_DIR}"/*.cact

echo "[2/2] Pushing .cact model weights to Android device (${DEVICE_DIR})..."
if command -v adb >/dev/null 2>&1 && adb get-state >/dev/null 2>&1; then
  adb shell "mkdir -p ${DEVICE_DIR} ${DEVICE_DIR}/kokoro ${DEVICE_DIR}/fallback"
  adb push "${CACHE_DIR}/whistle.cact" "${DEVICE_DIR}/whistle.cact"
  adb push "${CACHE_DIR}/mirage.cact"  "${DEVICE_DIR}/mirage.cact"
  adb push "${CACHE_DIR}/needle3.cact" "${DEVICE_DIR}/needle3.cact"
  echo "Done. Verify on phone with: adb shell ls -lh ${DEVICE_DIR}"
else
  echo "INFO: No adb device connected. Copy the 3 .cact files in ${CACHE_DIR} into ${DEVICE_DIR}/ on your phone."
fi
