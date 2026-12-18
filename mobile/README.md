# Sistrum Mobile

Sistrum's Android app: a standalone, offline-first music player and library
manager built with Jetpack Compose and Kotlin.

## Status

- Android is the only supported target. It supports Android 12 (API 31) and
  newer, compiles against API 37.2, targets API 37, and ships `arm64-v8a`.
- `sharedLogic` is an Android library holding domain models, policies, parsers
  and shared use cases used by `androidApp`.
- Library scanning, storage, playlists, favorites, playback, listening history
  and settings are local to the device. Sync, pairing, MQTT, QR scanning and
  remote control are not part of the app.
- Cover artwork is decoded as static single-bitmap images (JPEG, PNG or WebP).
  The fullscreen "Living artwork" setting animates a background derived from a
  static cover; it is not an animated-artwork file format.

See [SISTRUM-MOBILE-REFERENCE.md](SISTRUM-MOBILE-REFERENCE.md) for architecture
and conventions, and the [mobile feature catalog](catalog/README.md) for feature
behavior and contracts.

## Module boundaries

```text
androidApp
  Android-only Compose screens, ViewModels, navigation, resources, and adapters
      |
      v
sharedLogic
  Platform-neutral models, use cases, parsers, validation, and business rules
```

`sharedLogic` stays UI- and Android-free. `androidApp` implements its ports and
owns the composition root.

## UI overview

- **Navigation** — Floating Home, Insight, Library, and Settings destinations
  each own an independent Android UI stack. Switching destinations preserves the
  open page in every other stack.
- **Appearance** — System, Light, Dark, and OLED themes, preset or custom accent
  color, and Reduce transparency. OLED keeps Dark's foreground colors and uses
  pure black app and player backgrounds. Selections persist locally.
- **Fullscreen player** — Playback Settings offers Solid and Living artwork
  (default) backgrounds. The player adapts to its window size after insets:
  Square for small near-square windows and landscape windows without room for
  two columns, Phone for large square and portrait windows, and Wide for
  landscape windows at least 840dp wide and 400dp high. Wide places artwork,
  metadata and controls on the left and Lyrics or Queue on the right. Phone and
  Wide show the output switcher; Square keeps a persistent drag handle and
  Lyrics/Queue buttons.
- **Orientation** — The app stays portrait below 600dp smallest width. At
  600dp and above (tablets and large foldables) it follows the system
  auto-rotate setting, including fullscreen playback.
- **Permissions** — Notifications are requested for playback and scan
  notifications. Local library access uses the Storage Access Framework folder
  picker; no broad storage permission is requested.

## Prerequisites

- JDK 21. The [Gradle Wrapper](gradle/wrapper/gradle-wrapper.properties) pins
  Gradle 9.9.4, and the [version catalog](gradle/libs.versions.toml) pins AGP,
  Kotlin, Compose BOM, and the app libraries.
- Android SDK Platform 37.2, Build Tools 37.0.0, NDK 30.0.16248370, and CMake
  4.1.2. Install these with Android Studio's SDK Manager or run
  `sdkmanager 'platforms;android-37.2' 'build-tools;37.0.0' 'ndk;30.0.16248370' 'cmake;4.1.2'`.
- Python 3 with `venv` and network access for the first provisioning run.
- Open `mobile/` in Android Studio or set `sdk.dir` in `mobile/local.properties`.
  See [local.properties.example](local.properties.example).

## Commands

Provision the native inputs from the repository root, then build:

```bash
bash mobile/tools/provision.sh
./mobile/gradlew -p mobile :androidApp:assembleDevDebug
./mobile/gradlew -p mobile :androidApp:assembleProdDebug
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest
```

`provision.sh` fetches Lua 5.5.1 (`scripts/fetch-lua.sh mobile`) and FFmpeg
9.1 (`scripts/build-ffmpeg-android.sh arm64-v8a`) with fixed SHA-256 checks,
and creates `mobile/build/provision-python` with `fonttools` and `brotli` for
the Material Symbols font subset task. It is safe to rerun. CMake fetches TagLib
2.3.2 and builds the analysis dependencies during the Gradle build. After
`./mobile/gradlew -p mobile clean`, rerun `bash mobile/tools/provision.sh`
before building: clean removes the generated FFmpeg headers under
`mobile/androidApp/build/ffmpeg/include`, and provisioning restores them.

To run Android host unit tests, build the host JNI libraries first:

```bash
cmake -S mobile/androidApp/src/main/cpp -B mobile/build/host-jni
cmake --build mobile/build/host-jni --parallel 4
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest :androidApp:testProdDebugUnitTest \
  -PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so -PhostJniDir=build/host-jni
```

Host unit-test prerequisites and explicit skips:

- `-PlyricsHostLibrary=...` enables the Lua plugin and artwork host tests. Without it those tests skip with an explicit "Host Lua library is not configured" assumption message instead of a silent pass.
- `-PhostJniDir=build/host-jni` points the player, TagLib and analysis bridges at the host libraries built above. The native analysis static-link check also needs `readelf` on `PATH` when `libsistrum_analysis.so` is available.
- `NativeAnalysisParityTest` runs `python3` for `workflow/tasks/M001/tools/signals.py`, and `NativeTagLibPinTest` runs `bash` and `cmake`; they fail loudly when a required tool is missing.
- The TagLib pin test also needs the verified archive cached by `mobile/NativeTagLib/fetch.sh` at `mobile/build/taglib-cache/taglib-2.3.2.tar.gz`. When the archive, `bash` or `cmake` is absent that test skips with an explicit message instead of downloading in a unit test.
- Pinned desktop reference text and fixtures (`e03ae81`) used by parity tests are cached under `androidApp/src/test/resources/parity/reference/`, so shallow clones and source tarballs without git history can run the parity suite.

