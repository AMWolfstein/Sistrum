> Historical upstream reference; use ../README.md for Horus commands and paths.

# Validation — incremental workflow upgrade

## TOR-004 slices 5–8 correctness matrix

| Requirement | Evidence |
|---|---|
| Stable finding id across line shifts | `test_state.test_stable_id_ignores_line...` |
| Baseline new/existing/resolved/accepted | `test_state.test_new_existing_resolved...`, `test_explicit_baseline...` |
| No resolution without a completed detector | `test_state.test_missing_tool...` |
| Scoped update keeps the full graph | `test_code_tools.test_scoped_update_keeps_the_previous_graph_scope`; full/incremental equality in `test_cgc_adapter` |
| Direct/import/indirect/shared/uncertain test links | `test_code_tools.test_relationships...`, `test_test_checks` |
| No test deletion / missing edge is UNVERIFIED | same tests; `new_code_without_test` only with `--base` |
| Review beyond three rounds and same-root recovery | `test_registry.ReviewEvidenceTests` |
| Stale diff / self-review refused | `test_registry.ReviewEvidenceTests`, `test_review_notes` |
| Hook exact staged content, partial staging, new files | `test_hooks` |
| Hook planning-only and user-hook preservation | `test_hooks`, `test_bootstrap` |
| Setup rerun/offline/idempotence; hook only when absent | `test_bootstrap`, `test_environment` |
| Refactor score/provisional/coverage/config invalidation/resume | `test_score`, `test_refactor` |
| Blind packet, bound assessment, stale/partial/self/unevidenced refusal | `test_refactor` |
| Unnecessary abstractions are an explicit subjective dimension | packet rubric in `refactor.DIMENSIONS`; `test_refactor` |
| Missing tools, stale LCOV, stale graph, unsupported language | existing audit/CGC tests, `test_refactor` |
| LSP cached file invalidated by changed import | `test_lsp_overlay.test_a_changed_import_dependency...` |

## Same-snapshot old/new benchmark (HEAD f05cd77 vs working tree)

One run on the same machine, same Python/tool versions, same fixture content. Old implementation is
the `f05cd77` export under a temporary Git repository; new is the working tree. Wall time includes
Python startup and the configured linters; max RSS is the child high-water mark.

| Scope | Old | New | Findings |
|---|---|---|---|
| Fixture `src/*.py`, `src/*.sh` (`--kind code`, Python+Shell) | 0.161 s, 53.4 MB | 0.131 s, 53.8 MB | 1 / 1 |
| App `scripts/` (`--kind code`, Python+Shell) | 0.368 s, 53.4 MB | 0.703 s, 55.7 MB | 1 / 1 |
| Score calculation, 10,000 runs (new only) | — | 1.022 s, 16.1 MB | deterministic |
| Accuracy fixture: 1 unused import, 1 clean file, 1 test string naming the file | 1 finding, 0 false positives (FINDINGS) | 1 finding, 0 false positives (INCOMPLETE: graph absent) | TP/FP=1/0 |
| Dart fixture: 1 unused import, 1 clean file | 1 finding, 0 false positives | 1 finding, 0 false positives | TP/FP=1/0 |
| Dart graph update, 2 files | full: 6 nodes, 6 edges | incremental: 6 nodes, 5 edges after removing one call | incremental touched only the changed file |
| Graph checks, 2 Dart files with 140-line bodies and duplicate body | — | 0.001 s, 3 expected findings | oversized ×2, duplicate ×1, FP=0 |
| Full vs incremental graph equality | covered | covered | `test_cgc_adapter` full_dump equality; failed update keeps last graph |

The new run is slower on `scripts/` because it imports state/graph support and has graph checks
available; the fixture run is within noise. A Dart `lib/utils` comparison was attempted but the old
export has no resolved package configuration: old returned INCOMPLETE after 123 s while new returned
35 findings after 107 s. That pair is **not** a valid comparison and is not counted as evidence.


Python 3.13 on Linux, 8 cores. Application sources, dependencies and CI were not changed.

