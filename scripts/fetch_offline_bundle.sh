#!/usr/bin/env bash
set -euo pipefail

# Downloads Cactus v4 android-arm64 runtime + .cact models on PC
# and pushes model weights directly to /sdcard/JarvisModels/ via adb.
# Large weights stay OUT of the APK.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
CACHE_DIR="${PROJECT_ROOT}/.offline_bundle"
CACTUS_CPP_DIR="${PROJECT_ROOT}/app/src/main/cpp/third_party/cactus"
DEVICE_DIR="/sdcard/JarvisModels"

mkdir -p "${CACHE_DIR}" "${CACTUS_CPP_DIR}/include" "${CACTUS_CPP_DIR}/lib/arm64-v8a"

echo "[1/4] Checking for Cactus CLI..."
if ! command -v cactus >/dev/null 2>&1; then
  echo "ERROR: 'cactus' CLI not found."
  echo "Install it first from https://github.com/cactus-compute/cactus"
  echo "  e.g. pip install cactus-compute   (or clone & build)"
  exit 1
fi

echo "[2/4] Downloading Cactus android-arm64 runtime & .cact models..."
# Expected models from q-plan.md: whistle (~17MB), mirage (~22MB), needle3 (~29MB)
for MODEL in whistle mirage needle3; do
  echo "  -> Fetching ${MODEL}..."
  cactus download android-arm64 --model "${MODEL}" --out "${CACHE_DIR}/${MODEL}"
done

echo "[3/4] Staging libcactus.a & cactus.h into C++ third_party directory..."
FOUND_HEADER="$(find "${CACHE_DIR}" -name 'cactus.h' | head -n 1 || true)"
FOUND_LIB="$(find "${CACHE_DIR}" -name 'libcactus.a' | head -n 1 || true)"
if [[ -n "${FOUND_HEADER}" && -n "${FOUND_LIB}" ]]; then
  cp "${FOUND_HEADER}" "${CACTUS_CPP_DIR}/include/cactus.h"
  cp "${FOUND_LIB}"    "${CACTUS_CPP_DIR}/lib/arm64-v8a/libcactus.a"
  echo "  -> Staged cactus.h and libcactus.a"
else
  echo "WARNING: cactus.h or libcactus.a not found in ${CACHE_DIR}."
  echo "         Inspect downloaded archive contents and copy manually into:"
  echo "         ${CACTUS_CPP_DIR}/include/cactus.h"
  echo "         ${CACTUS_CPP_DIR}/lib/arm64-v8a/libcactus.a"
fi

echo "[4/4] Pushing .cact model weights to Android device (${DEVICE_DIR})..."
if command -v adb >/dev/null 2>&1 && adb get-state >/dev/null 2>&1; then
  adb shell "mkdir -p ${DEVICE_DIR} ${DEVICE_DIR}/kokoro ${DEVICE_DIR}/fallback"
  find "${CACHE_DIR}" -name '*.cact' -exec adb push {} "${DEVICE_DIR}/" \;
  echo "  -> Done. Verify on phone with: adb shell ls -lh ${DEVICE_DIR}"
else
  echo "INFO: No adb device connected. Run these commands once your phone is plugged in:"
  echo "  adb shell mkdir -p ${DEVICE_DIR}"
  echo "  find \"${CACHE_DIR}\" -name '*.cact' -exec adb push {} \"${DEVICE_DIR}/\" \\;"
fi
