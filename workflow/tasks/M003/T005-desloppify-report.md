# M003-T005 — Desloppify report

- Author: Ptah. Date: 2026-12-17. Base: `main` at `947a7d6` (T004).
- Report only: no app code changed and no fixes applied. This file is the only repo change; the user picks findings by number and fixes happen later.
- Scope: shipped production app source only:
  - `mobile/androidApp/src/main/kotlin` (304 Kotlin files)
  - `mobile/sharedLogic/src/main/kotlin` (31 Kotlin files)
  - `mobile/androidApp/src/main/cpp` (7 C/C++/header files)
- Excluded: tests (`src/test`, `src/androidTest`), `workflow/`, Gradle/build outputs (`build/`, `.gradle/`, `.cxx/`, `.kotlin/`), vendored native trees (`mobile/NativeAnalysis`, `NativeLua`, `NativeTagLib`), generated assets/resources, bundled Lua plugins, release scripts/tools, docs and catalog.

## How the scan was run

The workflow's bundled `desloppify 1.0` was run on a temporary read-only copy of the production source trees under `/tmp/opencode/m003-t005/`, so no `.desloppify/` state, query files or badges were created in the repo. Temporary copies and state were removed after the report.

The bundled `workflow/runtime/desloppify-venv` contains only `desloppify` and `pip` (no optional `tree-sitter`). To let the tool use its tree-sitter phases (function extraction, import analysis, AST smells, cohesion, unused imports, signature analysis), the scan reused the tree-sitter packages already bundled in the workflow's CGC environment (`workflow/runtime/venv/lib/python3.14/site-packages`) through `PYTHONPATH`. No packages were downloaded and nothing in `workflow/` was modified.

Exact commands:

```bash
REPO=/home/amwolfstein/Documents/GitHub/Sistrum
TS="$REPO/workflow/runtime/venv/lib/python3.14/site-packages"
BIN="$REPO/workflow/runtime/desloppify-venv/bin/desloppify"

# androidApp Kotlin (temporary copy of mobile/androidApp/src/main/kotlin)
cd /tmp/opencode/m003-t005/work-app
PYTHONPATH="$TS" DESLOPPIFY_ROOT="$PWD" DESLOPPIFY_NO_BADGE=true \
  "$BIN" --lang kotlin scan --path mobile/androidApp --profile objective --no-badge

# sharedLogic Kotlin (temporary copy of mobile/sharedLogic/src/main/kotlin)
cd /tmp/opencode/m003-t005/work-shared
PYTHONPATH="$TS" DESLOPPIFY_ROOT="$PWD" DESLOPPIFY_NO_BADGE=true \
  "$BIN" --lang kotlin scan --path mobile/sharedLogic --profile objective --no-badge

# native C++ (temporary copy of mobile/androidApp/src/main/cpp)
cd /tmp/opencode/m003-t005/work-cxx
PYTHONPATH="$TS" DESLOPPIFY_ROOT="$PWD" DESLOPPIFY_NO_BADGE=true \
  "$BIN" --lang cxx scan --path mobile/androidApp/src/main/cpp --profile objective --no-badge
```

### Tool limitations / not analyzed

- **ktlint not installed:** the `ktlint_violation` detector was skipped for Kotlin, so formatting/style violations were not checked.
- **jscpd/npx not installed:** boilerplate duplication detection was skipped. The tree-sitter duplicate-function detector did run.
- **cppcheck not installed:** the C++ lint detector was skipped and C++ security fell back to regex heuristics only. C++ `compile_commands.json` lives under build output (`.cxx/`) and was intentionally not passed.
- **Subjective review not run:** the 20 subjective dimensions were left unassessed and scored 0. The tool's strict/overall scores are therefore not meaningful quality scores; see raw totals below.
- **Android resources/XML, Gradle scripts, Lua plugins, shell/JS scripts and docs** were not in scope.
- **Kotlin orphan/test-coverage detectors are unreliable in this setup** and their findings were dropped as false positives (details below).

### Raw tool totals

| Scan | Production files | Raw issues | Tool objective | Tool strict |
| --- | ---: | ---: | ---: | ---: |
| androidApp Kotlin | 304 | 638 | 79.9 / 100 | 20.0 / 100 |
| sharedLogic Kotlin | 31 | 61 | 60.6 / 100 | 15.1 / 100 |
| native C++ | 7 | 13 | 51.4 / 100 | 12.8 / 100 |

Raw counts include the dropped false positives below. Objective scores are depressed by those false positives; strict/overall scores are depressed by unassessed subjective dimensions. Do not use these numbers as a quality baseline without fixing the tool gaps.

## Findings at a glance

