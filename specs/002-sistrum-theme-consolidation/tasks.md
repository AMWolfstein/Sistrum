# Tasks: Sistrum theme consolidation (M002)

Single checklist. Detailed items per task: the matching `T0n` section of [owner-plan.md](owner-plan.md).
Common checks and roles: [plan.md](plan.md). One commit per task with its ID; push after it (owner decision).

- [ ] M002-T001 Inventory and consolidate theme selection
  - Acceptance: Only Sistrum is selectable and saved theme values migrate to it; light/dark/system and unrelated settings unchanged; route/capability table added to this row's evidence or plan.md. Detail: owner plan T01.
  - Paths / checks: `lib/models/theme_settings.dart`, `lib/providers/theme_provider.dart`, `lib/main.dart`, `lib/theme/dynamic_color_wrapper.dart`, `lib/screens/settings/appearance_settings_page*.dart`, related tests and l10n / common checks.
  - Depends on: planning commit.
  - Evidence:

- [ ] M002-T002 Fixed tint, outlines, shared Artist blur and glass removal
  - Acceptance: Fixed 0.20 appearance and outlines; glass settings, keys and strings gone; one shared Artist blur used by collections including Album; no liquid engine or `liquid_glass_widgets`; no Chrome external black shadow. Detail: owner plan T02.
  - Paths / checks: `lib/widgets/sistrum_*`, `lib/widgets/album_detail_header.dart`, `collection_scaffold.dart`, `lib/controllers/sistrum_glass_warmup.dart`, providers, `pubspec.yaml`, tests / common checks.
  - Depends on: M002-T001.
  - Evidence:

- [ ] M002-T003 Online Playlist layout as the single collection template
  - Acceptance: Shared scaffold/header exposes typed slots; Playlist screen keeps its look. Detail: owner plan T03.
  - Paths / checks: `lib/screens/playlist_screen.dart`, `lib/widgets/collection_scaffold.dart`, `album_detail_header.dart`, `sistrum_artist_header.dart` / common checks.
  - Depends on: M002-T002.
  - Evidence:

- [ ] M002-T004 Migrate online collection screens
  - Acceptance: Every online collection route uses the shared layout with its actions and states intact. Detail: owner plan T04.
  - Paths / checks: album, artist, extension collection, podcast show and other online routes from T001 / common checks.
  - Depends on: M002-T003.
  - Evidence:

- [ ] M002-T005 Migrate offline collection screens
  - Acceptance: Every offline collection route uses the same widgets; no new network need. Detail: owner plan T05.
  - Paths / checks: local album, downloaded album, library artist, library mix, library tracks folder, audiobook and other offline routes from T001 / common checks.
  - Depends on: M002-T004.
  - Evidence:

- [ ] M002-T006 Shared chrome, navigation and general components
  - Acceptance: Header buttons, navigation, mini player, menus, dialogs, sheets and controls use shared Sistrum/Cupertino components; behavior preserved. Detail: owner plan T06.
  - Paths / checks: `lib/widgets/`, `lib/screens/main_shell.dart` / common checks.
  - Depends on: M002-T005.
  - Evidence:

- [ ] M002-T007 Remaining UI migration to Cupertino
  - Acceptance: No Material widgets left in app UI or root; preserved effects, localization, navigation and semantics work. Detail: owner plan T07.
  - Paths / checks: `lib/` / common checks.
  - Depends on: M002-T006.
  - Evidence:

- [ ] M002-T008 Remove obsolete dependencies and dead paths
  - Acceptance: `material_ui`, `material_3_expressive`, `liquid_glass_widgets` gone (or residual approved by owner); no dead branches or unused strings/assets; no duplicate collection layouts. Detail: owner plan T08.
  - Paths / checks: `pubspec.yaml`, `lib/`, `test/`, `integration_test/` / common checks.
  - Depends on: M002-T007.
  - Evidence:

- [ ] M002-T009 [FINAL] Final validation, performance and cumulative review
  - Acceptance: Owner plan T09 and acceptance criteria met; Android arm64 build passes and APK handed to the owner; device and profiling items reported as not verified. Detail: owner plan T09.
  - Paths / checks: cumulative diff from `110332b1` / common checks.
  - Depends on: M002-T008.
  - Evidence:
