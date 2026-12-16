# Airmedy Mobile Agent Guide

## Scope and current phase

`mobile/` is Airmedy's Android application: a standalone, offline-first music
player and library manager built with Kotlin, Jetpack Compose, and Android
platform APIs. It does not sync with or depend on a desktop app, database, or
remote-control server.

The project is **Android-only**. The desktop and iOS sources were removed after
verified parity; their original sources and tests remain available through the
pinned git baseline `e03ae81` for provenance checks. Do not add iOS or desktop
targets back to the tree.

Read `README.md` in this directory before changing mobile code. From the
repository root, use `./mobile/gradlew`; from this directory, use `./gradlew`.

## Architecture

The mobile app keeps business logic shared and UI in Android:

```text
androidApp (Android Compose UI, ViewModels, navigation, Android adapters)
    -> sharedLogic (common models, use cases, ports, validation)
```

- `sharedLogic/src/commonMain` contains platform-neutral domain models, use
  cases, repository/service interfaces (ports), validation, and reusable
  business rules. It must not import Android, Compose, navigation, or UI state
  APIs.
- `androidApp` owns every Android screen, composable, ViewModel, navigation
  graph, Android resource, lifecycle binding, and implementation of shared
  ports. Android code calls shared use cases; it must not duplicate their
  business rules.
- Keep dependency direction inward: UI/adapters depend on `sharedLogic`;
  `sharedLogic` depends only on its own contracts and multiplatform libraries.
  Construct dependencies at the Android composition root. Prefer constructor
  injection; do not add a DI framework without a task-level reason.
- Android audio playback is an `androidApp` native adapter: FFmpeg performs
  demux/decode and AAudio receives float PCM. Do not add a Media3/MediaCodec
  decoder fallback unless a task explicitly changes that policy. Build its
  generated Android libraries first with
  `bash scripts/build-ffmpeg-android.sh arm64-v8a`, or run
  `bash mobile/tools/provision.sh` from the repository root.
- Lyric parsing lives in shared logic: `PrepareLyrics`, `LrcLyricsParser`
  (including SPL), `TtmlLyricsParser`, `AdditionalLyricsParser` (YRC, QRC, LYL,
  LYS and LQE), `LyricsTimeline` and `LyricsAuxiliaryTracks`. Keep their
  behavior aligned with the pinned baseline (`e03ae81`) and preserve stored
  format and credit fields. Android owns only presentation.
- Keep provider management and ranking in the shared `LyricsPluginService`.
  Provider files, preferences, HTTP transport, and the Lua JNI runtime stay in
  `androidApp`; the Lua sandbox lives in `mobile/NativeLua`. See the
  [mobile lyrics plugins catalog](catalog/lyrics-plugins/README.md).
- Update notices use the shared `AppReleaseSource` and `UpdateNoticeStore`
  ports and `CheckForAppUpdate` use case. Android owns GitHub HTTP access,
  DataStore history, and presentation. See [App updates](catalog/app-update/README.md)
  and [Build and release](catalog/build-and-release/README.md).

## Mobile UI philosophy

The mobile app should feel calm, tactile, and intentionally lightweight: dark
or light content lives behind a small number of translucent glass controls.
Prefer visual hierarchy, motion, and spacing over dense chrome or decorative
surfaces. Preserve the same visual intent using native Android Compose.

### Theme and colour

- `androidApp/ui/theme/AirmedyTheme.kt` and `AirmedyColors` are the single
  source of truth for app colours. Feature composables must consume these
  tokens rather than introducing raw `Color(...)` values.
- The supported modes are `System`, `Light`, `Dark`, and `Oled`; persist the choice
  through `ThemePreferences`. OLED inherits Dark foregrounds with pure black
  backgrounds and darker surfaces. Do not add dynamic artwork colours unless
  the task explicitly asks for them.
- Primary is always `#E11D48`. Selected controls use it for foreground colour,
  while inactive controls retain the normal theme foreground rather than
  switching to an unrelated accent.
- Glass uses a translucent themed tint with a subtle `borderGlass`; it must
  remain legible in both modes.

### Glass navigation

