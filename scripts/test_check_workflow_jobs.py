"""Tests for the release workflow dependency checker and exact pin."""

import hashlib
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

SCRIPTS = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPTS))

import check_workflow_jobs as checker

WORKFLOW_PATH = SCRIPTS.parent / ".github/workflows/release.yml"
VALID_BYTES = WORKFLOW_PATH.read_bytes()
VALID_WORKFLOW = VALID_BYTES.decode("utf-8")


def mutate(old: str, new: str, count: int = 1) -> str:
    found = VALID_WORKFLOW.count(old)
    if found != count:
        raise AssertionError(f"anchor occurs {found} times, expected {count}: {old!r}")
    return VALID_WORKFLOW.replace(old, new, count)


def small_workflow(jobs: str) -> str:
    return "name: Fixture\non: push\njobs:\n" + jobs


BASE_JOBS = """  first:
    runs-on: ubuntu-latest
    steps:
      - run: echo first
  second:
    runs-on: ubuntu-latest
    needs: first
    steps:
      - run: echo ${{ needs.first.outputs.value }}
  third:
    runs-on: ubuntu-latest
    needs: [first, second]
    steps:
      - run: echo ${{ needs.first.outputs.value }} ${{ needs.second.result }}
"""

EXPECTED_NEEDS = {
    'get-version': (),
    'build-android': ('get-version',),
    'create-release': ('get-version', 'build-android'),
}

EXPECTED_JOB_FIELDS = {
    'get-version': {
        'runs-on': r'''    runs-on: ubuntu-latest''',
        'outputs': r'''    outputs:
      version: ${{ steps.version.outputs.version }}
      is_prerelease: ${{ steps.version.outputs.is_prerelease }}''',
    },
    'build-android': {
        'runs-on': r'''    runs-on: ubuntu-latest''',
        'needs': r'''    needs: get-version''',
        'if': r'''    if: ${{ github.event_name != 'workflow_dispatch' || inputs.mobile }}''',
    },
    'create-release': {
        'runs-on': r'''    runs-on: ubuntu-latest''',
        'needs': r'''    needs: [get-version, build-android]''',
        'if': r'''    if: >-
      ${{ !cancelled()
      && needs.build-android.result == 'success' }}''',
        'permissions': r'''    permissions:
      contents: write''',
    },
}

