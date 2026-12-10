# Native packages and third-party code (`D-NTV`)

Sources: `Packages/NativeLua`, `Packages/NativeTagLib`, `Packages/NativeSFB`,
`Packages/NativeAnalysis`, `scripts/`. Read in full.

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-NTV-01 | **Lua 5.4.7** is vendored and statically linked; source archive SHA-256 is `9fbf5e28ef86c69858f6d3d34eccc32e911c1a28b4120ff3e84aaa70cfbf1e30`. | `scripts/fetch-lua.sh`; `Packages/NativeLua/README.md` | MUST if plugin compatibility is kept. |
| D-NTV-02 | NativeLua is a C shim (~716 lines) exposing a restricted `lua_State` per plugin, the host function table, JSON decode with depth 16/nesting 512/8 headers, a 1000-instruction hook, and removal of `dofile/load/loadfile/require/collectgarbage/string.dump`. | `Packages/NativeLua/Sources/NativeLua/NativeLua.c` | MUST. Android port must reproduce the sandbox, not just run Lua. |
| D-NTV-03 | Lua memory limit is 64 MiB and stack limit 8 MiB per call; exceeding either aborts the call as a plugin failure. | `LuaPluginRuntime`, `NativeLua.c` | MUST. |
| D-NTV-04 | **TagLib 2.3.2** is fetched and compiled by SwiftPM; `NativeTagLib/Properties.cpp` adds bit depth, codec detection and `airmedy_set_picture` for artwork replacement. | `scripts/fetch-taglib.sh`; `Packages/NativeTagLib/Sources/NativeTagLib/Properties.cpp` | MUST if the same tag semantics are required. Android `MediaMetadataRetriever`/`jaudiotagger` differ; verify field-by-field. |
| D-NTV-05 | TagLib writes preserve unknown frames/atoms where the format allows and rewrite only edited fields; the writer's round-trip verification is part of the contract (`D-LIB-22/23`). | `TagLibMetadataWriter` | MUST. |
| D-NTV-06 | **SFBAudioEngine 0.14.0** is vendored as an `.xcframework` for macOS (arm64 + x86_64) with FLAC, mpg123, ogg, opus, vorbis, wavpack; it is macOS-only and cannot be used on Android. | `Packages/NativeSFB/README.md`, `scripts/setup-sfb.sh` | BLOCKED on Android; replace with Media3/ExoPlayer + FFmpeg extension. |
| D-NTV-07 | SFBAudioEngine supplies decoding, output, EQ hooks, crossfade buffer access and spectrum; the app's `AudioDeck`/`AudioEngineGraph` are thin wrappers over it. | `Infrastructure/Audio` | Replacement must preserve `D-AUD` contracts, not API names. |
| D-NTV-08 | **FFmpeg 9.0.2** is built statically for Darwin (arm64/x86_64) for analysis; a separate Android build script exists (`build-ffmpeg-android.sh`) but no Android app code is modified by this audit. | `scripts/build-ffmpeg-darwin.sh`, `scripts/build-ffmpeg-android.sh` | MUST for analysis parity. |
| D-NTV-09 | **aubio 0.4.9** is built statically against vendored **FFTW3F** so tempo/onset use FFTW rather than aubio's bundled Ooura FFT. | `scripts/build-aubio-darwin.sh`, `build-fftw3-darwin.sh` | MUST. Different FFT backends can change tempo/onset numbers. |
| D-NTV-10 | NativeAnalysis is a C bridge (`bridge.c`, `ffmpeg_analyzer.h` 514 lines, `ffmpeg_shared_mu.c`) that decodes with FFmpeg and feeds PCM to aubio; shared state is mutex-protected for concurrent component calls. | `Packages/NativeAnalysis` | MUST if the same numeric features are required. |
| D-NTV-11 | The analyzer timeout is 180 s and cancellation exits with code −5; partial output is discarded. | `FFmpegAudioAnalyzer`; `D-ANL-03` | MUST. |
| D-NTV-12 | Native code is built per architecture; the macOS app ships arm64 + x86_64, Android ships `arm64-v8a` only (per `mobile/androidApp`). | `scripts/build-macos.sh`, `mobile/androidApp/build.gradle.kts` | Informational. |
| D-NTV-13 | Third-party licenses are shipped with the app; any Android replacement must be license-compatible (LGPL/GPL boundaries matter for FFmpeg builds). | repository `LICENSES`/packaging; `docs/plugins` | MUST for distribution. |
| D-NTV-14 | The ZIP reader/writer is the system tool on macOS (`/usr/bin/unzip`/`zip` or `Archive`), not a bundled library; the app enforces its own size/entry limits before extraction. | `LyricsPluginArchive`, `PlaylistTests` (`zip.terminationStatus`) | SHOULD. Android can use `ZipInputStream` with the same pre-checks. |
| D-NTV-15 | All pinned dependency downloads are verified by SHA-256 where the script defines one (Lua fixed hash; FFmpeg/aubio/TagLib use release tarballs; scripts fail on mismatch when a hash is present). | `scripts/*` | MUST for reproducible builds. |
