# ktlint formatting (TOR004 batch 8 / TOR003 order 9)

## Objective and requirements
Reduce ktlint findings (about 7,371 app + 4,993 test) with the ktlint auto-formatter (`~/.local/bin/ktlint`, 2.0.0) over `mobile/**/*.kt` (production and tests, excluding build output and vendored code). FORMATTING ONLY: no functional diff, no renames, no logic change.

Rules:
- Add a repo `.editorconfig` that records the agreed baseline: disable (with a comment why) the rules that need renames or are intentional: `property-naming` (356 screaming-snake-case, intentional), `function-naming` (197, intentional test names such as `D_PLAY_35_...`), and any rule whose auto-fix would change behavior or API. Keep max line length at the current setting.
- Run `ktlint -F` (format) only; never hand-edit logic. Anything ktlint cannot auto-fix stays and is reported with counts.
- No test deleted, disabled or weakened; @Test counts stay 1203 unit / 383 device.

## Design references
- design/01-design.md

## Execution tasks
- [x] T001 — Add `.editorconfig`, run ktlint format, record before/after counts.
  - Dependencies: none.
  - Files: `.editorconfig`, `mobile/**/*.kt`.
  - Steps: design/01-design.md; count findings before (per rule); apply format; count after; compile; full suites.
  - Tests: compileDevDebugUnitTestKotlin and compileDevDebugAndroidTestKotlin, assembleDevDebug/ProdDebug, full dev and prod unit suites green with 1203 tests.
  - Acceptance: remaining findings listed per rule with reason; whitespace-insensitive and import-order-insensitive comparison of tokens shows no functional change; evidence/T001-notes.md.

## Final acceptance
Independent review PASS bound to the fingerprint, full check green, one commit `style(app): apply ktlint formatting [TOR009]`, pushed.

## Decisions and evidence
Evidence: `evidence/T001-notes.md`.
