<div align="center">

<img src="mobile/androidApp/src/main/ic_launcher-playstore.png" alt="Sistrum app icon" width="96" height="96" />

# Sistrum

**A local-first Android music player and library manager for your offline collection.**

[![License](https://img.shields.io/badge/license-GPL--3.0-0d1117?style=flat-square)](LICENSE)
[![Kotlin](https://img.shields.io/badge/Kotlin-Android-%237f52ff?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Last.fm](https://img.shields.io/badge/last.fm-da0b0b?style=flat-square&logo=last.fm&logoColor=white)](https://www.last.fm/)

</div>

## Overview

**Sistrum** is a standalone Android app for browsing and playing music stored on your phone. Add folders from your device, browse albums, artists, genres and composers, build playlists, read synced lyrics, and listen offline. Library scanning, playback state, playlists, favorites, listening history and settings stay on the device; no desktop app, sync server or account is required.

## Get started

Sistrum requires **Android 12 or later** on an **ARM64** device. No signed APK has been published yet: the [GitHub releases page](https://github.com/AMWolfstein/Sistrum/releases) has no releases and the `android-v1.0.0` tag does not exist. Until a release is published (which requires the signing and Last.fm secrets in [.github/SECRETS.md](.github/SECRETS.md)), build from source below. After installing Sistrum, open **Settings → Library → Add folder** and choose where you keep your music. Sistrum reads the files in place and keeps its library database on the device. On Android 13 and later, allow notifications so playback and scanning controls are visible.

Sistrum uses the application IDs `com.amwolfstein.sistrum` (prod) and `com.amwolfstein.sistrum.dev` (dev). These are new apps to Android; they install beside Airmedy and do not inherit Airmedy's library, playlists, favorites or settings.

## Features

- **Library and search** — Add local folders through the system folder picker, browse tracks, albums, artists, genres and composers, rescan on a schedule, edit tags and artwork, and search your collection.
- **Playlists and Favorites** — Create and edit manual playlists, save favorites, pin playlists, import and export M3U8, and build rule-based smart playlists or Mood Radio queues from your local library.
- **Playback** — Queue, shuffle, repeat, gapless transitions and crossfade. Play through the main app, mini player, fullscreen player, notification, lock screen and home-screen widget.
- **Sound controls** — 10-band equalizer with preamp and stereo width, volume normalization, and Library Analysis for loudness and mood features.
- **Lyrics** — Read embedded lyrics, local sidecar files and a chosen lyrics folder, or look up lyrics through bundled or installed Lua providers. Timed lines follow playback, with translations, romanizations and karaoke word timing when available.
- **Artist artwork** — Edit artist artwork manually or use bundled and installed Lua providers for online artist images.
- **Listening insights and Last.fm** — Track listening history, genres and top artists or tracks on the device, and optionally connect Last.fm for scrobbling and favorite sync.
- **Customization** — System, Light, Dark and OLED themes, custom accent color, 12 interface languages, and tablet and foldable layouts.

### Audio formats

| Format            | File extensions |
| ----------------- | --------------- |
| MP3               | `.mp3`          |
| FLAC              | `.flac`         |
| AAC / ALAC in M4A | `.m4a`          |
| WAV               | `.wav`          |
| Ogg Vorbis        | `.ogg`          |
| Opus              | `.opus`         |
| AIFF              | `.aif`, `.aiff` |
| Monkey's Audio    | `.ape`          |
| WavPack           | `.wv`           |
| DSD               | `.dsf`, `.dff`  |

### Supported lyrics formats

| Format                     | Sidecar extension |
| -------------------------- | ----------------- |
| TTML (W3C and Apple Music) | `.ttml`           |
| Lyricify Quick Export      | `.lqe`            |
| Lyricify Syllable          | `.lys`            |
| NetEase YRC                | `.yrc`            |
| QQ QRC (plain-text format) | `.qrc`            |
| SPL                        | `.spl`            |
| LRC and Enhanced LRC       | `.lrc`            |
| Lyricify Lines             | `.lyl`            |
| Plain text                 | `.txt`            |

## Plugins

Sistrum bundles the **LRCLIB** and **lrc.red** lyrics providers and the **Wikimedia** artist artwork provider. Open **Settings → Integration → Lyrics** or **Artist Artwork** and choose **Install plugin** to add a ZIP containing a Lua provider. To build your own plugin, start with the [plugin development guide](docs/plugins/plugin.md), then follow the [lyrics provider tutorial](docs/plugins/lyrics-provider.md) or the [artist artwork provider tutorial](docs/plugins/artist-artwork-provider.md).

## Build from source

| Tool or library         | Version       | Used for                                   |
| ----------------------- | ------------- | ------------------------------------------ |
| JDK                     | 21            | Running the Android build                  |
| Android SDK Platform    | 37.2          | Compiling the app (minimum API 31)         |
| Android SDK Build Tools | 37.0.0        | Packaging the app                          |
| Android NDK             | 30.0.16248370 | Compiling native audio and plugin code     |
| CMake                   | 4.1.2         | Building native components                 |
| Gradle Wrapper          | 9.9.4         | Running build and test tasks               |
| Android Gradle Plugin   | 9.5.3         | Android build configuration                |
| Kotlin                  | 2.5.0         | App code and shared logic                  |
| Compose BOM             | 2026.12.00    | Android UI                                 |
| Room                    | 2.8.5         | Local library storage                      |
| FFmpeg                  | 9.1           | Audio decoding for playback and analysis   |
| aubio                   | 0.4.9         | Tempo and onset detection                  |
| FFTW                    | 3.3.11        | Analysis FFT backend                       |
| TagLib                  | 2.3.2         | Reading and writing audio metadata         |
| Lua                     | 5.5.1         | Running provider plugins                   |

Prerequisites: JDK 21, an Android SDK with Platform 37.2, Build Tools 37.0.0, NDK 30.0.16248370 and CMake 4.1.2, plus Python 3 with the `venv` module and network access for the first dependency download. See [mobile/local.properties.example](mobile/local.properties.example) for the SDK path and optional Last.fm credentials.

Copy the local properties template, set `sdk.dir` to your Android SDK, then provision the native inputs and build from the repository root:

```sh
cp mobile/local.properties.example mobile/local.properties
# Edit mobile/local.properties and set sdk.dir=/path/to/Android/Sdk
bash mobile/tools/provision.sh
./mobile/gradlew -p mobile :androidApp:assembleDevDebug
./mobile/gradlew -p mobile :androidApp:assembleProdDebug
```

`provision.sh` downloads and verifies Lua 5.5.1 and FFmpeg 9.1, builds the FFmpeg Android libraries, and creates an isolated Python environment with `fonttools` and `brotli` for font subsetting. CMake downloads the pinned TagLib 2.3.2 and analysis dependencies automatically during the Gradle build. All generated native inputs and build outputs are ignored by Git.

The `dev` and `prod` variants have separate application IDs (`com.amwolfstein.sistrum.dev` and `com.amwolfstein.sistrum`) and can be installed side by side. See the [Android developer guide](mobile/README.md) for architecture, test commands, layout notes and release information.

### Tests

```sh
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest
cmake -S mobile/androidApp/src/main/cpp -B mobile/build/host-jni
cmake --build mobile/build/host-jni --parallel 4
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest :androidApp:testProdDebugUnitTest \
  -PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so -PhostJniDir=build/host-jni
```

The connected device suite under `mobile/androidApp/src/androidTest` requires an authorized USB-connected ARM64 phone. Only the `dev` flavor is installed for device tests:

```sh
ANDROID_SERIAL=<phone-serial> ./mobile/gradlew -p mobile :androidApp:connectedDevDebugAndroidTest
```

**Verification status:** the 171 shared-logic tests and 1,205 app tests pass locally, and the 385-test connected device suite passed on an Android 15 ARM64 phone. Full lint did not complete: it was stopped after about 5 hours with no report. Signed release builds and remote GitHub Actions runs have not been executed.

## License

GPL-3.0. Copyright © misa198 (Airmedy). Sistrum changes © AMWolfstein. Sistrum is based on Airmedy by [misa198](https://github.com/misa198); [LICENSE](LICENSE) holds the license text and [NOTICES](NOTICES) lists third-party notices. The Android APK also bundles the license texts under `assets/licenses/`.
