---
name: "speckit-implement"
description: "Execute the implementation plan by processing and executing all tasks defined in tasks.md"
compatibility: "Requires spec-kit project structure with .specify/ directory"
metadata:
  author: "github-spec-kit"
  source: "templates/commands/implement.md"
---

## Repository execution policy (local adaptation)

Read `.specify/project-policy.md` (it overrides upstream defaults; the owner's current
instructions override both) and, once per session, `.specify/memory/constitution.md`.
Skill names refer to `.agents/skills/<name>/SKILL.md`; slash/dollar commands are optional aliases.
In brief: one planning commit; sequential tasks (M###-T### and TOR-### share one lifecycle, planning
proportional to scope); review to PASS or BLOCKED, with recovery after two similar failures; one commit per completed task with its ID in
the message; owner extras as TOR-###; one final cumulative review. No approval gates, `[P]` parallel
tasks or unbounded implement/converge cycles; a planning-only request never starts implementation.
Planning follows "Map-first planning" in the policy. Ponytail applies while implementing code,
tests, config or scripts, not to planning documents.

## User input and prerequisites

For a small standalone modification without an explicitly requested plan, use
`.agents/skills/quick-task/SKILL.md` instead of feature prerequisites below. It
creates a direct `TOR-###` record, not a fake feature/spec/plan. Existing feature extras
continue as TOR tasks in their authorized feature.

Consider the user's current instructions, especially planning-only requests.
Run `.specify/scripts/bash/check-prerequisites.sh --json --require-tasks --include-tasks`
from the repository root; read the feature spec.md, plan.md, tasks.md and relevant
supporting artifacts. Use `SPECIFY_FEATURE_DIRECTORY` to select an existing feature
if the ignored local pointer is missing. Do not infer feature ownership from the
current Git branch name. Preserve unrelated changes.

## Sequential execution

One lifecycle for every task, `M###-T###` or `TOR-###`; only the planning around it differs
(a mission has spec/plan/tasks once, a TOR has its own short record). Do not repeat
mission-level planning inside a task. One active writer per worktree: no second agent
edits this checkout while a task runs; use another worktree for parallel work.

1. Confirm planning artifacts are committed once. If only a plan was requested, stop. Each task then
   executes directly from its own row; never re-plan or re-research inside a task.
   Otherwise take the first unfinished task and **resume** it rather than restarting:
   `python3 workflow/work.py resume ACTUAL_ID` shows its record, review rounds, changed files
   and next step. Completed tasks and recorded review rounds are never repeated.
2. **Map first, scoped:** `python3 workflow/codegraph/code_tools.py update --paths <the task's files>`
   (plain `update` when the task spans the project). Inspect scope/coverage. A failed refresh
   never blocks this task: report it, navigate manually and never silently use an old map. Evidence goes under the task's row.
3. Implement only the current task (see "Execution discipline"). Run targeted checks while
   working; run broader checks when the affected scope justifies it, not after every edit.
4. Independent review: `python3 workflow/work.py review ACTUAL_ID` prepares a concise package
   (requirements, round, diff, checks); give it to a reviewer following
   `.agents/reviewers/task-reviewer.md`, then record the verdict with `review ACTUAL_ID --result
   PASS|NEEDS_FIXES|BLOCKED --reviewer NAME --implementer NAME --diff-hash HASH --checks "..."` (HASH is printed by the package).
   A PASS is bound to the exact diff and stops counting if the reviewed files change. After two
   materially similar failures at the same root cause, the package requires the recovery fields
   before another attempt; continue unrelated tasks while the owner decides a blocker.
5. `python3 workflow/work.py task complete ACTUAL_ID --implementer AUTHOR` (closes the recorded PASS; never creates one), then
   `validate`. Commit code, tests, registry, TASK_HISTORY.md and the task row together once, with
   the ID in the message (`fix(player): stop double seek [M001-T003]`). No WIP/fix/review commits;
   no parallel `[P]` execution.
6. Owner extras use `task reserve --mission ACTUAL_MISSION --tor` (`M###-TOR-###`) and run the
   same lifecycle before [FINAL]. Do not reset review counters or silently expand a task.
7. The [FINAL] task reviews all T/TOR changes against spec/plan with full feasible checks inside
   the same independent review lifecycle; all final fixes and evidence are one commit.

## Execution discipline

Practices adapted from DeepSeek Stack and Agency Agents (see `workflow/THIRD_PARTY_NOTICES.md`);
they refine the steps above and add no stage, gate or reviewer.

- **Smallest task-scoped diff.** Touch only what the task requires; walk every changed line and
  ask "does the task need this exact line?". Three similar lines beat a premature helper. Note
  out-of-scope findings as follow-ups instead of editing them. Refactors get their own task.
- **Verify by running.** Choose the narrowest real check before editing, note the baseline, make
  one change at a time, read the first real error, fix the root cause, rerun. Paste/record the
  actual output; never claim a result you did not run, and never weaken, skip or delete a test,
  type or lint rule to get green.
- **Unknown cause?** Use `.agents/skills/diagnosing-bugs/SKILL.md` as a guide (reproduce, shrink, hypothesise, prove); it never blocks work when the evidence already shows the cause.
- **Regression first for bugs.** Where a cheap local test target exists, write the smallest test
  that fails for the bug's reason, then the smallest fix; otherwise record why a closer check was used.
- **Blast radius.** Before a risky change, query the map for callers/dependents of the touched
  symbols (`code_tools.py query --symbol ...`), then check what static analysis misses: native/FFI/JNI
  and platform-channel boundaries, generated code, persisted data and timing. Prove the one or two
  facts the change is safe because of by running something, and say what stayed unproven.
- **Do not repeat failures.** After two fixes fail the same way, stop editing: list the attempts
  and the assumption they share, test that assumption with the cheapest probe (a log line, a
  version check, a grep of the real call site), then choose a genuinely different approach from a
  clean state. Record the recovery fields required by the review package before another attempt;
  report a genuine BLOCKED to the owner with the evidence.
- **Recover context from files, not chat.** The task row/record, `work.py resume`, `git log` and
  `.specify/memory/project-memory.md` carry the state. When a session is long or you repeat
  yourself, finish or revert the current step and continue from those; do not keep a parallel
  progress file.
- **Principles beyond Ponytail.** Make steps idempotent so a crash can be rerun; give each writer
  its own file/branch/key before reaching for locks; when replacing an API migrate every caller and
  delete the old one in one change (no shims); assert observable behavior, not internals; explain what
  limits a benchmark before trusting its number.
- **Learn once.** When a mistake recurs or the owner corrects you, add one line with
  `work.py memory add --kind lesson|problem|decision "..."`; prefer a test or check over prose when
  one is cheap. Do not log conversation.

## Outcome

Report completed tasks and commit IDs, actual checks/review outcomes, remaining findings and
limitations. Publish only when authorized. No automatic merging, force-pushing or extra approvals.
