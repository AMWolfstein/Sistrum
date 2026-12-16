# M002 implementation strategy

- Ten sequential tasks, one commit each, each with checks and an independent review (author != reviewer).
- Renames are mechanical and isolated from behavior changes: T001 changes values, T002 moves code,
  T005 changes the build model, T008 changes versions, T009 changes packaging. A regression can
  therefore be traced to one commit.
- Every task keeps both suites green. Tests that assert old paths or names are updated to the new
  path or name with the same assertion strength.
- T008 upgrades dependencies in small groups (build tooling, AndroidX, networking, native) and records
  old/new/source per dependency. No alpha, beta, RC or snapshot versions. A dependency whose stable
  upgrade breaks behavior stays pinned, with the reason recorded.
- Release (minified) builds take over 30 minutes on this machine, so they are run as recorded steps in T002, T009 and T010, not inside every workflow check.
- T009 measures a release APK before any change, then applies one optimization at a time and keeps it
  only with a measured gain and green tests. Looper is evaluated by reading its source.
- On-device checks (install, playback, widget, icon on launcher) run if an ARM64 phone is connected.
  Otherwise they are reported as not executed, never as passed.
- No history rewrite, force-push or branch deletion.
