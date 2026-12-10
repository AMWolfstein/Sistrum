> Historical upstream reference; use ../README.md for Horus commands and paths.

# Code navigation tools

Standalone **CodeGraphContext (CGC) 0.6.13** on the workflow SQLite engine, resource/Bash/native
adapters, and direct language-server semantic queries. No MCP server, tasks, planning, review gates,
fingerprints, hooks or application dependencies. Run commands from the repository root.

## Installation

Python 3.10+ only. No Node, no database service.
`python3 workflow/work.py setup` does this for you; manually:

```sh
python3 -m venv .work/code-tools-python
.work/code-tools-python/bin/python -m pip install --no-deps -r workflow/codegraph/requirements.txt
python3 workflow/codegraph/cgc_adapter.py version      # also: status, compat
```

`requirements.txt` is fully pinned and installed without a resolver. CGC's own graph-database and
server dependencies (kuzu, falkordb, redis, mcp, ...) are deliberately absent: CGC runs on the
workflow SQLite engine (`cgc_sqlite.py`), registered in place of its embedded database. The installed
CGC package is never modified.

Direct language-server queries need no packages: a server already on `PATH` (or named by
`WORKFLOW_LSP_<LANGUAGE>`) is used, and nothing is downloaded or installed. Supported languages and
default commands are in `lsp_overlay.LANGUAGES` (Dart, Rust, C/C++, Python, Go, Kotlin, Java).
SDKs and language servers remain external prerequisites; missing servers are reported, never
presumed. On this Android project use the configured Flutter/Dart SDK, JDK 25 and Rust 1.99.1.
Semantic references are separate from a complete call graph and do not replace compiler checks.

## Update the map

```sh
export CODEGRAPH_SHELL_PYTHON="$PWD/.work/code-tools-python/bin/python"
python3 workflow/codegraph/code_tools.py update
```

One command collects CGC symbols/relationships (calls, imports, inheritance, containment), structured resource links,
parse-only Bash evidence, JNI/UniFFI boundary candidates and literal Flutter
platform channels. Outputs live in ignored `.work/codegraph/`; the source checkout
is never executed by these graph/resource/shell collectors. CGC indexes a private, hard-linked
mirror, so the application tree is never written (no `.cgcignore`, no caches). Missing Bash dependencies stay explicit coverage gaps.

Default inventory: existing tracked and unignored untracked source files reported
by Git, filtered to the supported extensions. Excludes `.git`, `.work`,
`.dart_tool`, `node_modules`, `build`, `target`, `vendor`, `third_party`/`third-party`/`thirdparty`,
`Pods`, `.gradle`, `.cxx`, `.venv` and `__pycache__` directories. C/C++ files only the Windows
toolchain builds (a `windows/`, `win32/` or `winrt/` directory, a `*_win`/`*_windows` name, or an
unconditional Windows header include) are out of scope on Linux and macOS and are listed under
`scope.excluded`; `WORKFLOW_INCLUDE_WINDOWS=1` keeps them. The saved `scope` lists inputs and exclusions. Tests and
tracked generated sources are included. A deleted tracked file is ignored.

For a limited region (replaces, rather than merges with, the saved map):

```sh
python3 workflow/codegraph/code_tools.py update --paths \
  lib/models/theme_settings.dart lib/theme/mornye_theme.dart rust_backend/Cargo.toml
```

Resources currently cover JSON, ARB, XML and TOML. YAML and Gradle/CMake semantics
are unsupported. Native matching uses only simple enclosing JVM owners and literal
JNI names/macros; nested/overloaded/dynamic cases remain unresolved. Channel records
are literal construction candidates, not proven connected handlers or runtime calls.
No generic Dart-to-Rust call is invented from matching names.

### How the graph is built and kept

- **Optimizations are on by default** (`CGC_OPTIMIZE=0` disables them for comparison): process-pool
  parsing sized by CPU and free memory (`CGC_WORKERS`), a content-addressed parse cache so unchanged
  files are never reparsed (incremental updates), bulk node/edge writes, cached tree-sitter queries and
  in-memory graph persisted to one SQLite file. The speedups are installed only when CGC's version and
  the SHA-256 of every CGC function they replace match the verified values (`cgc_adapter.py compat`);
  otherwise CGC runs unmodified and the reason is reported.