## Tests

- `python3 -m unittest discover -s workflow -p 'test_*.py'` in an installed copy: **131 passed**
  (registry, lock recovery, interrupted operations, IDs, review evidence, memory/commits, bootstrap, environment).
- `python3 -m unittest discover -s workflow/codegraph -p 'test_*.py'`: **162 passed**
  (CGC engine semantics, adapter, parser cache, audit/code-tools incl. workflow exclusion, shell and direct LSP adapters).
- `setup --offline`, `doctor`: PASS in the installed copy.

## CGC benchmark (829 Dart/Kotlin/Java/C++ files from the Sistrum app, same tree for every run)

| Run | Cold | No change | 1 file changed | Nodes / edges |
|---|---|---|---|---|
| Legacy Node CodeGraph 1.6.2 (`init` / `sync`) | 22.2 s | 0.9 s | 3.1 s | 20,413 / 60,700 (its own schema) |
| CGC 0.6.13 plain (`CGC_OPTIMIZE=0`, workflow SQLite engine) | 588 s | 0.2 s | 590 s | 11.0 k symbols; 20,325 CALLS |
| CGC 0.6.13 optimized (default) | **68.9 s** | **0.2 s** | 60.5 s | 11.0 k symbols; 20,322 CALLS |

- Optimized vs plain CGC: **8.5x faster cold**, same File/Function/Class/CONTAINS counts; CALLS differ by 3 of 20,325.
- Incremental: 828/829 parses came from the cache; the remaining ~52 s is graph serialization, which is
  rebuilt in staging. Incremental is therefore only ~12% faster than cold.
- The legacy tool is faster on this corpus. It is a different engine (no cross-language relationships, Node/npm
  runtime, different node kinds), so node and edge counts are not comparable one-to-one. The upgrade targets
  the spec (one Python/SQLite stack, offline, atomic publication, stale-graph reporting), not raw speed over legacy.

## Behaviour checked

- Failed update keeps the last graph and reports it stale (`test_cgc_adapter`).
- Generated artifacts and `workflow/` are excluded from audits/tasks/commits unless `--workflow` is passed.
- Stale lock reclaim: dead PID, reused PID (kernel start time), foreign host and concurrent contenders; interrupted reserve/complete repaired.
- Review evidence is invalidated by any later change to reviewed files; administrative records do not invalidate it.
- Ordinary tasks run with no CGC, no Git, or a failed graph; administrative failures never block development.

## Limits

- Parsers (tree-sitter) are downloaded once by `setup`; indexing works offline afterwards.
- Only Python 3.13 was run; 3.10 is untested. Rust/other-ABI parser behaviour was not verified.
- The independent review is described in the final report, not in this file.

## Independent review

A fresh read-only reviewer (not a Justice League member) found no high-severity issue. Fixed from its findings:
stale-lock reclaim now serializes on a guard directory; a hash-bound PASS cannot complete when Git cannot verify
the change; completion/resume recompute against the base recorded by the last review; `setup` no longer holds the
registry lock during installs; subprocess timeouts are reported instead of tracebacks; option-like Git bases rejected.
Known and left: a round-3 PASS that goes stale cannot be re-reviewed (reported as unresolved, other tasks continue);
`memory add` rewrites the managed memory file (hand-edited prose is not preserved).

## Second independent review (Green Lantern, commit 9519daed): CHANGES_REQUIRED, fixed here

- HIGH: a PASS could be recorded on a change the reviewer never saw → `review --diff-hash` (printed in the package) is refused on mismatch.
- HIGH: a recorded PASS without implementer ignored `--implementer` at completion → now compared with the reviewer and required by the CLI.
- Policy/skills no longer stop a task when the code-map refresh fails; `publish` no longer deletes the manifest before the swap; `doctor` lists missing parsers.
- Then fixed (all remaining findings): partial staging is detected and reported (warning, not a gate); the hash now covers symlink targets and the executable bit of new files; the reclaim guard records its owner and the lock token is re-checked before removal; `repair` closes records of tasks completed before an interrupted write; interrupted `init --migrate` / `migrate` reruns clean legacy twins and validate; output directories refuse symlinks; ShellCheck runs in batches of 200 without skipping files; Ruff receives only the selected files; support files install through a temporary file; IDs above 999 validate.
- Residual: lock reclaim of a process paused between its last check and the removal is narrowed, not eliminated (a kernel lock would remove it, but breaks the process-identity recovery the spec asks for). Windows was not tested.

