# Sistrum Theme Consolidation

## Mission objective

Refactor the existing Sistrum Flutter UI into one consistent Cupertino-based theme. Keep the name `SistrumTheme`; do not introduce Horus or another theme. Use the existing **Online Playlist screen in Sistrum mode** as the single visual and structural reference for all collection detail screens, online and offline. Preserve all existing functionality.

Baseline: supplied `Sistrum-main (1).zip`. Reconcile this plan with the actual checkout before implementation. The screenshot of Afro Rotation is the visual reference; capture baseline screenshots and performance measurements before changes.

## Workflow

- Create one Mission with nine normal Tasks (T), not TORs. Allocate actual IDs through the existing workflow registry; numbers below are relative sequence numbers.
- Use the current workflow unchanged. Follow its planning, implementation, validation, review and commit gates. First planning commit contains planning documentation only. Keep task documentation and implementation scoped to the corresponding task; maintain TASK_HISTORY according to existing rules.
- Keep one active task per worktree and complete gates before advancing. Do not bypass failures, weaken tests or modify workflow enforcement to pass this mission.
- Maintain a single checklist of tasks and evidence. Record baseline, changed files, tests, screenshots and unresolved issues.

## Non-negotiable design decisions

| Area | Required result |
|---|---|
| Theme | Existing Sistrum only; no rename |
| Collection layout | Existing Online Playlist design |
| Online / Offline | Same actual shared layout and visual components |
| UI | Cupertino; remove Material UI paths and dependencies |
| Glass clarity | Fixed visual equivalent of 20% |
| Glass outlines | Always enabled; no user toggle |
| Glass levels | Remove Flat/Frosted/Liquid selection |
| Liquid Glass | Remove engine, lens, refraction and glass-specific backdrop sampling |
| Collection background | Existing Artist blur extracted into one reusable implementation |
| Album background blur | Remove its separate implementation and replace with shared Artist effect |
| Other blur/glow | Preserve existing Sistrum effects |
| Chrome shadow | Remove unwanted black external shadow; retain outlines and shape |

## Task checklist

### T01 — Inventory and consolidate theme selection

- [ ] Inventory actual theme branches, imports, settings, providers, persistence keys, translations and tests. Capture reference screenshots of Online Playlist (top, collapsed, scrolling, selection), other collections, Now Playing and Settings in light/dark modes.
- [ ] Keep Sistrum as the only visual theme; remove Material theme selection and migrate saved theme preferences to Sistrum. Preserve light/dark/system appearance and unrelated settings.
- [ ] Retain `SistrumTheme`, tokens, palettes and existing useful shared components. Remove obsolete `context.isSistrum` branches incrementally when their replacements are ready; do not break intermediate builds.
- [ ] Record every online/offline collection route and its capabilities before migration.

### T02 — Fixed tint, outlines, centralized Artist blur and glass removal

- [ ] In `lib/widgets/sistrum_chrome.dart`, preserve the actual visual output of clarity 0.20 (not an arbitrary 20% opacity). The existing `blurThreshold` at line 313 is 0.2 for non-frosted mode and 0.5 for frosted; sampling uses strict `clarity > blurThreshold`. Capture baseline with outlines ON.
- [ ] Remove Glass Clarity Slider, Glass Outlines toggle, glass level selectors, associated obsolete providers, persistence keys and translations. Existing user values must no longer alter the fixed design. Preserve unrelated preferences.
- [ ] Keep ordinary decorative outlines permanently ON, including selection pill where applicable. Preserve their geometry and appearance without relying on liquid-glass rim lighting.
- [ ] Extract the existing Artist header effect from `lib/widgets/sistrum_artist_header.dart`. The existing collapse blur uses `18 * Curves.easeOut.transform(collapse)` and is gated by `sistrumLiquidGlassProvider` (around lines 513–528). Decouple before deleting the provider. Preserve collapse, fade, zoom, clipping, repaint isolation and reduced-motion behavior. Reuse the effect for all collection screens, supporting video, static artwork and local/cached sources. Do not introduce a new blur engine.
- [ ] Remove only the separate Album header background blur from `album_detail_header.dart` and replace it with the shared Artist implementation. Keep `SettledBlur` if other features still use it.
- [ ] Remove liquid lens, refraction, glass-specific backdrop sampling, liquid backdrop and related engine-specific rendering. Remove `liquid_glass_widgets` when all usages are replaced, including navigation/selection components. Do not replace it with another glass package.
- [ ] Remove Chrome's unwanted black external shadow centrally: `ownShadows` in `sistrum_chrome.dart` around lines 357–364, and glass/material shadow interpolation and application around lines 366–410 as applicable. Preserve circular/pill geometry, tint, outline, hit targets and interactions. Do not remove unrelated shadows. Verify on-device that the rectangular-looking artifact around Back, Share/More, Home and Search disappears; source proves a shadow exists, not that it is the sole cause of the artifact.
- [ ] Verify the fixed appearance and shared blur on device, including scrolling and video. Do not silently disable the Artist effect to achieve performance targets.