- **Staged publication.** A graph is built in `.work/codegraph/cgc/staging/`, validated (SQLite
  integrity, no skipped-write markers in CGC's log, engine saves and error counters, File nodes for the
  mirror) and swapped in with one atomic rename. A failed, timed-out or interrupted update keeps the
  last valid graph; `status` / the update output report it **stale** with the reason.
- **No generated artifacts in tasks or audits.** Graph, mirror, logs and caches live only under
  ignored `.work/`; application audits and maps skip `workflow/` and its installed assets
  (`--workflow` includes them).
- **In-place update.** When the file set is unchanged and only a few files changed (at most 25 and at
  most a tenth of the files), the published graph is copied and only those files are re-indexed, then the
  files that call into them, inherit from them or call a name they define are re-linked
  (`mode: incremental` in the manifest; ~17 s instead of ~65 s on 829 files). The result is compared
  with a full rebuild in the tests and must be identical. A changed file set, a CGC or adapter change,
  20 updates in a row, any error or a failed check falls back to a full rebuild and records
  `incremental_fallback`. `CGC_INCREMENTAL=0` always rebuilds.
- **Language-server overlay (optional, off unless a server is installed).** `cgc_adapter.py lsp status`
  shows which servers were found (`dart language-server`, `rust-analyzer`, `clangd`,
  `pyright-langserver`, `gopls`, `kotlin-lsp`, `jdtls`; `WORKFLOW_LSP_<LANG>` overrides the command; nothing
  is downloaded). `lsp extract [--language dart] [--budget SECONDS]` asks the server for each file's outgoing
  calls, caches them per file content hash (only changed files are asked again) and merges them into a
  copy of the published graph: an existing call the server also reports is `lsp:confirmed` (shown as
  `EXTRACTED`, context `lsp`); one it does not report stays, marked `lsp:unconfirmed`; a call only the server
  found is added as `lsp:added`. CGC edges are never deleted. A cache is merged only for the installed server's command and version (with no server installed the cache is trusted as
  recorded, since it still describes the same file contents); replacing a server removes its marks on the next `index`
  (`lsp.identities` in the manifest). A cache is reused only for the same server command and version and for files whose content is unchanged; it is
  not re-checked when a *different* file that a call points into is edited (confirmation can then be stale until that
  caller file changes or the cache is cleared). A missing, slow or failing server only produces a
  warning; the CGC graph is unchanged. Measured on Mornye (Dart) by Superman: a full extraction took 17.8
  minutes, so run it in the background; later runs cost only the changed files. `lsp apply` re-merges the
  cache without asking a server. Dart name collisions (`String.trim()` bound to a local `trim`) are already
  labelled `HEURISTIC_CALLS`/`INFERRED`; the overlay is what confirms or contradicts them.
- **Test → code table.** `python3 workflow/codegraph/code_tools.py tests [--code lib/a.dart]` lists, per test
  file, the application files it calls, ranked, with `confirmed` and `guessed` counts. It reads the saved
  map, so run `lsp extract` first where a server is available (it changes the graph database), then `code_tools.py update` (it
  rewrites the map from the graph), then `tests`. Inline Rust test modules and
  indirect coverage through fixtures or mocks are not seen.
- **Upgrading CGC.** See [CGC_UPGRADE.md](CGC_UPGRADE.md).
- **Not mapped:** local variables and parameters (kept in the database, omitted from the map), and
  calls across languages (a shared name is not a binding; bridges are native-binding candidates).
  `CGC_STORE` relocates the store; `CGC_PYTHON` selects another interpreter.

## Ask about a file or symbol

```sh
python3 workflow/codegraph/code_tools.py query --file lib/theme/mornye_theme.dart
python3 workflow/codegraph/code_tools.py query --symbol MornyeTheme --limit 30
```

