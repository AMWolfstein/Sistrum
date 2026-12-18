# Remove dead code, unused strings and dependencies (TOR004 batch 6)

## Objective and requirements
Apply batch 6 of `workflow/tasks/TOR004/audit-report.md` (sections 4.2, 4.5, 4.6): delete the 55 dead declarations (including whole files TrackTable.kt, PlaceholderContent.kt, Greeting.kt, GreetingUtil.kt, Platform.kt, and the no-op branch at LegacySyncConversion.kt:139-143), remove the 44 unused string keys from values/strings.xml and every locale file, remove the 2 unused dependencies (graphics-shapes, icons-lucide-android), regenerate the Material Symbols subset font if its constants are removed. Keep: `androidsvg-aar`, the 69 test-only symbols, license assets, JNI/Room/Manifest/serialization-referenced symbols, the unwired lyrics-source preference (report only). No test is deleted, disabled or weakened. File splits and ktlint are separate TORs (TOR008, TOR009).

## Design references
- design/01-design.md

## Execution tasks
- [x] T001 — Remove dead declarations, unused strings and unused dependencies.
  - Dependencies: none.
  - Files: `mobile/**` main sources, `res/values*/strings.xml`, Gradle files, as named in the report.
  - Steps: design/01-design.md; re-verify each item has zero references (grep incl. reflection, DI, manifest, Lua, JNI, XML, tests) before deleting; delete in small groups, compile after each.
  - Tests: full dev and prod unit suites green, assembleDevDebug/ProdDebug (and release variant assemble if feasible), existing 1203 unit tests unchanged.
  - Acceptance: every item deleted or, if a reference is found, listed with evidence in `evidence/T001-notes.md`.

## Final acceptance
Independent review PASS bound to the fingerprint, full check green, one commit `refactor(app): ... [TOR007]`, pushed, GitHub CI green.

## Decisions and evidence
Evidence: `evidence/T001-quality.json`, `evidence/T001-notes.md`.
