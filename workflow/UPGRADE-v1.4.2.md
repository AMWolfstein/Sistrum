# v1.4.2 — Execution efficiency and quality audit

Apply over v1.4.1 as a separate workflow-only maintenance commit. Do not change AGENTS.md, records, state.py, CGC, application code, Git hooks, or an active task's saved stash. This document and the routed local policy specify the new numeric-estimate and verification behavior; the previous root AGENTS.md remains byte-identical for safe maintenance. Agent assignments remain external to the workflow.

## Verification without repetitive full runs

For active adaptive tasks:

* `python workflow/work.py verify ID --only "exact approved check name"` runs that approved command alone, records its own local diagnostic logs/JSON, and cannot satisfy any delivery gate. Repeat `--only` to select multiple approved names. The diagnostic run neither overwrites nor promotes task verification. During implementation use existing project-native narrower test commands when appropriate.
* `python workflow/work.py verify ID` evaluates all approved checks; it executes a check or reuses a prior actually executed PASS only for a supported direct host command with an explicit owner-approved complete-input policy. The result labels each command EXECUTED/REUSED, carries the origin hash and log digest, and shows cache eligibility. Successful checks may be reused independently even if another check failed. A failed/mixed outcome for the same bound inputs is not cacheable. The current full matrix must satisfy all required checks before review and delivery.
* `python workflow/work.py verify ID --fresh` runs all checks again, without reuse. Final integration always runs fresh. Builds, arbitrary shell commands, device tests and unknown-input commands are not reused. Let Gradle/Flutter use their existing incremental builds; the workflow does not certify or skip a build artifact on its own.
* Review and local commit gates validate the current diff, required checks, source records, reusable fingerprints and log hashes. Historical CI can validate record bindings without requiring ignored logs on another machine. Diagnostics are local only. Preserve original failed and mixed results; a pass on retry does not establish that a test was flaky.
* Legacy non-adaptive tasks retain their original explicit whole-record `--reuse` behavior. Evidence created before 1.4.2 or before the current task contract epoch lacks the required per-check bindings and is not promoted into the new cache.

### Cache input policy (optional, not a new mandatory gate)

Within the exact check object in an owner-approved task contract (or new plan), add a policy only after source-level read-set analysis. Example shape, not a ready-made policy for Sistrum:

```json
{
  "name": "host tests",
  "argv": ["flutter", "test", "--no-pub"],
  "required": true,
  "cache_inputs": {
    "paths": ["lib", "test", "assets", "scripts"],
    "external_env": [],
    "external_tools": [],
    "reason": "Reviewed imports, fixtures, generated files, subprocesses and complete deterministic read set; this example is only valid after that review.",
    "owner_approved": true
  }
}
```

`paths` are explicit existing repository-relative files/directories, including ignored generated files if consumed; `external_env` names environment variables whose values identify external input files/directories; `external_tools` optionally names external executables. The environment is hashed, not logged. Account for SDK, dynamic reads, package assets, external native libraries, fixtures, generated files, working directory, feature defines, test data and actual behavior. Do not approve a guessed read set; any missing, unsafe, changing or unproven input yields fresh execution. Flutter bindings include package configuration, package roots and relevant SDK files as well as basic Dart source/test roots; size limits and symlinks may cause a conservative miss. Caching requires deterministic, non-device, non-network, non-stateful host checks. The cache does not infer a complete read set from CGC or prove an agent's claim correct. Review the declared complete read set independently. Use `--fresh` if in doubt. Do not add cache policies to final integration or change acceptance criteria to get a cache hit.

An existing task can adopt an approved input policy using the supported `task amend ID --plan FILE --reason ... --owner-approved` after resume. This creates a new epoch; no prior PASS is silently transferred. Keep all original commands, required flags, scope and acceptance. If the scope is uncertain, leave the policy absent. The exact checks in T004 include both engine variants; do not remove either while both are required. First isolate the two failing device check groups with `--only`, then run the full matrix after fixes stabilize. The first full 1.4.2 verification may still take as long as before. This release makes repeated diagnosis cheaper but does not guarantee reuse or a particular speedup on the physical device.

