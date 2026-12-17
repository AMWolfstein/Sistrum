# Sistrum cleanup: Last.fm removal, Insight, logo, audit, Airmedy rename

## Objective and requirements

Remove Last.fm, simplify Insight, apply the new logo, produce a code-quality report, and finish the Airmedy to Sistrum rename without losing user data.

## Design references

- [Design](design/01-design.md)
- [Implementation strategy](design/02-implementation.md)

## Execution tasks

- [x] T001 — Remove Last.fm
  - Depends on: none.
  - Files: `lastfm/` packages in app and sharedLogic, navigation, settings, listening, playback service, manifest, strings, Gradle, `.github/`, docs.
  - Steps: delete the integration end to end and clear its stored session on upgrade.
  - Tests: both suites; Last.fm-only tests removed and listed, all others intact.
  - Acceptance: no Last.fm UI, code path, network call or required secret; local listening history still records.
- [x] T002 — Insight shows This phone only
  - Depends on: T001.
  - Files: `ui/screens/Insight*.kt`, `library/listening/`, strings, Insight tests.
  - Steps: remove the source selector, its state and strings; always query this phone.
  - Tests: both suites; Insight assertions updated.
  - Acceptance: no All devices / This phone option anywhere in Insight; no data deleted.
- [ ] T003 — Insight range labels
  - Depends on: T002.
  - Files: `res/values*/strings.xml`, Insight tests.
  - Steps: `7D` to `7 Days`, `30D` to `30 Days`, natural equivalents in other locales.
  - Tests: both suites.
  - Acceptance: full-word labels in every locale.
- [ ] T004 — New logo in About and README
  - Depends on: T001.
  - Files: `README.md`, `AboutContent.kt`, drawable assets.
  - Steps: replace both icons with the supplied wordmark, aspect ratio kept, app asset compressed.
  - Tests: both suites; rendered preview of About and README.
  - Acceptance: both places show the supplied logo; launcher icon unchanged.
- [ ] T005 — Desloppify report
  - Depends on: T001-T004.
  - Files: `workflow/tasks/M003/T005-desloppify-report.md` only.
  - Steps: run desloppify on app code, summarize findings by impact. No fixes.
  - Tests: both suites unchanged.
  - Acceptance: report with real findings; no app file modified.
- [ ] T006 — Rename Airmedy to Sistrum
  - Depends on: T001-T005.
  - Files: `AirmedyTests/`, `Airmedy*.kt`, Kotlin and C++ identifiers, Room database, docs, scripts, `mobile/parity/`.
  - Steps: rename per the design, with a Room migration and safe handling of the legacy directory.
  - Tests: both suites, migration test from the previous schema, minified prod release build.
  - Acceptance: every remaining `airmedy` hit outside `workflow/` is an approved keep or attribution; 1.0.0 data survives the upgrade.

## Final acceptance

- All six tasks closed with independent review; both unit suites pass.
- Anything not executed (device tests, lint) is listed as not executed.

## Decisions and evidence

- User approved scope and order on Dec 17; rename is last.
- Desloppify fixes are out of scope until the user picks findings.
- `workflow/config.json` is not modified inside this project.
