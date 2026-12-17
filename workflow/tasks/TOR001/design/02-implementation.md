# Implementation

Files likely touched: `mobile/androidApp/src/test/.../ShellWidgetNoPlacementParityTest.kt` (and possibly `mobile/androidApp/src/main/kotlin/com/amwolfstein/sistrum/widget/PlayerWidget.kt` if the race is in production code), `mobile/tools/parity/tag_main.cpp`, `.github/workflows/android-ci.yml`.

Steps
1. Read the test's `await` helper (lines 43-58) and `PlayerWidget.update` (jobs launched on a shared scope). Reproduce the failure by running the test class repeatedly, or by forcing slow scheduling, before changing it. Record the reproduction.
2. Fix the cause. Re-run the class at least 20 times; all must pass.
3. `tag_main.cpp`: lines calling `sistrum_bit_depth` and `sistrum_codec` go back to `airmedy_bit_depth` and `airmedy_codec`. Verify with `bash mobile/tools/parity/build.sh` (full run must exit 0, no error).
4. `android-ci.yml`: drop `|| true` and the comment that explains it; keep the libavformat check.
5. Full unit suite with host JNI (command in checks.json) passes with 0 failures.

Review focus: no assertion weakened, the race is truly fixed (not hidden by a longer timeout), `git grep -n airmedy_ -- mobile/tools/parity` explained.
