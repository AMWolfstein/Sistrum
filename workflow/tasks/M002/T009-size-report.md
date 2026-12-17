# M002-T009 — APK size optimization and Looper evaluation

- Author: Ptah. Base: `main` at `fdabd7c` (T008). Date: 2026-12-17.
- Build measured: `./mobile/gradlew -p mobile :androidApp:assembleProdRelease -x lintVitalAnalyzeProdRelease --console=plain` (unsigned APK; no signing secrets on this machine).
- Objective: reduce the prod release APK without dropping codecs, features, plugins, locales, `minSdk 31` or 16 KB page support.

## Result

| APK | Bytes | MiB | SHA-256 |
| --- | ---: | ---: | --- |
| Baseline (`fdabd7c`) | 24,156,199 | 23.04 | `b38e22c5d19bc19bc43b3d094055ea64a718e7118c75d2c8fafcb4d6451590fa` |
| Final (this task, after F1 fix) | 11,518,503 | 10.98 | `b56a079cb4ef4da2e9f2713e2e6a9a9bf9b1a08843a9c8cd710ebe9b177828d5` |
| **Total reduction** | **−12,637,696** | **−12.05** | **−52.32%** |

The baseline was rebuilt from the clean tree and reproduced the same SHA-256. Both variants are arm64-v8a only, `minSdk = 31`, `targetSdk = 37`, version `1.0.0` (10000), unchanged.

## Before/after size table, one change at a time

Each row is the APK file size after that single change, with the previous kept row as the base. Changes that did not help were reverted.

| # | Change | APK bytes | Delta vs previous | Delta % | Main library evidence |
| ---: | --- | ---: | ---: | ---: | --- |
| 0 | Baseline | 24,156,199 | — | — | 10 native libs, 14,480,360 B raw |
| 1 | Four icon PNGs → WebP (q95; monochrome lossless) | 22,126,423 | −2,029,776 | −8.40% | res entries 2,593,614 → 563,828 B |
| 2 | Analysis dependencies and `sistrum_analysis` built with `-Oz`, function/data sections, `--gc-sections` | 21,847,895 | −278,528 | −1.26% | `libsistrum_analysis.so` 2,690,984 → 2,424,000 |
| 3 | TagLib, `tag_c` and `NativeTagLib` built with `-Oz`, sections, hidden visibility | 21,323,607 | −524,288 | −2.40% | `libsistrum_tags.so` 2,222,864 → 1,696,856 |
| 4 | TagLib parsers for formats Sistrum never accepts turned off (`WITH_ASF`, `WITH_MATROSKA`, `WITH_MOD`, `WITH_SHORTEN`, `WITH_TRUEAUDIO=OFF`) | 21,045,079 | −278,528 | −1.31% | `libsistrum_tags.so` 1,696,856 → 1,412,080 |
| 5 | `-Wl,--exclude-libs,ALL` on `lyrics`/`tags`/`player`, `-fvisibility=hidden` on `analysis`/`player`; static-lib symbols no longer exported | 20,160,343 | −884,736 | −4.20% | tags 1,412,080 → 730,688; lyrics 280,912 → 238,824; player 240,520 → 89,760 |
| 6 | `-Wl,--no-eh-frame-hdr` on C-only analysis JNI and playback FFmpeg only (not on the C++ `tags`/`lyrics`/`player` JNI libs) | 19,961,879 | −198,464 | −0.98% | avcodec 7,246,448 → 7,109,376; avformat 1,179,096 → 1,149,672; avutil 528,992 → 515,984; analysis 2,423,744 → 2,396,160 |
| 7 | Playback FFmpeg built with `--enable-lto` | 19,731,191 | −230,688 | −1.16% | avcodec → 6,942,328; avformat → 1,093,960; avutil → 510,760; swresample 70,216 → 67,048 |
| — | *Analysis LTO attempted (FFTW/aubio/FFmpeg)* | *19,796,727* | *+65,536* | *+0.33%* | *analysis 2,396,160 → 2,458,632; reverted* |
| 8 | C-only native deps omit unwind tables (`-fno-asynchronous-unwind-tables -fno-unwind-tables`) | 19,054,839 | −676,352 | −3.43% | avcodec → 6,540,760; avformat → 1,001,000; avutil → 466,408; swresample → 62,440; analysis 2,256,640 |
| 9 | Compress `jniLibs` in the APK (`jniLibs.useLegacyPackaging = true`) | 14,197,095 | −4,857,744 | −25.49% | 10 native libs raw 11,406,848 B → 6,627,665 B compressed |
| 10 | Compress `classes.dex` (`dex.useLegacyPackaging = true`) | 11,518,503 | −2,678,592 | −18.87% | `classes.dex` 5,663,816 → 2,985,228 B compressed |
| — | *Linker `--icf=safe` attempted on the four JNI libs* | *11,518,503* | *0* | *0%* | *byte-identical APK; reverted* |

