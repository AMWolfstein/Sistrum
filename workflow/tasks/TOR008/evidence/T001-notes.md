# TOR008-T001 notes

Scope: pure-move split of the ten production Kotlin files listed in `PLAN.md` (TOR004 batch 7) plus mechanical helper extraction from tests listed in TOR003 order 6 where safe. No logic, API behavior, declaration name, package or test assertion was changed. No test was deleted, disabled or weakened. No staging, commit, push or state-changing `workflow/cli.py` command was performed.

Baseline: HEAD `b413e12` (`refactor(app): remove dead code, unused strings and dependencies [TOR007]`); working tree clean except `workflow/tasks/TOR008/`.

Method:
- One target file at a time, compiled after each file.
- Member helpers that cross files became top-level `internal` extension functions in sibling files in the same package; top-level helpers moved as-is (or became `internal`) in sibling files in the same package.
- Original imports were copied into each new file (deduplicated); imports are excluded from the proof below. Unused imports left by the move are formatting work for TOR009.
- Extracted class/object members were dedented by 4 spaces to become top-level; original expressions, comments, strings and line order were preserved.
- No test source was modified except moving two existing helper declarations in `AppNavigationTest.kt` into a new sibling test file (same package, already `internal`, no assertion or test-method changes).

## Before/after line counts

| Original file | Before | After (main file) | New sibling file(s) |
|---|---:|---:|---|
| `player/PlaybackService.kt` | 3042 | 1041 | `PlaybackServiceDispatch.kt` 279; `PlaybackServiceNotifications.kt` 379; `PlaybackServiceQueueSession.kt` 292; `PlaybackServiceMoodRadio.kt` 277; `PlaybackServiceAudio.kt` 324; `PlaybackServicePlayback.kt` 410; `PlaybackServiceTransport.kt` 581; `PlaybackServiceLyrics.kt` 118; `PlaybackServiceMetadataEdit.kt` 193 |
| `MainActivity.kt` | 1364 | 1200 | `MainActivityMetadataExport.kt` 175; `MainActivitySystemControls.kt` 228 |
| `library/storage/LocalLibraryRepository.kt` | 1250 | 740 | `LocalLibraryRepositoryModels.kt` 255; `LocalLibraryRepositoryPersistence.kt` 355 |
| `library/scan/LibraryService.kt` | 1221 | 741 | `LibraryServiceScan.kt` 118; `LibraryServiceAdmission.kt` 228; `LibraryServiceSync.kt` 272 |
| `library/storage/LocalLibraryDao.kt` | 1157 | 956 | `LocalLibraryRows.kt` 206 |
| `library/storage/LegacySyncConversion.kt` | 940 | 584 | `LegacySyncConversionArtwork.kt` 160; `LegacySyncConversionEntities.kt` 153; `LegacySyncConversionFiles.kt` 137 |
| `App.kt` | 873 | 814 | `AppSupport.kt` 154 |
| `ui/navigation/AppDestinationContent.kt` | 827 | 794 | `AppDestinationSupport.kt` 138 |
| `library/storage/LocalSchema.kt` | 749 | 587 | `LocalSchemaMigrator.kt` 169 |
| `ui/navigation/FullScreenPlayerLyricsPanel.kt` | 744 | 276 | `FullScreenPlayerLyricsRows.kt` 579 |
| `androidTest/.../AppNavigationTest.kt` | 1070 | 965 | `AppNavigationTestSupport.kt` 167 |

Total line counts of new files include duplicated imports; non-blank non-import declaration lines are unchanged apart from the visibility/receiver differences listed below.

## Proof of no logic change (multiset comparison)

For each split I compared the sorted multiset of stripped non-blank non-import lines of the original `HEAD` file with the union of the resulting files. After canonicalizing the two allowed move artifacts (leading `private` -> `internal` visibility, and the extension receiver prefix `PlaybackService.` / `MainActivity.` / `LocalLibraryRepository.` / `LibraryService.` inserted in moved function declaration lines), every multiset is identical with zero remaining old-only or new-only lines. Excluded lines are blank, `package` and `import` lines only. No expression, body, comment, string, default value or declaration name line differs.

