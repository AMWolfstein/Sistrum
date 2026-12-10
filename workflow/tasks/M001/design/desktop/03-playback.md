# Playback queue and transport (`D-PLAY`)

Sources: `Airmedy/Domain/Playback/PlaybackQueue.swift`,
`Airmedy/Application/Playback/PlaybackService.swift` (1,230 lines),
`Airmedy/Application/Playback/PlaybackPorts.swift`, `catalog/player`.
Tests: `PlaybackQueueTests`, `PlaybackPersistenceTests`, `PlaybackCrossfadeTests`,
`PlaybackPolicyTests`, `ListeningTests`.

## Queue semantics

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-PLAY-01 | The queue capacity defaults to 1000 (user choices 100/500/1000/2000/3000); duplicates are removed on replace/restore, keeping the first occurrence. | `PlaybackQueue.replace/restore` | MUST. |
| D-PLAY-02 | `replace(ids, start:)` keeps the source order and sets the current index; out-of-range start falls back to 0 (or -1 when empty). | `PlaybackQueue.replace` | MUST. |
| D-PLAY-03 | Shuffle keeps the current track and the already-played history in place; it randomizes only the remaining tail. `setShuffle(false)` restores the original source order while keeping the same current track. | `PlaybackQueueTests.testShuffleKeepsCurrentAndHistoryAndUnshuffleRestoresSourceOrder` | MUST. This is asserted: order prefix `[a,b]` before shuffle-off, suffix is `{c,d}`. |
| D-PLAY-04 | `playNext(existingID)` moves an already-queued track to immediately after the current item without duplicating it. | `PlaybackQueueTests.testPlayNextMovesExistingTrackWithoutDuplicatingIt` | MUST. Asserted `[a,b,c,d]` + playNext(`a`) → `[b,a,c,d]`. |
| D-PLAY-05 | Batch `playNext` of existing tracks at capacity moves them in selection order and never drops the current item. | `PlaybackQueueTests.testPlayNextBatchMovesExistingTracksInSelectionOrderAtCapacity` | MUST. |
| D-PLAY-06 | `playNext` of a new track when the queue is at `maxSize` evicts from the tail, keeps the incoming track, and keeps the current track. | `PlaybackQueueTests.testAppendAtCapKeepsIncomingTrackAndCurrent` | MUST. |
| D-PLAY-07 | Appending a batch at capacity keeps the first N incoming tracks in selection order and drops the tail. | `PlaybackQueueTests.testAppendingBatchAtCapKeepsFirstNewTracksInSelectionOrder` | MUST. |
| D-PLAY-08 | Removing several tracks while shuffled preserves the shuffled order of what remains; only `.all` wraps. | `PlaybackQueueTests.testRemovingSeveralTracksKeepsShuffledOrderAndWrapsOnlyForRepeatAll` | MUST. |
| D-PLAY-09 | `advance()` at the end with `.off` sets index to `count` (no current) and returns nil; with `.all` wraps to 0. `repeat .one` re-returns the current track without moving. | `PlaybackQueue.advance` | MUST. |
| D-PLAY-10 | Queue changes are persisted as original order + active order + current ID + shuffle flag, so a relaunch restores the exact shuffled state. | `PlaybackService` snapshot; `PlaybackPersistenceTests` | MUST. Storing only "shuffle=true" is not enough. |
| D-PLAY-11 | Restoring validates that the active order contains exactly the original set; otherwise it falls back to source order and disables shuffle. | `PlaybackQueue.restore` | MUST. Guards corrupted state files. |

