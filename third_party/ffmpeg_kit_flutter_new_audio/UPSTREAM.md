# Native audio engine: sources and updates

Shared FFmpeg of the FFmpegKit AAR, FFaudio, a small C++ bridge, Oboe. There is no SDL and no second
FFmpeg copy. The app does not use the engine yet; the device tests of this module run it.

## FFaudio

- Source: https://github.com/Odalith/FFaudio, version 4.3, commit
  `1a392391beec36effad7c36068d96812bce7d12e` (head of pull request 42, "V4.3")
- License: LGPL-2.1-or-later, text in `LICENSES/LGPL-2.1.txt` (upstream `license.txt`), shipped with
  the app
- Vendored: `lib/` (63 files) as `android/src/main/cpp/ffaudio/lib/`
- SHA-256 of `git archive --format=tar <commit> lib license.txt CHANGELOG.md`:
  `4fd4570a95d2d343117ec835b9f47ec6ff38365c38a635d5a544384fc229c650`

Not compiled: `chaos.c`, `output_sdl2.c`, `output_sdl3.c`, `threads_win32.c`, `fingerprint.c` (needs
Chromaprint).

## FFmpeg headers and libraries

- Libraries: `com.antonkarpenko:ffmpeg-kit-audio:3.0.0`, AAR SHA-256
  `c9054f0ebbe1c286e6c6c81f6f28d6c278cfd5e98e2e4c9a0080618c270e860d` (arm64-v8a; FFmpeg n9.1,
  LGPL-3.0-or-later as built; license texts in the AAR and in the app's FFmpeg entry)
- Headers: 50 files from https://github.com/FFmpeg/FFmpeg, tag n9.1, commit
  `74e4393595cf2b5857f0da925c4e0dd74ea306e5` (LGPL-2.1-or-later), only those the compiled files
  include, unmodified, in `android/src/main/cpp/ffmpeg/`
- One header that FFmpeg's configure generates is written here: `libavutil/avconfig.h`
  (little endian, fast unaligned access)

`build.gradle` checks the AAR checksum before it takes the libraries from it, and
`bridge/ffmpeg_version_check.c` stops the build when the header versions change. The libraries are
linked only; the APK gets them once, from the AAR. The AAR's checksum is recorded; a backup copy
outside git is the owner's choice.

## Oboe

1.11.2, static inside `libmornye_engine.so`, fetched by CMake with the SHA-256 pin of the app's
native build. Apache-2.0, shipped in `assets/licenses/oboe.txt`.

## Local patches

`android/src/main/cpp/ffaudio/` holds upstream plus the patches in `patches/`, already applied.
`android/src/main/cpp/SHA256SUMS` lists the upstream checksums: all files match except the patched
`lib/ffaudio.c`, `ffaudio.h`, `filtergraph.c`, `globals.h`, `input.c`, `mixer.c`, `threads_posix.c` and
`track.c`, which match after reversing the patches from the last to the first.

1. `0001-resample-with-swr.patch`: the player and the separate decoder use swresample, never libsoxr.
   libsoxr in this AAR crashes under concurrent resampling: with FFaudio 24 of 40 runs crashed with
   soxr and 0 of 40 with swr. `patches/soxr-crash-probe.c` shows the same without FFaudio (8 threads,
   12 of 40 runs crashed).
2. `0002-truncated-file-ends-as-error.patch`: a local file whose audio stops more than 0.5 s before the
   stream's declared length ends as an error (`AU_ERR_FILE`) instead of finished. Upstream skips damaged
   frames and treats the end of data as the normal end, so a half file looked complete. What it has is
   still played. Not judged: network streams, play ranges with an end, lengths guessed from the bit rate
   (MP3 without a Xing header), less than 0.5 s missing, and a seek past the data that is left. A
   truncated file also goes undetected where the length is read from the data still present: WAV, AC-3,
   Matroska, WebM, Ogg and WMA.
   Two sound files can be reported as truncated: a FLAC cut by stream copy that keeps the old length,
   and a WMV whose video runs longer than its audio.
3. `0003-shared-process.patch`: FFmpeg is shared with FFmpegKit (`FFAUDIO_SHARED_FFMPEG`), so FFaudio
   leaves FFmpeg's log level, log callback and network setup alone. On Android its mutexes use priority
   inheritance where the system offers it (looked up at run time), so the audio thread is not held up
   behind a lower-priority thread.
4. `0004-descriptor-source.patch`: a source `fdsource:N` reads an open file descriptor through its own
   duplicate with its own position. The caller may close its descriptor once the call returned, and the
   path is never reopened (Storage Access Framework and proxy descriptors). A read error ends the track
   as an error.
5. `0005-track-end-and-shortfall.patch`: `au_set_track_end()` sets where a track ends, with gapless
   and crossfade following that point; `au_get_shortfall()` counts output frames missing at the start,
   after a seek or change, and while buffering a network source.

## Build

NDK 30.0.16248370, CMake 4.1.2, arm64-v8a, minSdk 24.

- `libffaudio.so`: C99 (GNU), `-fvisibility=hidden -fno-math-errno -DFFAUDIO_BUILDING -DFFAUDIO_SHARED_FFMPEG`; exports the
  FFaudio API only and links the AAR's libav libraries dynamically
- `libmornye_engine.so`: C++17 with a private static C++ runtime; exports the `me_*` and JNI
  functions only
- 16 KB page alignment; link maps are written next to the CMake build output

## Relinking

The app is free software under GPL-3.0-or-later and the whole build is in its source tree. Change
FFaudio here and rebuild the app: `libffaudio.so` is a separate shared library.

## Updating

Fetch the pinned commit, check the sha256 and license, replace only `ffaudio/`, reapply `patches/` in
order, refresh headers only together with the AAR version, regenerate bindings (once they exist),
build, run the module's device tests and the playback profile, update this file and `SHA256SUMS`.
Ordinary builds never fetch FFaudio.

Device tests, with a phone connected, from the app's `android/` folder:
`gradle :ffmpeg_kit_flutter_new_audio:connectedDebugAndroidTest`.