| Split | Old non-blank non-import lines | New union | Identical after visibility/receiver normalization |
|---|---:|---:|---|
| PlaybackService | 2820 | 2820 | yes (0 differences) |
| MainActivity | 1202 | 1202 | yes (0 differences) |
| LocalLibraryRepository | 1091 | 1091 | yes (0 differences) |
| LibraryService | 1107 | 1107 | yes (0 differences) |
| LocalLibraryDao | 1019 | 1019 | yes (0 differences) |
| LegacySyncConversion | 856 | 856 | yes (0 differences) |
| App | 768 | 768 | yes (0 differences) |
| AppDestinationContent | 711 | 711 | yes (0 differences) |
| LocalSchema | 716 | 716 | yes (0 differences) |
| FullScreenPlayerLyricsPanel | 603 | 603 | yes (0 differences) |
| AppNavigationTest | 881 | 881 | yes (0 differences) |

Raw differing lines before normalization are exactly the visibility changes and extension receiver additions listed in the next section.

## Every visibility change

All changes are `private` -> `internal` (no symbol became more public than module-internal). Existing `internal`/public declarations that kept their visibility are not listed.

### `PlaybackService.kt`

- 63 instance properties -> `internal`:
  `commandMutex`, `dependencies`, `failedSkipTrackIds`, `foreground`, `listeningRuntime`, `localLibrary`, `lyricsForceRefresh`, `lyricsLibrary`, `noisyAudioReceiver`, `preloadJobs`, `queueMetadataLock`, `queue`, `realMoodRadioBackend`, `requestGeneration`, `restored`, `scope`, `settingsRestored`, `audioManager`, `currentPlayEnded`, `decoder`, `equalizerPreferences`, `equalizerSettings`, `fadeJob`, `focusRequest`, `heldSkipBackwards`, `isDucked`, `lastMoodRadioRefill`, `latestStartId`, `libraryRevision`, `listeningFadeMaxMs`, `listeningFadeOutgoing`, `listeningFadeStartedAt`, `listeningFadeStartedElapsed`, `listeningSeekedToEnd`, `listeningTracker`, `mediaSession`, `metadataEditHeld`, `metadataEditNewAttempt`, `metadataEditTrackId`, `moodRadioRefillJob`, `moodRadioRevision`, `moodRadioStartInFlight`, `muted`, `normalizationSettings`, `playbackDeckGains`, `playbackNormalization`, `playbackPreferences`, `pollDelayMs`, `preloadedItem`, `preloadJob`, `preloadTarget`, `preloadTicket`, `preventSleep`, `queueMetadataJob`, `queueMetadataTicket`, `recoveringTrackId`, `recoveryRefusedTrackId`, `recoveryWait`, `restoreJob`, `resumeOnFocusGain`, `sessionWriter`, `volume`, `wakeLock`.
- 16 companion members -> `internal`:
  `ActionPauseForTransientFocusLoss`, `ActionDuck`, `ActionRestoreFocus`, `PreviousRestartThresholdMs`, `LegacyTrackAdvanceChannelId`, `TrackAdvanceSilentChannelId`, `NotificationId`, `NowPlayingArtworkSizePx`, `QueueFillingActions`, `PreloadResyncActions`, `MoodRadioStoppingActions`, `BackgroundPreferenceActions`, `ForegroundCommandActions`, `nowPlayingArtworkCache`, `nextArtworkCrossfadeId`, `lyricsLock`.
