# M003 design

Scope collected from the user in the Kemet channel (Dec 17) and approved with "تمام نفذ الخطه" after the six-item list was shown. Baseline: main 5f410cb, Sistrum 1.0.0.

1. **Last.fm removal.** Delete the integration end to end: sources, scrobble tracker, UI entry points, manifest entries, BuildConfig keys, strings in all locales, CI secrets usage, docs. Local listening history and Insight must keep working. Credentials/session data left on disk by 1.0.0 are cleared. Tests that exist only for Last.fm are removed with the feature and listed in the task evidence; no other test is removed or weakened. CHANGELOG history is not rewritten.
2. **Insight source.** Insight always shows This phone. Remove the All devices / This phone selector, its state and its strings. No listening data is deleted.
3. **Insight ranges.** Range labels use the full word: `7 Days`, `30 Days` in English, the natural equivalent in every other locale. Labels must fit on a phone screen.
4. **Logo.** User artwork `/home/amwolfstein/OpenBot/Shared/M003-logo/1797496772642.png` (1912x544 RGBA wordmark on a grey background) replaces the icon at the top of README.md and the icon in the app About screen. Use as supplied: no redraw, no crop of the mark, aspect ratio kept. Launcher icon is unchanged. App asset is downscaled and compressed to limit APK growth.
5. **Desloppify audit.** Run the bundled desloppify on app code only. Report only, no fixes. Findings are summarized for the user, who picks what gets fixed later.
6. **Airmedy to Sistrum, last.** Rename tracked files, folders, identifiers, native symbols, storage names and old package references. Kept unchanged by user decision: misa198 copyright in README and NOTICES, the lexorank-go source link, everything under `workflow/`. Factual attribution that names the upstream project also stays. `workflow/config.json` is protected and cannot be part of a task commit (enforcement boundary); its stale `AirmedyTests` reference entry is handled separately after the project closes.

## Risks
- Room table `airmedy_database_anchor`: needs a versioned migration; upgrading from a 1.0.0 database must preserve all user data.
- `AirmedyNative` is a legacy on-disk directory name: renaming the string must not orphan data of an existing install.
- JNI names must change together on the Kotlin and C++ sides; host JNI tests and a release (minified) build verify this.
