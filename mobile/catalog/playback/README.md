# Playback

Sistrum plays audio from the local library. `sharedLogic` owns queue order, loudness calculation, and listening qualification. Android's playback service owns transport, native audio, system controls, and local session restore. [Shared playback rules](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player) · [Local library](../library/README.md)

## Shared contract

[PlaybackQueue](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackQueue.kt) keeps the same set of unique library track IDs in two orders. `originalTrackIds` holds the source order as modified by insertions and removals. `activeTrackIds` drives playback and the queue panel. `currentIndex` points into the active order, with `-1` denoting no selection. Shuffle and repeat are part of the snapshot. A queued ID is resolved to a local audio file when the service loads it.

- The queue holds up to the configured maximum: default 1,000 tracks, with choices from 100 to 3,000. Adding a new track to a full queue preserves the current track and trims the oldest history first, then the farthest future entries as needed.
- Enabling shuffle on an existing queue shuffles only the tracks after the current one. For example, if B is current in A → B → C → D, only C and D can swap. Disabling shuffle restores the source order and finds B by ID. Repeat All wraps through the same active order.
- Seek and the three-second Previous rule belong to the service. The queue supplies transitions and exposes `peekNext()` for preloading without moving the cursor. For example, Repeat One makes the current ID its own successor.

### Loudness and listening

The shared normalization rule returns target LUFS minus source LUFS in dB. Album mode uses the mean of available album loudness values when the next queued track belongs to the same album and the album is continuous. Otherwise it uses the current track's loudness. With clipping prevention, boost is limited by that track's true peak. For example, a −20 LUFS track with a −14 LUFS target asks for +6 dB. A −2 dB true peak caps that boost at +2 dB. A track without analysis gets 0 dB. [Shared gain calculation](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/VolumeNormalization.kt) · [Android service](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt)

