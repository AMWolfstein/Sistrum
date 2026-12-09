# Portable repository workflow

This folder contains the executable helpers, analysis tools, Ponytail provenance,
and installable Spec Kit/agent defaults. Copy the **tracked `workflow/` folder** to
another Git repository; do not copy this project's task registry, history, specs,
quick-task records, project memory or `.work/` environments.

All agents use the same repository instructions. No CLAUDE.md, global agent config,
marketplace plugin or host-specific hooks are needed. These are instructions and
helpers, not an executable sandbox forcing an agent to obey.

## Install or transfer

From the target Git repository root, with Python 3.10+ and Git installed:

```sh
python3 workflow/work.py setup
python3 workflow/work.py doctor
python3 workflow/work.py status
```

No Node, Docker, server, database service or administrator rights are needed. Language-server
queries use servers already on `PATH`; setup installs no SDKs. No app/runtime dependencies, OS
packages, global agent configuration or APKs are installed.

Setup:

- Adds the ignored local `.work/` cache rule if necessary.
- Installs **missing** shared instructions, skills, Spec Kit templates/scripts and
  the workflow identity GitHub check from `workflow/assets/`. Existing files and
  project customizations are preserved. Review old custom instructions for compatibility.
- Creates root AGENTS.md pointing to this guide, or appends that entrypoint once
  if an existing AGENTS.md has no workflow reference. Its existing instructions survive.
- Creates TASK_HISTORY.md when absent. With valid local registered tasks it
  reconstructs their completion list; a fresh project gets an empty list and registry.
- **Never replaces or rewrites an existing TASK_HISTORY.md**, even on repeated or
  offline setup. Unknown existing history/legacy task records without matching
  registry are retained and reported INCOMPLETE for explicit reconciliation.
- Installs a local `commit-msg` hook only when none exists; an existing hook is preserved and a
  managed hook is written beside it with manual invocation instructions. Setup never writes a shared
  `core.hooksPath`. The hook is a local safeguard, bypassable with `--no-verify`, not a security boundary.
- Installs the pinned CodeGraphContext (CGC) and parser packages into `.work/code-tools-python`
  from `workflow/codegraph/requirements.txt` (`pip --no-deps`, fully pinned), reusing a healthy
  environment. Everything stays under ignored `.work/`; after this first install the workflow runs
  offline. Explicit environment overrides still win.

`setup --offline` still prepares local support/history but never downloads missing
packages. A new transferred copy can therefore report INCOMPLETE until dependencies
are installed. Missing assets means the folder copy is incomplete, not permission
to import task data from another project.

For transfer from Git, export only tracked files, for example:

```sh
git archive HEAD workflow | tar -x -C /path/to/target-repository
```

The target must already be a Git repository. Do not overwrite a customized target
workflow without reviewing its diff. `workflow/assets/` is the portable default
source; root `.agents/` and `.specify/` are installed/project-specific configuration.
When updating shared workflow instructions, update the corresponding asset too.
Setup is create-only, not a blind upgrade mechanism. Project task data is deliberately
outside this distribution; copying only this folder does not import Mornye tasks.

## Entry points and readiness

```sh
python3 workflow/work.py status
python3 workflow/work.py doctor
python3 workflow/work.py doctor --full
python3 workflow/work.py validate
```

`status` reports branch/commit, changed paths, reserved/completed tasks, next M/TOR
numbers and registry/history consistency. `doctor` checks Git/root/ignored paths,
the pinned CGC 0.6.13 (installed, and its verified speedups compatible) and real pinned Bash/TOML parsing. The optional `lsp` doctor check lists semantic servers already on `PATH`. Core PASS does not mean an application build
or device test passed. `--full` also checks app-tool availability
(Dart, Rust, JDK, Android, clang-tidy, ruff, shellcheck), not execution.

Analysis defaults currently target this project's Flutter/Dart, Rust, Android
JDK/SDK/NDK, Kotlin/Java, C/C++, Python and Bash sources. Toolchain versions are
read from `rust_backend/rust-toolchain.toml`, `android/app/build.gradle.kts` and
`.fvmrc`; **adapt `codegraph/audit-config.json`,
project constitution and platform probes for another project's actual architecture.**
No SDK/JDK/Rust installation or all-language coverage is inferred from copying files.
A new project with different languages/build variants needs its own analysis adapters.

