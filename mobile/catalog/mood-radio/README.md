# Mood Radio

Mood Radio builds a playback queue around a seed track from the local library. The playback service owns the seed and replenishes the queue using the shared Kotlin selector. [Shared selector](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/mood/MoodRadio.kt) · [Playback](../playback/README.md)

## Platform status

| Shared | Android |
| --- | --- |
| Candidate ranking, diversity, batch size, and refill threshold | Compose track menus and a Queue indicator. Eligibility comes from the local Room library and requires Library Analysis to be enabled. |

## Ownership and data flow

```mermaid
flowchart LR
    Menu["Compose track menu"] --> Controller["PlaybackController"]
    Controller --> Service["Android PlaybackService"]
    Analysis["Room analysis features"] --> Service
    Service --> Selector["Shared Mood Radio selector"]
    Service --> Queue["Shared PlaybackQueue"]
```

| Owner | Responsibility |
| --- | --- |
| Shared | `selectMoodRadioCandidates` selects up to 15 tracks from a ranked candidate list, avoiding recent albums and artists when possible. `PlaybackQueue` applies the replacement or append. [MoodRadio](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/mood/MoodRadio.kt) · [PlaybackQueue](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackQueue.kt) |
| Android | `PlaybackController` sends the seed ID to the foreground playback service. The service reads local analysis features and publishes the queue and radio activity as flows. [PlaybackController](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackController.kt) · [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt) |

## Shared contract

Each candidate needs energy, danceability, brightness, and tempo. `selectMoodRadioCandidates` picks candidates with weighted random draws and avoids the current batch's albums and last three artists when possible. [MoodRadio](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/mood/MoodRadio.kt)

Each batch contains up to 15 tracks. For the first three picks, selection considers up to the nearest 20 remaining candidates. Later picks consider the rest of the ranked pool. Random choice favors closer candidates and first looks for a new album and a primary artist outside the last three recorded artist IDs in the batch. If that yields no options, it allows a repeated album, then a repeated artist. For example, a batch can fill from a single album when that album supplies all eligible neighbors. [MoodRadio](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/mood/MoodRadio.kt) · [MoodRadioTest](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/mood/MoodRadioTest.kt)

## Behavior

**Start Mood Radio** appears in track menus while Library Analysis is enabled, including Home, Library, Search, the fullscreen player, and queue rows. The Queue header shows a radio activity indicator while the service has an active seed. The action is offered for local tracks once analysis is enabled, without waiting for the seed's own analysis to finish. [Track menu](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/TrackContextMenu.kt) · [Queue panel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerQueuePanel.kt)

Starting from the current track replaces the queue around it and preserves its loaded position and playing or paused state. Starting from another track replaces the queue and plays that seed first. If no other track has complete features, the station starts with the seed alone. A refill uses the original seed when fewer than three tracks remain ahead. It excludes the entire active queue, including played entries, then appends new IDs in selection order. The service remembers the last attempt to avoid retrying the same empty refill repeatedly. [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt)

## Android

Menu eligibility comes from the local library IDs while Library Analysis is enabled. At selection time the Room analysis store ranks nearby tracks by Euclidean distance across energy, danceability, brightness, and tempo, dividing tempo differences by 200 BPM and limiting the candidate pool to 80 tracks. The radio lookup operates on local library tracks and playback resolves audio through its usual local file path. The service checks refills on its playback loop and observes the analysis setting for the lifetime of the service. [LocalAnalysisRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalAnalysisRepository.kt) · [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt)

## Persistence and lifecycle

The active seed and refill bookkeeping live in the playback service. Ordinary session persistence saves the generated queue and position in DataStore. Restoring a saved radio queue opens it paused with radio inactive. Playing a regular selection, clearing the queue, or manually adding, removing, or reordering tracks ends the station. [Playback session lifecycle](../playback/README.md#persistence-and-lifecycle)

The service ends radio when Library Analysis is disabled. If the tracks are still available, the generated queue continues as an ordinary queue. If tracks are removed from the library, the usual playback queue filtering applies. [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt)

## Invariants

- Use local library track IDs and analysis features for eligibility and selection.
- Keep the original seed for every refill and exclude all IDs already in the active queue.
- Let the playback service own radio activity independently of the views and saved queue.

## Verification

Run focused suites from the repository root when changing selection or playback integration. [Mobile build setup](../build-and-release/README.md)

```sh
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest \
  --tests 'com.amwolfstein.sistrum.mood.MoodRadioTest'
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest \
  --tests 'com.amwolfstein.sistrum.parity.analysis.AnalysisMoodParityTest' \
  --tests 'com.amwolfstein.sistrum.parity.playback.PlaybackServiceCommandTest'
```

- The shared suite checks missing metrics, queue exclusion, and the 80-candidate cap. Android parity tests cover analysis feature derivation and playback service commands. [MoodRadioTest](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/mood/MoodRadioTest.kt) · [AnalysisMoodParityTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/analysis/AnalysisMoodParityTest.kt) · [PlaybackServiceCommandTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/playback/PlaybackServiceCommandTest.kt)
- For changes to menus or analysis settings, check the eligible and ineligible menu states and the Queue indicator on an authorized device. The connected device suite ran on an Android 15 ARM64 phone for the M002 local verification pass; the manual menu and analysis-settings check above was not performed.
