# TOR009-T001 notes

Scope: apply ktlint 2.0.0 (`~/.local/bin/ktlint`) auto-format to `mobile/**/*.kt` (production and tests, excluding build output and vendored code) with a repo-root `.editorconfig` baseline. Formatting only: no logic, API, behavior, test assertion or test-name change; no test deleted, disabled or weakened. No staging, commit, push or state-changing `workflow/cli.py` command was performed.

Baseline: HEAD `35eb1d5` (`refactor(app): split large files by responsibility [TOR008]`); working tree clean except `workflow/tasks/TOR009/`.

## `.editorconfig` baseline

Added repo-root `.editorconfig` (`root = true`) with `[*.{kt,kts}]`:
- `ktlint_standard_property-naming = disabled` (354 baseline findings): intentional screaming-snake-case/backing property names; renaming is out of scope.
- `ktlint_standard_function-naming = disabled` (1,299 baseline findings): intentional long parity test names such as `D_PLAY_35_...`; renaming is out of scope.
- `ktlint_standard_string-template-indent = disabled` (1,335 baseline findings): its auto-fix rewrites indentation inside raw string literals, which changes string content/test expectations.
- `max_line_length = 140`: preserves ktlint's current default line length (baseline max-line-length findings start at 141 columns). Long lines remain reported, not hand-split.
Each disabled rule is documented with a comment in `.editorconfig`.

## ktlint per-rule counts

Commands used:
```
~/.local/bin/ktlint --reporter=json "mobile/**/*.kt" "!**/build/**" "!**/vendor/**" "!**/third_party/**"
~/.local/bin/ktlint -F "mobile/**/*.kt" "!**/build/**" "!**/vendor/**" "!**/third_party/**"
~/.local/bin/ktlint --reporter=json "mobile/**/*.kt" "!**/build/**" "!**/vendor/**" "!**/third_party/**"
```
**Before: 26,371 findings. After: 212 findings** (0 from disabled rules because the rules are disabled; their pre-disable baseline counts are recorded in the table). 590 of 633 Kotlin files were modified.

