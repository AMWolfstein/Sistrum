# M001 Android design audit — index

Read-only audit for M001. Baseline: `rebase` at `e03ae81`, upstream reference
`b04fc9a` (Airmedy 2.1.1). No application source, workflow file, Git ref or
workflow lifecycle state was changed.

## Deliverables

| File | Contents |
| --- | --- |
| [01-ui-inventory-desktop.md](01-ui-inventory-desktop.md) | Desktop UI inventory (Presentation + `catalog/ui`) with stable `U-AREA-NN` IDs, exact paths/symbols, actions, state and defaults. |
| [02-android-current-state.md](02-android-current-state.md) | Current Android/sharedLogic/NativeLua state with stable `A-AREA-NN` IDs, what works locally, what is sync-dependent, schema/migrations, tests and the gap register. |
| [03-platform-differences.md](03-platform-differences.md) | Desktop behaviors with no direct Android equivalent, proposed Android form and whether the user must decide. |

## Method

- Read `workflow/REFERENCE_LOCK.md` first.
- Enumerated every file under `Airmedy/Presentation/` (143 files, 24,472 Swift
  lines) and every UI entry point, menu, sheet, alert, settings row, keyboard
  shortcut and `@AppStorage`/`UserDefaults` key.
- Read the desktop UI catalog (`catalog/ui/README.md`) and the mobile feature
  catalog pages that describe the existing Android contract.
- Enumerated all 194 Kotlin files under `mobile/androidApp/src/main/kotlin` and
  `mobile/sharedLogic/src/commonMain/kotlin` (34,148 lines), all Room entities,
  migrations, sync entry points, playback services, lyrics/plugin runtime and
  test sources.
- Cross-checked current behavior against the verified baseline report produced
  earlier for `e03ae81` (`/home/amwolfstein/OpenBot/Shared/M001-baseline-anubis/baseline.md`).

## Counts

- Desktop UI inventory: **76** `U-*` entries across 7 areas.
- Android current state: **53** `A-*` entries.
- Gaps: **31** `G-*` items.
- Platform differences: **26** `D-*` items.

## Not read / not verified

- Domain, Application and Infrastructure Swift sources are Thoth's part and
  were not audited here. Presentation-only models (`PlaybackModel`,
  `SearchModel`, `HomeOverviewModel`, `MobileDevicesModel`,
  `MobileLibrarySyncModel`, settings models) were read because they carry UI
  behavior.
- Not every line of every large visual file was read in full (for example
  `VirtualTable.swift`, `TrackTableViewport.swift`, `RecentlyAddedGridCell.swift`,
  `LivingArtworkBackground.swift`, `TrayPill.swift`,
  `BlurredArtworkBackground.swift`, `HomeAnalyticsCharts.swift`). Their public
  contracts and all entry points were inspected; pixel-level animation math was
  not re-derived.
- `mobile/androidApp/src/main/cpp/ffmpeg_player.cpp` was read only through its
  Kotlin JNI boundary and CMake configuration; DSP internals were not audited.
- iOS is frozen and was not audited.
- No app, test suite, emulator or desktop runtime was run for this audit.
  Test counts come from the source tree and the earlier verified baseline.
- Localization: the 12 locale files exist on both platforms; only the English
  key set and platform defaults were inspected.