Exit 0 means successful helper operation; INCOMPLETE/error returns 2. Setup may
prepare history/support successfully while missing packages/toolchains remain.
Logs are ignored under `.work/workflow-setup.log`. Managed Python prefixes are
verified before pip; no fake local symlink may redirect installation into system Python.

## Rules for implementation: Ponytail

Before writing source, tests, config or scripts, read/apply
[the core Ponytail skill](../.agents/skills/ponytail/SKILL.md) in full mode. Read the
affected code/callers/config/tests, reuse existing components before adding code,
and make the smallest complete change. Never cut validation, error/data-loss
handling, security, accessibility or relevant audio/hardware guarantees to save lines.
Ponytail governs implementation only; planning documents are not shaped by it.

Use [Ponytail review](../.agents/skills/ponytail-review/SKILL.md) inside the existing
review round; it creates no extra loop. Non-trivial logic needs meaningful targeted
checks; trivial docs need link/template/diff checks, not artificial tests/APKs.
Current owner instructions override defaults; respond in their language. Load only the
skills the task needs; [domain practices](../.agents/skills/domain-practices/SKILL.md) are read
by section, and only when their trigger applies. Also on demand (paths are the installed ones; in this source tree they live under `workflow/assets/`): [diagnosing bugs](../.agents/skills/diagnosing-bugs/SKILL.md)
when a cause is unknown, [language review lenses](../.agents/skills/language-review/SKILL.md) for the languages in
a diff, and [context budget](../.agents/skills/context-budget/SKILL.md) for long or multi-agent work. Keep AGENTS.md short and read documents once.

## Choose the path

Read [project policy](../.specify/project-policy.md) and
[constitution](../.specify/memory/constitution.md).

- Small isolated low-risk modification: [quick-task skill](../.agents/skills/quick-task/SKILL.md),
  one TOR record, no spec/plan or separate final task.
- Substantial/high-risk change or explicitly requested planning: Spec Kit specify →
  plan → tasks. One commit contains all finished planning artifacts. Planning-only
  requests stop there and never authorize implementation.
- Read-only questions/audits/navigation and Git-only fetch/push do not create task records.
- If small work grows or affects playback/native/data contracts/migrations, move
  to full planning; never relabel high-risk work to avoid the plan.

Skills are ordinary instructions in `.agents/skills/<name>/SKILL.md`; any agent
can read them directly. Slash/dollar command names are optional host aliases.
For planned work read `speckit-specify`, `speckit-plan`, `speckit-tasks`, then
`speckit-implement` only when implementation is authorized. Clarify/analyze/checklist
are optional, not an additional approval ceremony.

## Map-first planning and tasks

```sh
python3 workflow/codegraph/code_tools.py update
python3 workflow/codegraph/code_tools.py query --file path/to/source
python3 workflow/codegraph/code_tools.py query --symbol SymbolName
```

Planning sessions start with update/scope inspection **before repository
investigation or technical plan/task drafting**. Query relevant symbols/files and
then read source/tests/build/native registrations. Record evidence/limitations in
plan.md; reuse the map while source is unchanged during that planning session.
Missing coverage can be manually verified and documented, never silently guessed.

The **first action of every task** (ordinary, nested/standalone TOR and final) is a map
refresh limited to the task's files (`update --paths ...`; plain `update` for project-wide work).
There is no dedicated map task/commit. Inspect scope/coverage. A failed refresh never blocks the
task: report it and navigate manually (search, reading), never relying silently on a stale map. The graph is incremental: unchanged files are not reparsed, a failed update keeps the
last valid graph and reports it `stale`. Map/cache stays ignored under `.work/`; evidence belongs
to its task record. A missing edge or a passing compile never proves dead code is unreachable.

## IDs, task records and root history

Never hand-assign IDs/counters. Use the actual returned ID/path, not example numbers:

```sh
# Feature directory is the ordinary Spec Kit directory, not a mission-ID allocator:
python3 workflow/work.py mission new --title "Feature name" --path specs/001-feature
python3 workflow/work.py task reserve --mission M001 --title "First outcome"
python3 workflow/work.py task reserve --mission M001 --title "Cumulative review" --final
# Owner extra in an active feature:
python3 workflow/work.py task reserve --mission M001 --tor --title "Extra request"
# Independent small change:
python3 workflow/work.py task reserve --title "Small request"
```

