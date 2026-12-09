# Sistrum

Sistrum is an Android-only, arm64-v8a music player built around local files,
extensions, high-resolution audio and synchronized lyrics. It is a fork of
[Mornye](https://github.com/mornyeapp/Mornye) by Zarz Eleutherius and keeps the
same LGPL-3.0-only license.

<p align="center">
  <img src="assets/brand/logo/png/sistrum-lockup-horizontal-dark@2x.png" alt="Sistrum" width="420">
</p>

## Features

- Local library scanning with Android Storage Access Framework and direct-file
  support, album art, metadata editing, search and saved views.
- Gapless playback, ReplayGain, parametric EQ, USB DAC / bit-perfect output,
  DSD and hi-res formats where the device supports them.
- Synchronized and plain lyrics, lyric editing, translation and pronunciation
  tools, plus the built-in Zarz-LRC provider.
- Extension-based metadata, streaming and download providers.
- Downloads with background progress, metadata/tag writing, CUE and archive
  import, backup and restore.
- Material and Sistrum themes, large-screen layouts and Arabic/French UI.

Sistrum currently ships only the `arm64-v8a` Android ABI. It is a separate
application from Mornye (`com.amwolfstein.sistrum`) and does not update over an
existing Mornye installation.

## Requirements

The repository pins its toolchain:

- Flutter `3.50.1` (`.fvmrc`), Dart bundled with it.
- Rust via `rust_backend/rust-toolchain.toml` and `rust_backend/Cargo.lock`.
- Android SDK 37, build-tools 37.0.0, NDK `30.0.16248370`, JDK 25.
- `libclang` for the Rust UniFFI binding generator on Linux.

FVM is optional. If you do not use it, install the exact Flutter version and
replace `fvm flutter` with `flutter` in the commands below.

## Development

```sh
flutter pub get
dart scripts/prepare_flutter_sdk.dart
dart scripts/gen_l10n.dart
flutter analyze
flutter test
```

`scripts/prepare_flutter_sdk.dart` applies a verified semantics-geometry patch
to the pinned Flutter SDK. Run it once per fresh SDK; `--check` only verifies.

Rust checks:

```sh
cd rust_backend
cargo check --workspace --locked --all-targets
cargo test --workspace
```

The Python workflow helpers are independent of the app:

```sh
python3 workflow/work.py doctor
python3 workflow/work.py setup --offline
python3 workflow/work.py validate
```

## Building the Android APK

Set the JDK and NDK, then run the repository build script:

```sh
export JAVA_HOME=/path/to/jdk-25
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/30.0.16248370
bash scripts/build_android.sh
```

The script builds a single `arm64-v8a` release APK at
`build/app/outputs/flutter-apk/app-release.apk`, audits the Rust backend, and
writes Dart symbols to `build/symbols/android`. Without a release keystore the
release APK is signed with the local debug key; that build is for testing, not
for distribution.

## Project layout

- `lib/` — Flutter application.
- `android/` — Android host, Kotlin audio/media services and Gradle build.
- `rust_backend/` — Rust crates behind the UniFFI bridge.
- `workflow/` — optional local audit/review/refactor helpers.
- `specs/` and `TASK_HISTORY.md` — mission history from the upstream project.

## License and attribution

Sistrum is distributed under **LGPL-3.0-only**. See [LICENSE](LICENSE) and
[COPYING](COPYING).

Based on Mornye by Zarz Eleutherius. Copyright 2026 AMWolfstein. Original
Mornye copyright and third-party notices are retained in [NOTICE](NOTICE) and
[rust_backend/NOTICE](rust_backend/NOTICE).

The images under `assets/readme/showcase-*.png` are old Mornye screenshots and
will be replaced after the new identity is installed and tested on a device.