## Advisory estimates and delivery messages

For v1.4.2 adaptive tasks, numeric changed file/line/new file/binary estimates are advisory (`CHANGE_ESTIMATE`); no approval or dedicated budget justification is required solely for an overrun. Guard reports classify changes into production, tests, generated, documentation, third_party and vendored heuristically; workflow records are excluded from application diffs. Review actual complexity/necessity. Scope, dependency permission, unauthorized test deletion, suppression, protected paths, large-file inspection, independent review and acceptance remain binding. Earlier commit validation retains original version-specific budget semantics.

After normal task completion, use `python workflow/work.py commit ID --subject "feat(audio): describe actual change" --description-file .work/commit-description.md`. The subject must be a conventional commit subject; the CLI adds `(ID)`. It is stored as delivery metadata, not an amendment of the reviewed task contract. Existing subjects/history are not rewritten. Push only when the owner authorizes.

## Implementation quality

The existing router supplies compact language and technology profiles for the affected Dart/Flutter, C/C++, Kotlin/Java, Rust, Python, Lua, SQLite, Gradle/CMake, FFI/JNI, audio and metadata work. Existing full specialist guides remain optional when relevant; the existing Matt Codebase Design skill is selected for relevant architecture/feature/refactor work. Self-review the diff for cohesion, ownership, errors, duplicated responsibility, avoidable abstractions, test quality and retained behavior before handing it to the independent reviewer. No extra gate, agent or downloaded skill.

## Application-only audit

`python workflow/work.py audit --level quick|full|deep [--kind tests] [--path ...] [--lang ...]`

* Quick: source-only supplemental test/quality candidates and mechanical metrics; no expensive compiler/CGC invocation. Full: existing CGC/native audit plus supplementary candidates, Python AST test checks, C++/Lua and other language pattern signals, and technology review checklists. Deep: Full with explicit optional owner-approved `--checks FILE` for installed runtime tools. No automatic sanitizers, device tests, mutation engine, or dependency installation. Run mutation tools only in a disposable worktree with explicit permission. No results are fabricated if unavailable.
* Import existing reports using repeated `--coverage-report <repo-relative LCOV>` and `--junit-report <repo-relative XML>`. Report observed line/branch/function metrics, test counts, slowest cases and mixed outcomes. These imported reports do not attest current source, configuration or device. Mixed outcomes are signals to investigate, not proof of flakiness. Raw XML output is not copied into the report.
* Supplemental static scans are heuristic candidates: literal-true assertions, direct assertion absence in Python tests, AST-identical Python test bodies, timing waits, skip markers, native allocation/global-state/FFI boundaries, privileged Lua API and metadata markers. They do not establish semantic duplication, correct behavior, excessive mocking, race freedom, complete call-graph reachability or sandbox security. Explicitly select owned adapters in third_party when auditing them. Existing CGC code and its coverage/exclusions remain unchanged.
* Health weights: static/graph 20, command execution 15, test quality 15, test coverage 10, architecture 15, simplicity 10, reliability/safety 15. Independent evidence-backed assessment is required for test quality, architecture and reliability/safety. Existing LCOV without verified run provenance remains observational and gets no coverage score; an incomplete composite is expected rather than a fake total. The command-execution score is not test-case coverage. Reports remain ignored in .work/health and .work/audit. No score is a delivery gate.

## Safe upgrade during suspension

The maintenance marker and checkpoint ref stay on the original machine. Confirm `maintenance status` reports SUSPENDED and the stash ref matches the recorded stash; keep the separate backup and evidence. Follow the package's APPLY.md and manifest, run workflow-maintenance, doctor and validate, commit only the listed workflow files, then validate history against the original HEAD before resume. Never pop/drop the stash, erase .work, reset the repository, rewrite records or bypass hooks. Resume with `maintenance resume --reason "Resume after v1.4.2 workflow-only maintenance" --owner-approved`. Refresh graph and perform fresh independent review; verify restored bytes and staged state. Any failure stops the process and leaves the checkpoint intact. Do not change AGENTS.md, because the current root file and its template must continue matching and the owner requested a workflow-only maintenance commit.
