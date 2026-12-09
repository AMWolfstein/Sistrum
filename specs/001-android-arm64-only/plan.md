# Implementation Plan: Android arm64-only Mornye

**Mission**: M001 | **Spec**: [spec.md](spec.md) | **Status**: planning only; implementation is not authorized.

## Summary

Delete features and platforms in dependency order, one task per feature, each task leaving the project analyzable and the Android arm64 build working: Discord, Link (with the Network Storage files that cannot compile without it), the rest of Network Storage, Android TV, desktop (Windows/Linux/macOS), iOS, then ABI/build/release/updater, then cleanup. A [FINAL] cumulative review closes the mission. Stored user data is left in place (A1).

## Repository evidence

- **Mission ID**: M001
- **Baseline commit**: `9f6b7d1`
- **Planning-start map update**: `python3 workflow/codegraph/code_tools.py update` succeeded: 37,317 symbols, 220,879 relationships, 2,721 extracted sources, 8 unindexed, 196 rejected cross-language calls, graph not stale (reused, 182 s).
- **Map scope and coverage**: whole repository except workflow files and `.work`; Dart, Kotlin/Java, Rust and scripts indexed. 8 sources unindexed (not listed by the tool output read here). Cross-language edges (Dart↔Kotlin↔Rust) are partial: runtime channels and `cfg(target_os)` need manual reading.
- **Queries and source checked**: inventory by Thoth (read-only) using the map plus grep over `lib/`, `android/`, `rust_backend/`, `scripts/`, `.github/`, `pubspec.yaml`; I re-checked Discord paths (`lib/services/discord_*`, `lib/widgets/discord_presence_settings.dart`, `rust_backend/crates/desktop/src/discord.rs`, `third_party/mornye_discord`, `scripts/*discord_sdk*`, `scripts/build_android.sh` Lite/Production switch, `.github/actions/discord-sdk`, `AndroidManifest.xml` lines 54-55) and the Link→Network Storage imports (at that check, `network_storage_service.dart:13`, `network_offline_saver.dart:8` and `network_library_upload.dart:7` imported Link; the reviewer later also found `network_storage_screen.dart:9` and `network_playback_cache.dart:8,174`, handled in T002).
- **Planning consequences**: Link and Network Storage are circular (Link uses Subsonic path helpers; NS offline/upload files and the Link helper imports in `network_storage_screen.dart`/`network_storage_service.dart` use Link; the playback cache only calls an eligibility helper that lives in the offline saver), so T002 removes Link and only the NS files that cannot compile without it (offline saver, library upload and their providers/actions; the Link imports in `network_storage_screen.dart`/`network_storage_service.dart`; the playback cache and player hooks stay until T003), plus the Rust (`crates/desktop`, `crates/mobile`), UniFFI and iOS Swift consumers of `mornye-link`; T003 removes the rest. Anubis review round 1 added these boundaries. `isDesktopPlatform` (414 uses in 161 files, counted again by the reviewer) is neutralized first. Shared desktop widgets and Cast crates are kept.
- **Coverage limits** (reviewer): the indexed scope was 2,847 files listed and 1,393 excluded; Gradle, YAML and CMake are not indexed, `AndroidManifest.xml` returns resources only, and the graph answers `calls`, not `imports`, so import counts come from grep. The map update ran at planning start (182.7 s build; later reuse is separate).
- **Unresolved evidence**: no build, analyze or test was run (read-only planning). `lib/widgets/desktop/` needs a file-by-file import check before deletion (T005). Cast's dependence on `mdns-sd`/`if-addrs`/`socket2`/`rustls` was checked by imports only. Upgrade behavior with legacy tables is untested. A missing graph edge never proves code unused.

## Technical Context

**Language/Version**: Dart/Flutter (`.fvmrc`), Kotlin/Java Android, Rust (`rust_backend`, UniFFI), shell/Python scripts

**Primary Dependencies**: Flutter plugins in `pubspec.yaml`; Rust workspace in `rust_backend/`; Gradle (`android/app/build.gradle.kts`)

**Storage**: SQLite databases (library, history, collections); settings (`lib/models/settings.dart`)

