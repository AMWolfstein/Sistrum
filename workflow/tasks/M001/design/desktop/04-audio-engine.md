# Audio engine and DSP (`D-AUD`)

Sources: `Airmedy/Infrastructure/Audio/**` (AudioEngineGraph 507, AudioDeck 503,
SFBAudioOutput, PCMRingBuffer, CrossfadeRamp, StereoWidener, DeckTimeline,
OutputSpectrum, MacMediaControls, MacSleepInhibitor, MacTrackNotifier);
`Airmedy/Application/Playback/PlaybackPorts.swift`.
Tests: `AudioEngineTests`, `PlaybackCrossfadeTests`, `OutputSpectrumTests`,
`NativeAudioStartupTests`, `VolumeIconTests`.

The macOS engine is SFBAudioEngine 0.14.0 (macOS-only). The table records the observable
DSP/graph contract that Android must reproduce with its own decoder/effect chain.

## Graph topology

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-AUD-01 | Two decks feed a bus mixer so two tracks can overlap for crossfades. Everything after the mixer is shared: EQ → stereo width → output. | `AudioEngineGraph.swift` | MUST. Android needs two player instances (or two ExoPlayer/Media3 players) mixed into one effects chain. |
| D-AUD-02 | Deck load is asynchronous; a deck reports loaded/failed and is not reused until released. | `AudioDeck.swift` | MUST. |
| D-AUD-03 | Audio is pulled in fixed chunks of **4096 frames**; the PCM ring holds **131072 frames** per deck. | `AudioDeck` (chunk 4096, ring 131072) | MUST if a ring-buffer design is used; otherwise keep latency/underrun behavior equivalent. |
| D-AUD-04 | The ring buffer is lock-free single-producer/single-consumer; `write` returns frames written, `read` returns frames read, `freeFrames`/`readIndex` are observable for tests. A short read does not spin. | `PCMRingBuffer.swift`; `AudioEngineTests` | MUST if ported; otherwise document the Android buffering model. |
| D-AUD-05 | Ring overrun drops the oldest unread frames? No — writes are bounded by free space; `written` is the accepted count and never exceeds capacity. | `PCMRingBuffer.swift`; `AudioEngineTests` (`written 6/read 6`, `written 4`, `freeFrames 0`, `readIndex 4`) | MUST. Do not block the decode thread. |
| D-AUD-06 | The output device format is negotiated at startup; unsupported formats fail startup with a reported error rather than silently resampling twice. | `SFBAudioOutput.swift`; `NativeAudioStartupTests` | SHOULD. Android: use the device-preferred sample rate, resample once. |
| D-AUD-07 | Deck position is computed from a timeline (frames rendered + seek base), not from wall-clock timers. `DeckTimeline` vectors: `position(15)=1.5`, `position(35)=0.5` after a loop, `position(60)=2.0`, `position(110)=5.0`. | `DeckTimeline.swift`; `AudioEngineTests` | MUST. Wall-clock position drifts and breaks lyric sync. |
| D-AUD-08 | `takeEnded(at:)` returns the deck indices that finished at that timeline instant, once. Vectors: at 29 → `[]`, at 35 → `[1]`, at 40 → `[]`, at 50 → `[2]`. | `AudioEngineTests` | MUST. End-of-track must fire exactly once. |

## Crossfade

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-AUD-09 | Crossfade uses an equal-power curve evaluated per frame on the render thread (`cos/sin` quarter-wave), not a linear fade. | `CrossfadeRamp.swift` | MUST. Linear fades dip in perceived loudness. |
| D-AUD-10 | A fade shorter than the buffer chunk still completes within one render callback; no fade state survives the callback. | `CrossfadeRamp`, `AudioEngineGraph` | SHOULD. |
| D-AUD-11 | When crossfade is off, the active deck continues gaplessly into the next track without an overlap. | `AudioEngineGraph` (`crossfadeDuration <= 0` path) | MUST. Gapless and crossfade are distinct modes. |
| D-AUD-12 | Crossfade duration 0 disables the feature; positive durations are applied as given (the service clamps them, see `D-PLAY-17`). | `SFBAudioOutput.setCrossfade`, `AudioEngineGraph.setCrossfade` | MUST. |
| D-AUD-13 | Playback rate changes pitch-preserving time-stretch only if the engine supports it; otherwise rate is rejected. | `PlaybackPorts`, `SFBAudioOutput` | SHOULD. Android: Media3 `PlaybackParameters`. |

## EQ and stereo width

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-AUD-14 | EQ is 10 peaking bands at 32/64/125/250/500/1k/2k/4k/8k/16k Hz, bandwidth 1 octave, gain −12…+12 dB. Band index maps directly to that array. | `SFBAudioOutput` (`setEQBand`, `EQPreset.frequencies`) | MUST. Android: use an octave-band EQ or biquad cascade with the same center frequencies. |
| D-AUD-15 | EQ is applied after the deck mix and before stereo width/output, so both crossfading tracks share one EQ. | `AudioEngineGraph` | MUST. |
| D-AUD-16 | Setting a band to 0 dB is a bypass for that band (no phase shift expected). | `AudioEngineGraph` | SHOULD. |
| D-AUD-17 | Stereo width is applied post-EQ by a mid/side widener; width 1.0 is neutral, 0 is mono, >1 widens. The engine reports support via `supportsStereoWidth()`. | `StereoWidener.swift`, `PlaybackPorts` | SHOULD. Preserve neutral/mono endpoints. |

## Metering

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-AUD-18 | Output spectrum is computed from the post-mix signal with a windowed FFT and published as magnitude bins for the visualizer; it is not derived from the file. | `OutputSpectrum.swift`; `OutputSpectrumTests` | SHOULD. Android can use Visualizer or its own FFT; bins must be comparable for UI parity. |
| D-AUD-19 | The spectrum buffer is published atomically; a reader never blocks the render thread. | `OutputSpectrum` | MUST. |
| D-AUD-20 | When playback is paused/stopped the spectrum decays/zeroes rather than freezing on the last frame. | `OutputSpectrum` | SHOULD. |

## Device and session behavior

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-AUD-21 | Audio session interruption (device change, route change, sleep) pauses or resumes consistently with the transport state. | `SFBAudioOutput` | MUST (Android audio focus). |
| D-AUD-22 | The engine is created once at bootstrap and reused; a failed startup yields a reported error and no partially initialized graph. | `AppBootstrap`, `NativeAudioStartupTests` | MUST. |
| D-AUD-23 | Native startup test asserts the graph can be constructed in the host test environment; it does not assert audible output. | `NativeAudioStartupTests` | Informational. Android needs an instrumented playback test instead. |