The connected device suite under `src/androidTest` runs on a USB-connected
ARM64 phone with USB debugging authorized. Use the `dev` flavor only
(application ID `com.amwolfstein.sistrum.dev`) and keep media volume muted if
you do not want audio during playback tests:

```bash
ANDROID_SERIAL=<phone-serial> ./mobile/gradlew -p mobile :androidApp:connectedDevDebugAndroidTest
```

Some vendor builds (for example ColorOS on Android 15) refuse runtime
permission grants from an instrumentation process. On such a phone, install the
dev APK with `adb install -g` so the notification permission is granted at
install time, install the matching androidTest APK, and run the same
instrumentation directly:
`adb shell am instrument -w com.amwolfstein.sistrum.dev.test/androidx.test.runner.AndroidJUnitRunner`.
On the reference OPPO CPH2307 phone this let all 385 device tests pass.

The Android app has two installable variants: `dev` uses application ID
`com.amwolfstein.sistrum.dev`; `prod` uses `com.amwolfstein.sistrum`. They can be
installed side by side. They are distinct from legacy Airmedy app IDs and do
not migrate data from them. The Kotlin namespace is `com.amwolfstein.sistrum`.

### Android versioning

Android CI, Android Build, and Android Release run on GitHub's `ubuntu-26.04`
x64 runner and cross-compile native libraries for `arm64-v8a` Android devices.
CI runs on `main`.

Android releases use a three-part `versionName` and a monotonically increasing
`versionCode`. The current version is `1.0.0` with version code `10000`
(`major * 10000 + minor * 100 + patch`). Bump both from the repository root
with:

```bash
bash scripts/bump-mobile-version.sh 1.0.1
```

The command accepts only `X.Y.Z` versions and derives the new version code.
The Android Tag workflow runs on `main`, accepts `1.0.0` and later, commits the
version bump (or tags the current commit when the version already matches),
creates an `android-vX.Y.Z` tag, and dispatches Android Release for that tag.
Android Release builds `prodRelease`, checks the signature and arm64 FFmpeg
packaging, publishes a prerelease containing `Sistrum-mobile-android-vX.Y.Z.apk`
and `SHA256SUMS`, and updates `releases/latest-release.json` on `main`. The
Publish Changelog workflow updates `mobile/CHANGELOG.md` and the release notes.
Required GitHub Actions secrets are listed in [.github/SECRETS.md](../.github/SECRETS.md).

No `android-v1.0.0` tag or GitHub release exists yet. A local unsigned
`prodRelease` build of `1.0.0` measured 11,518,503 bytes (10.98 MiB) with
`arm64-v8a` native libraries; compressed native libraries and dex cut the
download size but add roughly 17 MB of extracted libraries and dex to installed
storage. Remote workflow runs and signed release builds were not executed for
the M002 local verification pass; the host and connected device suites were run
locally. Full lint did not complete: it was stopped after about 5 hours with no
report.

### FFmpeg player build

Android playback uses FFmpeg directly for local audio: FFmpeg demuxes and
decodes every enabled music format, then the native player sends float PCM to
AAudio. It does not use a Media3 or platform-decoder fallback. All Android app
variants require `scripts/build-ffmpeg-android.sh arm64-v8a` to have run first
(provisioning does this). It downloads the pinned FFmpeg 9.1 tarball to a
temporary cache and writes generated headers and `.so` files below
`mobile/androidApp/build/` and `mobile/androidApp/src/main/jniLibs/`. Those
artifacts are ignored by Git and require Android NDK 30.0.16248370.

The FFmpeg build enables the complete upstream decoder/demuxer/parser registry,
so music never falls back to Android decoding. It stays smaller than a full
distribution by excluding programs, encoders, muxers, filters, devices and
network protocols. It is LGPL-only: it does not enable GPL or nonfree
components. Release attribution must provide the matching FFmpeg source
archive, configure line, and any patches.

### App update notices

See [App updates](catalog/app-update/README.md) for the Android startup check
and [Build and release](catalog/build-and-release/README.md) for publishing
release pointers. Android reads `releases/latest-release.json` on GitHub for
the `android-vX.Y.Z` channel.

## Lyrics provider plugins

See the [mobile lyrics plugins catalog](catalog/lyrics-plugins/README.md) for
ZIP installation, provider and format priorities, and sandbox verification.
Plugin author guides are in [docs/plugins](../docs/plugins/plugin.md).

## Lyrics

See the [mobile Lyrics catalog](catalog/lyrics/README.md) for source selection,
Find Lyrics, provider caching, supported formats, and fullscreen rendering.

## Listening tracking

See [Listening](catalog/listening/README.md) for playback accounting, local
history, retention, and insights.

## Permissions and local storage

- Library folders are persisted Storage Access Framework tree grants. Tracks
  are read in place through open file descriptors.
- The library database and artwork cache live in app-private storage; dev and
  prod installs keep separate data.
- Media notification, lock-screen controls, and the home-screen player widget
  drive the same playback service as the in-app player.