### T03 — Extract the Online Playlist layout as the single collection template

- [ ] Use `lib/screens/playlist_screen.dart` Sistrum path as the canonical reference. It already wraps the page in `SistrumArtistSurface` and builds `CollectionScaffold` with an app bar, selection bar and slivers. It also uses `AlbumDetailHeader`, `MotionHeaderBanner`, `HeaderMetaRow`, `HeaderShareMore` and `CollectionHeaderActions`.
- [ ] Evolve the existing `lib/widgets/collection_scaffold.dart` and existing header/surface components instead of duplicating them or building a parallel theme framework.
- [ ] Centralize artwork placement, size, aspect behavior, header typography, metadata placement, action row geometry, spacing, list rows, dividers, scrolling/collapse and transitions. Use the reference Playlist layout, NOT Album layout, as the source of truth.
- [ ] Expose typed inputs/slots for artwork/video, title, metadata, action availability/callbacks, content slivers, loading/empty/error states and selection. Preserve collection-specific capabilities; do not force irrelevant buttons to appear.
- [ ] Keep data fetching, playback, downloading and business logic outside shared presentation. Avoid per-screen copies, styling overrides and parallel online/offline templates.
- [ ] Validate that the reference Online Playlist retains its visual identity except the explicitly approved blur/shadow/glass changes.

### T04 — Migrate online collection screens

- [ ] Migrate online Playlist, Artist, Album, Loved Songs and every other applicable online collection route discovered in T01 to the shared layout.
- [ ] Artist-specific discography, top tracks, related content and other sections remain content slots; retain all actions and navigation. Do not impose a playlist data model on artist/album screens.
- [ ] Preserve loading, errors, pagination, selection, queue, download, favorite, share and menus where supported.
- [ ] Verify screenshots at matching scroll positions and equivalent content states.

### T05 — Migrate offline collection screens

- [ ] Migrate local/downloaded albums, library artist, local playlists, loved songs, library mixes and all applicable offline collection routes. Known files include `local_album_screen.dart`, `downloaded_album_screen.dart`, `library_artist_screen.dart` and `library_mix_screen.dart`; discover exact remaining routes rather than invent filenames.
- [ ] Use exactly the same shared layout/widgets as online. Differences are content, metadata, available actions and data providers, not separate visual implementations.
- [ ] Use local/cached artwork and video when available, static artwork fallback otherwise, and existing missing-art fallback. No new network requirement in offline mode.
- [ ] Verify airplane-mode access, local playback, downloaded content, favorites, playlist editing and existing selection behavior where applicable.

### T06 — Shared Chrome, navigation and general components

- [ ] Consolidate header buttons, floating navigation, mini player, menus, dialogs, sheets, selection controls, buttons and icons using existing Sistrum components and Cupertino equivalents.
- [ ] Use fixed tinted surfaces and permanent outlines, without unwanted external Chrome shadow or glass engine.
- [ ] Preserve gestures, accessibility, safe areas, navigation state, animations, selection and playback controls.
- [ ] Keep existing non-glass Sistrum blur/glow effects intact. Do not globally delete BoxShadow or blur APIs.

