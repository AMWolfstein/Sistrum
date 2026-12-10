# Analysis and mood (`D-ANL`)

Sources: `Airmedy/Domain/Analysis/*`, `Airmedy/Application/Analysis/*`,
`Airmedy/Infrastructure/Analysis/*`, `Airmedy/Infrastructure/SQLite/SQLiteAnalysis.swift`,
`Packages/NativeAnalysis/*`, `scripts/` (FFmpeg 9.0.2, aubio 0.4.9).
Tests: `AnalysisTests`, `MoodRadioTests`, `HomeAnalyticsTests`.

## Feature extraction

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-ANL-01 | Analysis feature names are exactly `rms, spectral_centroid, spectral_flux, tempo, crest, onset_variance, loudness_range`. `version = 2`. | `Domain/Analysis/AnalysisMood.swift` | MUST. Names are persisted keys. |
| D-ANL-02 | Extraction is split into components (FFmpeg-based and aubio-based); a track can be analyzed for only the requested component, and a missing file is reported, not retried forever. | `AnalysisTests.testNativeAnalyzerRunsOnlyRequestedComponentAndReportsMissingFile` | MUST. |
| D-ANL-03 | The native FFmpeg analyzer has a **180 s** timeout and cancellation maps to exit code **−5**. | `Infrastructure/Analysis/FFmpegAudioAnalyzer.swift` | MUST for the desktop harness; Android may implement natively but must match cancel semantics. |
| D-ANL-04 | Supported input formats for analysis are the library audio extensions decoded by FFmpeg; unsupported/corrupt files produce a component failure. | `AnalysisTests.testNativeAnalyzerReadsSupportedFormats` | MUST. |
| D-ANL-05 | Feature rows record the file's analysis generation and the global percentile generation. A changed file is re-analyzed; unchanged rows are reused. | `SQLiteAnalysis.swift`; `AnalysisTests.testComponentPersistenceFailureRetryAndChangedFile` | MUST. |
| D-ANL-06 | Disabling analysis cancels in-flight work and leaves the current track `pending` (not failed, not half-written). | `AnalysisTests.testDisablingCancelsInflightAndLeavesTrackPending` | MUST. |
| D-ANL-07 | A failed component is retried on the next run; a partial row is never published as complete. | `AnalysisTests.testComponentPersistenceFailureRetryAndChangedFile` | MUST. |
| D-ANL-08 | Analysis runs with a bounded worker count configured in settings; changing workers reschedules without losing completed rows. | `AnalysisService`, `SQLiteAnalysis.analysisSettings` | SHOULD. |
| D-ANL-09 | Analysis progress is persisted (`pending`, per-component done/failed counters, `libraryDone`) so a crash resumes instead of restarting the library. | `AnalysisTests` (`generation`, `failed`, `libraryDone` counters) | MUST. |

## Percentiles and mood

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-ANL-10 | Percentiles are computed per feature over all finite feature values, using linear interpolation at `rank = p * (n - 1)`; stored as P1, P5, P50, P95, P99. Empty feature sets yield no percentile entry. | `AnalysisMood.percentiles` | MUST. |
| D-ANL-11 | Normalization maps a value to `1 / (1 + exp(-2.5 * (clamp(v,P1,P99) - P50) / spread))` with `spread = (P95 - P5) / 2`. Missing percentile → 0.5; zero spread → 0.5. | `AnalysisMood.normalize` | MUST. Test asserts `normalize(7, nil) == 0.5` and `p50("rms") == -22.5` for `[-40, -5]`. |
| D-ANL-12 | Energy = `0.32*n(rms) + 0.23*n(spectral_centroid) + 0.17*n(spectral_flux) + 0.18*n(min(tempo,180)) + 0.10*(1 - n(crest))`. | `AnalysisMood.derive` | MUST. Weights are exact. |
| D-ANL-13 | Tempo score: 0 for tempo ≤ 60 or ≥ 180; `(tempo-60)/55` up to 115; `(180-tempo)/65` above 115. | `AnalysisMood.derive` | MUST. |
| D-ANL-14 | Danceability = `0.45*tempoScore + 0.30*(1 - n(onset_variance)) + 0.15*(1 - n(crest)) + 0.10*(1 - n(loudness_range))`. | `AnalysisMood.derive` | MUST. |
| D-ANL-15 | Mood "brightness"/third value is `n(spectral_centroid)`; the derive function returns `(energy, danceability, brightness)` in that order. | `AnalysisMood.derive` | MUST. |
| D-ANL-16 | Mood computation is deterministic for the same stored percentiles; no random jitter in derive. | `AnalysisMood`; `AnalysisTests.testMoodPercentilesAndFormulas` | MUST. |
| D-ANL-17 | Changing any feature/formula bumps the analysis version so stale mood values are recomputed; version 2 is the current contract. | `AnalysisMood.version`, `SQLiteAnalysis` | MUST. |

## Mood radio

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-ANL-18 | Mood radio targets an energy/danceability region and samples within tolerance; tracks lacking the required features are excluded. | `Domain/Playback/MoodRadio.swift`; `MoodRadioTests` | MUST. |
| D-ANL-19 | Mood playlist generation converts the target into constrained smart-playlist rules (feature ranges), not opaque scores. | `MoodRadioTests`, `PlaylistTests.testMoodPlaylistSelectionProducesOnlyConstrainedRules` | MUST. |
| D-ANL-20 | Mood density grid buckets both axes (energy × danceability) and handles tracks with missing features explicitly (excluded bucket). | `PlaylistTests.testMoodDensityGridBucketsBothAxesAndHandlesMissingFeatures` | SHOULD for UI. |
| D-ANL-21 | Analysis data is never blocked on network or sync; it is local-only. | `AnalysisService` | MUST. Offline-first. |

## Native harness note

`Packages/NativeAnalysis` is a C bridge (`bridge.c`, `ffmpeg_analyzer.h`, 514 lines,
`ffmpeg_shared_mu.c`) over FFmpeg/aubio. It can be rebuilt on Linux with the pinned
FFmpeg 9.0.2 and aubio 0.4.9 sources in `scripts/`, which makes the numeric feature output
provable on this host (see `D-LNX`). The macOS build's exact linked versions are recorded
in `D-DEP`.