EXPECTED_JOB_STEPS = {
    'get-version': [
        r'''      - name: Get version
        id: version
        env:
          EVENT_NAME: ${{ github.event_name }}
          INPUT_VERSION: ${{ github.event.inputs.version }}
        run: |
          if [ "$EVENT_NAME" = "workflow_dispatch" ]; then
            VERSION="$INPUT_VERSION"
          else
            VERSION="${GITHUB_REF#refs/tags/}"
          fi
          if [[ ! "$VERSION" =~ ^v?[0-9]+\.[0-9]+\.[0-9]+([.-][0-9A-Za-z.-]+)?$ ]]; then
            echo "Invalid release version" >&2
            exit 1
          fi
          printf 'version=%s\n' "$VERSION" >> "$GITHUB_OUTPUT"

          # Check if version contains -preview, -beta, -rc, or -alpha (NOT -hotfix)
          VERSION_LOWER=$(echo "$VERSION" | tr '[:upper:]' '[:lower:]')
          if [[ "$VERSION_LOWER" == *"-preview"* ]] || [[ "$VERSION_LOWER" == *"-beta"* ]] || [[ "$VERSION_LOWER" == *"-rc"* ]] || [[ "$VERSION_LOWER" == *"-alpha"* ]]; then
            echo "is_prerelease=true" >> "$GITHUB_OUTPUT"
            echo "Detected pre-release version: $VERSION"
          else
            echo "is_prerelease=false" >> "$GITHUB_OUTPUT"
            echo "Detected stable version: $VERSION"
          fi''',
    ],
    'build-android': [
        r'''      - name: Free disk space
        run: |
          # Remove large unused tools (~15GB total). Docker prune was dropped:
          # it took 1-2 minutes and the rm below already frees enough.
          sudo rm -rf /usr/share/dotnet
          sudo rm -rf /opt/ghc
          sudo rm -rf /opt/hostedtoolcache/CodeQL
          sudo rm -rf /usr/local/share/boost
          sudo rm -rf /usr/share/swift
          sudo rm -rf /usr/local/.ghcup
          df -h''',
        r'''      - name: Checkout repository
        uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1''',
        r'''      - name: Setup Java
        uses: actions/setup-java@de7274f081f381c8f8158605e0321c36c376e2e6 # v6.0.1
        with:
          distribution: "temurin"
          java-version: "25"''',
        r'''      - name: Activate pinned Rust toolchain
        working-directory: rust_backend
        run: rustup show''',
        r'''      - name: Install Rust binding generator dependencies
        run: |
          sudo apt-get update
          sudo apt-get install -y libclang-dev''',
        r'''      - name: Cache Gradle
        uses: actions/cache@55cc8345863c7cc4c66a329aec7e433d2d1c52a9 # v6.1.0
        with:
          path: |
            ~/.gradle/caches/modules-2
            ~/.gradle/wrapper
          # Do not publish transforms of the decrypted SDK in shared caches.
          key: gradle-public-dependencies-${{ runner.os }}-${{ hashFiles('**/*.gradle*', '**/gradle-wrapper.properties') }}
          restore-keys: gradle-public-dependencies-${{ runner.os }}-''',
        r'''      - name: Cache Android NDK
        uses: actions/cache@55cc8345863c7cc4c66a329aec7e433d2d1c52a9 # v6.1.0
        with:
          path: /usr/local/lib/android/sdk/ndk/30.0.16248370
          key: ndk-30.0.16248370''',
        r'''      - name: Install Android SDK & NDK
        run: |
          echo "ANDROID_HOME=$ANDROID_HOME"
          echo "ANDROID_SDK_ROOT=$ANDROID_SDK_ROOT"

          yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses || true

          # Install NDK r30 (supports 16KB page size for Android 15+)
          # Keep the installed platform aligned with compileSdk/targetSdk.
          "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" \
            "ndk;30.0.16248370" \
            "platforms;android-37.0" \
            "build-tools;37.0.0" \
            "cmake;4.1.2"

          echo "ANDROID_NDK_HOME=$ANDROID_HOME/ndk/30.0.16248370" >> "$GITHUB_ENV"''',
        r'''      - name: Setup Flutter
        uses: subosito/flutter-action@1a449444c387b1966244ae4d4f8c696479add0b2 # v2
        with:
          channel: "stable"
          flutter-version-file: .fvmrc
          cache: true''',
        r'''      - name: Cache pub dependencies
        uses: actions/cache@55cc8345863c7cc4c66a329aec7e433d2d1c52a9 # v6.1.0
        with:
          path: ~/.pub-cache
          key: pub-${{ runner.os }}-${{ hashFiles('pubspec.lock') }}
          restore-keys: pub-${{ runner.os }}-''',
        r'''      - name: Get Flutter dependencies
        run: |
          flutter pub get
          dart scripts/gen_l10n.dart''',
        r'''      - name: Prepare Flutter framework patch
        run: dart scripts/prepare_flutter_sdk.dart''',
        r'''      - name: Generate app icons
        run: dart run flutter_launcher_icons''',
        r'''      - name: Build release APKs
        env:
          LASTFM_API_KEY: ${{ secrets.LASTFM_API_KEY }}
          LASTFM_API_SECRET: ${{ secrets.LASTFM_API_SECRET }}
        run: |
          bash scripts/build_android.sh --target lib/main.dart \
            --dart-define="LASTFM_API_KEY=$LASTFM_API_KEY" \
            --dart-define="LASTFM_API_SECRET=$LASTFM_API_SECRET"
          ls -la build/app/outputs/flutter-apk/''',
        r'''      - name: Sign and verify release APKs (V1/V2/V3/V4)
        env:
          VERSION: ${{ needs.get-version.outputs.version }}
          KEYSTORE_BASE64: ${{ secrets.KEYSTORE_BASE64 }}
          KEY_ALIAS: ${{ secrets.KEY_ALIAS }}
          KEYSTORE_PASSWORD: ${{ secrets.KEYSTORE_PASSWORD }}
          KEY_PASSWORD: ${{ secrets.KEY_PASSWORD }}
        run: |
          set -euo pipefail
          : "${KEYSTORE_BASE64:?Missing KEYSTORE_BASE64}"
          : "${KEY_ALIAS:?Missing KEY_ALIAS}"
          : "${KEYSTORE_PASSWORD:?Missing KEYSTORE_PASSWORD}"
          export KEY_PASSWORD="${KEY_PASSWORD:-$KEYSTORE_PASSWORD}"

          umask 077
          signing_dir="$(mktemp -d "$RUNNER_TEMP/mornye-signing.XXXXXX")"
          trap 'rm -rf "$signing_dir"' EXIT
          printf '%s' "$KEYSTORE_BASE64" | base64 --decode > "$signing_dir/release.jks"
          build_tools="$ANDROID_HOME/build-tools/37.0.0"
          apksigner="$build_tools/apksigner"
          apk_dir=build/app/outputs/flutter-apk

          for target in arm64-v8a:arm64; do
            abi="${target%%:*}"
            label="${target##*:}"
            apk="$apk_dir/Mornye-${VERSION}-${label}.apk"
            "$apksigner" sign \
              --ks "$signing_dir/release.jks" \
              --ks-key-alias "$KEY_ALIAS" \
              --ks-pass env:KEYSTORE_PASSWORD \
              --key-pass env:KEY_PASSWORD \
              --v1-signing-enabled true \
              --v2-signing-enabled true \
              --v3-signing-enabled true \
              --v4-signing-enabled true \
              --out "$apk" "$apk_dir/app-${abi}-release.apk"

            # V4 is written beside the APK as "$apk.idsig" for incremental
            # ADB installs; normal installers keep using V1-V3 inside the APK.
            if [ ! -s "$apk.idsig" ]; then
              echo "ERROR: APK signature V4 file was not created: $apk.idsig" >&2
              exit 1
            fi

            # Verify the app's supported Android versions, then explicitly
            # exercise V1 too: the manifest's minSdk 24 normally skips it.
            "$apksigner" verify "$apk"
            report="$("$apksigner" verify --verbose --print-certs --min-sdk-version 21 \
              --v4-signature-file "$apk.idsig" "$apk")"
            for scheme in 1 2 3 4; do
              if ! grep -Eq "Verified using v${scheme} scheme.*: true" <<< "$report"; then
                echo "ERROR: APK signature V${scheme} did not verify: $apk" >&2
                exit 1
              fi
            done
            if grep -qi "Android Debug" <<< "$report"; then
              echo "ERROR: Refusing to publish a debug-signed APK" >&2
              exit 1
            fi
            package="$("$build_tools/aapt2" dump packagename "$apk")"
            python3 scripts/apk_signing.py --verify-package "$package" <<< "$report"
            printf '%s\n' "$report" | grep -E '^Verifies$|^Verified using v[1234] scheme|certificate SHA-256 digest:'
          done''',
        r'''      - name: Audit signed Rust APKs before upload
        env:
          VERSION: ${{ needs.get-version.outputs.version }}
        run: |
          python3 -m unittest discover -s scripts -p 'test_check_backend_apk.py'
          apk_dir=build/app/outputs/flutter-apk
          python3 scripts/check_backend_apk.py "$apk_dir/Mornye-${VERSION}-arm64.apk" \
            --backend rust --abis arm64-v8a
          "$ANDROID_HOME/build-tools/37.0.0/zipalign" -c -P 16 4 \
            "$apk_dir/Mornye-${VERSION}-arm64.apk"
          (cd "$apk_dir" && sha256sum Mornye-*.apk > SHA256SUMS.txt)''',
        r'''      - name: Record Android symbol provenance
        run: |
          test -s build/symbols/android/app.android-arm64.symbols
          test -s build/app/outputs/mapping/release/mapping.txt
          git rev-parse HEAD > build/symbols/android/commit.txt
          sha256sum build/app/outputs/flutter-apk/Mornye-*.apk > build/symbols/android/apk-sha256.txt''',
        r'''      - name: Retain Android debug symbols
        uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
        with:
          name: android-symbols-${{ needs.get-version.outputs.version }}-${{ github.sha }}-${{ github.run_id }}-${{ github.run_attempt }}
          if-no-files-found: error
          retention-days: 90
          path: |
            build/symbols/android/
            build/app/outputs/mapping/release/mapping.txt''',
        r'''      - name: Upload APK artifact
        uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
        with:
          name: android-apk
          if-no-files-found: error
          path: |
            build/app/outputs/flutter-apk/Mornye-*.apk
            build/app/outputs/flutter-apk/Mornye-*.apk.idsig
            build/app/outputs/flutter-apk/SHA256SUMS.txt''',
    ],
    'create-release': [
        r'''      - name: Checkout repository
        uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1
        with:
          fetch-depth: 0  # Full history needed for git-cliff''',
        r'''      - name: Generate changelog with git-cliff
        id: changelog
        uses: orhun/git-cliff-action@a9a95522b26fe6403f7bb24031f21fb573d0f5ff # v4.9.1
        with:
          config: cliff.toml
          args: --latest --strip header
        env:
          GITHUB_TOKEN: ${{ secrets.GITHUB_TOKEN }}
          OUTPUT: /tmp/changelog.txt''',
        r'''      - name: Show generated changelog
        run: |
          echo "Generated changelog:"
          cat /tmp/changelog.txt''',
        r'''      - name: Download Android APK
        uses: actions/download-artifact@9000827ccba6bdab643e8b6fd33ac0654aef8333 # v8.0.2
        with:
          name: android-apk
          path: ./release''',
        r'''      - name: Verify downloaded artifacts and write SHA256SUMS.txt
        run: |
          cd release
          sha256sum --check SHA256SUMS.txt
          rm -f SHA256SUMS.txt
          sha256sum Mornye-* > SHA256SUMS.txt
          cat SHA256SUMS.txt''',
        r'''      - name: Prepare release body
        env:
          VERSION: ${{ needs.get-version.outputs.version }}
          REPO_OWNER: ${{ github.repository_owner }}
          REPO_NAME: ${{ github.event.repository.name }}
        run: |
          CURRENT_REF=$(git rev-list -n 1 "$VERSION" 2>/dev/null || git rev-parse HEAD)
          PREVIOUS_TAG=$(git describe --tags --abbrev=0 "${CURRENT_REF}^" 2>/dev/null || true)

          # The notes written in CHANGELOG.md lead and git-cliff's commit list
          # is folded under them; without notes the list stands alone. Its
          # compare footer gives way to a previous-tag lookup from git.
          python3 scripts/release_notes.py body --version "$VERSION" \
            --commits /tmp/changelog.txt --output /tmp/release_body.txt

          if [ -n "$PREVIOUS_TAG" ]; then
            printf '\n**Full Changelog**: [%s...%s](https://github.com/%s/%s/compare/%s...%s)\n' \
              "$PREVIOUS_TAG" "$VERSION" "$REPO_OWNER" "$REPO_NAME" "$PREVIOUS_TAG" "$VERSION" \
              >> /tmp/release_body.txt
          fi

          apk_info="$(python3 scripts/apk_signing.py --print-info)"
          cat >> /tmp/release_body.txt << FOOTER

          ---

          ### Downloads

          #### Android
          - **arm64**: \`Mornye-${VERSION}-arm64.apk\` (the only supported Android build)
          - \`*.apk.idsig\`: V4 signatures for \`adb install --incremental\` only; normal installs do not need them

          \`SHA256SUMS.txt\` lists the SHA-256 of every file above.

          ### Installation
          **Android**: Enable "Install from unknown sources" and install the APK
          FOOTER

          echo "Release body:"
          cat /tmp/release_body.txt''',
        r'''      - name: Create Release
        uses: softprops/action-gh-release@efb35369e0ad2afab669f228072c1b0d510eae64 # v3.0.3
        with:
          tag_name: ${{ needs.get-version.outputs.version }}
          name: Mornye ${{ needs.get-version.outputs.version }}
          body_path: /tmp/release_body.txt
          files: ./release/*
          draft: false
          prerelease: ${{ needs.get-version.outputs.is_prerelease == 'true' }}
        env:
          GITHUB_TOKEN: ${{ secrets.GITHUB_TOKEN }}''',
    ],
}