APK deltas for uncompressed native libraries differ slightly from raw library deltas because 16 KB-aligned entries add zip padding; both numbers are recorded in the table above.

**F1 correction (rows 6–10):** rows 6–10 were first measured before independent review F1. The original build passed `--no-eh-frame-hdr` to all four JNI libraries, which removed `PT_GNU_EH_FRAME` from the C++ libraries and would make caught TagLib exceptions abort on Android. After removing the flag from `sistrum_tags`, `sistrum_player` and `sistrum_lyrics`, the corrected sizes above account for restoring their headers: +65,536 B in the stored-lib rows (6–8 and the reverted analysis-LTO row) from 16 KB page padding, and +41,644 B once libs are compressed. The final row is a direct measurement of the rebuilt APK; the three rebuilt C++ libraries grew 57,680 B raw (`tags` 686,352 → 730,688; `lyrics` 228,264 → 238,824; `player` 86,976 → 89,760) and 41,645 B deflated, with 1 B absorbed by zip alignment.

### Final APK composition

| Group | Uncompressed B | Compressed B |
| --- | ---: | ---: |
| `lib/arm64-v8a` (10 libs) | 11,406,848 | 6,627,665 |
| `classes.dex` | 5,663,816 | 2,985,228 |
| `resources.arsc` | 737,052 | 737,052 |
| `AndroidManifest.xml` + `DebugProbesKt.bin` | 15,356 | 4,007 |
| `res/` | 974,162 | 900,353 |
| `assets/` | 506,413 | 185,977 |
| `META-INF/` | 83,439 | 29,863 |
| `kotlin/` | 54,475 | 12,697 |
| `org/commonmark/` | 24,470 | 11,234 |
| **Total ZIP entries** | **19,466,031** | **11,494,076** |

ZIP overhead (headers/central directory) brings the 11,494,076-byte compressed entry sum to the 11,518,503-byte APK file.

Largest entries (compressed): `libavcodec.so` 3,988,944; `classes.dex` 2,985,228; `libsistrum_analysis.so` 1,308,154; `resources.arsc` 737,052; `libavformat.so` 581,045; `libsistrum_tags.so` 313,292; `libavutil.so` 225,797; 4 WebP drawables 563,828 combined.

### Notes and trade-offs for each kept change

