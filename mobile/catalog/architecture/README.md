# Mobile architecture

Sistrum Mobile keeps business rules in the Android library `sharedLogic` and owns its Jetpack Compose UI, ViewModels, and platform adapters in `androidApp`. The app assembles its dependencies and decides how long its UI, services, and subscriptions live.

## Module boundaries

```mermaid
flowchart LR
    Android["androidApp (Android application)"]
    subgraph Shared["sharedLogic (Android library)"]
        Rules["Domain models, policy, parsers, use cases, ports"]
    end
    Android -->|Gradle project dependency| Rules
```

`sharedLogic/src/main/kotlin` owns domain models, policy, use cases, validation, and port interfaces. It depends on Kotlin coroutines and serialization and stays free of Android, Compose, navigation, ViewModels, UI resources, and concrete platform effects. [Android build](../../androidApp/build.gradle.kts) · [Shared library build](../../sharedLogic/build.gradle.kts) · [Gradle settings](../../settings.gradle.kts)

The Gradle build includes `:androidApp` and `:sharedLogic`. Both modules are `com.android.application` / `com.android.library` projects. `:sharedLogic:testAndroidHostTest` is kept as an alias of `:sharedLogic:testDebugUnitTest` so existing verification commands and JUnit XML locations keep working. [Gradle settings](../../settings.gradle.kts) · [Shared library build](../../sharedLogic/build.gradle.kts)

## Shared rules and ports

Packages group related rules, models, and ports under `com.amwolfstein.sistrum`. The use case or coordinator owns the rule. The Android adapter owns the effect.

| Package | Shared owner | Ports and platform effects |
| --- | --- | --- |
| `player` | [PlaybackQueue](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackQueue.kt), [VolumeNormalization](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/VolumeNormalization.kt), and [ListeningTracker](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/ListeningTracker.kt) own queue ordering, gain calculations, and listening rules. | Android playback services own transport, audio output, and persistence. |
| `lyrics` | [PrepareLyrics](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/PrepareLyrics.kt) prepares lyrics for playback. [LyricsPluginService](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginService.kt) manages providers and runs lookup. | `LyricsPluginStore`, `LyricsPluginSettings`, and `LyricsPluginProvider` let Android supply storage, preferences, and provider execution. |
| `mood` | [MoodRadio](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/mood/MoodRadio.kt) selects tracks from supplied candidates. | Android queries local analysis and enqueues selected track IDs. |
| `lastfm` | [LastFmScrobbleTracker](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmScrobbleTracker.kt) owns listening thresholds and scrobble eligibility. | Android owns authorization, session storage, and Last.fm requests. |
| `update` | [CheckForAppUpdate](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/update/CheckForAppUpdate.kt) compares versions and checks notice history for a release channel. | `AppReleaseSource` supplies release data and `UpdateNoticeStore` persists notice history. |
| `smart` | [SmartPlaylistConfig](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/smart/SmartPlaylist.kt) defines rules, groups, sorting, and limits. | Android stores rules and evaluates them with local SQLite queries. |
| `domain`, `artwork` | Library models and policy, audio quality, theme colors, lexicographic ranking, playlist cover rules, and artwork palette extraction. | Android maps database rows and files onto these models. |

## Composition and lifetime

[AirmedyApplication](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/AirmedyApplication.kt) owns the process-scoped graph: storage bootstrap, library runtime, playback runtime, playlist runtime, listening runtime, Last.fm service, MusicBrainz cache, lyrics plugin service, and artist artwork plugin service. It lazily constructs them and starts storage bootstrap and metadata recovery on a worker.

[MainActivity](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt) wires ViewModels, permissions, external links, the folder pickers, and Compose. [MainViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainViewModel.kt) owns shell navigation and combines it with persisted appearance settings as an `AppUiState` flow. The activity collects UI state with lifecycle-aware APIs.

