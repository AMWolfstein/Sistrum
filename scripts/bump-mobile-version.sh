#!/usr/bin/env bash
# Bumps the Android application version and derives the version code.
# Version code = major * 10000 + minor * 100 + patch.
# Usage: bash scripts/bump-mobile-version.sh <new-version>
# Example: bash scripts/bump-mobile-version.sh 1.0.1

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ANDROID_BUILD_FILE="${REPO_ROOT}/mobile/androidApp/build.gradle.kts"
MAX_VERSION_CODE=2147483647

if [[ $# -ne 1 ]]; then
    echo "Error: expected exactly one argument" >&2
    echo "Usage: bash scripts/bump-mobile-version.sh <new-version>" >&2
    exit 1
fi

NEW_VERSION="$1"

if [[ "$NEW_VERSION" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]]; then
    RAW_MAJOR="${BASH_REMATCH[1]}"
    RAW_MINOR="${BASH_REMATCH[2]}"
    RAW_PATCH="${BASH_REMATCH[3]}"
else
    echo "Error: version must match X.Y.Z format (got: $NEW_VERSION)" >&2
    exit 1
fi

normalize_component() {
    local value="$1"
    value="${value#"${value%%[!0]*}"}"
    printf '%s' "${value:-0}"
}

MAJOR_STR=$(normalize_component "$RAW_MAJOR")
MINOR_STR=$(normalize_component "$RAW_MINOR")
PATCH_STR=$(normalize_component "$RAW_PATCH")

if (( ${#MAJOR_STR} > 6 )); then
    echo "Error: major version is out of range (got: $NEW_VERSION)" >&2
    exit 1
fi

if (( ${#MINOR_STR} > 2 || ${#PATCH_STR} > 2 )); then
    echo "Error: minor and patch must be between 0 and 99 (got: $NEW_VERSION)" >&2
    exit 1
fi

MAJOR=$((10#$MAJOR_STR))
MINOR=$((10#$MINOR_STR))
PATCH=$((10#$PATCH_STR))

if (( MINOR > 99 || PATCH > 99 )); then
    echo "Error: minor and patch must be between 0 and 99 (got: $NEW_VERSION)" >&2
    exit 1
fi

NEW_VERSION_CODE=$((MAJOR * 10000 + MINOR * 100 + PATCH))

if (( NEW_VERSION_CODE < 1 || NEW_VERSION_CODE > MAX_VERSION_CODE )); then
    echo "Error: version code $NEW_VERSION_CODE for $NEW_VERSION is outside the Android range 1..$MAX_VERSION_CODE" >&2
    exit 1
fi

OLD_VERSION=$(sed -nE 's/^[[:space:]]*versionName = "([0-9]+\.[0-9]+\.[0-9]+)"/\1/p' "$ANDROID_BUILD_FILE")
OLD_VERSION_CODE=$(sed -nE 's/^[[:space:]]*versionCode = ([0-9]+)/\1/p' "$ANDROID_BUILD_FILE")

if [[ -z "$OLD_VERSION" || -z "$OLD_VERSION_CODE" ]]; then
    echo "Error: could not detect Android version from $ANDROID_BUILD_FILE" >&2
    exit 1
fi

if (( NEW_VERSION_CODE <= OLD_VERSION_CODE )); then
    echo "Error: version code $NEW_VERSION_CODE for $NEW_VERSION must be greater than current code $OLD_VERSION_CODE (no downgrades)" >&2
    exit 1
fi

echo "Bumping Android version: $OLD_VERSION ($OLD_VERSION_CODE) → $NEW_VERSION ($NEW_VERSION_CODE)"

sedi() {
    if [[ "$(uname)" == "Darwin" ]]; then
        sed -i '' "$@"
    else
        sed -i "$@"
    fi
}

sedi "s/versionName = \"${OLD_VERSION}\"/versionName = \"${NEW_VERSION}\"/" "$ANDROID_BUILD_FILE"
sedi "s/versionCode = ${OLD_VERSION_CODE}/versionCode = ${NEW_VERSION_CODE}/" "$ANDROID_BUILD_FILE"

echo "  updated mobile/androidApp/build.gradle.kts"
echo ""
echo "Done. Android version bumped to $NEW_VERSION ($NEW_VERSION_CODE)"