**Testing**: `flutter analyze`, `flutter test`, `cargo test`/`clippy` for the remaining crates, `scripts/test_*.py`, `scripts/check_backend_apk.py`; device/APK checks only when authorized

**Target Platform**: Android arm64-v8a (phones/tablets, plus Cast and Android Auto already present)

**Project Type**: mobile app with Rust backend

**Constraints**: no behavior change for kept features; one commit per task; each task compiles/analyzes on its own

**Scale/Scope**: about 4,100 files; deletions of roughly 100 Dart Link files (~33k lines), Link/desktop Rust crates (~19k lines), four platform trees

## Constitution Check

Gates are in `.specify/memory/constitution.md` and `.specify/project-policy.md`: one planning commit, sequential tasks, independent review to PASS or BLOCKED, with recovery after two similar failures, per-task map refresh, one commit per task with ID, no APK unless authorized. This plan respects them. No violations to justify.

## Task order and rationale

| Task | Scope | Why here |
|---|---|---|
| T001 | Discord (Dart, settings, desktop Rust module, `third_party/mornye_discord`, SDK scripts/CI action, Lite/Production switch, manifest removals, strings) | Independent and self-contained; also removes the Discord SDK build branch before ABI work |
| T002 | Mornye Link + Link-dependent NS offline/upload files | Breaks the Link/NS circle from the Link side |
| T003 | Rest of Network Storage + Subsonic | Needs T002 first |
| T004 | Android TV | Small; touches MainActivity/manifest/20 Dart branches |
| T005 | Windows/Linux/macOS: trees, `crates/desktop`, desktop services/deps, `isDesktopPlatform=false`, desktop CI | After T001-T003 so Link/Discord/NS desktop parts are already gone |
| T006 | iOS: `ios/`, podspec, `apps.json`, helpers, iOS branches/CI | After desktop so shared pubspec/CI edits happen once |
| T007 | arm64-only (no arm32, no universal APK): Gradle, build/check scripts, CI/release, updater, `isArm32Only` | Last build-script task; touches scripts edited in T001/T005/T006 |
| T008 | Dead deps, assets, l10n keys, docs/README, leftover branches | Cleanup after all removals |
| T009 | [FINAL] cumulative review | Closes mission |

## Per-task approach (details live in tasks.md rows)

Each task starts with a scoped map refresh, queries callers of the symbols it deletes, deletes files, repairs every referencing import/registration/provider/settings field/route/search-catalog entry/home layout, removes owned localization keys and dependencies only when the map and grep show no remaining user, then runs `flutter analyze` and the targeted tests. Persisted fields in `settings.dart` for removed features are removed from the model but old stored values must be ignored safely (code generation `settings.g.dart` is regenerated).

## Project Structure

### Documentation

```text
specs/001-android-arm64-only/
├── spec.md
├── plan.md
└── tasks.md
```

### Source layout after the mission

```text
android/            # Android app (arm64-v8a only), no TV resources
lib/                # Dart app without Link/Network/Discord/TV/desktop/iOS branches
rust_backend/       # crates for Android only (link and desktop removed)
scripts/            # Android arm64 build/check scripts
third_party/        # remaining plugins only (mornye_discord, darwin/windows forks removed)
.github/workflows/  # ci.yml and release.yml for Android arm64; workflow-integrity.yml kept
```

**Structure Decision**: keep the existing single Flutter project; only delete and trim.

## Risks

1. Link/NS cycle (handled by T002 scope).
2. NS is wired into the player, library, covers and downloads; the sources pipeline must lose its network source type without breaking local sources (T003 checks).
3. Link hooks (`activeRemotePlaybackProvider`) feed the mini player, volume control and queue gestures; remove the provider and its readers in the same task.
4. Persisted data: do not drop columns/tables; do not crash on old rows (A1, FR-009).
5. `lib/widgets/desktop/` is partly shared with phone screens.
6. CI/release workflows fail if files are removed without editing them in the same task.
7. arm32 and universal-APK users get no update; the updater must not suggest one (T007).
8. Cast keeps `ACCESS_LOCAL_NETWORK` and its mDNS crates.

## Complexity Tracking

No constitution violations.