Audio, library scanning, library analysis, and playlist work have their own service or repository lifetimes. [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt) · [LibraryScanService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/scan/LibraryScanService.kt) · [LibraryAnalysisService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/analysis/AnalysisService.kt)

## Example of a shared use case at startup

```mermaid
sequenceDiagram
    participant A as MainActivity
    participant M as AppUpdateViewModel
    participant U as CheckForAppUpdate
    participant R as AppReleaseSource
    participant S as UpdateNoticeStore
    A->>M: Start once in a production build
    M->>U: check(installedVersion)
    U->>R: Read latest tag
    alt Newer tag in the Android channel
        U->>S: Check whether version was shown
        opt Version is unseen
            U->>R: Fetch release details
        end
    end
    U-->>M: Candidate or no update
    opt Model has a candidate
        M->>U: markShown(update)
        U->>S: Record version
        S-->>U: Recorded or already shown
        U-->>M: Result
        opt Version was recorded and model can present
            M-->>A: Publish pending notice
        end
    end
```

A production install at `1.0.0` can surface an unseen `android-v1.1.0` release. `MainActivity` starts the use case through a ViewModel and publishes a flow for Compose. Android provides the release source and notice store, and the shared use case makes the eligibility decision. [Shared test](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/update/CheckForAppUpdateTest.kt) · [Android model](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/AppUpdateViewModel.kt)

## Concurrency

- Expose shared asynchronous work as suspend functions and use `Flow` for streams of state. Use structured concurrency and propagate cancellation. Keep `Dispatchers.Main` out of shared code so the caller owns scheduling. The shared update test checks that cancellation from the release source propagates without writing notice history. [CheckForAppUpdateTest](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/update/CheckForAppUpdateTest.kt)
- Scope Android work to its ViewModel, composition, or service owner. For example, the update ViewModel rethrows `CancellationException` from its `viewModelScope` job and reports other failures. [AppUpdateViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/AppUpdateViewModel.kt)
- Keep blocking file, network, and database work off the main dispatcher. The playback render callback stays free of JNI calls, locks, allocation, and file I/O. [Native player](../../androidApp/src/main/cpp/ffmpeg_player.cpp)

## Repository resources and native code

Android packages both bundled plugin folders from the root [plugins](../../../plugins/) directory through Gradle tasks `lyricsPluginAssets` and `artistArtworkPluginAssets`. The C Lua sandbox lives in [mobile/NativeLua](../../NativeLua/) and is compiled by CMake and called through JNI. Metadata and analysis native code live in [NativeTagLib](../../NativeTagLib/README.md) and [NativeAnalysis](../../NativeAnalysis/README.md). [Android CMake](../../androidApp/src/main/cpp/CMakeLists.txt) · [Android build](../../androidApp/build.gradle.kts)

## Verification

Run Gradle commands from the repository root. See the mobile setup instructions for build prerequisites. [Mobile README](../../README.md#commands) · [Android CI](../../../.github/workflows/android-ci.yml)

| Layer | Check |
| --- | --- |
| `sharedLogic/src/test/kotlin` | Use `kotlin.test` and coroutine test scopes for shared rules and fake ports. Run `./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest` for host evidence such as [queue ordering](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/player/PlaybackQueueTest.kt) or [update eligibility and cancellation](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/update/CheckForAppUpdateTest.kt). |
| `androidApp/src/test/kotlin` | Run a focused app host test such as `./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest --tests 'com.amwolfstein.sistrum.update.AppUpdateViewModelTest'` for [update state and persistence ordering](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/update/AppUpdateViewModelTest.kt). Host tests need the host JNI libraries (`-PlyricsHostLibrary` and `-PhostJniDir`). |
| `androidApp/src/androidTest/kotlin` | Compose instrumentation covers interactions such as [navigation](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/AppNavigationTest.kt). Device or emulator execution requires an authorized ARM64 device; the device suite ran on a connected Android 15 ARM64 phone for the M002 local verification pass. |
