# Local Spec Kit policy

GitHub Spec Kit provides specify → clarify (when needed) → plan → tasks → implement. This document
adds the owner's local execution and Git rules; they are not upstream defaults. Current owner
instructions win. Read the constitution and the applicable `speckit-*` skill (files in
`.agents/skills/<name>/SKILL.md`; slash/dollar commands are optional aliases). Read each document
once per session; do not re-read what you already hold.

## Principles

- Improve development, never obstruct it: administrative or optional-tool failures are reported and
  worked around when safe, but a failing or unchecked application change is never marked validated.
- Ponytail (`.agents/skills/ponytail/SKILL.md`, `ponytail-review`) applies **when implementing** code,
  tests, config or scripts, and inside the existing review round. It does not apply to planning
  documents and creates no extra task, round or commit.
- One active writer per worktree. Parallel work uses another worktree or branch.
- Load only the skills and documents the current task needs; `domain-practices` sections are read
  only when their trigger (Rust, mobile, UI, tooling, Git) applies. `diagnosing-bugs` (cause unknown),
  `language-review` (languages in the diff) and `context-budget` (long or multi-agent work) are read the same way.

## Preparation and identities

`python3 workflow/work.py status` at session start; `doctor` checks required tools; `setup` installs
the pinned workflow environment under `.work/` (no Node, Docker, servers or admin rights; offline after
the first setup). See workflow/README.md for details, recovery and distributed limits.

Identities come from the allocator, never by hand: mission `M001`, task `M001-T001`, TOR `TOR-001`
(`M001-TOR-001` for an extra inside a mission). Dates never appear in IDs. TOR numbers form one global
pool; reserved IDs are never reused; `init` cannot reset an existing registry; an old registry with
`TOR001`-style IDs migrates once with `work.py migrate`. `mission new --title ... --path specs/<feature>`
once per feature; `task reserve --mission M### --title ...` per task, `--final` for the cumulative
review, `--tor` for an extra; without `--mission` it creates a standalone TOR record. Fetch/reconcile
the latest registry before allocating or publishing.

## When to plan

Small, isolated, low-risk edits are a standalone **TOR** (`quick-task` skill): no spec/plan, no
planning commit, no final task, planning proportional to scope (a short record). Multi-domain
changes, feature removals, architecture, playback, native bindings, migrations and substantial theme
work use Spec Kit. Always plan when requested; a planning-only request never authorizes
implementation. If a TOR grows, stop expanding and plan. Read-only questions, audits, navigation and
Git-only fetch/push create no task.

## One lifecycle for T and TOR

Every task (`M###-T###`, `TOR-###`, `[FINAL]`) runs the same steps; do not repeat mission-level
planning inside a task. A task starts from its own row (acceptance, paths, checks) and executes at
once: no new spec, plan, research or clarification round. If the row misses something, fix that row
and continue; only a scope change that contradicts spec/plan sends the work back to planning, once.

1. **Resume or start.** `work.py resume ID` shows the record, review rounds, changed files and next
   step; completed work and recorded rounds are never repeated.
2. **Map, scoped.** `python3 workflow/codegraph/code_tools.py update --paths <task files>` first
   (plain `update` for project-wide work); inspect scope/coverage. A failed refresh never blocks the
   task: report it, fall back to manual navigation (search, reading) and never rely silently on a stale map. Evidence goes in the task's record or row.
3. **Implement and check.** Smallest complete change, targeted checks while working, broader checks
   when the affected scope justifies them. Follow "Execution discipline" in `speckit-implement`.
4. **Review.** `work.py review ID` prepares a package; an independent reviewer (`task-reviewer.md`)
   returns PASS, NEEDS_FIXES or BLOCKED; record it with `review ID --result ...`. Each round stores
   result, reviewer and implementer identity and a hash of the reviewed diff; editing the reviewed
   files invalidates the PASS. Review continues until PASS, BLOCKED or no safe progress. After two
   materially similar failures at one root cause, the next round requires the recorded recovery
   fields (assumption, probe, strategy, verification) before another attempt; a changed diff or
   wording alone is not progress. Self-review is labelled as such
   and is not an independent PASS; a different Git author name proves nothing.
