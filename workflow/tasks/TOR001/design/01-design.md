# Design: stabilize CI

## Problem
The first CI run of the full unit suite after Workflow V2 (commit 8584af7) failed on GitHub with 1183 of 1184 tests passing.

1. **Flaky widget test.** `ShellWidgetNoPlacementParityTest.D_03_U_TRAY_02_publishing_without_a_placed_widget_writes_nothing_and_refresh_shows_live_track` failed at line 81 on GitHub and passed locally twice. It waits for background jobs with a time-limited loop, so a slow runner can end the wait early or let a job from an earlier test touch the shared widget store.
2. **Parity tool does not build on a clean machine.** M003-T006 renamed `airmedy_bit_depth` and `airmedy_codec` to `sistrum_*` in `mobile/tools/parity/tag_main.cpp`. That file deliberately links the unmodified pinned original shim from commit e03ae81, which still exports the `airmedy_*` names, so `mobile/tools/parity/build.sh` ends with a compile error. CI currently tolerates this with `|| true`.

## Fix
1. Find the actual race in the widget test or in `PlayerWidget`, and fix the cause: wait for the job to finish deterministically instead of by elapsed time, and isolate the widget store between tests. Do not loosen or remove assertions; the behavior the test protects must stay protected.
2. Restore the two original names in `tag_main.cpp` (a pinned-reference file, not renamed code). Keep a comment saying why.
3. Remove `|| true` from the host JNI step in `.github/workflows/android-ci.yml` so a broken parity build fails CI.

## Out of scope
Any other test, `workflow/` files, `AGENTS.md`, app behavior. No device tests, no full lint.
