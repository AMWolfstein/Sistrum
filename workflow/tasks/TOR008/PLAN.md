# Split large Kotlin files (TOR004 batch 7 + TOR003 order 6, scoped)

## Objective and requirements
Split the largest Kotlin files into smaller files by responsibility with NO behavior change. Pure moves: same package, same public/internal API, same logic, same names. No test deleted, disabled or weakened; test count stays 1203 unit / 383 device.

Scope (this TOR): production Kotlin files of 700+ lines from the TOR004 report: PlaybackService.kt (~2,965), MainActivity.kt, LocalLibraryRepository.kt, LibraryService.kt, LocalLibraryDao.kt, LegacySyncConversion.kt, App.kt, AppDestinationContent.kt, LocalSchema.kt, FullScreenPlayerLyricsPanel.kt; plus test files over 1,000 lines and tests over 60 lines from TOR003 where a split is purely mechanical (move helpers/fixtures into support files; split by test group).
Out of scope (recorded for later, not done here): the 6 flat directories (package moves), the 3 large C++ files, files under 700 lines, ktlint formatting (TOR009).

## Design references
- design/01-design.md

## Execution tasks
- [x] T001 — Split the large files by responsibility, no behavior change.
  - Dependencies: none.
  - Files: the files listed in scope and new sibling files in the same package/directory.
  - Steps: design/01-design.md; one file at a time, compile after each; prefer top-level extension functions/classes in new files; do not change visibility except where required to move code, and list any such change in the notes.
  - Tests: full dev and prod unit suites green with the same 1203 tests; assembleDevDebug/ProdDebug; androidTest compiles.
  - Acceptance: each target file noticeably smaller (aim under ~800 lines for PlaybackService, under ~700 for the rest where practical); git diff shows moved code only; evidence/T001-notes.md lists before/after line counts and every visibility change.

## Final acceptance
Independent review PASS bound to the fingerprint, full check green, one commit `refactor(app): split large files [TOR008]`, pushed.

## Decisions and evidence
Evidence: `evidence/T001-notes.md`.
