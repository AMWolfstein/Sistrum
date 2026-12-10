# Lyrics parsing and timeline (`D-LYR`)

Sources: `Airmedy/Domain/Lyrics/*`, `Airmedy/Application/Lyrics/*`,
`Airmedy/Infrastructure/Lyrics/*` (TTMLLyricsParser 800, LrcLyricsParser 302,
DurationLyricsParser, LyricifyLinesParser, LyricifySyllableParser, LyricsText,
LyricsParsingText, NativeLyricsContentParser, FileLocalLyricsStore),
`catalog/lyrics`. Tests: `LyricsParserTests`, `LyricsTimelineTests`,
`KaraokeLyricsTextTests`, `LyricsAuxiliaryTracksTests`.

## Source selection

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LYR-01 | Lyrics resolution order: local sidecar files, embedded tags, then enabled providers in preference order. Preferences are read from DB settings, not per-view state. | `Application/Lyrics/LyricsService.swift`; `catalog/lyrics` | MUST. |
| D-LYR-02 | Sidecars are files with the **same basename** as the audio file (case-sensitive on macOS by default but must be extension-matched), with recognized lyric extensions. An optional subfolder can be enabled and named. | `FileLocalLyricsStore`; settings `lyrics_subfolder_enabled`, `lyrics_subfolder_name` | MUST. Preserve subfolder semantics. |
| D-LYR-03 | `prefer_local_lyrics` decides whether a local hit short-circuits provider lookup; when false, providers may still be queried and optionally replace the local result. | settings `prefer_local_lyrics`; `LyricsService` | MUST. |
| D-LYR-04 | An explicit lyrics folder can be configured (`lyrics_folder_enabled`, `lyrics_folder_path`, `lyrics_folder_bookmark`). On Android the equivalent is a persisted tree URI, not a bookmark blob. | `SQLiteLyrics.localLyricsSettings` | MUST (contract), MAY (storage format). |
| D-LYR-05 | A provider result saved for a track is persisted and reused; it is invalidated when the track's metadata is edited. | `LyricsService`; `MetadataEditTests.testSaveUpdatesRelationshipsSearchAndClearsLyricsPreservingUserData` | MUST. |
| D-LYR-06 | The current lyric and its loading/failure state live in `PlaybackService`, so all surfaces show the same lyric for the same track. | `PlaybackService`, `catalog/lyrics` | MUST. |
| D-LYR-07 | Timed focus (current line) is computed from the shared playback position on each surface; there is no per-view timer. | `LyricsTimeline`, `catalog/lyrics` | MUST. |