| # | Finding | Where | Why it matters | Effort | Risk | Recommended |
| ---: | --- | --- | --- | --- | --- | --- |
| 1 | Copy-pasted composer/genre UI stack | 8 files under `ui/components` and `ui/screens` | The same UI is maintained in four near-identical pairs, so fixes and design changes can drift between composers and genres. | medium | low | yes |
| 2 | `PlaybackService` is a god class | `player/PlaybackService.kt` | A 2,965-line service with 114 methods and a 316-line `onCreate()` is hard to change without breaking playback. | large | high | yes |
| 3 | Giant `MainActivity.onCreate()` | `MainActivity.kt` | One 679-line function mixes lifecycle, state, navigation and UI, making regressions hard to spot. | large | medium | yes |
| 4 | Giant Compose root functions | `App.kt`, `ui/navigation/AppDestinationContent.kt` | Two root composables of 712 and 687 lines are hard to read, test and extend safely. | large | medium | yes |
| 5 | Giant legacy migration function | `library/storage/LegacySyncConversion.kt` | The 487-line `migrate()` has high complexity and no direct tests, so refactoring risks user-data migration. | large | high | no |
| 6 | `LocalLibraryRepository` has too many responsibilities | `library/storage/LocalLibraryRepository.kt` | 1,267 lines and 24 disconnected function clusters mix folders, tracks, artwork, lyrics, search and playback queries. | large | medium | yes |
| 7 | `LocalAnalysisRepository` mixes unrelated analysis concerns | `library/storage/LocalAnalysisRepository.kt` | 14 disconnected function clusters combine settings, feature storage, progress, mood statistics and similarity queries. | medium | medium | yes |
| 8 | `LibraryTracksViewModel` mixes table state and playback actions | `ui/screens/LibraryTracksViewModel.kt` | 10 disconnected clusters combine column/sort/filter state with queue and playback start logic. | small | low | yes |
| 9 | 74 genuinely unused imports | 25 files under `androidApp` | Dead imports add noise and slow reading; this is a safe mechanical cleanup. | small | low | yes |
| 10 | Overloaded flat UI directories | `ui/screens`, `ui/components`, `ui/navigation`, `player` | 59, 57, 27 and 22 files sit in single folders, but moving files is high churn for little user benefit. | large | medium | no |
| 11 | Native FFmpeg player file is large and low-cohesion | `androidApp/src/main/cpp/ffmpeg_player.cpp` | One 671-line file mixes decoding, buffering, rendering, audio output and JNI entry points, with reduced C++ tooling coverage. | medium | medium | no |
| 12 | Large sharedLogic lyric parsers | `sharedLogic/.../lyrics/TtmlLyricsParser.kt`, `LyricsXml.kt` | 613 and 509 lines are harder to review, though tests exist and no duplication or dead imports were found in sharedLogic. | medium | low | no |

## Finding details

### 1. Copy-pasted composer/genre UI stack (verified)

- Tool found two near-duplicate function pairs: `ComposerContextMenu` vs `GenreContextMenu` (98% duplicate, 47 LOC each) and `ComposerRow` vs `GenreRow` (96% duplicate, 47 LOC each).
- Manual diff confirmed the context menus differ only in function name, KDoc and import order; the rows differ only in function name and one `contentDescription` string (`composer_row_open` vs `genre_row_open`).
- Manual verification also found the same pattern in two more pairs the tool did not flag: `ComposerDetailsContent.kt` vs `GenreDetailsContent.kt` (135 lines each, 84.4% similar) and `LibraryComposersContent.kt` vs `LibraryGenresContent.kt` (110 lines each, 72.7% similar).
- Call sites: `ComposerDetailsContent` / `GenreDetailsContent`, `LibraryComposersContent` / `LibraryGenresContent`, plus row tests `ComposerRowTest` / `GenreRowTest`.
- Suggested fix: extract shared composables parameterized by labels/content descriptions (or a small collection model) and keep the existing screen-level test tags and strings. Start with the row and context-menu pairs (small), then the details/list screens (medium).

### 2. `PlaybackService` is a god class (verified)

- File: `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt` (2,965 LOC).
- Tool: 114 methods / 2,861 LOC in class, complexity score 711, nesting depth 5, longest function 316 LOC. Verified `onCreate()` spans lines 246-561.
- 17 test files under `mobile/androidApp/src/test` reference `PlaybackService` or `PlaybackServiceCommandTest` scenarios.
- Suggested fix: split cohesive collaborators (queue/state persistence, audio focus/route handling, notifications/media session, command handling) behind a smaller service facade. Keep existing tests as the safety net; do this as a dedicated task, not mixed with feature work.

### 3. Giant `MainActivity.onCreate()` (verified)

- File: `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt` (1,367 LOC).
- Tool: 30 methods / 1,205 LOC in class, complexity score 1831, longest function 679 LOC, cyclomatic complexity 32. Verified `onCreate()` spans lines 417-1095.
- 9 test files reference `MainActivity`.
- Suggested fix: move the large `setContent` tree and wiring into smaller composables/state holders and keep `onCreate()` for Android lifecycle setup only.

