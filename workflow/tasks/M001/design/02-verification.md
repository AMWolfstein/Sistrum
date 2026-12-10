# M001 design: verification

## Test layers

| Layer | Location | Runs |
| --- | --- | --- |
| Pure logic | `sharedLogic/src/commonTest/.../parity/<area>` | Every task |
| Services, DB, host JNI (Lua, TagLib, analyzer) | `androidApp/src/test/.../parity/<area>` | Every task, dev and prod |
| Device behavior | `androidApp/src/androidTest/.../parity/device` and existing instrumented tests | Compiled every task; run from T022 and early whenever a phone is attached |

All parity test packages start with `me.misa198.airmedy.parity.`. Tests are written before the
implementation of their rows (red, then green).

## Where progress is recorded

Everything that changes during execution lives under `mobile/parity/`, inside the diff that `check`
hashes and review reads: `status.tsv`, `golden.sha256`, `removed-tests.tsv`, `corrections.md`.
`PARITY.md`, `REFERENCE.md`, `tools/gate.py` and `tools/ownership.tsv` are pinned by SHA-256 inside
the locked `checks.json`. Every gate run also compares them, `checks.json` and `design/` with the
planning commit. `PLAN.md` is excluded because the workflow ticks it.

Before the first `check` on a fresh machine, run `scripts/build-ffmpeg-android.sh arm64-v8a`: the
workflow builds the app before this gate runs. Stage new files before `check`, so the reviewed
snapshot and the commit hash them the same way.

## The task gate

`tools/gate.py T0NN` runs in addition to the workflow's baseline Gradle checks. It fails when:

- a row of this or an earlier task is still `Unverified`;
- evidence names a method that does not carry the row ID, does not exist, or did not run and pass
  in the required suite (app unit tests in both dev and prod);
- a `host` row is `Device-pending`, or a `device` row is `Verified` without a phone result;
- the task's parity test package (or an earlier one) has no tests;
- any of the baseline test methods at `e03ae81` is missing, skipped or ignored without being listed
  in `removed-tests.tsv` (only from T023, with a reason and a passing replacement in the same
  suite; only the sync and pairing classes listed in the gate may be marked `obsolete`, and never
  a library-analysis case);
- a required golden file is missing, or an entry ever committed in the manifest changed or vanished;
- a vector file differs from the literals of the pinned original tests;
- at T001 and FINAL: regenerating tags and analysis from the originals gives different bytes;
- from T024: one of the five offline acceptance scenarios has no passing phone test;
- from T022: the connected dev-flavor tests fail or a due row is `Device-pending`;
- at T025 and FINAL: desktop or iOS sources, targets or scripts remain, a license or notice is missing,
  changed or not shipped in the APK, or a clean copy of the tree does not provision and build.

## Device testing

The user chose their own phone with USB debugging and authorized installing test builds. Only the
`dev` flavor (`me.misa198.airmedy.app.dev`) is installed and tested; the connected test task may
uninstall it afterwards. The installed production app and its data are never touched. The gate
only uses the phone named in `ANDROID_SERIAL` (set to the user's handset), never an emulator.
Until a phone is attached, device behavior is reported as `Device-pending`, never as verified.

Starting states for the offline acceptance (T024): the dev app is uninstalled first for the clean
install; the upgrade check installs the `e03ae81` dev APK, creates data and installs the new APK
over it. Only dev-app data on the phone is affected.

## Review

Each task is implemented by Ptah and reviewed on the current diff by Anubis (independent). Reviews
check source mapping against the upstream files, and that each row's method really tests that row.
Horus runs the workflow commands and commits. After three `NEEDS_FIXES` the workflow's recovery
gate applies.
