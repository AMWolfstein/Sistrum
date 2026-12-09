---
name: quick-task
description: "Execute a small low-risk modification as a standalone TOR-### task: same lifecycle as a mission task, planning proportional to scope, no spec/plan, independent review to PASS or BLOCKED, with recovery after two similar failures; one commit."
---

# Direct TOR task

Read root AGENTS.md and `.specify/project-policy.md`. Use for a small, isolated modification when no
planning was requested and no high-risk boundary is affected. No spec.md, plan.md, feature pointer or
planning commit. Read-only questions/audits/navigation and Git-only fetch/push create no task.

1. **Resume or reserve.** For an unfinished task run `python3 workflow/work.py resume TOR-###` and
   continue; never allocate a new number to escape a failure. Otherwise
   `python3 workflow/work.py task reserve --title "Concrete task name"` (inside an active feature add
   `--mission M### --tor` and record it in that feature's tasks.md before the final task). Use the
   returned ID/path; never assign IDs by hand.
2. **Map first, scoped:** `python3 workflow/codegraph/code_tools.py update --paths <files the task touches>`
   and inspect coverage. A failed refresh never blocks the task: report it, navigate manually and do not rely silently on a stale map.
3. **Record.** Fill only the allocated `.specify/quick-tasks/TOR-###.md` (template:
   `.specify/templates/quick-task-template.md`): request, baseline, paths, acceptance, checks, map result.
4. **Implement** with Ponytail full mode: read callers/config/tests first, make the smallest complete
   change (see "Execution discipline" in `speckit-implement`: verify by running, regression test for
   bugs, blast radius via the map for risky changes, no repeated failed fixes). Documentation-only
   edits need link/diff checks, not artificial tests or APK builds.
5. **Review.** `python3 workflow/work.py review TOR-###` builds the review package; a reviewer using
   `.agents/reviewers/task-reviewer.md` returns PASS, NEEDS_FIXES or BLOCKED, recorded with
   `review TOR-### --result ... --reviewer NAME --implementer NAME --diff-hash HASH --checks "..."`. The PASS is bound
   to the exact diff; editing the reviewed files afterwards requires another round. For work that is
   already committed, add `--base PARENT --head COMMIT` to bind the immutable range; the package
   prints both, and `task complete` replays that range without repeating the flags. After two
   materially similar failed attempts at the same root cause, record the recovery fields shown by
   the review package before asking for another review (other tasks continue). Self-review is not
   an independent PASS.
6. **Complete and commit once.** `python3 workflow/work.py task complete TOR-### --implementer AUTHOR`
   (it only closes a recorded PASS; it never creates one), then `validate`. One commit with the code, record, registry
   and TASK_HISTORY.md, message containing the ID (`fix(ui): align header [TOR-004]`). Push only
   when authorized.

One standalone TOR has no separate final task: its review covers the whole diff. Preserve unrelated
edits. If the work grows past a small low-risk task, stop expanding, keep the evidence and move to
full Spec Kit planning; never relabel a high-risk change to skip the plan.