5. **Complete and commit once.** `task complete ID --implementer AUTHOR` (closes the recorded PASS; never creates one), then
   `validate`. Commit code, tests, registry, TASK_HISTORY.md and the task record/row together, with
   the ID in the message (`feat(scope): subject [M001-T003]`, `[TOR-004]`). No WIP, fix, review-only
   or map-only commits; preserve unrelated edits; never broad-stage. `work.py history` regenerates
   TASK_HISTORY.md.

## Durable audit state, Refactor Mode and local hooks

Normal audit stays report-only and score-free. `audit --record` stores stable findings under
`.work/state/workflow.sqlite`; `--baseline` compares a recorded run id (or `last`); `--suppress ID --reason`
keeps a finding visible and still scored. Refactor Mode is opt-in (`work.py refactor --target N`),
uses the same audit/CGC/review/task lifecycle, and never edits code or invokes a model. Setup installs
a local `commit-msg` hook only when none exists; it is a bypassable safeguard, not security. It
allows planning/workflow-only commits and requires an independent PASS bound to the exact staged
content for code commits.

## Map-first planning

At the start of a planning session, after reading the request and these rules but before
investigating the repository or drafting the plan, run `python3 workflow/codegraph/code_tools.py
update`; inspect the recorded scope, exclusions and coverage (a limited `--paths` snapshot is not
evidence of project coverage). Use `query --file` / `query --symbol` to find components, callers,
resources and native boundaries, then read the source, registrations and tests before choosing
architecture, paths or checks. Record a concise **Repository evidence** section in plan.md: baseline
commit, map outcome, scope/coverage, what was read, limitations. Reuse the map for the whole planning
session while sources are unchanged. If the update fails or coverage is incomplete, say so, trace the
paths manually, mark assumptions, and never treat a missing edge as proof of dead code. Planning
fallbacks do not relax the per-task map refresh.

## One planning commit

`speckit-specify`, `speckit-plan` and `speckit-tasks` (clarify/analyze optional) produce spec.md,
plan.md and **tasks.md**, the single consolidated checklist (rows with acceptance, paths, checks and a
short `Evidence:` line); research, contracts and data-model content live as sections of plan.md unless
large. No separate task log, no restated spec in plan, no restated plan in tasks. Commit the finished
planning artifacts together once; intermediate stages stay uncommitted. For a request limited to an
intermediate artifact, produce and report only that.

## Standalone TOR records

`.specify/quick-tasks/TOR-###.md` from `.specify/templates/quick-task-template.md` holds request,
baseline, paths, acceptance/checks, map result, review rounds and completion. Obtain the number from
`task reserve --title ...`; never overwrite a record or restart review counting with another ID. Missing
review capability is a blocker, not permission to self-review. An extra during an active authorized
feature is `task reserve --mission M### --tor`, recorded in that feature's tasks.md before [FINAL]; a
stale pointer or a completed plan does not make a new request part of a feature.

## Final task

The last task of a feature is `[FINAL]`: refresh the map, run the full feasible checks, review the
cumulative diff and cross-language/runtime boundaries against spec/plan, fix within the same
review-to-pass loop, and commit fixes plus evidence once. No APK unless authorized. `speckit-converge` is
inspection only here; it never creates unbounded task cycles.

## Memory, evidence and publishing

`work.py memory add --kind decision|problem|lesson "..."` keeps short durable notes in
`.specify/memory/project-memory.md` (decisions with their reason, recurring problems, lessons). Do
not record conversation or task documentation. Record each task's changed files, checks with outcomes,
review rounds, limitations and completion in its record/row; never put a guessed commit hash in its own
record. Missing tools, old failures and skipped device/ABI coverage must be explicit. A passing compile
or a missing graph edge does not prove code unreachable; static "unused" reports alone never justify
removal (audit skill: Keep / Merge / Rewrite / Remove). Push only when authorized; never merge
automatically, force-push or rewrite unrelated history.
