# Insight

Insight shows the local library's size, growth, and audio quality alongside listening history recorded on this device. Android calculates the reports locally from Room library tables and daily listening aggregates. [Listening](../listening/README.md) · [Library](../library/README.md)

## Platform status

| Capability | Shared | Android |
| --- | --- | --- |
| Library and History | ListeningTracker definitions and local data contracts | `InsightViewModel` computes from Room flows and `LocalAnalyticsRepository` |
| Charts | — | Vico timelines with value markers |

## Ownership and data flow

```mermaid
flowchart LR
    A["Local library and playlist projection"] --> B["InsightViewModel and LocalAnalyticsRepository"]
    C["Daily track and attempt totals"] --> B
    D["Range and source selections"] --> B
    B --> E["Library and History cards"]
    E -->|Tap ranked track| F["Playback"]
    E -->|Tap ranked artist| G["Artist detail in Insight"]
```

| Component | Responsibility |
| --- | --- |
| Android | [MainActivity](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt) collects `InsightViewModel.uiState` at the Insight root. The model combines the local library, playlists, and listening flows with the selected ranges and source. [InsightContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/InsightContent.kt) renders the result. [InsightViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/InsightViewModel.kt) · [LocalAnalyticsRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/LocalAnalyticsRepository.kt) |

## Library

Library and History default to seven days. Each section independently offers seven days (`7D`), 30 days (`30D`), and all time (`All`). Changing Library to all time changes its chart to yearly buckets and leaves History on its selected range. [InsightViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/InsightViewModel.kt)

- **Totals and quality.** Track, album, artist, playlist, and file-size totals cover the local library regardless of range. Count playlists from the visible projection and exclude Favorites. For example, Favorites and one visible manual playlist count as one. Quality buckets are lossy, lossless, hi-res, DSD, and unknown. A 24-bit FLAC counts as hi-res and an M4A without codec metadata counts as unknown. [LocalAnalyticsRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/LocalAnalyticsRepository.kt) · [AudioQuality](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/domain/AudioQuality.kt)
- **Growth.** Count local tracks cumulatively by their creation date in local time. Recent ranges show a point for each day through today and carry in the count from before the first visible day. All time groups additions by year. For example, a track added in December and another on January 10 give `[1, 1, 1, 1, 1, 1, 2]` for the seven days ending January 10. A track with an unreadable creation date still counts in the Library totals. [LocalAnalyticsRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/LocalAnalyticsRepository.kt)

## History

- **Source filter.** All devices and This phone are offered. If existing history rows carry another source ID (for example, legacy data preserved from earlier versions), that source appears as an additional device option. An unavailable selection resolves to All devices. For example, history recorded on this phone stays under This phone while legacy rows remain separate. [InsightViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/InsightViewModel.kt) · [LocalListeningRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/LocalListeningRepository.kt)
- **Time, plays, and streak.** Recent activity shows daily buckets with zeroes for missing dates. All time groups recorded activity by month. Recent ranges compare listening time with the preceding window of the same length when that window has positive listening time. The streak counts consecutive positive listening days back from today, or yesterday when today has no listening, and can extend beyond the selected range. For example, 90 seconds on January 8 and 30 seconds on January 9 give 120 seconds and a two-day streak on January 10. With 60 seconds in the preceding week, the comparison is a 100% increase. [InsightViewModelTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/ui/screens/InsightViewModelTest.kt) · [HomeAnalyticsParityTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/listening/HomeAnalyticsParityTest.kt)
- **Outcomes and average.** The outcome breakdown counts completed, skipped, and stopped attempts. Average Session divides attempt listening seconds by the sum of those outcomes, using whole seconds. For example, 90 attempt seconds across one completion and one skip yield a 45-second average. With zero ended attempts, the average is zero. [LocalAnalyticsRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/LocalAnalyticsRepository.kt)
- **Rankings and genres.** History totals include daily rows for removed tracks. Rankings and genres require a match in the local library. Rank tracks by qualified plays, then listening time, then title. Rank artists and genres by credited listening time. Each credited artist or genre receives the track's time, so breakdowns can overlap. The genre chart keeps five named genres and combines the remaining positive time into Other. For example, a removed track's 25 seconds still appear in activity, while its track, artist, and genre are absent from the current breakdowns. [LocalAnalyticsRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/listening/LocalAnalyticsRepository.kt)
- **Ranked items.** Most played tracks shows five rows initially and expands to the available ranking of up to 50. Tapping rank three starts playback at index two in the full ranking, even while the list is collapsed. Tapping a top artist opens the artist detail in the Insight navigation stack. [InsightContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/InsightContent.kt)

## Persistence and refresh

Insight reads existing daily aggregates and the local library. For example, a day can remain visible in all-time History after its raw sessions expire. [Listening persistence](../listening/README.md#persistence-and-lifecycle)

- Room flow changes recompute the state on a background dispatcher while subscribed. For example, a committed listening update can refresh the open History section through its daily stats flow. The Library growth timeline fits the chart width and supports a single data point. [InsightViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/InsightViewModel.kt) · [InsightCharts](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/InsightCharts.kt)

## Verification

Run the focused suite for the affected view model and analytics after [mobile build setup](../build-and-release/README.md).

```sh
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest \
  --tests 'com.amwolfstein.sistrum.ui.screens.InsightViewModelTest' \
  --tests 'com.amwolfstein.sistrum.parity.listening.HomeAnalyticsParityTest' \
  --tests 'com.amwolfstein.sistrum.parity.listening.InsightRefreshPathTest'
```

- Android host tests cover period buckets, source filtering, totals, rankings, refresh, and failure recovery. Compose coverage exercises selectors, ranked-track expansion, and single-point charts. [Host tests](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/ui/screens/InsightViewModelTest.kt) · [Analytics parity tests](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/listening/HomeAnalyticsParityTest.kt) · [Compose tests](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/InsightContentTest.kt)
- With a populated local library, change the two ranges independently, apply a device filter, select a timeline bucket, open a ranked artist, and play a track from the expanded ranking. Check chart descriptions and selectors with TalkBack or large text. The connected device suite ran on an Android 15 ARM64 phone for the M002 local verification pass; the manual TalkBack and large-text check above was not performed.