- 2 nested data classes -> `internal`: `MoodRadioStart`, `MoodRadioRefill`.
- 103 moved helper functions -> `internal` top-level extension functions (`PlaybackService.<name>`):
  `abandonRestore`, `acceptTransition`, `advanceAfterCompletion`, `advanceAfterSeekedEnd`, `analysisEnabledOrFalse`, `analysisEnabledOrNull`, `analysisOffEpoch`, `androidPlaybackState`, `applyMaxQueueSize`, `applyOutputGain`, `applySavedQueueLimit`, `applyTransitionSettings`, `awaitFileRecovery`, `awaitStorageReady`, `cancelPreload`, `clearArtworkCrossfade`, `clearRestoredSession`, `commandPendingIntent`, `commitMoodRadioRefill`, `configureOutput`, `consumeNativeTransition`, `createChannel`, `createSilentTrackAdvanceChannel`, `currentMoodRadioRefill`, `currentSession`, `dispatch`, `duckForFocusLoss`, `endMoodRadio`, `enqueueListening`, `fail`, `finishListeningCrossfade`, `followingId`, `handleCommandFailure`, `handleTransition`, `hasPlaybackPresentation`, `heldPositionMs`, `holdCurrent`, `holdForRecovery`, `listeningReason`, `liveAnalysisDisabled`, `loadLyrics`, `loadNowPlayingArtwork`, `maybeStartCrossfade`, `moodRadioBackend`, `needsForegroundPlaceholder`, `normalizationGain`, `notification`, `notifyAdvance`, `nowPlayingContentIntent`, `observeWidget`, `pauseCurrent`, `pauseForTransientFocusLoss`, `playCurrent`, `playLibrary`, `playWindow`, `playbackSource`, `preloadNext`, `publishHeld`, `publishNowPlaying`, `publishQueue`, `publishSessionQueue`, `reconcileWithLibrary`, `recordFailedAttempt`, `recoverAfterOutputDisconnect`, `refreshCurrentLyrics`, `refreshNormalizationGains`, `refreshPlaybackPosition`, `releaseHeld`, `requestMoodRadioRefill`, `resolveAlbum`, `resolveCollection`, `resolveLibraryShuffle`, `resolveMoodRadioStart`, `resolveRequest`, `resolveSelection`, `restoreAfterFocusGain`, `restoreCurrent`, `restoreFocusGain`, `resumeCurrent`, `seekBy`, `seekCurrent`, `setVolume`, `settleCommand`, `showForeground`, `showStartupForeground`, `skipFailedTrack`, `skipToNext`, `startMoodRadio`, `stopAtCurrentTrack`, `stopPlayback`, `storageFailed`, `storageReady`, `supersedesPendingSelection`, `syncFavorite`, `teardownSession`, `toggleFavorite`, `trackAdvanceChannel`, `updateNotification`, `updateNowPlayingTransportState`, `updateWakeLock`, `useMuted`, `useQueueLimit`, `useSavedQueueLimit`.
- `PlaybackService` kept as member (no visibility change): `pollAudio`, `reloadCurrentLyrics`, `registerNoisyAudioReceiver`; lifecycle methods (`onCreate`, `onStartCommand`, `onDestroy`), companion object and test seams (`hasOpenDecoderForTest`, `decoderForTest`, `decoderPositionForTest`, `preloadedTrackIdForTest`, `isCrossfadingForTest`, `awaitDestroyCleanupForTest`) stay in `PlaybackService.kt`.

### `MainActivity.kt`

- 13 moved functions -> `internal` extension functions:
  `MetadataRecoveryPrompt`, `currentSystemMusicVolume`, `deliverStartedWork`, `exportDocument`, `exportMetadataArtwork`, `exportMetadataOriginal`, `isDarkTheme`, `openMediaOutputSwitcher`, `originalDocumentIntent`, `predictSystemMusicVolumeChange`, `setSystemMusicVolume`, `updateRequestedOrientation`, `updateSystemBarAppearance`.
- 9 properties -> `internal`: `activityStarted`, `libraryRelinkFolder`, `librarySettingsViewModel`, `metadataArtworkExporter`, `metadataEditViewModel`, `metadataOriginalExporter`, `metadataRecoveredExporter`, `playbackRestartPending`, `systemMusicVolumeState`.
- 1 member function -> `internal`: `bootstrapReady`.

### `LocalLibraryRepository.kt`

- 20 moved private helpers -> `internal` extension functions:
  `albumIDsForTracks`, `albumModels`, `albumsForTracksAndIDs`, `browseTrack`, `cleanupEntities`, `decodeDelimiters`, `deleteTracksInBatches`, `effectiveAlbumCovers`, `encodeDelimiters`, `entityDetails`, `hydrateRows`, `hydrateTracks`, `metadataRead`, `moodRadioModels`, `parseDateAdded`, `persist` (private 5-arg overload), `prefix`, `publishCoverChanges`, `rebuildRelationships`, `validateArtistArtworkOrder`.
- 6 properties -> `internal`: `database`, `identity`, `timestamp` (constructor properties), `dao`, `search`, `json`.

### `LibraryService.kt`

- 27 moved private helper declarations -> `internal` extension functions:
  `addFolderNow`, `admissionCancelled`, `applyScheduling`, `begin`, `cancelAdmission`, `claimAdmission`, `discardRejected`, `failBusy`, `failIfCurrent`, `finishBusy` (both overloads), `markCompleted`, `markWorkStarted`, `mutate`, `notifyTracksDeleted`, `onScanCompleted`, `ownsAdmission`, `refresh`, `report` (both overloads), `restoreAccessNow`, `run`, `schedule`, `setPhase`, `startScan`, `syncNow`, `timerPass`.
