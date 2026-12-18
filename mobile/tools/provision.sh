#!/usr/bin/env bash
# Provision every native dependency the Android app needs from a clean checkout.
#
# Safe to run repeatedly. Downloads are verified by the original scripts:
#   scripts/fetch-lua.sh          (Lua 5.5.1, fixed SHA-256)
#   scripts/build-ffmpeg-android.sh (FFmpeg 9.1, fixed SHA-256)
#
# The generated Lua sources, FFmpeg shared libraries, headers and font Python
# environment are ignored by git and can be removed at any time; running this
# script restores them.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
MOBILE="${ROOT}/mobile"
cd "${ROOT}"

if [[ ! -f mobile/NativeLua/Sources/NativeLua/lua/lapi.c ]]; then
    echo "==> Fetching Lua for mobile"
    bash scripts/fetch-lua.sh mobile
fi

if [[ ! -f mobile/androidApp/src/main/jniLibs/arm64-v8a/libavcodec.so \
      || ! -f mobile/androidApp/build/ffmpeg/include/libavcodec/avcodec.h ]]; then
    echo "==> Building FFmpeg for Android arm64-v8a"
    bash scripts/build-ffmpeg-android.sh arm64-v8a
fi

# The Gradle font-subset task needs fontTools and brotli. Keep that interpreter
# inside this checkout so a clean copy never borrows one from another checkout.
# Versions and wheel hashes are pinned in tools/requirements-font.txt.
FONT_PYTHON="${MOBILE}/build/provision-python/bin/python3"
if [[ ! -x "${FONT_PYTHON}" ]] || ! "${FONT_PYTHON}" -c 'import fontTools, brotli' 2>/dev/null; then
    echo "==> Creating the font-subset Python environment"
    rm -rf "${MOBILE}/build/provision-python"
    python3 -m venv "${MOBILE}/build/provision-python"
    "${FONT_PYTHON}" -m pip install --quiet --disable-pip-version-check --require-hashes --only-binary=:all: \
        -r "${MOBILE}/tools/requirements-font.txt"
fi

# build.gradle.kts reads python3 from mobile/local.properties and passes it to
# ProcessBuilder as a command. Point it at the absolute path of this checkout's
# environment, preserving every other property.
if [[ -f "${MOBILE}/local.properties" ]]; then
    temporary="$(mktemp "${MOBILE}/local.properties.XXXXXX")"
    grep -v '^python3=' "${MOBILE}/local.properties" > "${temporary}" || true
    printf 'python3=%s\n' "${FONT_PYTHON}" >> "${temporary}"
    mv -f "${temporary}" "${MOBILE}/local.properties"
fi

echo "native dependencies are ready"
