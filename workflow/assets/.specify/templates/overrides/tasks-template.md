# Tasks: [FEATURE NAME]

Input: spec.md and plan.md in this directory. Follow `.specify/project-policy.md`. Replace every
bracketed example before committing. This is a planning artifact, not authorization to implement.
This file is the single consolidated checklist: rows, acceptance, paths, checks and evidence live
here; do not create a separate task log or restate plan.md. Read plan.md's Repository evidence
before choosing paths, dependencies and checks; disclose uncovered areas instead of inventing facts.

## Execution rules

Sequential tasks with allocated `M###-T###` IDs; no parallel markers. Every task (T, TOR, FINAL)
follows one lifecycle: map refresh limited to its files, implementation with targeted checks,
independent review (`work.py review`, until PASS or BLOCKED with recovery after two similar failures), `task complete`, one commit that
carries the task ID. Fill the row's `Evidence:` line when the task completes.

## Implementation

[Reserve each task with `workflow/work.py task reserve --mission ACTUAL_MISSION --title "Concrete
outcome"` and paste its real checkbox. Do not commit example IDs.]
- [ ] [ALLOCATED_ID] [Concrete outcome]
  - Acceptance: [observable behavior/result].
  - Paths / checks: [files] / [actual targeted commands and baseline expectations].
  - Depends on: planning commit.
  - Evidence: [filled at completion: checks run and results, review round/result, limitations]

## Owner extras

[Initially none. Reserve `M###-TOR-###` extras from the global TOR pool before the final task
when the owner asks; same row format. Do not invent extras during planning.]

## Final cumulative review

[Reserve with `--final`; paste its real checkbox. It reviews all T/TOR work against spec.md/plan.md.]
- [ ] [ALLOCATED_FINAL_ID] [FINAL] Cumulative review
  - Acceptance: cumulative review passes; actionable findings resolved.
  - Paths / checks: all files changed for this mission / full feasible commands; APK or device checks only when authorized.
  - Depends on: every implementation and TOR task. Review runs to PASS or BLOCKED, with recovery after two similar failures; all fixes and evidence in one commit.
  - Evidence: [filled at completion]

Mark a task complete only through `task complete` after real checks and an independent PASS.
After two materially similar non-PASS reports, record the recovery fields before another attempt; report a genuine BLOCKED to the owner.