1. **WebP icons:** `sistrum_about_app_icon`, `ic_launcher_background`, `ic_launcher_foreground` saved at WebP quality 95 (`method=6`); `ic_launcher_monochrome` saved lossless (59,954 B, smaller than lossy). Dimensions (1024/1080 px) and alpha are unchanged. Full-resolution RGB PSNR vs the PNGs is 37.9–38.5 dB for the three q95 images and infinite for monochrome; launcher icons are displayed downscaled from 1080 px. Source assets total 2,805,252 → 563,828 B.
2. **Analysis size flags:** `mobile/NativeAnalysis/build-android.sh` now compiles FFTW, aubio and the static analysis FFmpeg with `-Oz -ffunction-sections -fdata-sections`; `sistrum_analysis` compiles with `-Oz`; link already uses `--gc-sections`. No source or feature flags changed.
3. **TagLib size flags:** `mobile/NativeTagLib/CMakeLists.txt` adds `-Oz -ffunction-sections -fdata-sections -fvisibility=hidden` to `tag`, `tag_c` and `NativeTagLib`.
4. **TagLib format options:** the app's scanner accepts exactly `mp3, flac, m4a, wav, ogg, opus, aiff, aif, ape, wv, dsf, dff` (`LibraryWalk.extensions`) and README lists those 10 formats. TagLib's parsers for WMA/ASF, Matroska, MOD/tracker modules, Shorten and TrueAudio were compiled but unreachable from Sistrum; they are off. Every Sistrum-supported format remains enabled and is covered by the existing fixture tests. Reverting only this row adds 278,528 B back.
5. **Hidden symbols:** the JNI libraries had been exporting static-library symbols (1,922 in `libsistrum_tags.so`, 299 in `libsistrum_lyrics.so`, 738 in `libsistrum_player.so`; analysis had 7). After `--exclude-libs,ALL`/`-fvisibility=hidden` they export 3, 2, 30 and 4 respectively, preserving every JNI entry point (Java_* functions). `tags`/`lyrics`/`player` no longer expose libc++/TagLib/Lua internals.
6. **No `.eh_frame_hdr` on C-only libraries only:** `-Wl,--no-eh-frame-hdr` is kept on playback FFmpeg and `sistrum_analysis` (C code; no C++ catch or unwinding on these frames). It removes the optional unwind-index section. `.eh_frame` remains, but Android's LLVM unwinder locates a library's unwind data through `PT_GNU_EH_FRAME`; without that header the unwinder finds none. The flag therefore must **not** be used on C++ libraries and was removed from `sistrum_tags`, `sistrum_player` and `sistrum_lyrics` after review F1. `sistrum_tags` catches `std::bad_alloc`/`std::exception` at its three JNI entry points and turns failures into Java `OutOfMemoryError`/`IOException`; with the header missing those caught errors aborted with SIGABRT. All three C++ libraries now have `GNU_EH_FRAME` again (analysis and the four playback FFmpeg libs intentionally do not).
7. **Playback `--enable-lto`:** `scripts/build-ffmpeg-android.sh` adds `--enable-lto`. Configure's decoder/demuxer/parser enables are untouched: the built 9.1 playback config enables 482 decoders, 359 demuxers, 68 parsers; exported symbol sets for `libavcodec.so` (195), `libavformat.so` (158), `libavutil.so` (640) and `libswresample.so` (23) are identical to the baseline APK.
8. **No unwind tables:** applied to C-only code: playback FFmpeg, analysis FFTW/aubio/static FFmpeg, and the C sources of `sistrum_analysis`. Trade-off: native crash backtraces through those FFmpeg/FFTW/aubio C frames lose unwind metadata; there is no change to codec output, formats, permissions or device support, and C++ JNI layers (`libsistrum_tags`, `libsistrum_lyrics`, `libsistrum_player`) keep their unwind tables.
9. **Compressed native libs:** `extractNativeLibs="true"`; the installer extracts the 10 `.so` files (11,406,848 B raw) to app storage. APK download shrinks by 4.83 MB, but **installed storage grows by roughly the extracted libraries (~11.4 MB)** because they are copied out of the APK instead of mmapped from it. All 10 libs keep 16 KB (`0x4000`) ELF LOAD alignment; the RELRO layout is unchanged from the baseline; `zipalign -c -P 16 4` passes, so 16 KB page support is kept. Android's 16 KB page-size guide lists compressed shared libraries and ELF 16 KB alignment as supported (AGP 8.5.1+ handles the packaging).
10. **Compressed dex:** `classes.dex` is stored deflated (5,663,816 → 2,985,228 B); ART/installer extracts it at install time. **Installed-size trade-off:** together with note 9, the download is ~7.5 MB smaller, but installed app storage grows by roughly 17 MB extra: ~11.4 MB for the extracted native libraries plus ~5.7 MB for the extracted dex, and install/startup is slightly longer. `minSdk 31` and all runtime behavior are unchanged. Reverting only this row adds 2,678,592 B. Both legacy-packaging choices are in `mobile/androidApp/build.gradle.kts` and are easy to revert independently if smaller installed storage is preferred.