## Third independent review (Green Lantern, commit 72c81ae5): CHANGES_REQUIRED, fixed here

- HIGH: a PASS can no longer be recorded without `--diff-hash` inside Git, and the CLI `task complete` only closes a recorded PASS (it never creates one). Skills, policy and README examples follow the new two-step flow.
- HIGH: `init --migrate` is repeatable after rows were already converted (canonical rows are accepted on re-import); legacy record files are removed only when identical to their converted twin.
- MED: reclaim of a dead lock is arbitrated by an OS file lock (`flock`) that dies with its holder; `repair` also regenerates `TASK_HISTORY.md`; the graph database and manifest are published as one generation switched by an atomic `current.json`; managed output files refuse symlinks; file names beginning with `-` are passed after `--`; the README no longer says to stop a task when the map refresh fails; indexing never downloads parsers on its own (only `setup`, or `CGC_ALLOW_PARSER_DOWNLOAD=1`) and `setup` reports `indexing.ready`/missing parsers; the review package shows file mode and symlink targets and prints `--base` when it is not HEAD.

## Third review (commit after `b49e863d`)

Findings fixed: v1 migration checks every destination before writing and refuses to overwrite a different file;
`init --migrate` on an existing registry finishes the legacy-record cleanup (one `rename_id` rule for init, migrate
and cleanup); `current.json` is read once per operation (`Store.snapshot()`), must name `db/graph-<gen>.sqlite` /
`manifest-<gen>.json`, and the previous version is kept so an in-flight reader finishes; cleanup failure after the
pointer switch is a warning, not a failed publish; lock creation and owner-record write happen under the reclaim
`flock`; `--diff-hash` needs at least 16 characters and completion inside Git refuses an unbound round; `index.lock`,
audit logs/reports and `request.json` refuse symlinks and use unique temporary files; `setup`/`indexing.ready` also
requires the pinned CGC. Tests: 86 workflow + 99 codegraph pass in an installed copy.

## Fourth review

Fixed: the pointer must be an object naming a database and manifest of one generation (`valid_pointer`); the manifest
carries its generation and `index`→`extract` and `status` read that exact version (state records its generation, a
mismatch reports stale); versions stay for 10 minutes and the previous one always, and a reader whose version vanished
re-reads once; lock-arbitration wait honours the lock timeout; `init --migrate` also restores a missing history;
Android Lint / clang-tidy logs refuse symlinks and write atomically; `resume` no longer calls an unbound PASS bound.
Tests: 88 workflow + 100 codegraph pass in an installed copy.

## Fifth review

Fixed: `Store.view()` is the single consistent read (pointer, manifest, last-attempt state; repeated when the pointer
moved) used by `status`, `stale`, the reuse check and `read_graph`, which now returns the manifest of the generation it
actually read (a vanished pinned version re-reads database and description together); `publish` stores the generation in
the manifest it returns; retention starts when a version is replaced; `read_json` never follows a symlink; Android Lint
log and XML report are written atomically through `write_managed`; `resume` reports an exhausted round budget instead of
asking for a fourth round. Tests: 88 workflow + 103 codegraph pass in an installed copy.

## Sixth review

Fixed: `extract` judges `stale`/`reused` from the version it actually read when the returned one vanished; `publish`
refreshes retention timestamps only on real managed files (never through a symlink); `view()` reports `stable: False`
after five unstable reads and `status`/`stale` then say the graph was republished; an interrupted Android Lint run
keeps its partial log (atomically) or drops the log reference. Tests: 88 workflow + 105 codegraph pass.