EXPECTED_WORKFLOW_LAYOUT = (
    'name: Release',
    '',
    'on:',
    '  push:',
    '    tags:',
    '      - "v*"',
    '  workflow_dispatch:',
    '    inputs:',
    '      version:',
    '        description: "Version tag (e.g., v1.0.0)"',
    '        required: true',
    '        default: "v1.0.0"',
    '      mobile:',
    '        description: "Build and release Android packages too"',
    '        type: boolean',
    '        default: true',
    '',
    'permissions:',
    '  contents: read',
    '',
    'jobs:',
    '  get-version:',
    '    runs-on: ubuntu-latest',
    '    outputs:',
    '      version: ${{ steps.version.outputs.version }}',
    '      is_prerelease: ${{ steps.version.outputs.is_prerelease }}',
    '    steps:',
    '',
    '  build-android:',
    '    runs-on: ubuntu-latest',
    '    needs: get-version',
    "    if: ${{ github.event_name != 'workflow_dispatch' || inputs.mobile }}",
    '    steps:',
    '',
    '',
    '',
    '',
    '',
    '',
    '',
    '',
    '',
    '',
    '',
    '',
    '',
    '',
    '',
    '',
    '',
    '',
    '',
    '  # The phone release.',
    '  create-release:',
    '    runs-on: ubuntu-latest',
    '    needs: [get-version, build-android]',
    '    if: >-',
    '      ${{ !cancelled()',
    "      && needs.build-android.result == 'success' }}",
    '    permissions:',
    '      contents: write',
    '',
    '    steps:',
    '',
    '',
    '',
    '',
    "      # The Android job's checksums are verified, then one SHA256SUMS.txt",
    '      # covering every asset replaces them.',
    '',
    '',
)


class WiringError(Exception):
    pass


def _trim(lines, step=False):
    lines = list(lines)
    while lines:
        line = lines[-1][1]
        if not line.strip():
            lines.pop()
        elif step and line.lstrip().startswith("#") and len(line) - len(line.lstrip(" ")) <= 6:
            lines.pop()
        else:
            break
    return lines