### T07 — Remaining UI migration to Cupertino

- [ ] Convert remaining Material UI widgets to Cupertino equivalents throughout the app, including Settings, Now Playing, Home, Search, Library and auxiliary screens. Preserve their current visual layouts and functionality; do not force collection detail layout onto unrelated screens.
- [ ] Preserve Now Playing moving backdrop, motion glow, cover glow, lyrics blur/word sweep, Home Album Pick blur, Listening Rewind and Lyrics Share blur. Preserve other existing non-glass Sistrum effects unless they are the separate Album header blur explicitly targeted above.
- [ ] Preserve lyric animations, player gestures and settings unrelated to theme/glass.
- [ ] Review app root and routing, including `MaterialApp.router` and Material inherited dependencies; migrate to Cupertino-compatible equivalents without breaking localization, navigation, overlays or semantics.

### T08 — Remove obsolete dependencies and dead paths

- [ ] Remove remaining Material visual branches and redundant theme checks, obsolete theme settings and glass-specific code. Remove `material_ui`, `material_3_expressive` and `liquid_glass_widgets` dependencies after confirming no required usages remain; regenerate dependency metadata normally.
- [ ] Do not replace third-party Material widgets with Flutter Material widgets merely to satisfy import counts. Migrate functional dependencies deliberately; report any unavoidable residual dependency and obtain approval rather than silently keeping it.
- [ ] Remove unused assets, translations, imports and tests only when justified; replace tests of removed settings with tests of the fixed behavior. Keep reusable blur helpers still needed by preserved effects.
- [ ] Audit all collection routes for duplicate layout implementations. Do not touch playback engines, Rust/native backend, database, scanner or unrelated networking.

### T09 — Final validation and performance

- [ ] Run existing workflow gates, Flutter analysis, unit/widget/integration tests and Android build. Use actual project commands and configured environment; record exact results.
- [ ] Test all online/offline collection types, light/dark modes, empty/loading/error states, missing artwork, video/static artwork, selection, menus, scrolling, collapse and navigation.
- [ ] Verify settings no longer expose theme selection, clarity slider, glass outline toggle or glass levels; persisted old values cannot override fixed appearance.
- [ ] Verify online/offline equivalent collection layouts share the same actual widgets and have matching geometry and styling at equivalent states. Compare screenshot reference and document intentional differences.
- [ ] Verify Chrome black shadow is gone and outlines remain. Verify Album-specific blur is gone and Artist blur is shared; all other preserved effects still work.
- [ ] Profile on the same physical Android device using comparable profile/release builds and repeatable scenarios: UI/raster frame times, jank, CPU/GPU where measurable, memory, scrolling and motion header behavior. Compare to baseline at 20% tint with outlines ON. Record results; no fabricated performance claims. Investigate regressions before completion.
- [ ] Final independent review and mission completion according to existing workflow. Report remaining blockers, deviations and test limitations.

## Acceptance criteria

One Sistrum theme; one shared collection layout based on Online Playlist; one shared Artist collection blur; no separate Album header blur; identical online/offline design architecture; fixed 20% tint appearance; permanent outlines; no unwanted Chrome shadow; no Liquid Glass engine or Material visual path; all other existing Sistrum blur/glow effects and app functionality preserved. No unrelated refactoring.

## Implementation boundaries and known uncertainties

The nine-task split is a planning proposal; registry assigns real IDs. The archive was inspected for the Playlist composition, Artist collapse blur gate and Chrome shadow implementation; the complete route/dependency inventory and runtime behavior must be verified during T01 and subsequent tasks. No source changes, builds or device measurements have been performed in preparing this plan. Do not claim pixel-perfect parity or performance improvements until measured. If a requirement conflicts with an existing functional dependency, report it and resolve within the mission without silently expanding scope.