Identities: mission `M001`, task `M001-T001`, TOR `TOR-001` (a TOR inside a mission is
`M001-TOR-001`). Dates never appear in IDs. **TOR has one shared numeric pool**: standalone
`TOR-001` forbids any mission `M###-TOR-001`; the next extra could be `M001-TOR-002`, the next
standalone `TOR-003`. Reserved/unfinished numbers are never reused and duplicates are rejected.
Mission/source folder numbering is independent. Completed final tasks close missions.
A registry written by the earlier workflow (`TOR001`) loads with a clear message; run
`python3 workflow/work.py migrate` once to rename IDs, records and history (data and order are kept).

[The local registry](../.specify/task-registry.json) stores reservations. Fill the
allocated record with request/baseline/paths/acceptance/checks/map/review evidence:
standalone records are `.specify/quick-tasks/TOR-###.md`; feature extras stay with the
authorized feature tasks.md before its final task (tasks.md is the single consolidated
checklist; there is no separate task log). A stale pointer/completed plan does not make an
unrelated request part of that feature. Resume an unfinished task with
`python3 workflow/work.py resume ID` (record, review rounds, changed files, next step) rather than
allocating a new number to evade a failure; `work.py repair` rebuilds a record lost to an
interrupted reservation (reserved tasks only).

## Execution, reviews and commits

Every task, `M###-T###` or `TOR-###`, runs one lifecycle: scoped map → implementation with
targeted checks → independent read-only review → `task complete` → one commit. Planning is
proportional to scope; mission-level planning is not repeated per task. One active writer per
worktree; use another worktree for parallel work.

```sh
python3 workflow/work.py review ACTUAL_ID                       # concise review package
python3 workflow/work.py review ACTUAL_ID --result PASS --reviewer NAME --implementer NAME --diff-hash HASH --checks "Actual results"
python3 workflow/work.py review ACTUAL_ID --base PARENT --head COMMIT   # review an already-committed range
python3 workflow/work.py task complete ACTUAL_ID --implementer AUTHOR        # uses the recorded PASS/range
python3 workflow/work.py validate
```

`review ACTUAL_ID` prints the task requirements, acceptance, impact/affected tests, audit state,
review round, previous results, changed files, a
size-limited diff (`--full` for all) and the recorded evidence. Recording a result stores round,
`PASS`/`NEEDS_FIXES`/`BLOCKED`, reviewer and implementer identities and a hash of the reviewed
change (diff against `--base`, default HEAD, plus new files; registry, history, task records,
memory are excluded). `task complete` accepts only a last-round PASS whose hash still matches;
editing the reviewed files invalidates it and needs another round. Review continues until PASS,
BLOCKED or no safe progress.

`--head` is opt-in range mode for work that is already committed: the review binds the immutable
range `<base>..<head>` with the same exclusions, no untracked files, and requires `<head>` to be a
reachable ancestor of the current branch. The package prints both `Base:` and `Head:`, and
`task complete` replays the recorded range without needing `--base/--head` again. Without `--head`
the worktree behavior is unchanged, including worktree and staged content hashes. After two
materially similar failures at one root cause, the next round requires the recorded recovery fields
before another attempt; unrelated tasks are not blocked. Identities are free labels: independence
means a separate review context, not a different Git author name; a same-label review is recorded as
self-review and cannot complete a task. Outside Git the review is recorded unbound. The local hook
refuses partial staging, a missing or stale PASS, self-review and a code commit without a registered
ID, while allowing planning/workflow-only commits (including the TOR-004 delivery and later planning
commits). No signatures, mandatory CI or agent-management engine are involved. See
[task-reviewer](../.agents/reviewers/task-reviewer.md).

Completion marks the record/checkbox and regenerates root [TASK_HISTORY.md](../TASK_HISTORY.md)
with **completed full IDs and names only**; detailed evidence stays in the record or row. Include
code/tests, registry, history and the record in **one task commit** whose message carries the ID
(`fix(player): stop double seek [M001-T003]`, `[TOR-004]`); no creation, map, WIP, fix, review or
completion commits. Preserve unrelated edits.

Full features end with one cumulative [FINAL] task reviewing every task and extra against
spec/plan, with full feasible checks inside the same independent review lifecycle; its fixes and evidence are one commit.
A standalone TOR needs no final task. No APK unless requested; no automatic merge, force push or
unrelated history rewrite.

### Durable audit state, baselines and Refactor Mode