## Transport and track transitions

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-PLAY-12 | One app-scoped playback service owns state; every surface (main, mini, tray, media keys) calls the same instance and reads the same snapshot. | `AirmedyApp`, `AppBootstrap`, `PlaybackService` | MUST. Android: one process-wide player repository, no per-screen players. |
| D-PLAY-13 | Playback state machine is `stopped → loading → playing ⇄ paused`; errors land in a stable failed state with the track retained. | `PlaybackService` (`state.state`) | MUST. |
| D-PLAY-14 | Load uses a preload deck: the next track is prepared before it is needed. A rejected preloaded hand-off falls back to loading the next track normally. | `PlaybackCrossfadeTests.testRejectedPreloadedHandOffFallsBackToLoadingNextTrack` | MUST. |
| D-PLAY-15 | Gapless advance only notifies for a *different* track when gapless is enabled; same-track loop does not emit a false track change. | `PlaybackCrossfadeTests.testGaplessAdvanceOnlyNotifiesForADifferentTrackWhenEnabled` | MUST. |
| D-PLAY-16 | A seek issued for a track that has already been replaced is dropped, not applied to the new track. | `PlaybackCrossfadeTests.testSeekForReplacedTrackIsDropped` | MUST. Needs a load generation token. |
| D-PLAY-17 | Crossfade duration is clamped to `min(saved, 12)` seconds and further to half of the outgoing track's duration, so short tracks never overlap beyond their length. | `PlaybackService` (`crossfadeSeconds` clamp; `duration = min(crossfade, current.duration/2)`) | MUST. |
| D-PLAY-18 | Crossfade starts only while playing, when not already fading, when no start is in flight, and when duration > 0. | `PlaybackService` (`startCrossfade` guard) | MUST. |
| D-PLAY-19 | Crossfade completion preloads the following track and finishes without reporting an error; the outgoing track's listening session is finalized at fade start. | `PlaybackCrossfadeTests.testCompletedFadePreloadsFollowingTrackWithoutError`; `PlaybackService` | MUST. |
| D-PLAY-20 | Album playback uses disc order beyond the detail page; an empty album still yields a queue with the requested start track if present. | `PlaybackCrossfadeTests.testAlbumPlaybackUsesDiscOrderBeyondDetailPageAndEmptyAlbumKeepsQueue` | MUST. |
| D-PLAY-21 | Shuffled album playback samples the whole album (up to 1000) rather than the visible page; unshuffle restores the selected tracks in source order. | `PlaybackCrossfadeTests.testShuffleSamplesWholeLibraryAndUnshuffleRestoresSelectedTracksInSourceOrder` | MUST. |
| D-PLAY-22 | "Play artist/genre/composer" loads at most 1000 tracks with the selected track centered so it is not at a page boundary. | `PlaybackService` (`offset = max(0, index - maxSize + 1)`) | MUST. |
| D-PLAY-23 | Library-wide shuffle samples up to 1000 tracks from the whole library. | `PlaybackService.samplePlaybackTracks` | MUST. |
| D-PLAY-24 | End-of-track advances the queue, records the attempt outcome and updates the play count only for a completed attempt. | `PlaybackService`, `ListeningRecorder` | MUST. |
| D-PLAY-25 | A track that fails to load is skipped per policy with a recorded failure outcome; it does not stall the queue forever. | `PlaybackService` error path | MUST. |

## Volume, EQ, normalization, output

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-PLAY-26 | Volume is a normalized value applied by the engine; mute is separate state and does not overwrite the stored volume. | `PlaybackService`, `SFBAudioOutput` | MUST. |
| D-PLAY-27 | EQ is a 10-band profile at `[32,64,125,250,500,1000,2000,4000,8000,16000]` Hz, gains in −12…+12 dB. 31 built-in profiles (flat, classical, club, …, sony_mellow) with fixed gain vectors. | `Domain/Playback/EQPreset.swift`; `PlaybackPolicyTests.testBuiltInEQPresetsHaveTenSupportedBands` | MUST. Copy the exact vectors; profile IDs are persisted. |
| D-PLAY-28 | A custom EQ profile is valid only with exactly 10 finite gains in −12…12; otherwise it is rejected. | `EQPreset.valid` | MUST. |
| D-PLAY-29 | Album gain applies only when playback is a continuous album run (same album, consecutive tracks); it is not applied on shuffle/loose selection. Peak is clamped to avoid clipping. | `PlaybackPolicyTests.testAlbumGainNeedsContinuousAlbumRunAndClampsPeak`; `Domain/Playback/Normalization.swift` | MUST. |
| D-PLAY-30 | Track gain/peak come from ReplayGain tags when present; missing tags mean unity gain and no peak clamp. | `Normalization.swift`, `TagLibMetadataExtractor` | MUST. |
| D-PLAY-31 | Stereo width is a 0…? control applied by the DSP graph; the engine reports whether it supports it before the UI exposes the control. | `PlaybackService`, `SFBAudioOutput` | SHOULD. Preserve the capability check. |
| D-PLAY-32 | Saved playback state includes queue, current track, position, shuffle, repeat, volume, EQ profile, crossfade and playback speed; restore is best-effort and never crashes on missing tracks. | `PlaybackService` snapshot; `PlaybackPersistenceTests` | MUST. |
| D-PLAY-33 | A saved queue whose tracks were deleted is pruned on restore; the current track falls back to the nearest valid item or stops. | `PlaybackPersistenceTests` | MUST. |

## Sleep inhibition and system integration

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-PLAY-34 | Sleep is inhibited while playing and released on pause/stop/exit. | `Infrastructure/Audio/MacSleepInhibitor.swift` | SHOULD (Android: keep-awake audio focus/wake lock). |
| D-PLAY-35 | Media keys/Now Playing report title, artist, album, artwork and position; remote commands map to the same service calls. | `Infrastructure/Audio/MacMediaControls.swift`, `MacTrackNotifier.swift` | SHOULD (Android: MediaSession). |
