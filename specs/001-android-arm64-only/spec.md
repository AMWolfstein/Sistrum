# Feature Specification: Android arm64-only Mornye

**Mission**: M001 | **Baseline**: `9f6b7d1` (Mornye v5.5.0 source on `main`) | **Status**: Draft (planning only; not authorized to implement)

**Input**: "Remove Windows, Linux, iOS, macOS, Android TV, Mornye Link, Network Storage, Discord, arm32/other ABIs and the universal APK. Only Android arm64 remains."

## User Scenarios & Testing

### User Story 1 - One Android arm64 app (Priority: P1)

The owner builds and ships a single app for Android phones/tablets on arm64-v8a. Nothing for other platforms, ABIs or removed features is built, tested, released or shown.

**Why this priority**: This is the whole goal; every other story serves it.

**Independent Test**: Run the project's Android build for `arm64-v8a`; the build succeeds, the APK contains only arm64 native libraries, and it installs and plays local music on an arm64 phone.

**Acceptance Scenarios**:

1. **Given** the cleaned tree, **When** the Android arm64 build runs, **Then** it succeeds and `check_backend_apk.py` reports only `arm64-v8a` libraries.
2. **Given** the installed app, **When** the owner plays, queues, searches and downloads local music, **Then** behavior is unchanged from baseline.

### User Story 2 - Removed features are gone, not hidden (Priority: P1)

Mornye Link, Network Storage (SMB/Subsonic/remote sources), Discord Rich Presence and Android TV UI no longer exist in code, settings, navigation, search catalog, strings or permissions.

**Independent Test**: Search the tree (excluding history/docs of removal) for each feature's identifiers: none remain. Settings, home shortcuts and the settings search show no entry for them.

**Acceptance Scenarios**:

1. **Given** the app, **When** the owner opens Settings and Home, **Then** no Link, Network Storage, Discord or TV entries appear.
2. **Given** the merged `AndroidManifest.xml`, **When** inspected, **Then** it has no leanback/TV launcher, banner, Discord SDK or Link service entries.

### User Story 3 - No dead platform trees or CI jobs (Priority: P2)

`windows/`, `linux/`, `macos/`, `ios/`, desktop Rust crate, desktop-only Dart services/dependencies, and the CI/release jobs for those targets are removed. CI and release only build Android arm64.

**Independent Test**: `flutter analyze`, the Dart/Rust tests that remain, and the CI workflow definitions pass/validate with no reference to removed targets.

### User Story 4 - Updates never offer arm32/universal builds (Priority: P2)

The in-app updater selects only the arm64 asset (no arm32 or universal fallback).

**Independent Test**: Update-checker tests cover asset selection with only arm64 present.

### Edge Cases

- Existing installs hold saved Link devices, network sources, Discord settings and sync tables: they must not crash the app or the DB migration after upgrade (unused data is tolerated).
- Cast shares local-network permissions/libraries with the removed features and must keep working.
- Shared widgets under `lib/widgets/desktop/` are used by phone screens and must not be deleted blindly.
- `isDesktopPlatform` has about 414 uses in 161 files: it is neutralized first and cleaned in stages.
- A device that is arm32, or any non-arm64 device, gets no installable build; the updater must not offer arm32 or universal assets.

## Requirements

### Functional Requirements

- **FR-001**: The app MUST build and run for Android `arm64-v8a` only; no other ABI and no universal APK is built, packaged, signed or published.
- **FR-002**: Windows, Linux, macOS and iOS project trees, native code, plugins, build scripts, packaging and CI/release jobs MUST be removed.
- **FR-003**: Android TV support (leanback, banner, TV launcher, TV navigation/shell code and branches) MUST be removed.
- **FR-004**: Mornye Link (Dart, Kotlin service/plugin, Rust crate and bindings, settings, home sections/shortcuts, remote-playback hooks, localization) MUST be removed.
- **FR-005**: Network Storage (SMB/Subsonic/network sources, upload/offline, scanner, screens, settings, player/library hooks, fixtures, license note) MUST be removed.
- **FR-006**: Discord Rich Presence and the Discord SDK (Dart service, settings, desktop Rust module, `third_party/mornye_discord`, SDK setup scripts, CI action, Lite/Production build switch) MUST be removed.
- **FR-007**: Features that stay MUST behave as at baseline: local library, playback, queue, lyrics, downloads, Cast, Android Auto, extensions, notifications, backup.
- **FR-008**: Dependencies, assets, licenses, localization keys and docs that only served removed features MUST be removed or updated; shared ones MUST stay.
- **FR-009**: Existing user data MUST NOT cause crashes after upgrade; deleting stored data is out of scope.
- **FR-010**: The updater MUST only select the arm64 asset; arm32 and universal asset selection is removed.

### Key Entities

- **Platform target**: build/runtime target; after this work only Android arm64-v8a exists.
- **Removed feature**: Link, Network Storage, Discord, Android TV; each is deleted as a unit.

## Success Criteria

- **SC-001**: A clean `arm64-v8a` Android build succeeds and the APK's native libraries are arm64 only.
- **SC-002**: `flutter analyze` reports no new issues relative to the baseline; remaining tests pass.
- **SC-003**: Repository-wide search finds no identifiers of the removed features outside the removal history.
- **SC-004**: CI/release workflows reference only the Android arm64 build.
- **SC-005**: Upgrade over a baseline install with Link/network/Discord data starts without crash (checked on a device or emulator when authorized).

## Assumptions

Decisions the owner did not state. Each uses the recommended default; tell the planner to change any of them before implementation.

- **A1 Data**: stored Link devices, network sources, Discord settings and sync tables are left in the databases unused in this mission; no destructive migration.
- **A2 Subsonic/OpenSubsonic** is part of Network Storage and is removed with it.
- **A3 Cast and Android Auto** are not in the removal list and stay (Cast shares local-network permissions and `mdns-sd`/`if-addrs`/`socket2`/`rustls` crates).
- **A4 Android TV**: remove banner/wordmark, `LEANBACK_LAUNCHER` and the leanback feature; the touchscreen requirement becomes the default (required).
- **A5 APK** (owner decision): the universal APK is removed together with arm32/other ABIs; one arm64-v8a APK is the only artifact. The universal/split flags, the universal and arm32 release assets and their updater selection disappear.
- **A6 Desktop flag**: `isDesktopPlatform` is made constant `false` first, then its branches are cleaned in stages.
- **A7 Tests**: `sqflite_common_ffi` and the `ffmpeg_kit_flutter_new_audio` override stay if tests or Android still use them.
- **A8 Docs**: README/docs are edited to drop removed platforms/features; files are deleted only if they are solely about a removed feature.
- **A9 Rollback**: baseline commit `9f6b7d1` on `main` is the rollback point.
- **A11 Android-used services**: `player_widget_service.dart` and `concert_calendar_service.dart` stay (Android uses them); only their iOS wiring goes.
- **A12 Upgrade test**: a baseline-DB fixture test is mandatory in T002/T003; the on-device upgrade test is recorded as pending when no device is authorized, separate from T009 verification of the fixture.
- **A10 Lite/Production build switch** (`MORNYE_DISCORD_SDK`, `--lite`, `--production`) disappears with Discord; one build variant remains.