## Looper evaluation (source study, no code copied)

Reviewed `https://github.com/sthrnilshaaa/looper` at commit `71b19ec44d824549a74a4074641ca250deb48881` (2026-12-15), release 3.3.0 (`arm64-v8a` offline APK downloaded from its GitHub release), and its `lib/`, `android/`, `pubspec.yaml`, `android/app/build.gradle.kts` and `proguard-rules.pro`. License: GPL-3.0. No source or assets from Looper were copied into Sistrum.

| Aspect | Looper 3.3.0 | Sistrum (this tree) |
| --- | --- | --- |
| UI / language | Flutter/Dart 3.11, 443 Dart files (~164k lines), Riverpod, 68 pub dependencies | Kotlin + Jetpack Compose, native Android |
| Playback | mpv via `mpv_audio_kit` (libmpv + codecs) | FFmpeg 9.1 shared libs + C++ JNI player |
| Metadata / database | Rust `metadata_god`, `jaudiotagger`, Isar | TagLib 2.3.2, Room/SQLite |
| Arm64 offline APK | 35,102,273 B (33.48 MiB), 1,591 entries | 11,518,503 B (10.98 MiB) final; 24,156,199 B (23.04 MiB) baseline |
| Native libs in APK | 47,237,208 B raw → 18,274,951 B compressed; `libapp.so` 24.4 MB, `libflutter.so` 11.3 MB, `libmpv_audio_kit.so` 8.0 MB, `libmetadata_god.so` 2.2 MB, `libisar.so` 1.1 MB | 11,406,848 B raw → 6,627,665 B compressed; `libavcodec.so` 6.5 MB, `libsistrum_analysis.so` 2.3 MB, `libavformat.so` 1.0 MB, `libsistrum_tags.so` 0.7 MB |
| Assets | 18,731,266 B raw → 8,822,181 B compressed (many full fonts incl. four ~2 MB Google Sans weights, Lucide variable fonts, images) | 506,413 B raw → 185,977 B compressed |
| `classes.dex` | 6,581,376 B (not compressed in its APK) | 5,663,816 B → 2,985,228 B compressed |
| Release shrinking | R8 minify + resource shrink; `jniLibs.useLegacyPackaging = true`; split-per-ABI (`arm64-v8a`, `armeabi-v7a`, `x86_64` + universal); `minSdk 29`, JDK 17, NDK 28.2, AGP 9.3.1/Kotlin 2.4.20 | R8 minify + resource shrink; `jniLibs` and `dex` legacy packaging after T009; arm64-v8a only; `minSdk 31`, JDK 21, NDK 30.0.16248370, AGP 9.5.3/Kotlin 2.5.0 |

**Feature differences observed:** Looper has 15 lyrics-provider clients, 7 lyric-format parsers including word-synced/richsync/TTML/KRC, a word-by-word karaoke renderer (`WordSyncedLyricText`, 557 lines; `AdvancedLyricRenderer`, 841 lines; 12 lyric styles), online animated/motion artwork (Apple Music/Tidal/YouTube video sources through `video_player`; `AnimatedArtworkService` + `AnimatedArtworkWidget`), 13 player styles, 18-band EQ, 12 widget layouts and desktop builds. Sistrum has its own line-synced lyrics + Lua plugins and no animated-artwork feature (already recorded in T006).

**Conclusion:** do not switch to Looper's stack or copy its code. Its arm64 APK is larger than even Sistrum's baseline (by ~11.0 MB) and ~23.6 MB larger than the final T009 APK, because Flutter's AOT snapshot/engine + libmpv + Rust metadata + Isar + large font assets outweigh the smaller native core. Adopting Looper would be a ground-up rewrite of UI, playback, database, plugins and tests, add online/video dependencies, and is outside M002's size scope; word-synced lyrics and motion artwork are new features, not size optimizations. Its build script confirms two practices Sistrum already had (R8/resource shrinking, single-ABI split) and one we measured and applied: compressed `jniLibs` (`useLegacyPackaging = true`). No Looper dependency or attribution is added.