## Seventh change set (CGC improvements)

Added: in-place one-file update (`cgc_incremental.py`; eligibility and fallback in `cgc_adapter.incremental_plan` /
`build_staged`); optional language-server overlay (`lsp_overlay.py`, `cgc_adapter.py lsp ...`); `code_tools.py tests`
(test→code table); vendor and Windows-only C/C++ exclusion; `CGC_UPGRADE.md`; the three LOW findings of the sixth review
(vanished file during `extract` marks stale, `utime(..., follow_symlinks=False)`, Android Lint log delete failure no longer
aborts the audit).

Measured on Mornye (829 indexed files, Linux): in-place update 17 s vs ~60 s full rebuild; graph after the update was
compared with a full rebuild of the same sources for a Dart rename, a Kotlin rename and two edited Dart files: 0 node and
0 relationship differences (17–25 s vs ~58 s). A Dart name-collision edit ran as a full rebuild (the earlier state was
failed), so that case is covered only by the small unit test of a new definition binding an unresolved call. The real Dart language
server confirmed 2 CGC calls and added 1 call CGC missed (`Box().open()`) on a two-file project.

Not measured / not done: a full-size LSP extraction was not rerun here (Superman measured 17.8 min for Dart); Rust, C/C++,
Python, Go, Kotlin and Java servers are wired by the same code but only Dart was run against a real server; the C/C++
"edge points at the header declaration" finding was not turned into a rule (no reproducible sample; clangd confirmation
covers it when `compile_commands.json` exists); no separate Dart collision heuristic was added because CGC already labels
those guesses `HEURISTIC_CALLS` (INFERRED) and an exploratory by-receiver rule in scratch (not preserved, so not reproducible) matched only a few dozen of ~25.7k Dart edges.

### After the seventh review (CHANGES_REQUIRED 575e6fb2)

Fixed: an unchanged class that inherited from an external name is relinked when a changed file defines that name, and
unreferenced external symbols are purged (Kotlin `Base`/`Child` case, now a test); LSP cache read/write/log refuse
symlinks, use exclusive temporary files and validate entries; the cache is bound to the server command and version;
`lsp apply` keeps a failed CGC attempt failed; a malformed cache cannot break an index; failure to copy the graph falls
back to a full rebuild and every full-rebuild choice records its reason; the Windows-header check no longer reads
through links and ignores `#if` blocks unrelated to the include; upgrade/rollback and command-order docs corrected.

Round 9 (GL on `3c0366d3`): the manifest now records a per-language fingerprint of the applied cache, so a refreshed cache whose merge failed is merged again by the next `index` even when the server identity is unchanged; languages whose server probe fails keep their recorded counts and fingerprint.

Tests after these fixes: 88 workflow (installed copy) + 141 codegraph (3 skipped) pass.

Eighth round: inheritance relinking now covers every file whose class extends a relinked one (3-file chain, Kotlin and Java, add and rename of the base); the overlay merges a cache only when it came from the installed server and version; input paths reject a symlink in any component; a forced rebuild records its reason.

Ninth round: a malformed language-server setting is a warning (never an index failure); the overlay records the server identity per language and removes the marks of a replaced server on the next index (also on a reused graph) because CGC's original method is kept in each marked edge; links in any path component stop the Windows-header read.

Tenth round: an in-place update clears the previous overlay from its own copy before publishing (a failure keeps the previous graph and reports stale); a malformed server setting merges nothing for that language and is reported as a warning; an undecodable version probe cannot stop an index.

Eleventh round: a server whose version cannot be read right now is not treated as replaced (the published overlay stays, a warning is recorded, and the next index retries); a broken server setting on a reused index clears the old marks and warns, as `lsp apply` does.

Twelfth round: the overlay is now decided per language (`overlay_decisions`: merge / clear / keep), so one server's trouble never changes another language's overlay or hides its warning; a version probe with a non-zero exit or no output counts as unreadable; a valid cache that could not be merged (for example after an in-place update) is retried by the next index.