Returns symbols, incoming/outgoing relationships, resource/native/channel evidence,
coverage and totals before truncation. Matching symbol names are exact (simple or
qualified); ambiguous matches remain separate. Definitions carry file/line locations.
The saved map is a snapshot: **run update after edits**. No fingerprint or hidden
freshness gate exists. Low coverage or absent references never proves dead code.

Direct language-server verification of the same indexed snapshot:

```sh
python3 workflow/codegraph/code_tools.py lsp symbols --file lib/theme/mornye_theme.dart --depth 1
python3 workflow/codegraph/code_tools.py lsp definition --file lib/theme/mornye_theme.dart --symbol MornyeTheme --body
python3 workflow/codegraph/code_tools.py lsp references --file lib/theme/mornye_theme.dart --symbol MornyeTheme
python3 workflow/codegraph/code_tools.py lsp version
```

The server runs read-only in the private mirror; the application tree is never written. Results are
repo-relative. `status` is `PASS`, `UNAVAILABLE` when the server is missing/unsupported, or `PARTIAL`
on timeout, an unknown symbol or a result outside the mirror; an empty list is never reported as a
silent success for a failed query. Symbols are cached by file content hash and server identity; definitions and workspace-wide
references are not cached. Do not run a graph update and an LSP query
concurrently on the same mirror. Files/toolchains absent from the snapshot produce limited semantic
evidence.

## Low-level adapter and tests

`cgc_adapter.py extract --request FILE --out FILE` keeps the original request/response shape.
Requests contain `root` (absolute), `files` (relative source paths) and optional `auxiliary` files;
the response has `nodes`, `edges`, `coverage`, `stats` and `tool` (version, `stale`, `stale_reason`).
Query results keep the same node/edge fields as before; relationships retain extracted/inferred
labels; ABI signatures and runtime behavior are never claimed verified.

```sh
CODEGRAPH_SHELL_PYTHON="$PWD/.work/code-tools-python/bin/python" \
  python3 -m unittest discover -s workflow/codegraph -p 'test_*.py' -v
```

Tests include the SQLite engine semantics, real CGC indexing (optimized equals plain CGC, incremental
equals full rebuild, stale-graph preservation, engine-error blocking), resource/Bash
regressions, JNI false positives, input containment, navigation and the direct LSP
semantic layer. Missing real tools produce explicit skips. Real LSP smoke checks are
separate because SDK/server availability varies by machine.

## Dead code, optimization and simplification scans

The default audit combines code, test quality and coverage gaps in one report,
without workflow tasks, automatic fixes or test execution:

```sh
python3 workflow/codegraph/code_tools.py audit
python3 workflow/codegraph/code_tools.py audit --lang dart
```

Specific scans remain available:

```sh
python3 workflow/codegraph/code_tools.py audit --kind code --lang dart
python3 workflow/codegraph/code_tools.py audit --kind dead-code --lang dart rust
python3 workflow/codegraph/code_tools.py audit --kind optimization --lang dart
python3 workflow/codegraph/code_tools.py audit --kind simplifier --lang dart
```

Default `--kind all` combines all five categories. `--kind code` selects the three
code categories; `--kind tests` selects test quality; `--kind gaps` selects coverage
hints. With no scope flags the CLI scans the checkout. Choose `--lang`, repeat
`--path` for file/folder scopes, or use `--base REV` for changed files. `--all`
explicitly selects the checkout scope; it is distinct from `--kind all`.
Filters intersect. Reports and full runner logs go under ignored
`.work/audit/<kind>/report.md` and `report.json`; another scan of the same kind
replaces those files. Do not run the same kind concurrently in one checkout.
Standalone equivalent: `python3 workflow/codegraph/audit.py` with the same options.

