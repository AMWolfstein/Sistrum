# TOR-004 design decisions and score deviations

This file records the in-repository comparison matrix and the decisions that are not obvious from the
code. It is deliberately short; the detailed external analysis remains a working note, not a
mandatory project document.

## Component matrix

| Component | Decision | Evidence / reason |
|---|---|---|
| Task registry, IDs, history, independent review binding | **KEEP** | `workflow/registry.py`, `review.py`; existing lifecycle is sufficient. |
| CGC 0.6.13, SQLite graph, staged publication, incremental cache | **KEEP / IMPROVE** | `codegraph/cgc_adapter.py`, `cgc_incremental.py`; scope preservation and LSP invalidation were fixed. |
| Audit engine, linter runners, protected paths | **IMPROVE** | `codegraph/audit.py`, `audit-config.json`; stable IDs, baselines, graph checks and state were added. |
| Test-quality and coverage hints | **MERGE / IMPROVE** | `test_checks.py` and `test_relationships.py` now share graph evidence with filename/LCOV fallback. |
| Serena adapter and environment | **REMOVE** | Direct LSP covers definition/references/documentSymbol; Serena files/deps are gone. |
| `commits.md` generation | **REMOVE** | No file, CLI, setup creation or documentation remains. |
| Three-round review cap | **REMOVE** | Replaced by unlimited rounds plus same-root-cause recovery. |
| Review package | **IMPROVE** | Acceptance, impact, tests, audit state, staged/worktree hashes, regressions and coverage gaps. |
| Refactor Mode | **ADD (smallest correct path)** | Opt-in blind packet + bound assessment + mechanical score; normal audit stays score-free. |
| Local commit hook | **ADD** | Setup installs it only when safe; planning-only commits and merges are allowed. |
| Durable findings/score state | **ADD** | One ignored `.work/state/workflow.sqlite`; graph rebuilds cannot erase it. |
| New task/planning/ledger/agent system | **REJECT** | Duplicates the registry/review/TOR flow and adds maintenance cost. |

## Score deviations from Desloppify (clean-room reimplementation)

No source, tests or docs from the OSNL Desloppify projects were copied. Our model follows the
verified properties, with these explicit deviations:

- Fixed pools **25% mechanical / 75% subjective**; the owner decision, not a configurable pool split.
- Provisional mechanical-only score until a blind packet is filled by a different named reviewer.
- Mechanical score is the weighted pass rate over files checked: `100 * max(0, 1 - penalty / files)`.
  Upstream uses `MIN_SAMPLE = 200` to damp one dimension against others; there is one mechanical
  pool here, so under 200 files is only reported as a `small` sample, never used to raise the score.
- Suppressed findings remain visible and still incur the mechanical penalty; they cannot inflate a target.
- Configuration/scope baseline hash covers audit config and tool config files, not production file
  names. Audit history also binds the test manifest; Refactor Mode compares per-test-name counts and
  assertion counts directionally, so adding a test/assertion is allowed while deleting/weakening one
  blocks until an accepted reason. In-code suppression comments are counted per file; an increase is
  a configuration change requiring an accepted reason. Production split/move does not invalidate the
  baseline; moving into a protected path does.
- `verified` is only populated for a complete, non-provisional scan; an incomplete detector set marks
  the target `UNVERIFIED`.
- No target-match penalty, no hidden queue/triage, no autonomous agent.

## Section 2 coverage decisions

- Complexity, naming, unused dependencies, security and error handling are delegated to the existing
  compiler/linter rules (Dart analyzer, Cargo/Clippy, Android Lint, clang-tidy, Ruff, ShellCheck) and
  the configured allowlists. They are not reimplemented as a second detector framework.
- Graph checks cover import cycles (source-derived because CGC may lack IMPORTS edges), oversized
  functions/classes (module nodes excluded), fan-out, duplicate bodies and flat directories.
- **Unnecessary abstractions** is an explicit subjective dimension in the Refactor packet; it is not
  mechanically detected. The same applies to architecture/naming/error-handling judgement beyond
  linter output.
- Missing tools or stale graphs are reported `UNAVAILABLE`/`PARTIAL`; they never resolve old findings.

## Known limits

- Only Dart was exercised against a real LSP server; other servers are reported absent.
- The benchmark covers Python/Shell audit and score calculation; Dart/Rust full-scan accuracy and
  incremental timing are not claimed here.
- Reviewer identity is a named label, not a cryptographic signature.