- 25 properties -> `internal`: `admissionLock`, `artwork`, `busy`, `clock`, `completedAdmission`, `editRegistry`, `extractor`, `files`, `foregroundOwner`, `identity`, `onChanged`, `onTracksDeleted`, `relinkOutcomes`, `repository`, `scanDispatcher`, `scheduling`, `scope`, `_snapshot`, `workers`, `admissionCounter`, `admission`, `mutation`, `scheduler`, `state`, `stopped`.
- 4 nested types -> `internal`: `ScanOwner`, `SchedulerStart`, `Admission`, `Parsed`.
- 1 nested companion object -> `internal` (`private companion object` -> `internal companion object`, holding `MetadataVersion`).
- 1 member function -> `internal`: `scanFolder` (kept as member; see skipped/kept note).

### `LocalLibraryDao.kt`

- No visibility changes. 24 top-level row data classes were already `internal` and moved unchanged to `LocalLibraryRows.kt`.

### `LegacySyncConversion.kt`

- 30 moved members -> `internal` top-level declarations (dedented out of the object):
  data classes `AssetInfo`, `StagedArtwork`; constant `PendingArtworkTable`; functions `activePlan`, `artworkExtension`, `audioAliasMatches`, `cachedArtworkKey`, `creditJson`, `ensureArtist`, `ensureAudioAlias`, `ensureComposer`, `ensureGenre`, `insertLyric`, `isCachedArtworkKey`, `migrateArtwork`, `migratePlaylistArtwork`, `moveAtomically`, `recordPendingArtwork`, `sha256File`, `tableExists`, `uniqueAudioAliasPath`, `writeCachedArtwork`; receiver helpers `Cursor.string`, `Cursor.long`, `Cursor.int`, `JsonObject.string`, `JsonObject.int`, `JsonObject.long`, `JsonObject.boolean`, `JsonObject.arrayNames`.

### `App.kt`

- 3 top-level declarations -> `internal`: enum `EqualizerProfileSheet`, functions `AlbumHeroHeaderGradient`, `resetAfterPagePop`.

### `AppDestinationContent.kt`

- No visibility changes (moved declarations were already `internal`).

### `LocalSchema.kt`

- No visibility changes (`SchemaHistoryException` and `LocalSchemaMigrator` were already `internal`).

### `FullScreenPlayerLyricsPanel.kt`

- 13 moved declarations -> `internal`: constants `LyricsCornerButtonSize`, `LyricsCornerButtonGap`; helpers `LyricsShowControlsButton`, `LyricsLoadingState`, `LyricsMessage`, `PlainLyricsList`, `LyricsLineSeek`, `TimedLyricsList`, `lyricsTween`, `LyricGroupRow`, `LyricsAuxiliaryMenuButton`, `auxiliaryEntry`, `auxiliaryTrackName`.
- 5 declarations left in `FullScreenPlayerLyricsPanel.kt` but shared with the moved rows file -> `internal`: `LyricsResumeFollowingMs`, `LyricsLineSeekHoldNanos`, extension `LyricsTimeline.Row.key`, `CreditRowKey`, extension `Modifier.lyricsEdgeFade`.

### `AppNavigationTest.kt`

- No visibility changes (`AppHarness` and `reduceAppState` were already `internal`).

## Kept in place, skipped, and non-mechanical items