Dart uses `dart analyze --format=machine`. Rust uses explicit `cargo +<channel>`
from `rust_backend` (the channel is read from `rust_backend/rust-toolchain.toml`),
with `--workspace --all-targets --locked`; dead-code scans
use `check`, while combined/optimization/simplifier scans use `clippy` with perf,
complexity and style lint groups. Python uses `ruff check --output-format=json`
and shell uses `shellcheck --format=json1` on the selected files; both report
`UNAVAILABLE` until installed, and their unclassified checks stay gaps. Compiler
runners may analyze more files than
the selected scope; reported candidates are filtered to selected files. These
runners may write build caches and Cargo may execute crate build scripts; they
do not fix application sources. Activate the repository's Flutter/Rust toolchains
before running. No APK is built by this command.

`audit-config.json` contains the curated diagnostic categories and protected
paths. Generated/vendor code is protected. Source-only code kinds exclude test
paths; the combined default includes them and Rust inline tests. Suggestions
are **review candidates**, not safe automatic deletions or measured speedups.
Dart suggestions depend on enabled analyzer lints: the allowlists name lints this
project enables (`flutter_lints` plus `analysis_options.yaml`), so a disabled lint
never appears. Kotlin/Java use shared Android Lint; C++ uses clang-tidy with actual compilation
commands. These provide configuration-specific diagnostics, not exhaustive unused
public-symbol/reachability detection.

Findings carry stable ids (`detector::repo/path::detail`, line excluded). `--record` persists
runs/findings in `.work/state/workflow.sqlite`; `--baseline last|<run-id>` reports
new/existing/resolved/accepted/unverified per detector, and `--suppress ID --reason ...` records a
visible suppression. `RAN`/`PASS`/`PARTIAL` count as a detector having run; a finding is comparable
only when the detector ran in both runs with the same scope. `INCOMPLETE`/`UNAVAILABLE`/absent
leaves findings unverified, and resolution needs complete (`RAN`/`PASS`) coverage on both sides.
Missing tools, a partial map or changed scope never resolve old findings.
Normal audit remains score-free; Refactor Mode is the only score consumer.

Exit status: `0` means no selected diagnostics or heuristic findings were emitted; `1` means candidates were found; `2` means incomplete coverage, no matching files, or invalid invocation, including `--kind code` without a saved or current graph. Findings do not make an incomplete scan
complete. Compilation errors or nonzero commands without usable diagnostics never
produce a clean result. A clean scan does not establish that no dead code remains.


## Agent instructions

[Code navigation](../../.agents/skills/code-navigation/SKILL.md) describes graph
and direct LSP use; [audit](../../.agents/skills/audit/SKILL.md) covers report-only
scans and source verification. [Code-auditor](../../.agents/reviewers/code-auditor.md)
provides optional read-only review guidance. Root AGENTS.md links these explicitly;
automatic skill discovery depends on the agent. None restores planning/tasks,
review gates or automatic commits/pushes. Written prompts alone are not independent
reviews, and findings never authorize speculative deletion.


### Test quality and coverage inputs

Test inspection checks literal Dart, Rust inline/integration, Kotlin and Java test
bodies for missing recognized assertions and exact-body duplicates. These are
review hints: helper assertions, expected exceptions, fixtures and parameters may
change the conclusion. Custom/parameterized/multiline syntax and C++ test bodies
are not fully supported and produce partial-inspection notices. Tests are never
automatically deleted or rewritten.

Gap inspection searches the discovered test corpus beyond the selected source
scope for direct name references, then reads existing `coverage/lcov.info` for
Dart and `rust_backend/target/lcov.info` for Rust. Paths/production suggestions are
in `audit-config.json`. No tests or coverage jobs run automatically. Missing,
malformed or older coverage produces INCOMPLETE/PARTIAL evidence. Repeated LCOV
records aggregate hits; a run's exclusions and source revision are not verified.
Indirect tests and assertions must be inspected manually before adding tests or
claiming a behavioral gap. Other languages have explicit missing coverage inputs.

When a saved graph exists, gap inspection also uses its code-to-test relationships instead of names
alone:

```sh
python3 workflow/codegraph/code_tools.py tests
python3 workflow/codegraph/code_tools.py tests --code lib/theme/mornye_theme.dart
```

