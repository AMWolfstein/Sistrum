# M002 design

Source of requirements: the user's M002 mission brief. Mode: refactor (behavior-preserving).

## Baseline (main @ 7b41018, M001 complete)

- `:sharedLogic:testAndroidHostTest`: 171 tests, 0 failed.
- `:androidApp:testDevDebugUnitTest` with host JNI libraries: 1204 tests, 1 failed in the full run
  (`ShellWidgetNoPlacementParityTest` D_03_U_TRAY_02). The same class passes when run alone: treat as
  suspected flaky; T001 must record whether it reproduces and must not weaken it.
- Host unit tests need `mobile/build/host-jni` and `-PhostJniDir` / `-PlyricsHostLibrary`.
- Debug APKs: 69 MB each (dev, prod). Release size is measured at the start of T009.
- Device (instrumented) tests have not been run for this baseline.

## Audit findings that shape the plan

1. The update checker, release notes links and About links point at `misa198/airmedy`. Unchanged,
   Sistrum would offer the upstream author's builds as updates. Fixed in T001.
2. CI workflows trigger on `master`; this repository uses `main`. The tag workflow regex rejects `1.x`.
   Fixed in T003.
3. ~711 tracked files mention "airmedy". Package `me.misa198.airmedy` is embedded in JNI symbol names,
   a `FindClass` call, ProGuard rules, intent actions and tests that assert source paths. T002 renames
   all of them together.
4. `workflow/config.json` runs `:sharedLogic:testAndroidHostTest`. After KMP removal (T005) a Gradle task
   with that name stays as an alias of the Android unit tests, so workflow files are not modified.
5. Sync code is already gone from production sources; only 7 test files remain in a package named
   `sync`, and `mobile/catalog` has sync/pairing docs. T006 relocates the tests (no deletion of
   coverage) and T007 retires the docs.
6. No animated-artwork feature was found in the Android sources or plugins. M002 preserves what exists
   and does not add it (feature work is out of scope). T006 re-verifies and records this.
7. `usesCleartextTraffic=true` is set; T006 determines whether plugins still require it.
8. `plugins/lrc-red` identifies itself with the upstream author's repository and e-mail. T001 changes
   the client identity to Sistrum without inventing an e-mail address.

## Identity decisions

| Item | From | To |
|---|---|---|
| Display name | Airmedy | Sistrum |
| Prod applicationId | `me.misa198.airmedy.app` | `com.amwolfstein.sistrum` |
| Dev applicationId | `me.misa198.airmedy.app.dev` | `com.amwolfstein.sistrum.dev` |
| Kotlin package / namespace | `me.misa198.airmedy` | `com.amwolfstein.sistrum` |
| Native libraries | `airmedy_*` | `sistrum_*` |
| Deep link scheme | `airmedy://` | `sistrum://` |
| Storage directory / DB file | `misa198.airmedy`, `airmedy.sqlite` | `amwolfstein.sistrum`, `sistrum.sqlite` |
| versionName / versionCode | 2.0.1 / 15 | 1.0.0 / 10000 |

versionCode = major*10000 + minor*100 + patch. The bump script is updated to derive it.

Kept unchanged: database schema including table `airmedy_database_anchor`, migration history,
historical records (M001, changelog history), upstream attribution, licenses and copyright notices,
pinned reference sources protected by the workflow config.

## Consequences

- A new applicationId is a new app to Android. It installs beside Airmedy and does not inherit its
  library, playlists, favorites or settings.
- Publishing signed releases needs a keystore and Last.fm keys as secrets on the new repository.
  Those are added by the user; code and CI are prepared for them.
