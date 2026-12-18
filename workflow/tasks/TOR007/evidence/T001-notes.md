# TOR007-T001 notes

Scope: TOR004 audit report section 4.2 (55 dead declarations), 4.5 (44 unused string keys), 4.6 (2 unused Gradle dependencies), plus Material Symbols subset font regeneration. No test was deleted, disabled or weakened; full dev and prod suites still contain 1203 unit tests. No staging, commit or push was performed.

## Method and baseline
- HEAD before this task: `b6f54e3` (`test(app): fix flaky waits, shared state and skipped tests [TOR006]`). Working tree was clean except untracked `workflow/tasks/TOR007/`.
- Each item was re-verified now with `git grep -w` across tracked production, unit/instrumentation test sources, XML/resources/manifest, C/C++/JNI, Lua/plugin bundles, Gradle scripts and docs; prose comments and UI label text were rejected as references. Deletion was done in small groups and each group was compiled:
  1. Whole dead files + `PlayerFoldingFeature.fullyOccluding`: `:androidApp:compileDevDebugKotlin` green.
  2. Data models/values and simple dead methods: `:androidApp:compileDevDebugKotlin` green.
  3. Remaining declarations + 6 Material Symbols constants: `:androidApp:compileDevDebugKotlin` green; `:androidApp:subsetMaterialSymbolsFont --rerun` green.
  4. 32 unused string keys across 13 `strings.xml` files: `:androidApp:compileDevDebugKotlin` and `:androidApp:processDevDebugResources` green.
  5. Dependency removal: `:androidApp:compileDevDebugKotlin` green.
- Every remaining hit for a deleted symbol was checked to be prose/comment/UI text only; no dedicated test exists for any deleted declaration.

## 4.2 Dead declarations (55 listed: 53 deleted, 2 kept)