Rows are `confirmed` (language server/exact CGC call), `inferred` (heuristic call), `imports`
(import only), `indirect` (through one helper) or `uncertain` (shared platform-channel name or native
candidate). The reverse view lists tests affected by one file; shared tests are marked. A missing edge
is `UNVERIFIED`, never proof that no test exists, and no test is ever deleted from these hints. With
`--base`, a changed file with no graph edge is reported as `new_code_without_test` (still
`UNVERIFIED`). A missing/stale map is reported as `UNAVAILABLE`/`PARTIAL` by the audit.


### Android JVM and C++ runners

```sh
python3 workflow/codegraph/code_tools.py audit --lang kotlin java cpp
python3 workflow/codegraph/code_tools.py audit --kind code --lang kotlin java --path android/app/src/main
python3 workflow/codegraph/code_tools.py audit --kind optimization --lang cpp --path android/app/src/main/cpp
```

Activate the project's JDK 25, Flutter, Android SDK and NDK environment first.
Kotlin/Java share one `:app:lintDebug` Gradle invocation, using a checked-in init
script to configure all warnings, enable test-source checking and write fresh
absolute XML output in memory. The tracked `android/gradlew` is used when present,
otherwise the `gradle` on PATH (this repository tracks only the wrapper
properties); none present is `UNAVAILABLE`, never a clean result. Gradle Kotlin
DSL (`.kts`) is not analyzed. The effective test-source setting is logged and
verified; missing/false confirmation makes coverage INCOMPLETE. App
Gradle sources are unchanged. A private per-run report path prevents stale-report
reuse; logs stream to `.work/audit/<kind>/android.log`. First use can compile Rust,
Flutter and Android dependencies. No assemble/APK task, test execution or auto-fix
is requested. Missing wrapper/toolchain, Gradle failure or Lint internal errors are
INCOMPLETE. Ordinary Lint code findings are candidates, not analyzer crashes.

The default variant/source roots in audit-config.json match this repository's
Debug main/debug/test/androidTest/rust wrapper sources. Other source sets and
Gradle `.kts` scripts are uncovered rather than silently cleared. Both JVM language
configurations must agree to share a run. Existing suppressions/baselines can limit
emitted diagnostics. Lint is useful for Android API/performance/simplification
patterns; it does not prove that arbitrary unused public Kotlin/Java declarations
are dead. Raw XML/logs retain diagnostics outside the curated categories; tool
metadata counts those as `unclassified_diagnostics`.

C++ default discovery selects the most recent existing Android Debug arm64
`compile_commands.json` from the configured `.cxx` locations. Other variants/ABIs
are unverified. To select another real configuration or executable:

```sh
export AUDIT_CPP_COMPILATION_DATABASE=/absolute/path/to/compile_commands.json
export AUDIT_CLANG_TIDY=/absolute/path/to/clang-tidy
```

A database directory is accepted too; alternate filenames are rejected because
clang-tidy reads the canonical filename. No database is fabricated or configured
automatically. `clang-tidy` comes from the override, PATH or activated NDK; there
is no runtime download. Selected translation units use the database's actual flags;
missing compile commands (including standalone headers/test targets) are explicit
PARTIAL/INCOMPLETE coverage. Headers are inspected as included, without claiming
that every header was reached. Stale build directories, absent generated headers,
compiler errors and timeouts stay incomplete. Only diagnostics in selected files
are classified; no fixes or native linkage changes are applied.

### Swift and Lua reference sources
`.swift` and `.lua` are included in the application corpus and parser prefetch. Optional LSP commands are `sourcekit-lsp` and `lua-language-server` (override via `WORKFLOW_LSP_SWIFT` / `WORKFLOW_LSP_LUA`). No Xcode or language server is required for setup. Publication fails if CGC silently omits requested Swift/Lua files. This is an inventory/coverage guard, not proof of symbol or call completeness. CGC 0.6.13 actual parser registration and extraction must be validated on the target machine; if unsupported, stop and implement a compatible parser adapter rather than silently dropping files. Dynamic Lua and Swift/native bindings require manual inspection. Full indexing has not been verified in the packaging environment.