Normal audit remains read-only and score-free; `--record` is required to persist a run in
`.work/state/workflow.sqlite`. Stable finding ids exclude line numbers, so a finding survives line
shifts. History is compared per detector with one rule for every status: `RAN`, `PASS` and `PARTIAL`
count as the detector having run when the config/scope match. A finding is comparable only when its
detector ran in both this run and the most recent earlier run that recorded it; new/existing require
that comparison. Resolution additionally requires complete coverage (`RAN`/`PASS`) on both sides.
`INCOMPLETE`, `UNAVAILABLE` or an absent detector leaves findings `UNVERIFIED`, never resolved or
new, and an incomplete run never hides a later completed detector. Configuration or scope changes
make an explicit baseline incomparable. `--baseline` accepts a recorded run id or `last`; a JSON
report is not durable history (use `--record` and its run id). Suppressed findings remain visible,
are reported, and still count in the mechanical penalty so suppression cannot inflate a target.

Exit codes for `audit`: `0` clean, `1` findings, `2` incomplete coverage or no files. In particular,
`audit --kind code` returns exit 2 when the saved graph is missing or stale (graph checks are
`UNAVAILABLE`/`PARTIAL`); that is intentional so CI does not treat an unverified graph as clean. The
report lists the gap and `code_tools.py update` refreshes the map.

```sh
python3 workflow/codegraph/code_tools.py audit --record
python3 workflow/codegraph/code_tools.py audit --record --baseline last
python3 workflow/codegraph/code_tools.py audit --baseline 12
python3 workflow/codegraph/code_tools.py audit --suppress 'dead-code::lib/a.dart::unused-import' --reason "generated by the build"
```

Refactor Mode is opt-in and never runs in ordinary `audit`:

```sh
python3 workflow/work.py refactor --target 95
python3 workflow/work.py refactor --lang dart --target 95
python3 workflow/work.py refactor --path lib/player --target 95
python3 workflow/work.py refactor --target 95 --plan-only
python3 workflow/work.py refactor --resume
```

It scans, records findings, scores a fixed 25% mechanical / 75% subjective model, and prints the
highest-impact root causes. It does not edit code, invoke a model, create tasks or run tests.
Configuration/scope changes, removed/weakened tests and added in-code suppression comments make the
baseline incomparable until `--accept-config-change --reason ...`; the accepted reason is stored and
is not wiped by later `--resume` runs. Missing required detectors return `UNVERIFIED`, never a
reached target. Tool configs anywhere in the tree are part of the configuration hash, so a nested
`ruff.toml` cannot silently suppress findings, and moving a source into a protected path (for
example `third_party/`) is a scope change. Test strength is compared directionally: adding tests or
assertions is allowed, while deleting or weakening a test blocks until accepted. `# noqa`,
`// ignore`, `@Suppress`, `#[allow]`, `# shellcheck disable` and similar suppression comments are
counted per file; adding one is a configuration change, not free score. Dart, Rust, Python and Bash
are the verified first scope; Kotlin/Java/C++ return `UNAVAILABLE`.

The subjective 75% needs a blind packet and a bound independent assessment:

```sh
# 1. Write a packet: scope/rubric/evidence only, no score and no target.
python3 workflow/work.py refactor --target 95 --implementer Ptah \
  --write-packet .work/refactor/review-packet.json
# 2. A different named reviewer fills every dimension with scores and existing file:line evidence.
python3 workflow/work.py refactor --assessment review-assessment.json --implementer Ptah
```

Packet dimensions include architecture, module organization, naming, complexity, duplication,
**unnecessary abstractions**, dependency boundaries, error handling and test quality; each has a
0-100 rubric and an evidence requirement. Import accepts only an assessment whose `packet_id`,
`packet_hash` and current `code_hash` match, whose reviewer differs from the implementer, and which
scores every dimension with at least one existing repository file reference. Stale, partial,
self-reviewed or unevidenced input is refused and the score stays provisional; a provisional score
never counts as a reached target. The CLI never invokes a model. Ordinary `audit` remains score-free.

Durable notes (decisions with the reason, recurring problems, lessons) go to
`.specify/memory/project-memory.md` with `work.py memory add --kind decision|problem|lesson "..."`
and `memory list [--grep ...]`: short, deduplicated, capped; never conversation or task documentation.

## Design decisions and score deviations

See [TOR004-DECISIONS.md](TOR004-DECISIONS.md) for the KEEP/IMPROVE/REMOVE matrix, the clean-room
score deviations, and which section 2 categories are delegated to linters versus the subjective
packet (unnecessary abstractions are explicitly subjective).

## Combined audit and optional semantic verification