Playback feeds position and timing to the shared listening tracker. A three-minute track qualifies once at 90 seconds, with the same attempt surviving pause and resume. [Listening contract](../listening/README.md#shared-contract)

## Platform status

| Capability | Shared | Android |
| --- | --- | --- |
| Queue and transport | Queue order, selection, shuffle and repeat | Foreground service and state flows |
| Gapless and crossfade | Successor selection | Two native source slots on one AAudio stream |
| Normalization and EQ | Loudness gain calculation | Source gain and 10-band native EQ |
| System controls | Queue transitions | MediaSession, notification, widget, resumption service, and Output Switcher |
| Session restore | Queue snapshot | `playback_session` DataStore JSON |

## Ownership and data flow

```mermaid
flowchart LR
    UI["Compose / ViewModel"] --> Controller["PlaybackController"]
    Controller -->|Service intents| Service["Android PlaybackService"]
    Service --> Runtime["AndroidPlaybackRuntime"]
    Runtime --> JNI["FfmpegDecoder JNI"]
    JNI --> FFmpeg["FFmpeg source slots"]
    FFmpeg --> DSP["PCM mix, normalization, EQ"]
    DSP --> AAudio["AAudio"]
    Service --> Rules["sharedLogic playback rules"]
```

| Owner | Responsibility |
| --- | --- |
| Shared queue and policies | Select IDs and compute gain and listening qualification. The caller serializes queue mutations. [Shared playback rules](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player) |
| Android controller and service | The controller sends explicit intents and exposes read-only playback and queue flows. The service serializes queue mutations, transport, native transition handling, and system callbacks. [PlaybackController](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackController.kt) · [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt) |
| Android native adapter | The runtime resolves IDs against the local library and creates the decoder. JNI owns the FFmpeg workers, PCM buffers, mix, and AAudio stream. [AndroidPlaybackRuntime](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/AndroidPlaybackRuntime.kt) · [FfmpegDecoder](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/FfmpegDecoder.kt) · [Native player](../../androidApp/src/main/cpp/ffmpeg_player.cpp) |

## Transport and queue commands

| Command | Observable behavior |
| --- | --- |
| Play or Shuffle a source | Replaces the queue with IDs from the source. Play begins at the requested index in the retained order. Shuffle begins with the first track in a randomized order. |
| Pause and Play | Pause retains track and position. Play resumes from that position, or starts from the beginning of the active order after natural completion with Repeat Off. |
| Next and natural end | Both use the queue's next transition. Repeat One selects the same ID. Repeat All wraps. With Repeat Off at the last track, natural completion keeps it paused at its end. Pressing Next there also keeps it paused, at position zero. Next and Previous to another track preserve a paused transport. |
| Previous | Restarts the loaded track when its position exceeds three seconds. At or before three seconds, it uses the queue. At the first entry, Repeat All wraps to the last and other modes replay the first. |
| Seek | Clamps to zero and to the duration when known. For example, seeking to 200 seconds in a 180-second track stops the position at 180 seconds. |
| Play Next or Append | Places a batch after the current ID or at the tail. Existing entries are moved and the current ID is excluded. With A current in A → B → C, Play Next [C, D] produces A → C → D → B. |
| Select, Remove or Reorder | Select plays an ID already in the queue. Removing the current ID selects its successor, with wrap at the tail only in Repeat All. Reorder accepts a complete permutation of active IDs and keeps the current ID. For example, sending A → C for a three-track queue leaves the order untouched. |
| Clear queue | Stops playback and resets the cursor, shuffle, and repeat. |

[Queue commands](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackQueue.kt) · [Android transport](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt)

## Gapless playback and crossfade

After loading a track or changing its successor, the service preloads the ID returned by `peekNext()`. With crossfade off, Android promotes the prepared slot in the AAudio callback at the track boundary. If the prepared handoff is unavailable, the service can load the successor at track end. Position comes from rendered audio, so decoding ahead does not advance the displayed time. [Android service](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt) · [Native player](../../androidApp/src/main/cpp/ffmpeg_player.cpp)

Crossfade is off at 0 seconds and supports 1–12 seconds when enabled, with 4 seconds as the initial enabled value. The player requires a prepared successor and an outgoing track at least two seconds long. The fade window opens at the smaller of the configured fade and half the outgoing duration and closes at 400 ms remaining. A 4-second setting on a 6-second track opens the window at 3 seconds remaining. If the service starts the fade at 2.8 seconds remaining, the overlap lasts at most 2.8 seconds. [Timing rules](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackModels.kt) · [Preferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackPreferences.kt)

```mermaid
sequenceDiagram
    participant Service as Playback service
    participant Queue as PlaybackQueue
    participant Engine as Native engine
    participant State as App and system controls
    Service->>Queue: Look up the immediate successor
    Queue-->>Service: B follows A
    Service->>Engine: Preload B
    Note over Service,Engine: A enters the crossfade window
    Service->>Engine: Begin overlap with B
    Engine-->>Service: B is active
    Service->>Queue: Advance selection to B
    Service-->>State: Publish B while A fades out
    Engine-->>Service: A's slot is free
    Service->>Engine: Preload the next eligible track
```

The incoming track becomes current at the start of the equal-power overlap. At the midpoint each source has a fade multiplier of about 0.707, in addition to its source gain. Both slots are occupied until the outgoing track retires. If an edit changes the upcoming order during a fade, the service finishes the overlap with the current pair and preloads the new successor once a slot is free. Pause, seek, and manual navigation can also end an active fade. Artwork blending consumes the transition separately. [Native mix](../../androidApp/src/main/cpp/ffmpeg_player.cpp) · [Playback service](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt)

EQ applies after the mix, with ten bands from 32 Hz to 16 kHz. For example, boosting 125 Hz affects the mixed signal throughout a crossfade. Source normalization is applied separately from EQ. Playback settings persist locally and can be changed while the player is idle. Writing a preference with an empty queue leaves foreground service startup to a playback action. [EQ preferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/EqualizerPreferences.kt) · [Settings](../settings/README.md)

## Android

- FFmpeg decodes and resamples local files to stereo float PCM. Its two sources have independent workers and share one AAudio stream. This is the sole decoder path. The render callback uses preallocated PCM and atomic state. JNI, locks, allocation, and file I/O stay outside the callback. [Native player](../../androidApp/src/main/cpp/ffmpeg_player.cpp)
- The service promotes itself to a `mediaPlayback` foreground service before taking audio focus and starting native playback. Permanent focus loss and an unplug pause playback. Transient focus loss can resume playback on focus gain, while a duck request lowers output gain. If a manual output change disconnects AAudio, the service reloads at the rendered position. [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt)
- The service publishes metadata, position, queue, and transport callbacks through `MediaSession` and its media notification. For example, lock-screen Next enters the same serialized path as Next in the app. The app uses the service's session token to open the system Output Switcher on supported versions. [MediaSession](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/AndroidPlaybackSession.kt) · [Output Switcher](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt)
- A home-screen widget and a read-only media resumption service expose current playback controls; both delegate to the same `PlaybackService`. [Player UI](../player-ui/README.md) · [MediaResumptionService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/MediaResumptionService.kt)

## Persistence and lifecycle

The session stores the queue snapshot and position in milliseconds on the current device. Restore filters IDs through the local library, resolves the selected file, and restores paused. For example, reopening a valid session saved at 42 seconds shows the item paused near 42 seconds. If the selected ID has been removed, the first available entry can become selected. Unreadable persisted data or an unloadable restored selection is discarded. [Session store](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackSessionStore.kt)

- Android saves to DataStore when publishing queue and command changes and on service teardown. A legacy queue-only payload starts at zero. Explicit Play or Shuffle cancels pending restoration. Service destruction closes the decoder, ends listening writes with a bounded drain, releases audio focus and MediaSession, unregisters the route-loss receiver, and cancels service jobs.
- When tracks are deleted or folders are rescanned, `PlaybackService` applies the shared `PlaybackQueue.retainAvailable` rule to the live queue and filters a session saved while the service was stopped at restoration. [Playback service](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt) · [Shared queue](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackQueue.kt)

On startup, the playback service recovers listening history alongside transport restoration. [Listening persistence and lifecycle](../listening/README.md#persistence-and-lifecycle)

## Invariants

- Keep queue mutations in the playback service through the shared queue. A reorder of upcoming tracks must preserve the current ID and replace any obsolete preload.
- Keep the render callback independent of UI, library I/O, and session writes. Publish transport from rendered position and advance the cursor once per handoff.
- Restore silently. Only a user command or an allowed system resume can start audio from a paused or idle state.

## Verification

Use focused checks for the affected behavior from the repository root. Prepare native dependencies as needed. [Mobile build setup](../build-and-release/README.md)

```sh
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest \
  --tests 'com.amwolfstein.sistrum.player.*'
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest \
  --tests 'com.amwolfstein.sistrum.player.*' \
  --tests 'com.amwolfstein.sistrum.parity.playback.*'
```

- Shared tests cover queue transitions and restoration, gain calculation, and listening thresholds. Android host tests cover fade eligibility, focus mapping, session filtering, and local asset resolution. [Shared playback tests](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/player) · [Android playback tests](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/player)
- For native audio changes, use authorized device checks for audible gapless and crossfade transitions, changes to the queue during a fade, output loss and recovery, interruptions, lock-screen commands, and silent restore. Offline renders and host tests cover parts of the path before hardware output; the connected device suite ran on an Android 15 ARM64 phone for the M002 local verification pass, while the audible hardware-output checks above were not performed.