### 4. Giant Compose root functions (verified)

- `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/App.kt`: `App()` spans lines 156-867 (712 LOC); tool complexity 1940, nesting depth 8, cyclomatic complexity 31; file is 873 LOC.
- `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/AppDestinationContent.kt`: `AppDestinationContent()` spans lines 126-812 (687 LOC); tool complexity 1821; file is 827 LOC.
- Suggested fix: extract destination routing, overlays/dialogs and fullscreen player wiring into focused composables/state holders, starting with `AppDestinationContent` or `App` in separate changes.

### 5. Giant legacy migration function (verified, not recommended now)

- File: `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LegacySyncConversion.kt` (945 LOC).
- Tool: `migrate()` spans lines 57-543 (487 LOC), complexity score 1311, cyclomatic complexity 60.
- No test file directly references `LegacySyncConversion`.
- Recommendation: leave alone unless the legacy migration path is being changed. If it is, add characterization tests around the migration first; the high risk outweighs the readability benefit today.

### 6. `LocalLibraryRepository` has too many responsibilities (verified)

- File: `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalLibraryRepository.kt` (1,267 LOC).
- Tool: 69 methods / 1,197 LOC, complexity score 215, 24 disconnected function clusters (98 functions). Verified methods span folders/bookmarks, track persistence and metadata edits, artwork, lyrics plugin settings/preferences, search indexing, mood-radio queries and playback track queries.
- 36 test files under `mobile/androidApp/src/test` reference `LocalLibraryRepository`.
- Suggested fix: split by domain (tracks/metadata, artwork, lyrics, search, playback queries) behind the existing repository facade so callers stay unchanged.

### 7. `LocalAnalysisRepository` mixes unrelated analysis concerns (verified)

- File: `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalAnalysisRepository.kt` (439 LOC).
- Tool: 23 functions, 14 disconnected function clusters. Verified it combines analysis settings, pending/track state, feature persistence, progress/failures, mood/percentile data and similarity/gain queries.
- 4 test files reference `LocalAnalysisRepository` (`AnalysisServiceParityTest`, `AnalysisTestSupport`, `NormalizationParityTest`, `SmartPlaylistParityTest`).
- Suggested fix: split settings/progress state, feature storage and similarity/gain queries into smaller collaborators with the same public interface.

### 8. `LibraryTracksViewModel` mixes table state and playback actions (verified)

- File: `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryTracksViewModel.kt` (244 LOC).
- Tool: 20 functions, 10 disconnected function clusters. Verified methods include sort/column/table option updates, filter query, retry, and `playTrack` / `playHomeTrack` / `playAll` / `playFromQueue`, plus top-level filter/sort helpers.
- 4 test files reference `LibraryTracksViewModel`.
- Suggested fix: move table layout/sort/filter state into a small state holder or pure functions and keep the ViewModel focused on screen state and playback requests.

### 9. 74 genuinely unused imports (verified)

- Tool flagged 221 unused imports in `androidApp`; 147 were false positives and excluded (see below), leaving **74 real unused imports across 25 files**.
- Top files: `AppDestinationContent.kt` (16), `FullScreenPlayerLyricsPanel.kt` (7), `MainActivity.kt` (6), `StackPageLayout.kt` (6), `ArtistArtworkContent.kt` (6), `PlaybackSettingsContent.kt` (4), `AlbumContextMenu.kt` (3), `FloatingNavigationBar.kt` (3), `MiniPlayer.kt` (3), `App.kt` (2), `GeneralContent.kt` (2), `IntegrationContent.kt` (2), `MetadataEditContent.kt` (2), plus 12 files with one each (`ArtistArtworkPluginService`, `LegacySyncConversion`, `LocalPlaybackLibrary`, `PlaybackService`, `PlaylistRow`, `TrackRow`, `AppearanceContent`, `CreatePlaylistDialog`, `InsightComponents`, `LocalTrackModels`, `PlaylistDetailsViewModel`, `SmartPlaylistEditorSheet`).
- Samples verified outside imports: `MainActivity` has zero body occurrences of `rememberUpdatedState`, `combine`, `collectLatest`, `Job`, `flowOf`, `PlaybackLibraryEvents`; `AppDestinationContent` has zero body occurrences of all 16 flagged names.
- Suggested fix: remove the verified imports only; do not remove `getValue`/`setValue` or aliased `AirmedyLog as Log` imports flagged by the tool.

### 10. Overloaded flat UI directories (verified, not recommended now)

