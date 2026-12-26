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
`lib/ffaudio.c`, `ffaudio.h`, `filtergraph.c`, `decoder.c`, `ffaudio_decoder.h`, `gain_cache.c`, `globals.h`, `input.c`, `mixer.c`, `output.c`, `output.h`, `threads_posix.c`,
`track.c` and `track.h`, which match after reversing the patches from the last to the first.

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
   leaves FFmpeg's log level, log callback and network setup alone. On Android the render lock, the one
   mutex the audio callback takes, has priority inheritance where the system offers it (API 28, looked up
   at run time). The other mutexes do not.
4. `0004-descriptor-source.patch`: a source `fdsource:N` reads an open file descriptor through its own
   duplicate with its own position. The caller may close its descriptor once the call returned, and the
   path is never reopened (Storage Access Framework and proxy descriptors). A read error ends the track
   as an error.
5. `0005-track-end-and-shortfall.patch`: `au_set_track_end()` sets where a track ends, with gapless
   and crossfade following that point; `au_get_shortfall()` counts output frames missing at the start,
   after a seek or change, and while buffering a network source.
6. `0006-track-speed-and-descriptor-gain.patch`: `au_set_track_speed()` sets one track's tempo on top of
   the speed of all tracks; a `fdsource:` name, which is reused for other files, is never a gain cache key;
   `au_decode_options_set_cancel()` ends a decoder open that waits for its source. `au_seek_track()`
   places a queued track's entry point, kept across an output re-open, and `au_set_track_gain()` sets one
   track's level. `au_finish_fade()` ends a running crossfade at once: the incoming track plays on alone.
   `au_set_voice_dsp()` gives the caller each voice's samples before its level, the fades and the volume, and
   a track level up to 4 hands the part above 1 to it. `au_set_pitch()` sets a pitch factor on top of the
   speed, and `au_set_skip_silence()` leaves out quiet passages. A mono source is copied to both channels of a
   stereo output without the 3 dB loss of swr's spread. While the pitch is shifted the reported position may
   trail further behind the input, because three tempo stages hold more audio.
7. `0007-broken-samples-are-silence.patch`: a decoded float sample that is no number, infinite or above
   +200 dB becomes silence before any filter sees it. Tempo and live filters keep such a value and would
   spoil the rest of the song. The app's own voice processing (`bridge/mornye_dsp.h`) does the same check
   for whatever a filter makes.
8. `0008-source-channel-layout.patch`: with `au_set_source_layout()` the application output follows the
   current track's channel layout, up to the count the route takes, instead of mixing everything to the
   layout it was opened with. The mix holds while the application opens the new output. A track of another
   layout (the outgoing one of a crossfade) is remixed with swresample's matrix.

`bridge/mornye_net.c` is linked into `libffaudio.so` with `-Wl,--wrap` on `av_read_frame` and on
`avformat_open_input`, `_find_stream_info`, `_seek_file` and `_close_input`. The vendored sources are not
changed for it. For network sources:

- A source that makes no progress for 15 s is given up, however FFmpeg's nested retries and FFaudio's
  own stand (FFaudio's interrupt callback is kept). A plain file heals after an outage of up to about
  10 s. An HLS segment is asked for again after 0, 1 and 3 s from where it broke off, a key or a
  playlist whose address does not say so after 0 and 1 s, also from a server that sends no
  `Accept-Ranges`; one that ignores `Range` cannot be resumed, and that is an error. A segment that
  falls silent for 10 s half way is asked for again from there. A seek gets a new 15 s. A
  live HLS playlist has 35 s once it is open; opening it has 15 s. Name lookup cannot be interrupted.
- A live station of the app's stream relay (`http://127.0.0.1:…/<32 hex>/live.*`) is not reconnected or
  retried here: the relay retries the station itself, and its end or error response goes to the handler.
- A response without a length (chunked, or closed at its end) is over when it ends: FFmpeg's reconnects
  are turned off for it, or it would start again from the beginning for ever. A station opened directly
  keeps them, known by an `icy-` response header; without any such header it ends instead. FFmpeg cannot
  tell a cut response without a length from a whole one, so it ends as finished; a reset or a timeout is
  still an error.
- FFaudio ends a stream whose connection is gone for good as finished, and so an HLS stream with missing
  segments. The wrappers record a failed read, and a source that did not open, and the engine reports such
  a track as an error. A later read or playlist open clears the record; a segment's is cleared when it
  opens on a later try, or by a seek. In a master playlist only the segments of the variant that plays
  count. A segment or key that stays cut off part way, or a key of the wrong length, is recorded as
  well. A segment is told from a key or a playlist by where FFmpeg n9.1's HLS reader opens it, so this is
  to be checked again with a new FFmpeg. A segment from a server that sends neither a length nor byte
  ranges cannot be told whole from cut when the engine gets it directly; through the app's relay a
  chunked one can. Nor can one whose server answers `Content-Range: bytes a-b/*` (total size unknown):
  one drop in a clear or fMP4 segment can then lose audio, and the track ends as finished.
- FFmpeg's extension check for HLS segments (`extension_picky`) is turned off only for a source whose
  address begins with `http://` or `https://`, never for a local file. What a playlist can open does not
  change with it: FFaudio's `protocol_whitelist` (`http,https,tls,tcp,crypto,httpproxy` for a network
  source) is inherited by every nested open, n9.1's HLS reader accepts only `file`, `http(s)` and `data`
  addresses (the first two are then refused by the list), and its HTTP reader follows redirects to
  web addresses only. FFmpegKit analysis does not pass through these wrappers.
- A source that stalls or breaks while FFmpeg is still working out its format is reported as a file or
  network error (-9), not as an unsupported format (-11). A response without a length that is cut there
  cannot be told from a whole one and can still be -11; the handler never takes a station for an
  unsupported format.
- A read that keeps failing without an I/O error (also in a local file) is recorded, so that it is not
  taken for a file shorter than it declares.
- HLS runs without connection reuse (`http_persistent=0`): FFmpeg n9.1 aborts the process
  (`Assertion v->input failed at libavformat/hls.c`) when a reused connection loses the last segments.
- FFmpeg n9.1 limits of HLS, not worked around here: the length of a master playlist is unknown when
  its first variant playlist is dead; such a source fails to open when one variant has lost all its
  segments.
- The app sends an HLS playlist through its relay as a playlist, whose addresses it rewrites. It is
  known by `.m3u8` in the address or, with this engine, by the response being one. The relay keeps what
  the playlists it serves still name, up to 65536 addresses (and twice that over all the playlists'
  lists, which may share addresses), and answers an error above that.

## Build

NDK 30.0.16248370, CMake 4.1.2, arm64-v8a, minSdk 24.

- `libffaudio.so`: C99 (GNU), `-fvisibility=hidden -fno-math-errno -DFFAUDIO_BUILDING -DFFAUDIO_SHARED_FFMPEG`; exports the
  FFaudio API and `mornye_net_take_lost` only, and links the AAR's libav libraries dynamically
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
