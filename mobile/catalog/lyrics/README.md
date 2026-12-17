# Lyrics

The mobile player shows a lyric from local files, embedded tags, or a provider lookup saved on the device. Shared Kotlin code prepares the selected lyric and computes its timeline. Android owns source selection, storage, and fullscreen rendering. There is no desktop-synced lyric source. [Shared preparation](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/PrepareLyrics.kt) · [LyricsLibraryService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsLibraryService.kt) · [MainActivity](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt)

## Platform status

| Capability | Shared | Android |
| --- | --- | --- |
| Source selection | Lyric model and provider lookup | Prefer local lyrics setting, local sidecar/embedded lookup, cached provider row, automatic provider fetch |
| Find Lyrics | Plugin search and lyric validation | Compose search and preview |
| Timed playback | Format detection, line groups, focus, and auxiliary tracks | Compose renders the shared timeline |
| Provider cache | Track ID and lyric fields | Room lyrics table |

## Ownership and data flow

| Component | Responsibility |
| --- | --- |
| Shared `LyricsPluginService` | Queries enabled providers and ranks returned variants. Format and provider priority affect future lookups. [Plugin service](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginService.kt) |
| Shared `PrepareLyrics`, `LyricsTimeline`, `LyricsAuxiliaryTracks` | Prepare plain or timed content, resolve the playing and focused groups from playback time, and expose translation and romanization choices. [Preparation](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/PrepareLyrics.kt) · [Timeline](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsTimeline.kt) · [Auxiliary tracks](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsAuxiliaryTracks.kt) |
| Android `PlaybackService` and `LyricsLibraryService` | Observe the active track, choose which lyric to show, and run provider lookup. Fullscreen prepares the selected lyric off the UI thread. [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt) · [LyricsLibraryService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsLibraryService.kt) · [Lyrics panel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerLyricsPanel.kt) |

## Shared contract

### Format preparation

An explicit format selects its parser. Untagged content checks for a TTML root, then Lyricify headers and numeric timing signatures, then tries the LRC family. LRC and SPL share a parser. TTML has its own parser. YRC, QRC, Lyricify Lines (LYL), Lyricify Syllable (LYS), and Lyricify Quick Export (LQE) use the additional parser. Plain text displays without timing. Untagged non-TTML content with no usable timed span falls back to plain text. Blank content, content over 1 MiB in UTF-8, malformed TTML, and timed formats without a usable span are invalid. For example, untagged `First phrase` displays as text, while the same content tagged LRC is invalid. An untagged TTML document with a timed `<p>` can play even without an Apple lyric key. [Preparation](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/PrepareLyrics.kt) · [Extended format detection](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/AdditionalLyricsParser.kt) · [Parser and preparation examples](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/lyrics/LyricsTimelineTest.kt)

The prepared timeline enables a left-to-right karaoke fill for word-timed TTML, SPL and untagged LRC-family lyrics with word timing, and timed YRC, QRC, LYS, and LQE. Explicit LRC and LYL highlight by line. For example, `[00:01.00]Hi [00:01.50]there[00:02.00]` prepares a word-timed SPL row from 1 to 2 s. Saving those bytes with an explicit LRC format switches the row to line highlighting. [Preparation](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/PrepareLyrics.kt) · [Format fixtures](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/lyrics/AdditionalLyricsParserTest.kt)

### Timeline and auxiliary tracks

Each row represents a line group or an instrumental interlude. In TTML, an immediately following background vocal joins a single lead line in the same group. In other formats it joins when it shares the lead start or begins before the lead ends. A short gap can hold the previous highlight. A gap of at least 7 s, measured from the latest end of the preceding groups, gets an interlude row. For example, if overlapping groups end at 11 s and 13 s and the next group starts at 20 s, the interlude spans 13–20 s and lights one more dot at 17, 18, and 19 s. [Timeline](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsTimeline.kt) · [Timing fixtures](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/lyrics/LyricsTimelineTest.kt)

Translations and romanizations come from the lyric content. TTML can carry them in the head or inline, LRC can attach follow-up translations, and LQE can match auxiliary sections by line start. The shared model groups options by language code or by numbered untagged slot. The player can show one translation and one romanization at a time. For example, a selected Vietnamese translation appears only under lines that carry that translation. Word-aligned romanization appears under its corresponding words when the row has word timing. [TTML parser](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/TtmlLyricsParser.kt) · [LRC parser](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LrcLyricsParser.kt) · [LQE fixtures](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/lyrics/AdditionalLyricsParserTest.kt) · [Auxiliary track IDs](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsAuxiliaryTracks.kt)

## Behavior

### Source selection and automatic lookup

**Prefer local lyrics** is on by default in **Settings → Integration → Lyrics → Local lyrics**. Local lookup checks the track's folder and its optional lyrics subfolder when enabled, then an optional dedicated lyrics folder chosen through the system folder picker, in the user's format order; embedded tag lyrics are used when no sidecar exists. A cached provider lyric is used when prefer-local is off, or as a fallback when no local lyric is available. When no cached provider lyric is selected, automatic lookup runs through the enabled Lua providers and caches the first accepted result for the current track; if lookup fails or returns nothing, a local lyric remains the fallback. If a selected lyric fails preparation, the panel shows Invalid Lyrics. [LyricsLibraryService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsLibraryService.kt) · [SafLocalLyricsFiles](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/SafLocalLyricsFiles.kt) · [LyricsLibraryViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LyricsLibraryViewModel.kt)