- Tool flagged 6 overloaded directories in `androidApp`:
  - `ui/screens`: 59 files, 0 child dirs
  - `ui/components`: 57 files, 0 child dirs
  - `com/amwolfstein/sistrum`: 7 files, 10 child dirs
  - `library`: 1 file, 10 child dirs
  - `ui/navigation`: 27 files, 0 child dirs
  - `player`: 22 files, 0 child dirs
- Verified counts match the tree. Recommendation: skip for now; moving 100+ files creates churn and merge conflicts without changing behavior. If touched, do it per feature area, not as a repo-wide move.

### 11. Native FFmpeg player file is large and low-cohesion (verified, not recommended now)

- File: `mobile/androidApp/src/main/cpp/ffmpeg_player.cpp` (671 LOC).
- Tool: large file, 8 disconnected function clusters (20 functions). Verified it contains decode/ring-buffer helpers, render/output/AAudio code and JNI exports (`Create`, `Open`, `Prepare`, `BeginCrossfade`, etc.).
- C++ lint (`cppcheck`) is unavailable, and security analysis fell back to regex heuristics, so the tool coverage is reduced.
- Recommendation: leave alone unless changing audio playback; if changed, split pure buffer/render helpers from JNI/AAudio code and keep the existing host/device playback tests green.

### 12. Large sharedLogic lyric parsers (verified, optional)

- `mobile/sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/TtmlLyricsParser.kt` (613 LOC) and `LyricsXml.kt` (509 LOC).
- `TtmlLyricsParser` calls `LyricsXmlReader.parse` and uses `LyricsXmlNode` types; two test files reference `TtmlLyricsParser` (`LyricsParserTest`, `LyricsParserParityTest`).
- The sharedLogic scan found no duplicate clusters, no unused imports and no other real findings after false positives were dropped.
- Recommendation: optional; only worth splitting if lyric parser changes become frequent.

## Other structural findings (not numbered above)

The androidApp scan reported 52 large/complex file findings. Beyond findings 2-6 above, 14 more files are at least 500 LOC:

`LibraryService.kt` (1,206), `LocalLibraryDao.kt` (1,157), `LocalSchema.kt` (749), `FullScreenPlayerLyricsPanel.kt` (744), `LivingArtworkBackground.kt` (716), `SmartPlaylistEditorSheet.kt` (657), `LibraryPlaylistsViewModel.kt` (651), `LibrarySettingsContent.kt` (645), `FullScreenPlayer.kt` (622), `FullScreenPlayerQueuePanel.kt` (584), `AnalysisService.kt` (567), `MetadataEditTransaction.kt` (556), `MiniPlayer.kt` (556), `PlaybackSettingsContent.kt` (526). The tool also flagged 32 smaller files for high complexity (for example `LyricsPluginCards.kt`, `TrackContextMenu.kt`, `PlaylistDetailsContent.kt`, `ArtistArtworkContent.kt`, `StackPageLayout.kt`, `FloatingNavigationBar.kt`, `InsightContent.kt`, `LibraryVirtualList.kt`). These are lower-priority variations of the same size/complexity theme and are not separately numbered.

## Checked and dropped (false positives)

| Tool finding | Raw count | Why dropped |
| --- | ---: | --- |
| Orphaned files | 337 (304 app + 29 sharedLogic + 4 C++) | The Kotlin resolver flagged every scanned file as zero-importers, including `MainActivity.kt` and `App.kt` (Android manifest entry points); C++ JNI exports are entry points too. Verified manifest activity/services and cross-file references, so all are false positives. |
| Untested modules | 86 (50 app + 29 sharedLogic + 7 C++) | Test coverage counted 3,733 production files for a 304-file scan and 335 for a 31-file scan, and flagged files with direct tests (for example `PlaybackService` has 17 test-file references, `LocalLibraryRepository` 36, `TtmlLyricsParser` 2). The detector is mis-scoped in this setup; no test-gap claim is made. |
| Hardcoded secret | 1 (sharedLogic `LyricsXml.kt:419`) | `private const val Token = "[\\p{L}\\p{N}_:.·-]+"` is a regex fragment for DTD tokens, not a credential. Dropped. |
| Unused imports | 147 of 221 | 133 are `getValue`/`setValue` imports in files that use delegated properties (`by remember`, `by mutableStateOf`, etc.), which Kotlin requires implicitly; 14 are `AirmedyLog as Log` alias imports where the alias is used. The remaining 74 are real and listed in finding 9. |

## Files changed and cleanup

- Only change in the repo: this report at `workflow/tasks/M003/T005-desloppify-report.md` (untracked, uncommitted).
- No app code modified, no fixes applied, no tests run, no device tests, no full lint, no commit/push/staging, no T006 started.
- All desloppify state/caches were kept under `/tmp/opencode/m003-t005/` and removed; no `.desloppify/`, `query.json`, state files or `scorecard.png` remain in the repo.
