# Plan: Sistrum theme consolidation (M002)

Requirements: [spec.md](spec.md), [owner-plan.md](owner-plan.md).

## Repository evidence

- Baseline commit `110332b1` (main = origin/main, clean). Map update: 29060 symbols, 2215 sources, 0
  partial, 3 unindexed.
- Theme: `AppThemeStyle { material, sistrum }`, default `material` (`lib/models/theme_settings.dart`);
  persisted as `theme_style`. `context.isSistrum`: 616 lines in 185 files.
- Glass: clarity default 0.75 (`sistrum_glass_clarity`), outlines `sistrum_glass_outlines`.
  `sistrum_chrome.dart` samples the backdrop only when `clarity > 0.2` (0.5 frosted), so the fixed 0.20
  appearance is tint + rim without backdrop filter or lens in both modes.
- `liquid_glass_widgets` imports: 10 files (chrome helpers, bottom bar, selection pill, slider,
  switch, browse widgets, home tab, collection scaffold, glass warmup, liquid backdrop).
- Artist collapse blur is gated by `sistrumLiquidGlassProvider` (`sistrum_artist_header.dart` ~528).
  Album header blur: `SettledBlur(sigma: 32)` in `album_detail_header.dart` ~496; `SettledBlur` is also
  used by Listening Rewind, so the widget stays.
- Material: `package:material_ui` imported by 340 files, `material_3_expressive` by 36;
  `MaterialApp.router` in `lib/app.dart`; `MaterialApp.createMaterialHeroController` in `main_shell.dart`.
- Collection screens using `SistrumArtistSurface` and/or `CollectionScaffold`: playlist, album, artist
  (surface only), local_album, downloaded_album, library_mix, library_tracks_folder (scaffold only),
  extension album/artist/playlist (`extension_collection_screens.dart`), audiobook, podcast_show.
  `library_artist_screen.dart` routes into `ArtistScreen`. T001 completes the route/capability table.
- Limitations: counts come from text search; routes, runtime behavior and native paths were not
  traced exhaustively. No device.

## Approach

Sequential M002-T001..T009 (owner plan T01..T09). Evolve `CollectionScaffold`,
`SistrumArtistSurface` and `AlbumDetailHeader`; no parallel framework. Branches on `isSistrum` are
removed as their replacements land, with a building tree after every task.

## Risks

- T007/T008 (removing `material_ui` from 340 files, including inherited `Theme`, `ColorScheme` and
  `TextTheme`) is by far the largest step. It may be split into extra mission tasks if one reviewable
  diff is not practical. A residual dependency that cannot be removed without losing function is
  reported to the owner for approval, per owner plan T08.
- Without a device, visual parity and shadow-artifact removal rest on widget tests, source review and
  the owner's own APK check.

## Roles

Ptah implements, Anubis reviews independently, Thoth researches when needed, Horus plans, records,
commits and pushes. Two Anubis/Ptah fix cycles per task; on a third round of findings Horus fixes.

## Checks

Per task: scoped map update, `flutter analyze` (no new issues vs baseline), `flutter test` (no new
failures vs baseline), search for removed identifiers, `python3 workflow/work.py validate`.
ARB changes: `dart scripts/gen_l10n.dart`; model changes: build_runner. Android build at T009 and
whenever dependencies or native registration change.