def _parse_wiring_jobs(workflow):
    lines = workflow.splitlines()
    markers = [i for i, line in enumerate(lines) if line == "jobs:"]
    if len(markers) != 1:
        raise WiringError("expected exactly one top-level jobs mapping")
    jobs, current = {}, None
    for index in range(markers[0] + 1, len(lines)):
        line = lines[index]
        if not line.strip():
            if current is not None:
                jobs[current].append((index, line))
            continue
        indent = len(line) - len(line.lstrip(" \t"))
        if "\t" in line[:indent]:
            raise WiringError(f"line {index + 1}: tab indentation")
        if line.lstrip().startswith("#") and indent <= 2:
            continue
        if indent == 2:
            match = re.fullmatch(r"  ([A-Za-z_][A-Za-z0-9_-]*):", line)
            if not match or match.group(1) in jobs:
                raise WiringError(f"line {index + 1}: malformed or duplicate job")
            current = match.group(1)
            jobs[current] = []
        elif indent < 4 or current is None:
            raise WiringError(f"line {index + 1}: unexpected indentation")
        else:
            jobs[current].append((index, line))
    if not jobs:
        raise WiringError("expected jobs")
    parsed, step_indices = {}, set()
    for name, body in jobs.items():
        fields, field, block = {}, None, []
        for index, line in body:
            if not line.strip():
                if field is not None:
                    block.append((index, line))
                continue
            indent = len(line) - len(line.lstrip(" "))
            if line.lstrip().startswith("#") and indent <= 2:
                continue
            if indent < 4 or (indent > 4 and field is None):
                raise WiringError(f"job '{name}': unexpected indentation")
            if indent > 4:
                block.append((index, line))
                continue
            if line.lstrip().startswith("#"):
                if field is not None:
                    block.append((index, line))
                continue
            match = re.match(r"^    ([A-Za-z_][A-Za-z0-9_-]*):(.*)$", line)
            if not match or (match.group(2) and not match.group(2).startswith(" ")):
                raise WiringError(f"job '{name}': malformed field")
            if field is not None:
                fields[field] = block
            field = match.group(1)
            if field in fields:
                raise WiringError(f"job '{name}': duplicate field")
            block = [(index, line)]
        if field is not None:
            fields[field] = block
        if "steps" not in fields:
            raise WiringError(f"job '{name}' has no steps")
        step_field = fields.pop("steps")
        if step_field[0][1] != "    steps:":
            raise WiringError(f"job '{name}': malformed steps field")
        rest = step_field[1:]
        starts = [p for p, (_, line) in enumerate(rest) if line.startswith("      - ")]
        if not starts:
            raise WiringError(f"job '{name}' has no steps")
        if any(line.strip() and not line.lstrip().startswith("#") for _, line in rest[: starts[0]]):
            raise WiringError(f"job '{name}': content before first step")
        steps = []
        for pos, start in enumerate(starts):
            end = starts[pos + 1] if pos + 1 < len(starts) else len(rest)
            block = _trim(rest[start:end], step=True)
            step_indices.update(index for index, _ in block)
            match = re.fullmatch(r"      - name: (.+)", block[0][1])
            if not match:
                raise WiringError(f"job '{name}': step without name")
            steps.append((match.group(1), "\n".join(line for _, line in block)))
        parsed[name] = {
            "fields": {
                key: "\n".join(line for _, line in _trim(value))
                for key, value in fields.items()
            },
            "steps": steps,
        }
    layout = tuple(line for index, line in enumerate(lines) if index not in step_indices)
    return parsed, layout


def release_wiring_failures(workflow):
    try:
        parsed, layout = _parse_wiring_jobs(workflow)
    except WiringError as error:
        return [str(error)]
    failures = []
    if layout != EXPECTED_WORKFLOW_LAYOUT:
        failures.append("workflow content outside step blocks differs")
    try:
        needs = checker.read_needs(workflow)
    except checker.WorkflowError as error:
        failures.append(f"needs reader: {error}")
        needs = None
    if needs is not None and needs != EXPECTED_NEEDS:
        failures.append(f"job dependency sets differ: {needs!r}")
    if set(parsed) != set(EXPECTED_JOB_FIELDS):
        failures.append(f"job set differs: {sorted(parsed)}")
    for job, expected_fields in EXPECTED_JOB_FIELDS.items():
        info = parsed.get(job, {"fields": {}, "steps": []})
        actual_fields = info["fields"]
        if actual_fields != expected_fields:
            failures.append(f"job '{job}' fields differ")
        if actual_fields.get("outputs") != expected_fields.get("outputs"):
            failures.append(f"job '{job}' outputs differ")
        if "continue-on-error" in actual_fields:
            failures.append(f"job '{job}' has job-level continue-on-error")
        actual_steps, expected_steps = info["steps"], EXPECTED_JOB_STEPS[job]
        if len(actual_steps) != len(expected_steps):
            failures.append(f"job '{job}' step count differs")
            continue
        for (actual_name, actual_block), expected_block in zip(actual_steps, expected_steps):
            expected_name = expected_block.splitlines()[0][len("      - name: ") :]
            if actual_name != expected_name:
                failures.append(f"job '{job}' step order/name differs: {actual_name!r}")
            if actual_block != expected_block:
                failures.append(f"job '{job}' step '{expected_name}' block differs")
    return failures