| Rule | Before | After | Note / remaining reason |
|---|---:|---:|---|
| `standard:function-signature` | 4665 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:multiline-expression-wrapping` | 3722 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:argument-list-wrapping` | 3473 | 2 | Template expression inside `Version13Database.kt` SQL string restored byte-identical to baseline (2 auto-correctable, deliberately left). |
| `standard:indent` | 2398 | 105 | Raw-string closing-quote indentation restored byte-identical to baseline; auto-fix would alter raw-string content (105 auto-correctable, deliberately left). |
| `standard:chain-method-continuation` | 2128 | 1 | `Room.databaseBuilder` kept contiguous in `SistrumDatabase.kt` because `StorageMigrationTest` scans source text for that literal; splitting it broke the test (1 auto-correctable). |
| `standard:string-template-indent` | 1335 | 0 | Disabled in `.editorconfig` baseline (auto-fix rewrites indentation inside raw string literals, changing string content). |
| `standard:function-naming` | 1299 | 0 | Disabled in `.editorconfig` baseline (intentional long parity test names; rename out of scope). |
| `standard:wrapping` | 938 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:class-signature` | 791 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:blank-line-before-declaration` | 789 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:statement-wrapping` | 624 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:max-line-length` | 508 | 49 | Cannot be auto-corrected; ktlint default 140 kept, manual line splitting out of scope. |
| `standard:function-literal` | 434 | 2 | ktlint -F left `use {\n cursor ->` and then reports "No newline expected before parameter" without autocorrecting; left as formatter output (2 auto-correctable). |
| `standard:blank-line-between-when-conditions` | 409 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:import-ordering` | 400 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:when-entry-bracing` | 397 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:property-naming` | 354 | 0 | Disabled in `.editorconfig` baseline (intentional screaming-snake-case names; rename out of scope). |
| `standard:if-else-wrapping` | 302 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:multiline-if-else` | 233 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:comma-spacing` | 200 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:semicolon` | 199 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:parameter-list-wrapping` | 142 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:binary-expression-wrapping` | 125 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:spacing-between-declarations-with-annotations` | 106 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:trailing-comma-on-call-site` | 86 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:op-spacing` | 51 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:spacing-between-declarations-with-comments` | 39 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:property-wrapping` | 38 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:if-else-bracing` | 33 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:no-wildcard-imports` | 20 | 20 | Cannot be auto-corrected; manual import expansion out of scope/risk of ambiguity. |
| `standard:try-catch-finally-spacing` | 19 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:no-blank-line-before-rbrace` | 16 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:trailing-comma-on-declaration-site` | 13 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:no-consecutive-blank-lines` | 10 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:function-expression-body` | 9 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:kdoc` | 8 | 8 | Cannot be auto-corrected; pre-existing dangling KDoc, left reported. |
| `standard:no-consecutive-comments` | 8 | 9 | Cannot be auto-corrected; 8 pre-existing plus 1 comment adjacency introduced by auto-format (`DescriptorAccessTest.kt`), left reported. |
| `standard:annotation` | 7 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:filename` | 6 | 6 | Cannot be auto-corrected; file rename out of scope, left reported. |
| `standard:no-multi-spaces` | 6 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:no-empty-first-line-in-class-body` | 5 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:enum-wrapping` | 4 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:string-template` | 4 | 4 | Redundant `${x}` braces inside string/raw-string literals restored byte-identical to baseline (4 auto-correctable, deliberately left). |
| `standard:backing-property-naming` | 3 | 3 | Cannot be auto-corrected; existing backing properties intentionally named for scan/tests, left reported. |
| `standard:mixed-condition-operators` | 3 | 3 | Cannot be auto-corrected; manual parenthesis change out of scope, left reported. |
| `standard:multiline-loop` | 3 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:annotation-spacing` | 2 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:curly-spacing` | 2 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:final-newline` | 2 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:no-unit-return` | 1 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:parameter-wrapping` | 1 | 0 | Auto-fixed by `ktlint -F`. |
| `standard:paren-spacing` | 1 | 0 | Auto-fixed by `ktlint -F`. |

The after count includes 114 remaining auto-correctable findings that were deliberately left to protect string/raw-string byte-identity or a source-scanning test (105 `indent` raw closing-quote indent, 4 `string-template`, 2 `argument-list-wrapping`, 1 `chain-method-continuation`) and 2 `function-literal` findings ktlint itself could not auto-fix. The other 98 are non-auto-fixable findings (49 `max-line-length`, 20 wildcard imports, 9 consecutive comments including the 1 new comment adjacency noted above, 8 KDoc, 6 filename, 3 mixed-condition, 3 backing-property). Full CSV: `workflow/tasks/TOR009/evidence/ktlint-counts-before-after.csv`.

## Formatting-only proof (rerunnable)

Script: `workflow/tasks/TOR009/evidence/token_diff.py`

Rerun from the repository root (baseline defaults to `HEAD` = `35eb1d5` pre-TOR009, uncommitted working tree is new):
```
python3 workflow/tasks/TOR009/evidence/token_diff.py
```
Recorded output: `workflow/tasks/TOR009/evidence/token-proof-output.txt`
```
baseline: HEAD
changed_kotlin_files=590
literal_token_differences=0
import_set_differences=0
duplicate_imports_removed=2
token_difference_files=0
```
The script tokenizes old (`git show HEAD:<path>`) and new files, ignores whitespace/newlines/comments, and applies only these explicitly listed canonicalizations identically to both sides:
1. **Import order:** import lines are compared as unordered sets. Two duplicate imports were removed by `import-ordering` (`kotlinx.coroutines.flow.collectLatest` duplicate in `PlaybackService.kt`, `kotlinx.coroutines.runBlocking` duplicate in `ShellWidgetParityTest.kt`); effective import sets are identical in all 590 files.
2. **Semicolons:** statement-separator `;` tokens are dropped (ktlint replaces them with newlines; 199 baseline findings).
3. **Trailing commas:** commas immediately before `)`, `]`, `}`, `>`, `>>`, `>>>`, `;` or `->` are dropped on both sides (call-site/declaration-site trailing commas and when-entry condition trailing commas).
4. **Added body braces:** outer braces directly after `->`, `if (...)`, `for (...)`, `while (...)`, `else` or `do` are dropped on both sides. This covers `when-entry-bracing` (397), `if-else-bracing` (33) and `multiline-loop` (3) additions; all bodies' inner tokens are compared unchanged.
5. **Explicit `: Unit`:** `:` `Unit` immediately before `{` or `=` is dropped on both sides (`no-unit-return` 1 and explicit Unit return added by `function-expression-body` on overridden Unit functions).
6. **Single-return/throw expression body:** `) [: Type] { return X }` and `) [: Type] { throw X }` are canonicalized to `) [: Type] = X` / `) [: Type] = throw X` on both sides (`function-expression-body`, 9 findings).
No other normalization is allowed. After these categories the token streams of all 590 changed files are identical (zero old-only/new-only token differences). Comments are excluded as non-code tokens, consistent with the whitespace/newline allowance.

### String literal / raw string byte-identity

The script separately checks the ordered token sequences of all regular string, char and raw-string literals old vs new with **no normalization**: `literal_token_differences=0` across all 590 files.
During the first format pass, ktlint changed literal text in 24 files:
- 106 raw-string literals across 20 files: closing `"""` indentation changed (inside the string value) and one `${paragraph}` became `$paragraph` in `LyricsSourceFormattingTest.kt`. All 106 raw literals were restored byte-for-byte from `HEAD`.
- 4 regular string literals: 3 redundant-brace rewrites (`"${it} Album"` -> `"$it Album"` in `LibraryAlbumsContentTest.kt`, `"${it} kbps"` -> `"$it kbps"` in `TrackInfoContent.kt`, `"line ${it} "` -> `"line $it "` in `RotatingLogFileParityTest.kt`) and 1 multiline template expression wrap in `Version13Database.kt`'s SQL literal. All 4 were restored byte-for-byte from `HEAD`.
Restoring these produced/left the remaining auto-correctable findings listed above (105 `indent` raw closing quotes, 4 `string-template`, 2 `argument-list-wrapping`).

### Source-scanning test exception

`StorageMigrationTest.D_DB_01_single_app_scoped_database_instance` scans production Kotlin sources for the literal text `"Room.databaseBuilder"`. `ktlint -F` split `Room` and `.databaseBuilder` onto separate lines in `SistrumDatabase.kt`, making the test fail (expected `[SistrumDatabase.kt]`, got `[]`). The call was kept on one line as `Room.databaseBuilder(context, SistrumDatabase::class.java, databaseFile.absolutePath)` (formatting only, no test change) and the test passes again. This leaves 1 `chain-method-continuation` finding in `SistrumDatabase.kt`, documented above.

## Verification

- `:androidApp:compileDevDebugKotlin`: green.
- `:androidApp:compileDevDebugUnitTestKotlin`: green.
- `:androidApp:compileDevDebugAndroidTestKotlin`: green.
- `:androidApp:assembleDevDebug :androidApp:assembleProdDebug`: green.
- `:androidApp:testDevDebugUnitTest --rerun -PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so -PhostJniDir=build/host-jni`: **166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors**.
- `:androidApp:testProdDebugUnitTest --rerun -PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so -PhostJniDir=build/host-jni`: **166 suites / 1203 tests / 0 skipped / 0 failures / 0 errors**.
- `:sharedLogic:testAndroidHostTest --rerun`: **24 suites / 169 tests / 0 skipped / 0 failures / 0 errors**.
- `@Test` counts before/after: **1203 unit / 383 device** unchanged; device/instrumentation tests were compiled only.
- Intermediate observations: one full dev run failed 2 `PlaylistScreenParityTest` cases with transient `Dispatchers.Main is used concurrently with setting it` (the class passed alone in 18/18 and the next full dev run passed 1203/1203); one StorageMigration source-scan failure was fixed by the `Room.databaseBuilder` formatting exception above.
- `git diff --check`: clean. **0 staged**, no commit/push. 590 tracked `.kt` files modified + new `.editorconfig` + `workflow/tasks/TOR009/` evidence.

## Not run

- Device/instrumentation tests (`connectedDevDebugAndroidTest`); androidTest sources were compiled only.
- Full lint/release build, GitHub CI, and official `workflow/cli.py check` (Horus runs the official check).
