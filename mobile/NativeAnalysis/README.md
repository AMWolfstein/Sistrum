# NativeAnalysis (Android/host)

On-device library analysis (M001 T010). The C sources under
`Sources/NativeAnalysis/` are byte-identical copies of the desktop package
`Packages/NativeAnalysis/Sources/NativeAnalysis/` at the pinned commit
`e03ae81` (the parity test `NativeAnalysisSourceParityTest` compares them with
`git show e03ae81:<path>`):

| File | SHA-256 |
| --- | --- |
| `bridge.c` | `dc03181486570f56f30fc438277ef8f53461268c742350f880d7edc6fc5d8aff` |
| `ffmpeg_analyzer.h` | `7defa0d0d801a4562f64c13a3b7bf83a02f893bc91fe6be1825893c8b3d8b17b` |
| `ffmpeg_shared_mu.c` | `a29adc55b671d05dd0624abac96f72f60ca11938cb1bfaa86ae485d48baa7f3b` |
| `ffmpeg_shared_mu.h` | `e14d669ec06079580e7b8de85a63e2f029aa7512bb03b610af51cb6948ceac40` |
| `include/NativeAnalysis.h` | `6c46e729048edc423ddf6930ec264457cee4f73fd70f3428c17b14cfa94d0877` |

The only new native code is the JNI wrapper
`mobile/androidApp/src/main/cpp/analysis_jni.c`. It calls
`airmedy_analysis_create_flag`, `airmedy_analysis_cancel`,
`airmedy_analysis_free_flag` and `airmedy_analyze` and copies the twelve
result values; it adds no analysis logic.

## Dependencies and provenance

`build-android.sh` downloads, verifies and builds the pinned desktop versions
(desktop `scripts/build-fftw3-darwin.sh`, `build-aubio-darwin.sh`,
`build-ffmpeg-darwin.sh` at `e03ae81`). Archives are checked against SHA-256
before use; no upstream C source is changed.

| Library | Version | Source | SHA-256 | Licence |
| --- | --- | --- | --- | --- |
| FFTW | 3.3.11 (single precision) | https://www.fftw.org/fftw-3.3.11.tar.gz | `5630c24cdeb33b131612f7eb4b1a9934234754f9f388ff8617458d0be6f239a1` | GPL-2.0-or-later |
| aubio | 0.4.9 (PyPI sdist, waf) | https://files.pythonhosted.org/packages/cd/80/302d89240603e5347c7f8026c8b02c59f8dfaec66c91a743d82de7c86006/aubio-0.4.9.tar.gz | `df1244f6c4cf5bea382c8c2d35aa43bc31f4cf631fe325ae3992c219546a4202` | GPL-3.0-or-later |
| FFmpeg | 9.0.2 (analysis build) | https://ffmpeg.org/releases/ffmpeg-9.0.2.tar.gz | `84960df915059e8754fef2cd7c9afeb614062b1b5458ec471eecee619ee04e98` | LGPL-2.1-or-later (no GPL or nonfree parts enabled) |

Build adaptations, all outside the upstream sources:

- aubio's waf gets the same two Python 3.11+ compatibility fixes that the
  desktop script applies.
- The JNI library compiles the desktop sources with
  `-ftrivial-auto-var-init=zero`, the same adaptation the T001 host harness
  uses: `ffmpeg_analyzer.h` leaves `AVChannelLayout` locals uninitialized
  before `av_channel_layout_copy()`.
- The analysis FFmpeg is a separate static build with the desktop filter,
  decoder, demuxer, parser and protocol lists, linked only into
  `libairmedy_analysis.so`. The player keeps its own shared LGPL FFmpeg from
  `scripts/build-ffmpeg-android.sh`, which has filters disabled and lives
  outside `mobile/` (see `mobile/parity/followups.md`).

Android outputs go to `mobile/build/analysis-android/<abi>/` (ignored by Git)
with `provenance.txt` recording the commit, versions, hashes, ABI, API level
and compiler. NDK 30.0.16248370, API 31, `arm64-v8a`. CMake runs the script
when the outputs are missing. The host gate links the same sources against
the T001 host builds in `mobile/build/parity/deps/` (`mobile/tools/parity/build.sh`).

## Licence texts

The upstream licence texts are kept in `licenses/`:

- `aubio-COPYING` (GPL-3.0)
- `fftw-COPYING`, `fftw-COPYRIGHT` (GPL-2.0-or-later)
- `ffmpeg-LICENSE.md`, `ffmpeg-COPYING.LGPLv2.1`, `ffmpeg-COPYING.GPLv2`,
  `ffmpeg-COPYING.GPLv3`

The app is GPL-3.0. The repository `NOTICES` file lists these three libraries.
The APK also carries `NOTICE` and every file above under `assets/`, because the
libraries are statically linked; `androidApp/build.gradle.kts` adds this
directory to the main assets.