```mermaid
sequenceDiagram
    autonumber
    actor Listener
    participant Player as Playback lyrics state
    participant Local as Local lyrics files and embedded tag
    participant Service as LyricsLibraryService
    participant Plugins as LyricsPluginService

    Listener->>Player: Play a track
    Player->>Service: resolve(trackId)
    Service->>Local: Read sidecar files or embedded lyric
    alt Prefer local and local lyric found
        Service-->>Player: Show local lyric
    else Cached provider lyric available and local not preferred
        Service-->>Player: Show cached provider lyric
    else No cached provider lyric selected
        Service->>Plugins: Fetch with library metadata
        alt Playable provider variant returned
            Plugins-->>Service: Lyric with format and credit
            Service->>Service: Cache if still current
            Service-->>Player: Show provider lyric
        else Lookup fails or returns no playable variant
            Service-->>Player: Show local fallback or unavailable
        end
    end
```

Lookup is attempted once while the same track stays eligible. A track change or a new selection cancels that lookup and allows a later attempt. **Refresh Lyrics** forces a fresh resolution for the current track. [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt)

### Find Lyrics

Open Find Lyrics from the fullscreen track menu. The search starts with the title and first credited artist. A blank title disables search. Both terms are trimmed, and an edit to either drops the original ISRC while retaining the track's album and duration for the query. For example, changing `Song` to `Song (Live)` lets the provider match the entered terms without the studio recording's ISRC. Ranked candidates show the provider and format and open a rendered or numbered source preview. Select is enabled when preparation succeeds. Saving replaces the provider row for the sheet's track ID and applies immediately if that track is still loaded; the sheet also offers saving a sidecar beside the track. If the track has left the library, saving fails and the sheet shows the error. [AndroidLyricsService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/AndroidLyricsService.kt) · [Find lyrics preview](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/FindLyricsPreviewContent.kt)

### Fullscreen playback

The panel can show loading, lyrics unavailable, invalid lyrics, plain text, or synced rows. In follow mode the focused row stays near the top and neighboring rows fade and blur with distance. Line-timed active rows scale to 1.06, duet lines align to the trailing edge, and background vocals use smaller text. A scroll gesture browses at full emphasis, and following resumes after three idle seconds. Nearby follow transitions use staggered critically damped springs when motion is enabled. For example, with playback paused, tapping a timed row seeks to the first line's start. The Playback settings' Lyrics Glow defaults to on and adds a glow to the sung region when supported. Credit appears after the lyric, and only HTTP and HTTPS links are tappable. [Lyrics panel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerLyricsPanel.kt) · [Row rendering](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerLyricLine.kt) · [Credit](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/LyricsCreditText.kt)

The language button appears when auxiliary tracks are available. Selecting the checked option clears it. Selections live with the fullscreen presentation and carry across tracks while that presentation stays open. For example, when the next track offers the same chosen language, its matching lines display that translation. Fullscreen control auto-hide and the optional screen-awake hold follow the [player UI contract](../player-ui/README.md). [Fullscreen](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayer.kt) · [Language menu](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerLyricsPanel.kt)

## Android

The focused row sits 40 dp from the top in the regular lyrics layout and 24 dp in Square, capped at half the available height. The nominal fades are 32 dp and 16 dp at the top respectively, and 96 dp at the bottom, capped to fit. For example, the Square layout keeps the focused row below the shorter top fade. Room flows drive source changes, and the lookup is tied to the current track and eligibility in Compose. [Lyrics panel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerLyricsPanel.kt) · [Lyrics preferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPreferences.kt)

## Persistence and lifecycle

The local library database stores one saved lyric per track ID with content, source, explicit format when known, credit, and a manual/automatic marker. An automatic save inserts only if absent and only while the track still matches the lookup metadata. A manual Find Lyrics save replaces the provider row. For example, if Find Lyrics saves while an automatic fetch is in flight, the provider result cannot overwrite that choice. Metadata edits clear the cached automatic provider lyric while keeping embedded tag lyrics and explicit manual selections. Removed tracks lose their provider rows. Previously saved rows for tracks still in the library remain available offline when provider settings change. Existing legacy provider rows keep their source and content; playback detects their format when none is stored. Local lyrics settings live in the app's `app_settings` row; `lyrics_glow` lives in the `lyrics` DataStore. [LocalLibraryRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalLibraryRepository.kt) · [Room schema](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalSchema.kt) · [LyricsPreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPreferences.kt)

## Invariants

- Choose sources and track the current selection by stable library track ID. For example, a candidate saved for track A after playback advances to B updates A's cache and leaves B's panel alone.
- Preserve stored format and credit through lookup, preview, and playback. For example, explicit LRC stays line-timed even when the same text would use word timing as untagged input.
- Keep automatic insertion and manual replacement inside the active-track transaction. For example, a lookup completing after the track is removed cannot reintroduce a provider row for it.

## Verification

With the [mobile build prerequisites](../build-and-release/README.md), run the focused suites from the repository root for changes to preparation, source resolution, or rendering:

```sh
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest \
  --tests 'com.amwolfstein.sistrum.lyrics.*'
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest \
  --tests 'com.amwolfstein.sistrum.lyrics.AndroidLyricsIntegrationTest' \
  --tests 'com.amwolfstein.sistrum.lyrics.LyricsSourceTest' \
  --tests 'com.amwolfstein.sistrum.parity.lyrics.*' \
  --tests 'com.amwolfstein.sistrum.ui.navigation.FullScreenLyricsPresentationTest'
```

Shared fixtures cover format detection, invalid input, background vocals, overlap, and auxiliary timing. Android host tests cover search terms, local sidecar resolution, and presentation timing. Android instrumented coverage exercises Room migration and cache races; the device suite ran on a connected Android 15 ARM64 phone for the M002 local verification pass. [Shared timeline tests](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/lyrics/LyricsTimelineTest.kt) · [Android Room tests](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/lyrics/ProviderLyricsStoreTest.kt) · [Android presentation tests](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenLyricsPresentationTest.kt)