## Options measured but NOT applied (user decision)

1. **Audio-only FFmpeg allow-list:** I built a temporary copy of the playback FFmpeg with only the audio decoders/demuxers/parsers for Sistrum's documented formats (the analysis allow-list: mp3/aac/alac/flac/pcm/vorbis/opus/ape/wavpack/dsd; containers mp3/aac/mov/flac/wav/aiff/ogg/ape/wv/dsf/dff; parsers mpegaudio/aac/flac/vorbis/opus). The four libs fall from 8,070,608 B raw to 1,456,992 B raw; deflate-compressed size falls from 4,830,248 B to 810,961 B, a projected APK saving of **~4,019,287 B (~3.83 MiB, final APK ~7.50 MB)**. This drops codecs and containers currently enabled by the complete playback registry (e.g. video codecs, WMA/AC3/DTS and other audio codecs), so it is **not applied**. It needs your approval if a smaller audio-only build is wanted.
2. **Reverting legacy packaging for smaller installed footprint:** keeping native libs and dex uncompressed costs +7,536,336 B APK (19,054,839 B, as measured at row 8) but avoids extraction copies on install (no extra ~11.4 MB native + ~5.7 MB dex in app storage). Current choice favors APK download size (user's stated goal); both lines are isolated in `build.gradle.kts`.
3. **Reverting TagLib unused-format trimming:** adds 278,528 B if you want TagLib's unreachable WMA/Matroska/MOD/Shorten/TrueAudio parsers compiled back in; no Sistrum-supported format is affected either way.

No option that drops a currently supported codec, format, plugin, locale or device was applied. `minSdk` remains 31 and arm64-v8a is unchanged.

## Verification actually run

- **Both host suites, fresh runs on the tree (the F1 fix changes only Android link options; the host build branch is untouched):**
  - `:sharedLogic:testAndroidHostTest --rerun-tasks`: **171 tests**, 0 failures, 0 errors, 0 skipped (fresh JUnit XML 04:08).
  - Host JNI rebuilt from the changed CMake (`rm -f mobile/build/host-jni/*.so; cmake -S ... -B ...; cmake --build ... --parallel 4`), then `:androidApp:testDevDebugUnitTest --rerun -PlyricsHostLibrary=... -PhostJniDir=...`: **1,205 tests**, 0 failures, 0 errors, 0 skipped (fresh JUnit XML 04:07). Counts are unchanged from T008; no test was deleted or weakened. This includes `TagLibParityTest`, `NativeTagLibPinTest`, `NativeAnalysisParityTest`, `LyricsPluginsParityTest`, playback/analysis/codec fixtures.
- **Release build:** `:androidApp:assembleProdRelease -x lintVitalAnalyzeProdRelease` succeeded after each kept change and again on the F1 fix; final APK 11,518,503 B, SHA-256 above.
- **C++ exception headers after F1:** `llvm-readelf -l` on the 10 libraries extracted from the rebuilt final APK shows `GNU_EH_FRAME` present in `libsistrum_tags.so`, `libsistrum_lyrics.so` and `libsistrum_player.so`, and absent as intended in C-only `libsistrum_analysis.so`, `libavcodec.so`, `libavformat.so`, `libavutil.so` and `libswresample.so`. Dynamic exports of the three C++ libraries are identical to the pre-fix APK (`tags` 3, `lyrics` 2, `player` 30; all JNI entry points; 0 removed, 0 added).
- **Codec/format preservation:**
  - Playback FFmpeg 9.1 config enables 482 decoders, 359 demuxers, 68 parsers; `--enable-decoders --enable-demuxers --enable-parsers` is unchanged in the script. Exported dynamic symbol sets of all four `libav*.so` libraries are identical to baseline (0 removed, 0 added).
  - Analysis FFmpeg config retains the expected decoders (MP3, AAC, ALAC, FLAC, PCM, Vorbis, Opus, APE, WavPack, DSD), demuxers and filters (`ebur128`, `aspectralstats`, `astats`); build script asserts filter symbols and links all static libs.
  - Version strings inside final APK: `9.1.4`/`9.1.6` in FFmpeg libs; `Lua 5.5` in `libsistrum_lyrics.so`.
  - TagLib fixtures cover all 12 scanner extensions (`.aif`, `.aiff`, `.ape`, `.dff`, `.dsf`, `.flac`, `.m4a`, `.mp3`, `.ogg`, `.opus`, `.wav`, `.wv`); all pass.
- **Features/attribution/locales:**
  - `assets/` 27 entries byte-identical to baseline, including all 6 bundled plugin files (`lrclib`, `lrc-red`, `wikimedia`); `lib/` entries (10), `META-INF/` (80), `kotlin/` (8), `org/` (1) sets unchanged.
  - `aapt2 dump configurations` identical baseline vs final; no app locale strings changed; all 12 `values-*` locale dirs plus default remain.
  - Permissions identical baseline vs final; manifest `package=com.amwolfstein.sistrum`, version `1.0.0`/10000, `minSdk 31`, `targetSdk 37`; only packaging attribute change is `extractNativeLibs=true` from legacy `jniLibs` packaging.
- **16 KB page support:** all 10 `.so` files extracted from the final APK have every `LOAD` segment aligned to `0x4000`; the `GNU_RELRO` layout is unchanged from the baseline; `zipalign -c -P 16 4` prints PASS.
- **Workflow check:** `python workflow/cli.py check` exited 0 on the staged tree after the F1 fix and re-stage (7 s with warm Gradle cache; JUnit XML reports 171 shared and 1,205 app tests, 0 failures/errors/skips; Gradle reported test tasks up-to-date after the fresh forced runs above).
- **Not run / not verified:** device/emulator tests (install, playback, widget, icon rendering, 16 KB device boot, compressed-dex execution), signed release build (no keystore secrets; APK is unsigned), full lint (`-x lintVitalAnalyzeProdRelease` approved by the user; full lint runs at T010), remote GitHub Actions runs. WebP icons were checked by dimensions/alpha/PSNR and decoded successfully, but not visually inspected on a phone. Audio-only FFmpeg option was measured by library build/deflate size, not packaged into an APK. `jniLibs`/dex legacy packaging was verified statically (ELF headers, 16 KB LOAD alignment, zipalign), not by installing on a device.

## Files changed (staged, uncommitted)

- `mobile/androidApp/build.gradle.kts` — compressed `jniLibs` and `dex` packaging.
- `mobile/androidApp/src/main/cpp/CMakeLists.txt` — analysis `-Oz`/sections/hidden/no-unwind; JNI link flags (`--exclude-libs,ALL`; `--no-eh-frame-hdr` only on analysis and playback FFmpeg, removed from the C++ `tags`/`lyrics`/`player` libs per F1); player hidden visibility.
- `mobile/NativeTagLib/CMakeLists.txt` — TagLib size flags and unused-format options.
- `mobile/NativeAnalysis/build-android.sh` — FFTW/aubio/analysis FFmpeg `-Oz`, sections, no-unwind flags.
- `scripts/build-ffmpeg-android.sh` — playback FFmpeg `--enable-lto`, no-unwind, `--no-eh-frame-hdr`.
- `mobile/androidApp/src/main/res/drawable-nodpi/` — 4 PNGs replaced by 4 WebP files (`ic_launcher_background`, `ic_launcher_foreground`, `ic_launcher_monochrome`, `sistrum_about_app_icon`).
- This report (untracked under `workflow/`, excluded from the staged tree per workflow rules).

No edits to workflow infrastructure, `PLAN.md`, `checks.json`, design docs, database schema, licenses/notices or attribution.
