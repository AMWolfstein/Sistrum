# Stabilize CI: widget test flake and parity tool build

## Objective and requirements
Make the GitHub Android CI pass on a clean machine: fix the flaky widget test and the parity tool build broken by the M003 rename. See `design/01-design.md`.

## Design references
- design/01-design.md
- design/02-implementation.md

## Execution tasks
- [x] T001 — Fix widget test flake, restore parity tool symbol names, make CI fail on a broken parity build.
  - Dependencies: none.
  - Files: ShellWidgetNoPlacementParityTest.kt (and PlayerWidget.kt only if the race is there), mobile/tools/parity/tag_main.cpp, .github/workflows/android-ci.yml.
  - Steps: design/02-implementation.md.
  - Tests: the widget test class passes 20 consecutive runs; `bash mobile/tools/parity/build.sh` exits 0; full unit suite with host JNI passes.
  - Acceptance: no assertion removed or weakened; root cause of the flake recorded; CI step no longer hides failures.

## Final acceptance
All checks.json commands pass; independent review PASS; one commit `fix(ci): ... [TOR001]`.

## Decisions and evidence
Root cause of item 2 confirmed in advance: `git show e03ae81:Packages/NativeTagLib/Sources/NativeTagLib/include/NativeTagLib.h` declares `airmedy_bit_depth` and `airmedy_codec`.