class CheckWorkflowJobsTest(unittest.TestCase):
    def assertPinFails(self, workflow):
        with self.assertRaises(checker.WorkflowError) as raised:
            checker.check_workflow(workflow)
        self.assertIn("requires updating the pin", str(raised.exception))

    def assertReaderFails(self, workflow, fragment=None):
        with self.assertRaises(checker.WorkflowError) as raised:
            checker.read_needs(workflow)
        if fragment is not None:
            self.assertIn(fragment, str(raised.exception))

    def assertWiringFailsWithMatchingPin(self, workflow):
        payload = workflow.encode("utf-8")
        with mock.patch.object(
            checker, "RELEASE_WORKFLOW_SHA256", hashlib.sha256(payload).hexdigest()
        ):
            checker.check_workflow(payload)
        self.assertTrue(release_wiring_failures(workflow))

    def test_pinned_workflow_keeps_release_wiring(self):
        expected = {
            "get-version": (),
            "build-android": ("get-version",),
            "create-release": ("get-version", "build-android"),
        }
        self.assertEqual(checker.check_workflow(VALID_BYTES), expected)
        self.assertEqual(checker.check_workflow(VALID_WORKFLOW), expected)
        self.assertEqual(release_wiring_failures(VALID_WORKFLOW), [])
        self.assertEqual(EXPECTED_NEEDS, expected)
        parsed, _ = _parse_wiring_jobs(VALID_WORKFLOW)
        self.assertEqual(
            parsed["get-version"]["fields"]["outputs"],
            EXPECTED_JOB_FIELDS["get-version"]["outputs"],
        )
        for job in expected:
            self.assertNotIn("continue-on-error", parsed[job]["fields"])

    def test_wiring_checks_fail_even_with_matching_pin(self):
        def disabled(name):
            old = f"      - name: {name}\n"
            return mutate(old, old + "        if: false\n")

        cases = {
            "publish replaced": mutate(
                "        uses: softprops/action-gh-release@efb35369e0ad2afab669f228072c1b0d510eae64 # v3.0.3\n",
                "        uses: example/no-publish@v1\n"),
            "publish disabled": disabled("Create Release"),
            "default working-directory added": mutate(
                "jobs:\n", "defaults:\n  run:\n    working-directory: ./missing-directory\n\njobs:\n"),
            "default shell added": mutate("jobs:\n", "defaults:\n  run:\n    shell: python\n\njobs:\n"),
            "job-level if added": mutate(
                "  get-version:\n    runs-on: ubuntu-latest\n",
                "  get-version:\n    runs-on: ubuntu-latest\n    if: false\n"),
            "job-level continue-on-error added": mutate(
                "  build-android:\n    runs-on: ubuntu-latest\n",
                "  build-android:\n    runs-on: ubuntu-latest\n    continue-on-error: true\n"),
            "notes disabled": disabled("Prepare release body"),
            "notes command commented": mutate(
                '          python3 scripts/release_notes.py body --version "$VERSION" \\\n',
                '          # python3 scripts/release_notes.py body --version "$VERSION" \\\n'),
            "version generation disabled": disabled("Get version"),
            "version output commented": mutate(
                "          printf 'version=%s\\n' \"$VERSION\" >> \"$GITHUB_OUTPUT\"\n",
                "          # printf 'version=%s\\n' \"$VERSION\" >> \"$GITHUB_OUTPUT\"\n"),
            "changelog replaced": mutate(
                "        uses: orhun/git-cliff-action@a9a95522b26fe6403f7bb24031f21fb573d0f5ff # v4.9.1\n",
                "        uses: example/no-changelog@v1\n"),
            "changelog disabled": disabled("Generate changelog with git-cliff"),
            "upload disabled": disabled("Upload APK artifact"),
            "upload replaced": mutate(
                "        uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2\n"
                "        with:\n          name: android-apk\n",
                "        uses: example/no-upload@v1\n        with:\n          name: android-apk\n"),
            "download disabled": disabled("Download Android APK"),
            "download replaced": mutate(
                "        uses: actions/download-artifact@9000827ccba6bdab643e8b6fd33ac0654aef8333 # v8.0.2\n",
                "        uses: example/no-download@v1\n"),
            "checksum disabled": disabled("Verify downloaded artifacts and write SHA256SUMS.txt"),
            "checksum command removed": mutate("          sha256sum --check SHA256SUMS.txt\n", ""),
        }
        for label, workflow in cases.items():
            with self.subTest(case=label): self.assertWiringFailsWithMatchingPin(workflow)
        parsed, _ = _parse_wiring_jobs(VALID_WORKFLOW)
        for job, info in parsed.items():
            for name, block in info["steps"]:
                header = block.splitlines()[0] + "\n"
                mutated = mutate(header, header + "        if: false\n", count=VALID_WORKFLOW.count(header))
                with self.subTest(job=job, step=name, disabled=True):
                    self.assertWiringFailsWithMatchingPin(mutated)

    def test_pinned_bytes_reject_any_change(self):
        changes = [
            mutate("name: Release\n", "name: Release \n"),
            mutate("name: Release\n\non:\n", "name: Release\n\n\non:\n"),
            VALID_WORKFLOW + "\n# trailing comment\n",
            VALID_WORKFLOW.rstrip("\n"),
            VALID_WORKFLOW.replace("\n", "\r\n"),
            VALID_WORKFLOW.rstrip("\n") + "\n  foreign:\n    bad-field\n",
            mutate("    needs: get-version\n", "    needs: [get-version, foreign]\n")
            .rstrip("\n") + "\n  foreign:\n    runs-on: ubuntu-latest\n",
            mutate("    if: >-\n      ${{ !cancelled()\n",
                   "    if: >-\n      # added folded line\n      ${{ !cancelled()\n"),
            mutate("          path: |\n            build/app/outputs/flutter-apk/Mornye-*.apk\n",
                   "          path: |\n            # added hash-prefixed line\n"
                   "            build/app/outputs/flutter-apk/Mornye-*.apk\n"),
            mutate("          printf 'version=%s\\n' \"$VERSION\" >> \"$GITHUB_OUTPUT\"\n\n",
                   "          printf 'version=%s\\n' \"$VERSION\" >> \"$GITHUB_OUTPUT\"\n"
                   "          # ${{ needs.ghost.result }}\n\n"),
        ]
        for index, workflow in enumerate(changes):
            with self.subTest(case=index): self.assertPinFails(workflow)

    def test_needs_reader_forms_and_comments(self):
        base = small_workflow(BASE_JOBS)
        self.assertEqual(
            checker.read_needs(base),
            {"first": (), "second": ("first",), "third": ("first", "second")},
        )
        cases = [
            ("    needs: first\n", "    needs:\n      - first \n", "second", ("first",)),
            ("    needs: first\n", "    needs: first # note\n", "second", ("first",)),
            ("    needs: [first, second]\n", "    needs:\n      - first\n      - second\n", "third", ("first", "second")),
            ("    needs: [first, second]\n", "    needs: [first, second] # note\n", "third", ("first", "second")),
            ("    needs: first\n", "    needs: # note\n      - first # item note\n", "second", ("first",)),
        ]
        for old, new, job, expected in cases:
            self.assertEqual(checker.read_needs(base.replace(old, new))[job], expected)
        commented = small_workflow(
            "  first:\n    name: It's ready # trailing note\n"
            "    runs-on: ubuntu-latest\n    steps:\n      # between steps\n"
            "      - run: echo ok\n        # inside step\n      - name: second step\n        run: echo ok\n"
        )
        self.assertEqual(checker.read_needs(commented), {"first": ()})
        skipped = small_workflow(
            "  first:\n     # odd indent comment\n# unindented comment\n"
            "    runs-on: ubuntu-latest\n    env:\n"
            "    # comment before env child\n      VALUE: hi\n"
            "    steps:\n      - run: echo ok\n"
        )
        self.assertEqual(checker.read_needs(skipped), {"first": ()})

    def test_needs_reader_rejects_bad_indentation_and_steps(self):
        head = "  first:\n    runs-on: ubuntu-latest\n"
        steps = head + "    steps:\n"
        cases = {
            "nested before field": "  first:\n      orphan: value\n    runs-on: ubuntu-latest\n",
            "nested after scalar": head + "      continued: value\n",
            "odd nested indentation": steps + "       - run: echo ok\n",
            "five-space nested": steps + "     - run: echo ok\n",
            "eight-space first step": steps + "        - run: echo ok\n",
            "step without colon space": steps + "      - run:echo ok\n",
            "scalar step entry": steps + "      - echo ok\n",
            "duplicate step if keys": steps + "      - name: test\n        if: true\n        if: false\n",
            "orphan after scalar step": steps + "      - run: echo ok\n            orphan: value\n",
            "step plain colon space": steps + "      - run: echo x: y\n",
            "step leading flow close": steps + "      - run: ]\n",
            "block field without content": steps + "  second:\n    runs-on: ubuntu-latest\n",
            "block scalar below baseline": steps + "      - run: |\n        echo ok\n",
        }
        for name, jobs in cases.items():
            with self.subTest(case=name): self.assertReaderFails(small_workflow(jobs))

    def test_needs_reader_rejects_malformed_jobs_and_needs(self):
        wf = small_workflow

        def needs_case(needs):
            return wf(
                "  first:\n    runs-on: ubuntu-latest\n    steps:\n      - run: echo ok\n"
                "  second:\n    runs-on: ubuntu-latest\n    " + needs + "\n"
            )

        cases = {
            "missing jobs mapping": "name: Fixture\non: push\n",
            "empty jobs mapping": "jobs:\n",
            "header without colon": wf("  bad\n"),
            "duplicate job": wf("  first:\n    runs-on: ubuntu-latest\n  first:\n    runs-on: ubuntu-latest\n"),
            "scalar job body": wf("  first: runs-on: ubuntu-latest\n"),
            "body line without colon": wf("  first:\n    runs-on: ubuntu-latest\n    bad-field\n"),
            "tab indentation": wf("  first:\n\truns-on: ubuntu-latest\n"),
            "body indent below four": wf("  first:\n   runs-on: ubuntu-latest\n"),
            "duplicate direct field": wf("  first:\n    runs-on: ubuntu-latest\n    runs-on: ubuntu-latest\n"),
            "duplicate needs field": wf(
                "  first:\n    runs-on: ubuntu-latest\n    needs: first\n    needs: first\n"
                "    steps:\n      - run: echo ok\n"),
            "top-level content after jobs": wf("  first:\n    runs-on: ubuntu-latest\nother: value\n"),
            "steps as scalar": wf("  first:\n    runs-on: ubuntu-latest\n    steps: true\n"),
            "steps as mapping": wf("  first:\n    runs-on: ubuntu-latest\n    steps:\n      name: x\n"),
            "needs without colon space": needs_case("needs:first"),
            "needs flow mapping": needs_case("needs: {job: first}"),
            "needs unclosed inline": needs_case("needs: [first"),
            "needs nested inline": needs_case("needs: [first, [first]]"),
            "empty inline needs": needs_case("needs: []"),
            "needs alias": needs_case("needs: *base"),
            "quoted needs scalar": needs_case('needs: "first"'),
            "quoted bracketed needs": needs_case('needs: "[first]"'),
            "single-quoted needs": needs_case("needs: 'first'"),
            "quoted inline need": needs_case('needs: ["first"]'),
            "quoted block need": needs_case('needs:\n      - "first"'),
            "block needs value": needs_case("needs: |\n      - first"),
            "scalar needs with child": needs_case("needs: first\n      - first"),
            "inline needs with child": needs_case("needs: [first]\n      - first"),
            "needs block without dash": needs_case("needs:\n      first"),
            "needs block wrong indent": needs_case("needs:\n        - first"),
            "needs block mapping item": needs_case("needs:\n      - x: y"),
            "empty needs block": wf(
                "  first:\n    runs-on: ubuntu-latest\n    needs:\n"
                "    steps:\n      - run: echo ok\n"),
            "duplicate inline need": needs_case("needs: [first, first]"),
            "duplicate block need": needs_case("needs:\n      - first\n      - first"),
        }
        for name, workflow in cases.items():
            with self.subTest(case=name): self.assertReaderFails(workflow)

    def test_needs_reader_scalar_forms(self):
        def job(body):
            return small_workflow(
                "  first:\n    runs-on: ubuntu-latest\n    " + body
                + "    steps:\n      - run: echo ok\n"
            )

        passing = [
            'name: "quoted value"', "name: 'single ''quote'''",
            'name: "it: is fine # inside quotes"', "name: It's ready # note",
            "notes: |\n      line", "args: --latest --strip header",
            "url: https://example.com", "name: plain value # trailing comment",
        ]
        for body in passing:
            self.assertEqual(checker.read_needs(job(body + "\n")), {"first": ()})
        failing = [
            "run: echo x: y", "run: ]", "run: }", "run: ,", "run: {a}",
            "run: &a", "run: *a", "run: !a", "run: %a", "run: @a",
            "run: `a", "run: - foo", "run: ? foo", "run: : foo",
            "run: |2", "run: >x", "run: | # comment", 'run: "unterminated',
            'run: "a" trailing', 'run: "a" # comment', 'run: "a\\"b"', "run:",
        ]
        for body in failing:
            with self.subTest(failing=body): self.assertReaderFails(job(body + "\n"))

    def test_needs_reader_reserved_references_and_context(self):
        def b_env(body):
            return small_workflow(
                "  a:\n    runs-on: ubuntu-latest\n    steps:\n      - run: echo ok\n"
                "  b:\n    runs-on: ubuntu-latest\n    needs: a\n    env:\n"
                + body + "    steps:\n      - run: echo ok\n"
            )

        two = small_workflow(
            "  a:\n    runs-on: ubuntu-latest\n    outputs:\n      value: yes\n"
            "    steps:\n      - run: echo ok\n"
            "  b:\n    runs-on: ubuntu-latest\n    needs: a\n    env:\n"
            "      needs: ${{ needs.a.outputs.value }}\n"
            "      if: needs.a.outputs.value\n      TEXT: plain # comment\n"
            "    steps:\n      - run: echo ${{ needs.a.outputs.value }}\n")
        self.assertEqual(checker.read_needs(two), {"a": (), "b": ("a",)})
        self.assertEqual(checker.read_needs(b_env("      needs: plain-value\n"))["b"], ("a",))
        valid_comment = small_workflow(
            "  a:\n    runs-on: ubuntu-latest\n    steps:\n      - run: echo ok\n"
            "  b:\n    runs-on: ubuntu-latest\n    needs: a\n"
            "    # needs.a.outputs.value\n    steps:\n      - run: echo ok\n")
        self.assertEqual(checker.read_needs(valid_comment)["b"], ("a",))
        quoted = small_workflow(BASE_JOBS.replace(
            "      - run: echo ${{ needs.first.outputs.value }}",
            "      - run: echo ${{ 'needs.first.outputs.value' }}"))
        self.assertEqual(checker.read_needs(quoted)["second"], ("first",))
        for body in [
            "      needs: ${{ needs.ghost.result }}\n",
            "      if: needs.ghost.result\n",
            "      VALUE: needs.ghost.result\n",
        ]:
            with self.subTest(env=body.strip()): self.assertReaderFails(b_env(body), "unknown job 'ghost'")
        for body in [
            "  first:\n    runs-on: ubuntu-latest\n    name: 'needs.ghost.result'\n    steps:\n      - run: echo ok\n",
            "  first:\n    # needs.ghost.result\n    runs-on: ubuntu-latest\n    steps:\n      - run: echo ok\n",
            "  first:\n    runs-on: ubuntu-latest\n    steps:\n      - run: |\n          # needs.ghost.result\n",
        ]:
            with self.subTest(ghost=body[:20]): self.assertReaderFails(small_workflow(body), "unknown job 'ghost'")
        top_jobs = "jobs:\n  first:\n    runs-on: ubuntu-latest\n    steps:\n      - run: echo ok\n"
        for outside in [
            "# needs.first.outputs.value\n",
            'env:\n  X: "${{ needs.first.outputs.value }}"\n',
            "notes: |\n  needs.first.outputs.value\n",
        ]:
            with self.subTest(outside=outside[:20]):
                self.assertReaderFails("name: Fixture\n" + outside + top_jobs, "outside any job")

        def run_fixture(expression):
            return small_workflow(
                "  first:\n    runs-on: ubuntu-latest\n    steps:\n"
                f"      - run: echo {expression}\n"
            )

        for expression, fragment in [
            ("${{ needs[0].result }}", "unsupported needs"),
            ("${{ needs.*.result }}", "unsupported needs"),
            ("${{ needs }}", "unsupported needs"),
            ("${{ needs['first'].outputs.value }}", "unsupported needs"),
            ("${{ needs.first }}", "unsupported needs"),
            ("${{ needs.first.outputs[0] }}", "unsupported needs selector"),
            ("${{ needs.first.outputs ['value'] }}", "unsupported needs selector"),
            ("${{ needs.first.outputs * }}", "unsupported needs selector"),
            ("${{ needs.first.outputs + 1 }}", "does not list it in needs"),
            ("${{ needs.first.* }}", "unsupported needs"),
        ]:
            with self.subTest(expression=expression):
                self.assertReaderFails(run_fixture(expression), fragment)

    def test_needs_reader_identifier_boundaries_and_colons(self):
        def job(name, extra=""):
            return f"  {name}:\n    runs-on: ubuntu-latest\n{extra}    steps:\n      - run: echo ok\n"

        hyphen = small_workflow(job("needs-build") + job("b", "    needs: needs-build\n"))
        self.assertEqual(checker.read_needs(hyphen)["b"], ("needs-build",))
        tags = "name: F\non:\n  push:\n    tags:\n      - release:test\n"
        jobs = "jobs:\n" + job("a")
        self.assertEqual(checker.read_needs(tags + jobs), {"a": ()})
        run = "      - run: echo ok\n"
        two = job("a") + job("b", "    needs: a\n")
        failing = {
            "block payload key": (small_workflow(job("a").replace(run, "      - run: |\n          needs: literal\n")), "unsupported needs"),
            "unindented comment": (small_workflow(two) + "# needs.a.result\n", "outside any job"),
            "header-level comment": (small_workflow(two) + "  # needs.a.result\n", "outside any job"),
            "job header comment": (small_workflow(two.replace("  b:\n", "  b: # needs.zz.result\n")), "unknown job 'zz'"),
            "capitalised key": (small_workflow(job("a", "    Needs: x\n")), "unsupported needs"),
            "top-level key": ("needs: x\n" + jobs, "outside any job"),
            "trailing colon": (small_workflow(job("a").replace(run, "      - run: echo:\n")), "end with ':'"),
            "tag mapping": (tags.replace("release:test", "release: test") + jobs, "must be a scalar"),
            "line separator": (small_workflow(job("a", "    name: a\u2028b\n")), "control character"),
        }
        for label, (workflow, fragment) in failing.items():
            with self.subTest(label=label):
                self.assertReaderFails(workflow, fragment)

    def test_needs_reader_comment_punctuation_and_dedent(self):
        first = "  a:\n    runs-on: ubuntu-latest\n    steps:\n      - run: echo ok\n"
        second = "  b:\n    runs-on: ubuntu-latest\n    needs: a\n"
        steps = "    steps:\n      - run: |\n          echo ok\n"
        expected = {"a": (), "b": ("a",)}
        for tail in ("(release check)", "- release check", "+ more", "`x`", "? @"):
            with self.subTest(tail=tail):
                comment = f"    # Use needs.a.result {tail}\n"
                workflow = small_workflow(first + second + comment + steps)
                self.assertEqual(checker.read_needs(workflow), expected)
        for selector in (" [0]", " .x", " *"):
            with self.subTest(selector=selector):
                comment = f"    # needs.a.result{selector}\n"
                workflow = small_workflow(first + second + comment + steps)
                self.assertReaderFails(workflow, "unsupported needs selector")
        for indent in ("", "  ", "    ", "        ", "         "):
            with self.subTest(indent=indent):
                workflow = small_workflow(
                    first + second + steps + f"{indent}# outside payload\n"
                )
                self.assertEqual(checker.read_needs(workflow), expected)
        resumed = small_workflow(
            first + second + steps + "    # end\n          echo again\n"
        )
        self.assertReaderFails(resumed, "unexpected indentation")
        outside = small_workflow(first + second + steps + "  # needs.a.result\n")
        self.assertReaderFails(outside, "outside any job")

    def test_needs_reader_accepts_only_spaces_and_printable_ascii(self):
        head = "  a:\n    runs-on: ubuntu-latest\n  b:\n    runs-on: ubuntu-latest\n"
        block = "    steps:\n      - run: |\n          echo ok\n"
        cases = [
            "    needs: \u00a0a\n",
            "    needs: [a\u00a0]\n",
            "    needs:\n      - a\u2003\n",
            "    needs: a\n    # Use needs.a.result\u2003(release check)\n",
            "    needs: a\n    # Use needs.a.result\u00a0[0]\n",
            "\u00a0# pseudo-comment\n",
            "\u2003\n",
            block + "          \t\n",
            block + "          \t# inside\n",
            "    name:\ta\n",
            "    name: caf\u00e9\n",
            "\ufeff    name: a\n",
            "    name: a\x0c\n",
            "    name: a\rb\n",
        ]
        for extra in cases:
            for newline in ("\n", "\r\n"):
                with self.subTest(extra=extra, newline=newline):
                    workflow = small_workflow(head + extra).replace("\n", newline)
                    self.assertReaderFails(workflow, "non-ASCII character")

    def test_needs_reader_leading_blank_lines_and_reserved_job_ids(self):
        head = "  a:\n    runs-on: ubuntu-latest\n    steps:\n      - run: {}\n"
        content = "          echo ok\n"
        for style in ("|", "|-", "|+", ">", ">-", ">+"):
            for newline in ("\n", "\r\n"):
                with self.subTest(style=style, newline=newline):
                    def workflow(blank):
                        jobs = head.format(style) + blank + content
                        return small_workflow(jobs).replace("\n", newline)

                    self.assertReaderFails(workflow(" " * 12 + "\n"), "leading blank line")
                    for spaces in (0, 4, 10):
                        blank = " " * spaces + "\n"
                        self.assertEqual(checker.read_needs(workflow(blank)), {"a": ()})
        later = small_workflow(head.format("|") + content + " " * 12 + "\n" + content)
        self.assertEqual(checker.read_needs(later), {"a": ()})
        base = "  a:\n    runs-on: ubuntu-latest\n"
        for name in ("null", "Null", "NULL", "true", "True", "TRUE", "false", "False", "FALSE"):
            for jobs in (
                f"  {name}:\n    runs-on: ubuntu-latest\n",
                base + f"    {name}: x\n",
                base + f"    env:\n      {name}: x\n",
                base + f"    steps:\n      - {name}: x\n",
                base + f"    steps:\n      - run: echo ok\n        {name}: x\n",
            ):
                with self.subTest(jobs=jobs):
                    self.assertReaderFails(small_workflow(jobs), "reserved YAML word")
            top = f"{name}: x\njobs:\n" + base
            self.assertReaderFails(top, "reserved YAML word")

    def test_needs_reader_rejects_dangling_references_and_cycles(self):
        cases = [
            (small_workflow(
                "  first:\n    runs-on: ubuntu-latest\n    steps:\n      - run: echo ok\n"
                "  second:\n    runs-on: ubuntu-latest\n    needs: missing-job\n    steps:\n      - run: echo ok\n"
            ), "unknown job 'missing-job'"),
            (small_workflow(
                "  first:\n    runs-on: ubuntu-latest\n    steps:\n      - run: echo ${{ needs.ghost.result }}\n"
            ), "unknown job 'ghost'"),
            (small_workflow(
                "  first:\n    runs-on: ubuntu-latest\n    steps:\n      - run: echo ok\n"
                "  second:\n    runs-on: ubuntu-latest\n    needs: first\n    steps:\n"
                "      - run: echo ${{ needs.first.outputs.ok }} ${{ needs.third.result }}\n"
                "  third:\n    runs-on: ubuntu-latest\n    steps:\n      - run: echo ok\n"
            ), "does not list it in needs"),
            (small_workflow(
                "  first:\n    runs-on: ubuntu-latest\n    needs: first\n    steps:\n      - run: echo ok\n"
            ), "dependency cycle: first -> first"),
            (small_workflow(
                "  first:\n    runs-on: ubuntu-latest\n    needs: second\n    steps:\n      - run: echo ok\n"
                "  second:\n    runs-on: ubuntu-latest\n    needs: [first]\n    steps:\n      - run: echo ok\n"
            ), "dependency cycle: first -> second -> first"),
        ]
        for workflow, fragment in cases:
            with self.subTest(fragment=fragment):
                self.assertReaderFails(workflow, fragment)

    def test_command_line_accepts_valid_and_rejects_changed_workflow(self):
        script = Path(checker.__file__)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            good = root / "good.yml"
            good.write_bytes(VALID_BYTES)
            result = subprocess.run(
                [sys.executable, str(script), str(good)], text=True, capture_output=True
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("create-release", result.stdout)
            bad = root / "bad.yml"
            bad.write_bytes(mutate(
                "    needs: [get-version, build-android]\n",
                "    needs: [get-version, build-android, foreign]\n",
            ).encode("utf-8"))
            result = subprocess.run(
                [sys.executable, str(script), str(bad)], text=True, capture_output=True
            )
            self.assertEqual(result.returncode, 1)
            self.assertIn("requires updating the pin", result.stderr)


if __name__ == "__main__":
    unittest.main()
