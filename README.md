<div align="center">

<img src="docs/airmedy-v2.webp" alt="Airmedy app icon" width="96" height="96" />

# Airmedy

**A local-first Android music player and library manager for your offline collection.**

[![License](https://img.shields.io/badge/license-GPL--3.0-0d1117?style=flat-square)](LICENSE)
[![Kotlin](https://img.shields.io/badge/Kotlin-Compose-%237f52ff?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Last.fm](https://img.shields.io/badge/last.fm-da0b0b?style=flat-square&logo=last.fm&logoColor=white)](https://last.fm/)

[![Android CI](https://github.com/misa198/airmedy/actions/workflows/android-ci.yml/badge.svg)](https://github.com/misa198/airmedy/actions/workflows/android-ci.yml)

</div>

## Overview

**Airmedy** is an Android app for browsing and playing music stored on your phone. Add folders from your device, browse albums, artists, genres and composers, build playlists, read synced lyrics, and listen offline. Library scanning, playback state, playlists, favorites, listening history and settings stay on the device; no desktop app or account is required.

## Get started

Airmedy requires **Android 12 or later** on an **ARM64** device. Install the APK from the [download page](https://airmedy.pages.dev/download/) or a GitHub release, then open **Settings → Library → Add Folder** and choose where you keep your music. Airmedy reads the files in place and keeps your library on the device. On Android 13 and later, allow notifications so playback and scanning controls are visible.

## Features

- **Library and search** — Add local folders, browse tracks, albums, artists, genres and composers, rescan on a schedule, edit tags and artwork, and search your collection.
- **Playlists and Favorites** — Create manual playlists, save favorites, import and export M3U8, and build smart playlists or Mood Radio queues from your local library.
- **Playback** — Queue, shuffle, repeat, gapless transitions and crossfade. Play through the main app, mini player, fullscreen player, notification, lock screen and home-screen widget.
- **Sound controls** — 10-band equalizer, preamp, stereo width, and Library Analysis for loudness normalization and Mood Radio.
- **Lyrics** — Read embedded lyrics and local sidecar files, or look up lyrics through bundled or installed Lua providers. Timed lines follow playback, with translations, romanizations and karaoke word timing when available.
- **Listening insights and Last.fm** — Track listening history, genres and top artists or tracks on the device, and optionally connect Last.fm for scrobbling.
- **Customization** — System, Light, Dark and OLED themes; 12 interface languages; tablet and foldable layouts.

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

Airmedy bundles the **LRCLIB** and **lrc.red** lyrics providers and the **Wikimedia** artist artwork provider. Open **Settings → Integrations** and choose **Install plugin** to add a ZIP containing a Lua provider. To build your own plugin, start with the [plugin development guide](docs/plugins/plugin.md), then follow the [lyrics provider tutorial](docs/plugins/lyrics-provider.md) or the [artist artwork provider tutorial](docs/plugins/artist-artwork-provider.md).

## Build from source

| Tool or library         | Version       | Used for                                   |
| ----------------------- | ------------- | ------------------------------------------ |
| JDK                     | 21            | Running the Android build                  |
| Android SDK Platform    | 37.1          | Compiling the app (minimum API 31)         |
| Android SDK Build Tools | 36.0.0        | Packaging the app                          |
| Android NDK             | 30.0.16248370 | Compiling native audio and plugin code     |
| CMake                   | 3.22.1        | Building native components                 |
| Gradle Wrapper          | 9.7.0         | Running build and test tasks               |
| Android Gradle Plugin   | 9.3.1         | Android build configuration                |
| Kotlin                  | 2.4.21        | App code and shared logic                  |
| Compose                 | 1.13.0        | Android UI                                 |
| Room                    | 2.8.5         | Local library storage                      |
| FFmpeg                  | 9.0.2         | Audio decoding for playback and analysis   |
| aubio                   | 0.4.9         | Tempo and onset detection                  |
| FFTW                    | 3.3.11        | Analysis FFT backend                       |
| TagLib                  | 2.3.2         | Reading and writing audio metadata         |
| Lua                     | 5.4.7         | Running provider plugins                   |

Prerequisites: JDK 21, an Android SDK with Platform 37.1, Build Tools 36.0.0, NDK 30.0.16248370 and CMake 3.22.1, plus Python 3 with the `venv` module and network access for the first dependency download. See [mobile/local.properties.example](mobile/local.properties.example) for the SDK path and optional Last.fm credentials.

Copy the local properties template, set `sdk.dir` to your Android SDK, then provision the native inputs and build from the repository root:

```sh
cp mobile/local.properties.example mobile/local.properties
# Edit mobile/local.properties and set sdk.dir=/path/to/Android/Sdk
bash mobile/tools/provision.sh
./mobile/gradlew -p mobile :androidApp:assembleDevDebug
./mobile/gradlew -p mobile :androidApp:assembleProdDebug
```

`provision.sh` downloads and verifies Lua 5.4.7 and FFmpeg 9.0.2, builds the FFmpeg Android libraries, and creates an isolated Python environment with `fonttools` and `brotli` for font subsetting. CMake downloads the pinned TagLib 2.3.2 and analysis dependencies automatically during the Gradle build. All generated native inputs and build outputs are ignored by Git.

The `dev` and `prod` variants have separate application IDs (`me.misa198.airmedy.app.dev` and `me.misa198.airmedy.app`) and can be installed side by side. See the [Android developer guide](mobile/README.md) for test commands, layout notes and release information.

### Tests

```sh
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest
cmake -S mobile/androidApp/src/main/cpp -B mobile/build/host-jni
cmake --build mobile/build/host-jni --parallel 4
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest :androidApp:testProdDebugUnitTest \
  -PlyricsHostLibrary=build/host-jni/libairmedy_lyrics.so -PhostJniDir=build/host-jni
```

Connected Android tests run on a USB-connected ARM64 phone with USB debugging authorized. Only the `dev` flavor is installed for device tests:

```sh
ANDROID_SERIAL=<phone-serial> ./mobile/gradlew -p mobile :androidApp:connectedDevDebugAndroidTest
```

## License

GPL-3.0 © [misa198](https://github.com/misa198). See [LICENSE](LICENSE) and [third-party notices](NOTICES). The Android APK also bundles these license texts under `assets/licenses/`.