- **PlaybackService reflection seam:** `pollAudio` stays a member of `PlaybackService` because `PlaybackCrossfadeTest` invokes it via `getDeclaredMethod("pollAudio", Continuation::class.java)`. Extracting it first caused four `NoSuchMethodException` failures; it was restored as an unchanged member and the suite passed.
- **PlaybackService cross-package test call:** `reloadCurrentLyrics` stays a member of `PlaybackService` because `PlaybackLyricsParityTest` (different package) calls it directly; making it a top-level extension would require editing test imports. `registerNoisyAudioReceiver` stays a member because it relies on the inherited `RECEIVER_NOT_EXPORTED` constant. `onCreate`, `onStartCommand`, `onDestroy`, companion object and test seams remain in `PlaybackService.kt`.
- **MainActivity:** relink methods (`rememberLibraryRelinkTarget`, `pendingLibraryRelinkTarget`, `takeLibraryRelinkTarget`, `clearLibraryRelinkTarget`, `handleLibraryFolderPicked`) stay members because existing tests in another package call them; `openLocalTrack` stays because it uses the `this@MainActivity` label. `onCreate` (676 lines) and its Compose tree stay in place, which sets the practical floor for this file (814/1200 lines remain).
- **LibraryService:** `scanFolder` stays a member because it uses the `this@LibraryService` label; it was made `internal` so moved `run` can call it. `migrate` in `LegacySyncConversion`, `retryPendingArtwork`, `readSettings`, `parseStringArray`, `PlaylistData` and `json` remain in the object.
- **LocalLibraryDao:** the 24 row data classes moved out, but the `LocalLibraryDao` Room `@Dao` interface itself (956 lines) was not split. Splitting Room DAO declarations would change the generated implementation/interface boundary and is not a pure move; listed as a follow-up rather than risking Room generation.
- **App.kt / AppDestinationContent.kt:** only their top-level helpers could move. `App` is one 712-line composable and `AppDestinationContent` is one 687-line composable; splitting their bodies into new composables would be a behavior-adjacent refactor, not a pure move, so they stay intact. Remaining files are `App.kt` 814 and `AppDestinationContent.kt` 794.
- **Test files over 1,000 lines:** only `AppNavigationTest.kt` had top-level helper/fixture declarations large enough to move mechanically: `AppHarness` and `reduceAppState` moved to `AppNavigationTestSupport.kt` (same package, androidTest). `FullScreenPlayerTest.kt` only has a 2-line `WordTimedTtml` constant and a single test class; moving 2 lines does not meaningfully split it. `PlaybackCrossfadeTest.kt`, `MetadataEditParityTest.kt`, `StorageMigrationTest.kt`, `StandaloneParityTest.kt`, `PlaybackServiceCommandTest.kt` and `FullScreenPlayerTest.kt` are each a single test class with no top-level fixtures to extract; splitting classes by test group would duplicate/relocate shared rules, state or Robolectric/native fixtures and is not purely mechanical, so skipped.
- **Tests longer than 60 lines (TOR003 order 6, 38 tests):** skipped. Breaking a long test into arrange/act/assert helpers changes the test structure and risks assertion/ordering changes; not purely mechanical under the "no assertion weakened" rule. No test was modified for this item.
- **Out of scope, untouched:** the 6 flat directories/package moves, the 3 large C++ files, other files under 700 lines (e.g. `LivingArtworkBackground.kt` 716, `SmartPlaylistEditorSheet.kt` 657), ktlint formatting (TOR009), and all TOR007 cleanup.

## Verification

- `:androidApp:compileDevDebugKotlin`: green after each split stage (PlaybackService; MainActivity; LocalLibraryRepository; LibraryService; LocalLibraryDao + LocalSchema; LegacySyncConversion; App + AppDestinationContent + FullScreenPlayerLyricsPanel; then final tree).
- `:androidApp:compileDevDebugUnitTestKotlin` and `:androidApp:compileDevDebugAndroidTestKotlin`: green on final tree.
- `:androidApp:assembleDevDebug :androidApp:assembleProdDebug`: green on final tree.
- `:androidApp:testDevDebugUnitTest --rerun -PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so -PhostJniDir=build/host-jni`: **166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors**.
- `:androidApp:testProdDebugUnitTest --rerun -PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so -PhostJniDir=build/host-jni`: **166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors**.
- `@Test` count before and after: **1203 unit / 383 device** (unchanged both before and after; device sources compiled only).
- `git diff --check`: clean. **0 staged**, no commit/push. Changed files are 1 modified androidTest source, 10 modified production sources, 24 new production sibling files, 1 new androidTest support file, plus untracked `workflow/tasks/TOR008/` evidence.
- Intermediate note: the first dev run failed 4 `PlaybackCrossfadeTest` cases on the reflected `pollAudio`; restored it as a member and reran. One intermediate dev run after a compile-only invocation showed 10 Lua plugin tests failing with Robolectric `UnsatisfiedLinkError: ... already loaded in another classloader` for the host JNI library (no lyrics code was touched); a single-class rerun and the subsequent full dev run both passed with 1203 tests, and the full prod run also passed. Final dev and prod runs above are the reported green results.

## Not run

- Device/instrumentation tests (`connectedDevDebugAndroidTest`); androidTest sources were compiled only.
- Full lint / ktlint (deferred to TOR009).
- Signed release build, GitHub CI, and official `workflow/cli.py check` (Horus runs the official check).
