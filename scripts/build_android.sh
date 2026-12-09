#!/usr/bin/env bash
# Build the arm64-v8a Android release APK for Sistrum.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(dirname "$SCRIPT_DIR")"
OUTPUT_DIR="$PROJECT_DIR/build/app/outputs/flutter-apk"
APK_NAME="app-release.apk"
FLUTTER_ARGS=()
for argument in "$@"; do
  case "$argument" in
    --target-platform|--target-platform=*|--split-per-abi|--no-split-per-abi)
      echo "Error: Android release builds are arm64-v8a only." >&2
      exit 1
      ;;
    *) FLUTTER_ARGS+=("$argument") ;;
  esac
done

cd "$PROJECT_DIR"
if [[ -x "$PROJECT_DIR/.fvm/flutter_sdk/bin/flutter" ]]; then
  FLUTTER_COMMAND=("$PROJECT_DIR/.fvm/flutter_sdk/bin/flutter")
  DART_COMMAND=("$PROJECT_DIR/.fvm/flutter_sdk/bin/dart")
elif command -v fvm >/dev/null 2>&1; then
  FLUTTER_COMMAND=(fvm flutter)
  DART_COMMAND=(fvm dart)
elif command -v flutter >/dev/null 2>&1; then
  FLUTTER_COMMAND=(flutter)
  DART_COMMAND=(dart)
else
  echo "Error: install the Flutter version pinned in .fvmrc with FVM." >&2
  exit 1
fi
PINNED_FLUTTER_VERSION="$(python3 -c 'import json, sys; print(json.load(open(sys.argv[1]))["flutter"])' "$PROJECT_DIR/.fvmrc")"
FLUTTER_VERSION="$("${FLUTTER_COMMAND[@]}" --version --machine | python3 -c 'import json, sys; print(json.load(sys.stdin)["frameworkVersion"])')"
if [[ "$FLUTTER_VERSION" != "$PINNED_FLUTTER_VERSION" ]]; then
  echo "Error: Flutter $PINNED_FLUTTER_VERSION is required; found $FLUTTER_VERSION." >&2
  exit 1
fi
"${DART_COMMAND[@]}" scripts/prepare_flutter_sdk.dart
"${DART_COMMAND[@]}" scripts/gen_l10n.dart
# `flutter test` regenerates the plugin registrant with dev dependencies,
# including integration_test. Release builds exclude them; drop the debug
# files so Flutter generates the release registrant instead of reusing it.
rm -f android/app/src/main/java/io/flutter/plugins/GeneratedPluginRegistrant.java
rm -f .flutter-plugins-dependencies
BUILD_GIT_COMMIT="$(git rev-parse --short=8 HEAD)"
"${FLUTTER_COMMAND[@]}" build apk \
  --release \
  --obfuscate \
  --split-debug-info "$PROJECT_DIR/build/symbols/android" \
  --target-platform android-arm64 \
  --dart-define="GIT_COMMIT=$BUILD_GIT_COMMIT" \
  --dart-define="SISTRUM_MOBILE=true" \
  ${FLUTTER_ARGS[@]+"${FLUTTER_ARGS[@]}"}

if [[ ! -f "$OUTPUT_DIR/$APK_NAME" ]]; then
  echo "Error: expected APK was not created: $OUTPUT_DIR/$APK_NAME" >&2
  exit 1
fi
python3 scripts/check_backend_apk.py "$OUTPUT_DIR/$APK_NAME" \
  --backend rust --abis arm64-v8a

echo "Built Android release APK: $OUTPUT_DIR/$APK_NAME"