- The app shell owns the only bottom navigation: Home, Insight, Library, and
  Settings. It floats above the navigation-bar safe area and must not be
  replaced by a standard docked `NavigationBar`.
- It is a true capsule: 72dp high, 36dp outer radius, 4dp inset, and a 64dp
  inner selection pill with 32dp radius. Preserve this radius relationship.
- Use Haze backdrop blur only with a corresponding `hazeSource`. Keep the
  strong 30dp blur scoped to this persistent nav rather than adding expensive
  blur effects to every list item or card.
- Icons are Material Symbols Rounded font glyphs via the `MaterialSymbol`
  composable (`me.misa198.airmedy.ui.components.MaterialSymbol`), loaded from
  `res/font/material_symbols_rounded.ttf`, never raw SVGs or legacy Material
  Icons. Pair each with its text label and provide Compose
  semantics/content descriptions.
- The selected pill is a single shared layer. It slides between tab slots with
  a soft, non-bouncy spring; it follows horizontal dragging continuously and
  selection changes only when the gesture ends in a tab's slot. Tapping a tab
  remains supported.

### Interaction and accessibility

- Prefer restrained 200–300ms colour and state transitions; no abrupt selected
  states, colour flashes, or bouncy motion.
- Preserve 48dp minimum touch targets, system insets, resource-backed strings,
  and selected semantics so Compose UI tests and assistive technologies can
  identify every destination.
- New screens should compose inside the existing shell and preserve the
  selected destination; do not put app navigation state into `sharedLogic`.

## Kotlin and Android conventions

- Use the Gradle version catalog in `gradle/libs.versions.toml`; do not hardcode
  dependency or plugin versions in module build files.
- Keep the existing Android SDK policy unless a task explicitly changes it:
  `minSdk 31`, compile SDK 37.1, and `targetSdk 37`.
- Expose asynchronous shared work as `suspend` functions and `Flow` where state
  updates are needed. Use structured concurrency and propagate cancellation;
  common code must not rely on `Dispatchers.Main`.
- Keep mutable UI state in Android ViewModels. Collect flows with lifecycle-aware
  Android APIs, and release listeners, jobs, and platform resources when their
  lifecycle ends.
- Put strings, icons, themes, and accessibility semantics in Android resources
  or Android UI code.
- Keep library scanning, storage, playlists, playback, listening history, and
  settings local to the device. Long-running scans and analysis use Android
  foreground services with progress notifications and cancellation. Do not
  reintroduce sync, pairing, MQTT, QR scanning, or remote control without an
  explicit product requirement.
- Add a test with each feature or fix: common business rules in `sharedLogic`
  common tests, Android adapter/ViewModel behaviour in Android host tests, and
  Compose UI behaviour in Android UI tests when UI is introduced.

## Workflow and verification

1. Inspect the relevant module and this guide before editing.
2. Add or update tests with the change, using `kotlin.test` for shared logic.
3. Run the narrowest relevant Gradle task first. Provision native inputs with
   `bash mobile/tools/provision.sh`; the baseline Android checks are:

   ```bash
   ./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest
   ./mobile/gradlew -p mobile :androidApp:assembleDevDebug
   ```

4. Host unit tests in `androidApp` need the host JNI libraries. Build them with
   CMake and pass their location to Gradle:

   ```bash
   cmake -S mobile/androidApp/src/main/cpp -B mobile/build/host-jni
   cmake --build mobile/build/host-jni --parallel 4
   ./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest :androidApp:testProdDebugUnitTest \
     -PlyricsHostLibrary=build/host-jni/libairmedy_lyrics.so -PhostJniDir=build/host-jni
   ```

5. Run connected device tests only on an authorized ARM64 phone, with the `dev`
   flavor (`me.misa198.airmedy.app.dev`) and `ANDROID_SERIAL` set. Never touch
   the production app or user media when running tests.
6. Update this README and this guide whenever the mobile module graph, shared
   contracts, platform boundary, commands, or supported targets change.

## Out of scope

- iOS or desktop implementations, Xcode projects, and Apple build commands.
- Shared UI code or a cross-platform design system.
- Desktop backend, database, remote-control protocols, and sync/pairing.
- Production signing, publishing, and release automation changes unrelated to
  Android.
