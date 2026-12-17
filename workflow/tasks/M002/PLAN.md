# Sistrum rebranding and native Android migration

## Objective and requirements

Turn the Android app into Sistrum 1.0.0 (`com.amwolfstein.sistrum`), Android-only, standalone, with
current stable dependencies, accurate docs and a smaller APK, without changing features, UI design or
database schema.

## Design references

- [Design, baseline and findings](design/01-design.md)
- [Implementation strategy](design/02-implementation.md)
- [Icon](design/03-icon.md)

## Execution tasks

- [x] T001 — App identity, links and version 1.0.0
  - Phase 1. Depends on: none.
  - Files: `mobile/androidApp/build.gradle.kts`, `mobile/settings.gradle.kts`, `res/values*/strings.xml`, manifest, update/About sources, storage and log identifiers, plugin manifests and client ids, `scripts/bump-mobile-version.sh`.
  - Steps: name, both applicationIds, version, deep link scheme, storage ids, user agents; point updates and links to `AMWolfstein/Sistrum`.
  - Tests: both suites; updated assertions for URLs and ids.
  - Acceptance: both variants build with the new ids; no runtime request targets `misa198/airmedy`.
- [x] T002 — Package, namespace, JNI and CMake rename
  - Phase 1. Depends on: T001.
  - Files: all Kotlin sources and tests, C/C++ JNI sources, CMake files, ProGuard rules, path-asserting tests.
  - Steps: move to `com.amwolfstein.sistrum`, rename JNI symbols and native libraries, update intent actions and reflection strings.
  - Tests: both suites with rebuilt host JNI libraries; minified release build.
  - Acceptance: no `me.misa198.airmedy` in active code outside attribution and history; DB schema files unchanged.
- [x] T003 — Repository infrastructure and website removal
  - Phase 1. Depends on: T002.
  - Files: `.github/`, `scripts/`, `public/`, `releases/`.
  - Steps: CI on `main`, tag rule accepts 1.x, Sistrum artifact names, remove the website and its publishing automation and desktop appcast.
  - Tests: both suites; static check of workflow YAML and scripts.
  - Acceptance: no workflow references `master` or removed paths; required secrets are documented.
- [x] T004 — Application icons
  - Phase 2. Depends on: T002.
  - Files: `res/drawable*`, `res/mipmap-*`, `ic_launcher-playstore.png`, About and splash assets.
  - Steps: generate adaptive, monochrome, legacy, round and store icons from the approved artwork; delete obsolete Airmedy icon assets.
  - Tests: both suites; rendered previews under circle and rounded-square masks.
  - Acceptance: icon matches the option approved by the user; no old icon remains in the APK.
- [x] T005 — Convert Kotlin Multiplatform to a native Android build
  - Phase 3. Depends on: T002.
  - Files: `mobile/sharedLogic/**`, Gradle scripts, version catalog, path-asserting tests.
  - Steps: make `sharedLogic` an Android library, inline expect/actual, switch to AndroidX Compose with BOM and AndroidX Lifecycle, keep module boundaries, keep the old test task name as an alias.
  - Tests: all 171 shared tests and the app suite.
  - Acceptance: no multiplatform plugin or JetBrains Compose artifact remains; test count does not drop.
- [x] T006 — Standalone local-file audit
  - Phase 4. Depends on: T005.
  - Files: manifest, network configuration, remaining `sync` test package, related sources.
  - Steps: remove sync remnants and unneeded permissions, decide cleartext traffic with evidence, verify lyrics, artist artwork and Lua plugins stay, record the animated-artwork finding.
  - Tests: both suites; offline behavior tests.
  - Acceptance: core playback and library work without network; every remaining permission has a stated user.
- [x] T007 — Documentation audit and rewrite
  - Phase 5. Depends on: T003, T006.
  - Files: `README.md`, `docs/`, `mobile/*.md`, `mobile/catalog/`, plugin and native READMEs.
  - Steps: rewrite for Sistrum, retire desktop/sync docs, keep attribution and licenses.
  - Tests: both suites; link check.
  - Acceptance: every documented command and path exists; no active doc describes removed features.
- [x] T008 — Stable dependency and service updates
  - Phase 6. Depends on: T005.
  - Files: version catalog, Gradle wrapper, native fetch scripts, CI action versions.
  - Steps: upgrade in small groups from official sources, stable only, record each decision.
  - Tests: both suites after each group; both variants build.
  - Acceptance: every dependency is either at latest stable or has a recorded reason.
- [ ] T009 — APK size optimization and Looper evaluation
  - Phase 7. Depends on: T008.
  - Files: build scripts, FFmpeg configuration, resources, evidence report.
  - Steps: measure baseline release APK, inspect Looper source, apply measured optimizations one at a time, keep all codecs and 16 KB page support.
  - Tests: both suites, codec fixtures, ELF alignment check.
  - Acceptance: before/after size table with per-change attribution; no codec or feature lost.
- [ ] T010 — Final regression, documentation revalidation and closure report
  - Phase 8. Depends on: T001-T009.
  - Files: docs touched by T008-T009, M002 reports under this folder.
  - Steps: clean build of both variants, full suites, device suite if a phone is connected, revalidate docs, write closure report.
  - Tests: full suites and release build from a clean state.
  - Acceptance: all executed checks pass; anything not executed is listed as not executed.

## Final acceptance

- Sistrum 1.0.0 builds in dev and prod with the new ids and icon.
- Both unit suites pass; no test deleted, disabled or weakened.
- Database schema unchanged; attribution and licenses intact.
- Closure report lists dependency changes, size results and unexecuted checks.

## Decisions and evidence

- Refactor mode: the work preserves behavior and has no external parity source.
- Workflow infrastructure is not modified; see design finding 4.
- Task evidence is written under `evidence/` by the workflow.
