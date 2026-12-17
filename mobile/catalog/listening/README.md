# Listening

Android records listening offline. The shared `ListeningTracker` decides when to emit listening writes, the playback service supplies position and timing, and the local store keeps raw history and daily totals. There is no history exchange or desktop sync. [Tracker](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/ListeningTracker.kt)

## Platform status

| Capability | Shared | Android |
| --- | --- | --- |
| Listening and outcomes | Session timing, play qualification, attempt lifecycle | Playback service, `ListeningRecorder`, and Room |
| Persistence | Source IDs and daily totals | Local listening tables in the app database |

## Ownership and data flow

```mermaid
flowchart LR
    Playback["Playback service"] -->|Position and clocks| Tracker["ListeningTracker"]
    Tracker -->|Listening writes| Recorder["ListeningRecorder"]
    Recorder -->|Record locally| Store[("Local history tables")]
    Store -->|History and play counts| Views["Home and Insight"]
```

| Component | Responsibility |
| --- | --- |
| Shared tracker | Emits session, attempt start, attempt finish, and qualified play writes for a library track ID and the local device identity. [ListeningTracker](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/ListeningTracker.kt) |
| Android | `PlaybackService` feeds writes to `ListeningRecorder`, which serializes them into `LocalListeningRepository`. The same repository maintains daily aggregates used by Insight and Home. [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt) · [ListeningRecorder](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/ListeningRecorder.kt) · [LocalListeningRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/LocalListeningRepository.kt) |

## Shared contract

A **playback attempt** opens when a track starts playing and survives pause and resume. A **listening session** records a span of playback. The tracker measures active time with the supplied monotonic clock and uses wall time for timestamps and the 60-second checkpoint. A pause flushes the current session and resume starts another under the same attempt. For example, playing for 12 seconds, pausing for seven, then playing for 11 yields two session rows and one attempt with 23 listened seconds. Ordinary session writes require at least 10 whole listened seconds. Skipping after nine seconds still finishes the attempt. [Tracker](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/ListeningTracker.kt) · [Timing tests](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/player/ListeningTrackerTest.kt)

Each attempt can qualify once. The track must be at least 30 seconds long and the reported playback position must reach half its duration or four minutes, whichever comes first. For example, a three-minute track qualifies at 90 seconds, a ten-minute track at four minutes, and a 20-second track never qualifies. Resuming or crossing a session checkpoint carries forward the attempt's qualification. [Qualification rule](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/ListeningTracker.kt)

The playback service supplies the outcome. A natural end or an automatic gapless or crossfade handoff records `completed`. A manual Next that ends the attempt records `skipped`, and stopping playback records `stopped`. At crossfade handoff, the incoming track starts a new attempt. Each track receives half the overlap in session time. For example, a four-second overlap followed by eight more seconds on the incoming track creates a two-second outgoing session and credits ten seconds to the incoming session. The overlap adjustment applies to sessions, while attempt time follows the handoff. [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt) · [Overlap test](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/player/ListeningTrackerTest.kt)

## Persistence and lifecycle

- **Identity.** `sourceDeviceId` is this phone's local ID. Rows keep their source ID separate; totals are summed only when the caller asks for all sources. Legacy source IDs from migrated data remain readable and filterable in Insight. [LocalListeningRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/LocalListeningRepository.kt)
- **Local commits.** Each write and its derived counters commit in one transaction. Session and attempt IDs prevent duplicate inserts, and only an open attempt can be finished. Daily track rows are keyed by source, local date, and track ID. Session seconds are split proportionally at local midnight. A 60-second session with 30 seconds on each side adds 30 to each day. Attempt counts, outcomes, and durations belong to the attempt's start date. A qualified play increments the daily play count on the qualification date and the local track's count. [LocalListeningRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/LocalListeningRepository.kt)
- **Startup recovery and retention.** `ListeningRecorder` runs recovery and cleanup before any write from this launch. It closes attempts left open by a prior process as `stopped` and prunes raw sessions and finished attempts older than 180 days by end time. Daily totals have no age cutoff. For example, a 181-day-old session can disappear while its daily seconds still count toward all-time history. [ListeningRecorder](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/ListeningRecorder.kt) · [LocalListeningRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/LocalListeningRepository.kt)
- **Write failure.** Android uses a bounded queue (64 entries) that reports dropped writes when full and gives the writer up to two seconds to drain on service teardown. An attempt whose finish was lost can be recovered if its start committed. [ListeningRecorder](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/ListeningRecorder.kt)

## Verification

Use focused checks from the repository root for changes to the corresponding behavior. [Mobile build setup](../build-and-release/README.md)

```sh
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest \
  --tests 'com.amwolfstein.sistrum.player.ListeningTrackerTest'
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest \
  --tests 'com.amwolfstein.sistrum.library.listening.ListeningPersistenceTest' \
  --tests 'com.amwolfstein.sistrum.parity.listening.ListeningParityTest'
```

- Shared tests cover session timing, qualification, checkpoints, and crossfade accounting. Android host tests cover local persistence, recovery, and midnight allocation. [Tracker tests](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/player/ListeningTrackerTest.kt) · [Persistence test](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/library/listening/ListeningPersistenceTest.kt) · [Listening parity tests](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/listening/ListeningParityTest.kt)
- Verify recording remains available offline and appears in Insight on the device; the offline airplane-mode device scenario passed in the connected device suite on an Android 15 phone, while a manual listening-history check was not performed.