## Formats and parsers

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LYR-08 | Supported lyric formats: `TTML, LQE, LYS, YRC, QRC, SPL, LRC, LYL, PLAIN_TEXT`. PLAIN_TEXT yields lines with no timestamps and empty metadata. | `NativeLyricsContentParser`, `Domain/Lyrics/Lyric.swift` | MUST. |
| D-LYR-09 | Plain-text lines are separated on newlines, trimmed, and empty lines dropped; they are never assigned synthetic timings. | `LyricParseResult`, `NativeLyricsContentParser` | MUST. |
| D-LYR-10 | LRC accepts `[mm:ss.xxx]` and `[mm:ss:xx]` timestamps, multiple timestamps per line, and metadata tags; the maximum accepted timestamp is **999:59.999**. Larger timestamps are rejected/ignored per parser. | `LrcLyricsParser.swift` | MUST. |
| D-LYR-11 | LRC metadata (`ti`, `ar`, `al`, `by`, `offset`, …) is parsed into key/value metadata; `offset` shifts line times and may be negative. | `LrcLyricsParser` | MUST. |
| D-LYR-12 | SPL is parsed by the LRC parser (same timed-line model). | `NativeLyricsContentParser` (`case .lrc, .spl`) | MUST. |
| D-LYR-13 | YRC and QRC are duration formats: each line carries start and end (or duration) plus per-word timing; the parser produces word timings for karaoke. | `DurationLyricsParser.swift` | MUST. |
| D-LYR-14 | Lyricify LYS syllable format: `[lineStart]word(start,duration) …`; `(text)` marks background vocals, `（…）` full-width parentheses also mark background, leading `(Main)`/`(Echo)` markers set duet/role, and untimed text is dropped or timed from the line. Overflowing `Int.max` durations are clamped. | `LyricifySyllableParser`; `LyricsParserTests.testSyllableTimingAndVocalProperties` | MUST. Asserted: `isBG [false,true,false,true]`, `isDuet [true,true,false,false]`, starts `[1000,1100,2100,2200]`, ends `[2000,1900,2300,2400]`. |
| D-LYR-15 | Lyricify "Quick Export" tolerates sparse and repeated auxiliary timestamps; lines are emitted in file order with non-decreasing times. | `LyricsParserTests.testQuickExportMatchesSparseAndRepeatedAuxiliaryTimestamps` | MUST. |
| D-LYR-16 | Lyricify LYL line format yields timed lines without word timings. | `LyricifyLinesParser.swift` | MUST. |
| D-LYR-17 | TTML parsing handles `<p>` with `begin`/`end`, `<span>` word timings, `ttm:role` (background/duet), translations/transliterations, and `itunes:…` metadata; unsupported markup is ignored without failing the whole document. | `TTMLLyricsParser.swift` (800 lines) | MUST. This is the largest parser and the main parity risk. |
| D-LYR-18 | A TTML document with no timed `<p>` yields an empty timed result (not an error); a malformed XML document is an error surfaced as provider failure. | `TTMLLyricsParser` | MUST. Distinguish "no lyrics" from "broken payload". |
| D-LYR-19 | The content parser strips comments, CDATA wrappers, processing instructions, DOCTYPE, and all tags not in the block-element set before text parsing; block elements (`tt, head, body, div, styling, layout, metadata, iTunesMetadata, translations, translation, transliterations, transliteration`) act as line separators. | `NativeLyricsContentParser.swift` | MUST. |
| D-LYR-20 | Parse result carries ordered lines plus metadata; a line has `startTime`, `endTime`, `words[]`, `isBG`, `isDuet`; a word has text + start/end. | `Domain/Lyrics/Lyric.swift`, `LyricParseResult.swift` | MUST. Persist the same shape. |
| D-LYR-21 | End time is never before start time; parsers clamp or drop inverted/zero-length intervals consistently. | parsers + `LyricsTimelineTests` | MUST. |

## Timeline and karaoke

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LYR-22 | The active line is the last line whose start ≤ position and whose end > position; a gap yields no active line (the previous line is not kept indefinitely). | `LyricsTimeline`; `LyricsTimelineTests` | MUST. |
| D-LYR-23 | Word highlighting advances by word start/end within the active line; a word with no end uses the next word's start or the line end. | `LyricsTimeline`, `KaraokeLyricsTextTests` | MUST. |
| D-LYR-24 | Seeking backwards updates the active line and word immediately; no animation state leaks across a seek. | `LyricsTimelineTests` | MUST. |
| D-LYR-25 | Auxiliary tracks (translation/transliteration) are matched to main lines by index/time and displayed with the main line, not merged into it. | `LyricsAuxiliaryTracksTests` | SHOULD. |
| D-LYR-26 | Line transitions use a spring animation in the desktop UI; timing thresholds are UI-only and do not affect the active-line computation. | `LyricsLineSpringTests` | MAY. |

## Provider lookup scheduling

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LYR-27 | Provider lookup reads provider order and format order from settings; disabled providers are skipped before any script call. | `LyricsProviderLookup`, `LyricsPluginService` | MUST. |
| D-LYR-28 | Fetch tries the requested formats in preference order and stops at the first non-empty parseable result; search returns candidates ordered by provider preference then format preference. | `LyricsProviderLookup`, `catalog/lyrics-plugins` | MUST. |
| D-LYR-29 | A provider failure (timeout, HTTP error, invalid payload) does not abort the chain; the next provider is tried and the error is remembered for the UI. | `LyricsProviderLookup` | MUST. |
| D-LYR-30 | Provider calls are cancellable; leaving the track or starting a new lookup cancels in-flight work and its HTTP request. | `LuaCallControl`, `LyricsProviderLookup` | MUST. |