| Symbol | Audit location | Status / evidence |
|---|---|---|
| `ArtistArtworkState` | `K/artistartwork/ArtistArtworkPlugins.kt:54` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `LibraryPlaylistRow` | `K/library/model/LibraryModels.kt:53` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `LibraryAnalysisProgress` | `K/library/model/LibraryModels.kt:130` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `ArtworkAssetRow` | `K/library/model/LibraryModels.kt:149` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `AlbumArtworkRevisions.revisions` | `K/library/artwork/AlbumArtwork.kt:15` | Deleted; remaining `revisions` hits are prose comments only. |
| `PlaybackEndReason.Companion.fromWire` | `K/library/listening/ListeningModels.kt:13` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `PlaylistService.previewTrackIDs` | `K/library/playlists/PlaylistService.kt:148` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `LibraryScanNotifications.foregroundInfo` | `K/library/scan/LibraryScanNotifications.kt:66` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `LibraryService.addFavorites` | `K/library/scan/LibraryService.kt:620` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `LibraryService.favoritesChangedExternally` | `K/library/scan/LibraryService.kt:744` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `SearchQuery.expression` | `K/library/search/SearchModels.kt:96` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `SearchQuery.phraseExpression` | `K/library/search/SearchModels.kt:100` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `localNames` (local val)` | `K/library/storage/LegacySyncConversion.kt:139` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `LocalLibraryRepository.reloadRelationships` | `K/library/storage/LocalLibraryRepository.kt:145` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `LocalLibraryRepository.completeLyricsPluginsMigration` | `K/library/storage/LocalLibraryRepository.kt:569` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `SistrumDatabaseIdentity.LegacyRoomSchemaVersion` | `K/library/storage/SistrumDatabaseIdentity.kt:27` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `SistrumStorage.isReady` | `K/library/storage/SistrumStorage.kt:98` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `SistrumLog.wtf` | `K/logging/SistrumLog.kt:51` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `LicenseAssets.Directory` | `K/settings/LicenseAssets.kt:22` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `AppUpdatePreferences.AutomaticChecksPreferenceKey` | `K/update/AppUpdatePreferences.kt:41` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `LyricsLibraryService.selectFolder` | `K/lyrics/LyricsLibraryService.kt:119` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `LyricsLibraryService.playbackContent` | `K/lyrics/LyricsLibraryService.kt:135` | Deleted; remaining hit is a doc comment in PrepareLyrics.kt. |
| `LyricsPreferences.setPreferredSource` | `K/lyrics/LyricsPreferences.kt:42` | KEPT (assignment: report only, do not delete the unwired lyrics-source preference). Zero code/test references re-verified; method left in place. |
| `SettingsDestinationModel.onLyricsSourceChanged` | `K/AppDestinationModels.kt:227` | KEPT (assignment: report only, do not delete the unwired lyrics-source preference). Zero code/test references re-verified; callback field left in place. |
| `LocalPlaybackLibrary.contentUri` | `K/player/LocalPlaybackLibrary.kt:74` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `PlaybackController.playArtist` | `K/player/PlaybackController.kt:101` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `PlaybackController.playGenre` | `K/player/PlaybackController.kt:103` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `PlaybackController.playComposer` | `K/player/PlaybackController.kt:105` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `PlaybackController.shuffleLibrary` | `K/player/PlaybackController.kt:107` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `PlaybackService.DuckedFocusGain` | `K/player/PlaybackService.kt:2859` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `MaterialSymbols.MaskedTransitions` | `K/ui/components/MaterialSymbols.kt:64` | Deleted; subset font regenerated. |
| `MaterialSymbols.Gradient` | `K/ui/components/MaterialSymbols.kt:66` | Deleted; only README prose hit; subset font regenerated. |
| `MaterialSymbols.Reorder` | `K/ui/components/MaterialSymbols.kt:88` | Deleted; only UI label text/test prose hits; subset font regenerated. |
| `MaterialSymbols.Mic` | `K/ui/components/MaterialSymbols.kt:89` | Deleted; subset font regenerated. |
| `MaterialSymbols.Cast` | `K/ui/components/MaterialSymbols.kt:93` | Deleted; only player_cast UI label string value hit; subset font regenerated. |
| `MaterialSymbols.DesktopWindows` | `K/ui/components/MaterialSymbols.kt:108` | Deleted; subset font regenerated. |
| `trackColumnWidths` | `K/ui/components/TrackTable.kt:61` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `TrackTableHeader` | `K/ui/components/TrackTable.kt:69` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `TrackTableRow` | `K/ui/components/TrackTable.kt:122` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `PlayerFoldingFeature.fullyOccluding` | `K/ui/navigation/AdaptivePlayerContent.kt:14` | Deleted; positional constructor calls updated in MainActivity.kt and AdaptivePlayerContentTest.kt (test assertion count unchanged). |
| `QueuePanelRowHeight` | `K/ui/navigation/FullScreenPlayerQueuePanel.kt:541` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `AlbumGroupHeader` | `K/ui/screens/AlbumlessTracks.kt:122` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `LibraryTrack.isLegacyFavorite` | `K/ui/screens/LibraryPlaylistsViewModel.kt:649` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `PlaceholderContent` | `K/ui/screens/PlaceholderContent.kt:13` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `Greeting` | `S/Greeting.kt:3` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `Greeting.greet` | `S/Greeting.kt:6` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `Platform` | `S/Platform.kt:5` | Deleted with Platform.kt whole file; remaining `Platform` hits are README prose/Android SDK wording only. |
| `AndroidPlatform` | `S/Platform.kt:9` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `getPlatform` | `S/Platform.kt:13` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `sayHello` | `S/GreetingUtil.kt:3` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `AlbumGroupActions` | `K/ui/screens/AlbumlessTracks.kt:109` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `ScrollingColumnsReserve` | `K/ui/components/TrackTable.kt:50` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `maxNumberWidth` | `K/ui/components/TrackTable.kt:53` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `TrackTableArtwork` | `K/ui/components/TrackTable.kt:215` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |
| `trackCellText` | `K/ui/components/TrackTable.kt:231` | Deleted (zero production/test/XML/manifest/JNI/Lua/Gradle references re-verified before deletion). |

### Whole files deleted (5)
- `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/TrackTable.kt` (entire file dead; contained `trackColumnWidths`, `TrackTableHeader`, `TrackTableRow`, `ScrollingColumnsReserve`, `maxNumberWidth`, `TrackTableArtwork`, `trackCellText`).
- `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/PlaceholderContent.kt` (`PlaceholderContent`).
- `mobile/sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/Greeting.kt` (`Greeting`, `greet`).
- `mobile/sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/GreetingUtil.kt` (`sayHello`).
- `mobile/sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/Platform.kt` (`Platform`, `AndroidPlatform`, `getPlatform`).

### Additional transitive helper removed
- `PlaybackController.playCollection` (private helper) had only the three deleted listed wrappers (`playArtist`, `playGenre`, `playComposer`) as callers; after removing those it had zero references, so it was deleted with them. No test referenced it. `PlaybackCollectionKind` remains for live collection UI/actions.
- Left untouched outside the 55-row list: `SistrumLog.ASSERT` constant (log facade level constant; `wtf` was removed), and `AppDestination.placeholderRes` plus four `placeholder_*` strings (formerly used only by the deleted `PlaceholderContent`). The audit did not list them; recorded here as follow-up observations rather than expanding this batch. (`playCollection` was removed because it was the private implementation of the listed wrappers; `placeholderRes` is an internal extension that was not listed in 4.2/4.5.)

### Kept by explicit instruction
- `LyricsPreferences.setPreferredSource` and `SettingsDestinationModel.onLyricsSourceChanged` form the unwired lyrics-source preference pair. The assignment says report only and do not delete; both remain unchanged even though they currently have zero call sites. `LyricsSource`, `preferredSource`, and `preferredLyrics` remain as before (`preferredLyrics` is test-referenced).

## 4.5 Unused strings (44 keys audited: 32 removed, 12 kept because tests reference them)
Counts before -> after:
- `mobile/androidApp/src/main/res/values/strings.xml`: 676 -> 644 `<string>` keys (32 removed).
- All 13 `strings.xml` files: 8,043 -> 7,629 string entries (414 copies removed: 32 keys x 13 files minus 2 keys absent in `values-en`; values-en 436 -> 406, other locales 630/631 -> 598/599).
- Audit total for the 44 keys was 565 copies: 414 removed for the 32 unreferenced keys + 151 copies retained for the 12 test-referenced keys.
- No `getIdentifier` dynamic lookup exists; no production/XML/manifest/Lua/JNI/non-Kotlin reference exists for any of the 32 removed keys.

### Removed (32 keys, 414 copies)
`insight_other_devices`, `player_repeat`, `playlists_no_match_title`, `equalizer_band_value`, `equalizer_profile_delete_description`, `playback_normalization_track`, `playback_normalization_album`, `playback_normalization_prevent_clip`, `playback_normalization_target`, `playback_normalization_target_value`, `playback_normalization_mode`, `playback_normalization_mode_track`, `playback_normalization_mode_album`, `playback_normalization_target_minimum`, `playback_normalization_target_maximum`, `lyrics_data_sources`, `lyrics_preferred_source`, `lyrics_source_auto_fetch`, `artist_artwork_description`, `track_context_menu_title`, `tracks_count`, `player_layout_square`, `player_layout_wide`, `player_posture_normal`, `player_posture_tabletop`, `player_posture_book`, `normalization_title`, `home_welcome`, `home_ready`, `home_discover`, `home_empty_title`, `home_empty_description`.

### Kept because tests use them (12 keys, 151 copies)
- `appearance_language_desc`, `appearance_theme_desc` - `src/test/.../parity/settings/SettingsTranslationParityTest.kt:20`.
- `playlist_pinned_section` - `src/androidTest/.../parity/playlists/PlaylistEditorDeviceTest.kt:206`, `SettingsTranslationParityTest.kt:73-74`.
- `about_sponsor` - `src/androidTest/.../AppNavigationTest.kt:507`.
- `about_open_data_folder` - `SettingsDeviceTest.kt:106`, `SettingsTranslationParityTest.kt:26`.
- `about_data_folder_unavailable` - `SettingsTranslationParityTest.kt:26`.
- `track_table_columns`, `track_table_compact` - `LibraryScreensDeviceTest.kt:144-145`.
- `home_empty_action` - `LibraryScreensHostTest.kt:286`.
- `home_tab_overview` - `HomeNavigationHostTest.kt:74`, `LibraryScreensHostTest.kt:295`.
- `home_tab_analytics` - `HomeNavigationHostTest.kt:73`, `LibraryScreensHostTest.kt:296`.
- `library_no_tracks` - `LibraryScreensHostTest.kt:311`.

## 4.6 Dependencies
- Removed direct dependency `implementation(libs.androidx.graphics.shapes)` (`androidx.graphics:graphics-shapes`) from `mobile/androidApp/build.gradle.kts`; no `androidx.graphics.shapes`/`RoundedPolygon` usage exists in production or tests. Also removed its catalog library alias/version from `mobile/gradle/libs.versions.toml`.
- Removed direct dependency `implementation(libs.compose.lucideIcons)` (`com.composables:icons-lucide-android`) from `mobile/androidApp/build.gradle.kts`; no `com.composables`/`icons.lucide` usage exists. Also removed its catalog alias/version from `mobile/gradle/libs.versions.toml`.
- Kept `com.caverock:androidsvg-aar` (`implementation(libs.androidsvg)`) as required for Markwon `ImagesPlugin` runtime SVG decoding in `ReleaseNotesMarkdown.kt`. Catalog entry remains.
- No `libs.androidx.graphics.shapes` / `libs.compose.lucideIcons` or module-coordinate references remain.

## Material Symbols font
- Removed 6 unreferenced constants from `MaterialSymbols.kt`: `MaskedTransitions`, `Gradient`, `Reorder`, `Mic`, `Cast`, `DesktopWindows` (test-only `PlayCircle` and `Power` kept). Current constants: 68 (74 before including the 6 removed).
- Regenerated `mobile/androidApp/src/main/res/font/material_symbols_rounded.ttf` via `:androidApp:subsetMaterialSymbolsFont --rerun`: **144,676 -> 133,732 bytes** (SHA-256 after: `9be7e5967a3c4c4765fb9cebc6fda270fef27c9acc2e452d31fe4d13758a7ece`). The font file is gitignored/generated by `preBuild`; the task ran successfully.

## 4.4 adjacent no-op
- `LegacySyncConversion.kt` dead local `localNames` and comment-only `if (sync_playlists || playlist_mutations)` branch (5 lines) removed with the listed local variable. The surrounding `local_playlists` import query remains unchanged.

## Verification
- `:androidApp:compileDevDebugKotlin`: green after each deletion group.
- `:androidApp:compileDevDebugUnitTestKotlin` and `:androidApp:compileDevDebugAndroidTestKotlin`: green.
- `:androidApp:testDevDebugUnitTest` (with `-PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so -PhostJniDir=build/host-jni`): **166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors**.
- `:androidApp:testProdDebugUnitTest` (same properties): **166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors**.
- `:androidApp:assembleDevDebug` and `:androidApp:assembleProdDebug`: green (APKs produced under `mobile/androidApp/build/outputs/apk/dev/debug/` and `mobile/androidApp/build/outputs/apk/prod/debug/`).
- `:androidApp:assembleProdRelease -x lintVitalAnalyzeProdRelease`: green (R8/resources succeeded; unsigned APK produced under `build/outputs/apk/prod/release/androidApp-prod-release-unsigned.apk` because no release keystore env was supplied locally).
- Test counts unchanged: 1203 unit tests in both dev and prod; no test source deleted, disabled or weakened. Only `AdaptivePlayerContentTest.kt` had a positional constructor argument removed to match the deleted `PlayerFoldingFeature.fullyOccluding` field; its assertions are unchanged.
- `git diff --check`: clean. **0 staged**, no commit/push. Changed paths are 46 tracked files (including 5 deleted files) plus untracked `workflow/tasks/TOR007/` evidence directory.

## Not run
- Device/instrumentation tests (`connectedDevDebugAndroidTest`), which require a USB phone/emulator; androidTest Kotlin was compiled only.
- Full lint (`lint` / `lintVitalAnalyzeProdRelease`), which is intentionally deferred per plan/user decision; release assembly was run with `-x lintVitalAnalyzeProdRelease`.
- Signed release build (no release keystore environment variables locally), full GitHub CI, and `workflow/cli.py check` (Horus runs the official check).