```sh
python3 workflow/codegraph/code_tools.py audit
python3 workflow/codegraph/code_tools.py audit --lang dart
python3 workflow/codegraph/code_tools.py audit --kind tests --path test
```

Default audit combines dead-code, optimization, simplifier, test-quality and
coverage-gap hints. It never fixes sources or executes app tests automatically.
Application audits and maps exclude `workflow/`, its installed assets (`.agents/`, `.specify/`,
the integrity check, AGENTS.md, TASK_HISTORY.md) and generated `.work/` artifacts; add
`--workflow` to include them for workflow maintenance. Regressions are found by comparing against
the same scan on a clean baseline revision. Optimization audits classify candidates Keep / Merge /
Rewrite / Remove and never remove code because a tool says it is unused.
Dart analyzer, explicit Rust Cargo/Clippy, shared Kotlin/Java Android Lint, real
C++ clang-tidy, Python ruff and Bash shellcheck configuration are documented in
[analysis README](codegraph/README.md). Missing compile commands, LCOV, toolchains,
unsupported syntax/configurations remain INCOMPLETE/PARTIAL, not clean results.
Read [audit skill](../.agents/skills/audit/SKILL.md) before interpreting suggestions;
verify runtime/native references before deletion and measure optimization claims.

`code_tools.py lsp symbols|definition|references --file ...` reads the private indexed
mirror through a server already on `PATH`. No SDK is installed. `PASS`, `UNAVAILABLE` and
`PARTIAL` are explicit; only tested languages/configurations may be claimed verified.
Never update the same mirror while querying it. See [navigation skill](../.agents/skills/code-navigation/SKILL.md).

## Integrity, collaboration and recovery

Fetch/reconcile latest registry before reservation/publishing. Local atomic locks
serialize helpers in **one checkout**, not disconnected clones or separate worktrees.
They can still choose the same number from an old Git snapshot. Validate against
the actual latest target commit before publishing:

```sh
python3 workflow/work.py validate --base ACTUAL_COMMIT_SHA
```

The installed Workflow identity GitHub check validates JSON/schema/counters,
canonical task records, exact completed history and immutable base reservations.
Make it a required branch-protection check to block merges; settings are not changed
by setup. Reconcile conflicting unmerged allocations with fresh IDs while preserving
target history; never force-push around the checks. No remote allocator or adversarial
sandbox is claimed, and remote CI is not deemed passed merely by local validation.

Setup creates missing history but preserves existing bytes/mtime. Normal verified
task completion deliberately appends/regenerates its canonical completion list.
Unknown/mismatched old history or task data is **not** reset: inspect/back up and
reconcile deliberately. `init`/`init --migrate` refuse existing registries and now
also refuse overwriting a nonmatching existing history. Do not copy another repo's
registry/history/specs into a new project. No unrecorded past task is invented.

`history` explicitly regenerates the projection from a valid local registry when
reconciliation is intended; it is not invoked by setup on an existing history file.
Reservations are persisted before auxiliary record writes; interrupted writes are
reported by validation and recovered from the reservation/evidence without reusing
IDs. A lock left by a crashed helper is recovered automatically: the lock records its owner's
PID, start time and host, and is removed only when that process is provably gone (same host,
PID dead or reused); a live or foreign-host owner is never stolen.
Do not run setup/allocations concurrently during provisioning. Do not run concurrent
same-kind audits or map updates/LSP queries against one output/mirror.

## Maintaining this folder and verification

Keep portable defaults in `workflow/assets/` aligned with shared instruction changes.
The unit tests fail when the installed `.agents/` instructions or
`workflow-integrity.yml` differ from `workflow/assets/`; project-data and policy
files are excluded from that check.
Project-specific root files survive setup; review upgrades instead of force-copying
over custom files. Package manifests/requirements are pinned; third-party provenance
and licenses are retained under codegraph/ponytail and installed Spec Kit metadata.
Package provenance is not a source-freshness gate. No old work.py state machine,
additional ship gate, provider-specific configuration or telemetry/session collector
is installed.

```sh
python3 -m unittest discover -s workflow -p 'test_*.py' -v
python3 -m unittest discover -s workflow/codegraph -p 'test_*.py' -v   # CGC tests need `work.py setup`
python3 workflow/work.py validate
```

Tests include task allocation/base preservation, stale-lock recovery and interrupted writes,
review binding and resume, installation safety, create-only history/support, repeat/concurrent
setup, the CGC engine/adapter and analysis regressions.
Native/app/device/other-ABI behavior is not verified by installing workflow files.
