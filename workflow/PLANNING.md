# Planning and execution contract

Workflow retains full Superpowers brainstorming and writing-plans, including design approval where required, detailed design/specification, implementation steps, interfaces, test commands and expected results. Store these under `workflow/tasks/<id>/design/`. Do not create a second execution ledger or upstream worktree. After planning, consolidate all approved requirements and detailed task references into `workflow/tasks/<id>/PLAN.md`. This is the sole execution queue. Use the CLI-generated template. Each task has a stable T001-style ID, dependencies on earlier tasks, affected files, steps or precise links to detailed plans, tests and acceptance criteria. Resolve conflicting interfaces before execution. Run `plan-ready` after writing the plan; then immediately execute the first unchecked task unless the user has requested planning only or an approval/blocker remains. No repeated planning or approval for already approved scope.

Run `next` to resume, read only the selected task and referenced design as needed. Implement with TDD where applicable, check actual outputs, review the current diff, fix findings, then run `check`, `review --evidence ...`, `task-done T001`. Only task-done marks the checkbox; it requires current check/review evidence. Continue until all tasks are checked, then run final checks and review and `complete`. Record task-specific test commands/results and review evidence in PLAN.md or linked evidence before task-done. CLI checks are baseline checks, not a substitute for task-specific tests. No auto-commit; CLI attempts push after validating each boundary; no mandatory upstream scripts, extra ledgers, worktrees or subagents. Self-review must be identified. If a genuine plan defect is discovered, record the reason and amend only affected unfinished tasks; revalidate with plan-amend --reason. Never silently change approved scope or completed task IDs. Handoff starts with status and next, not brainstorming. Do not mark blocked tasks complete.


Read `workflow/COMMITS.md` for mandatory planning/task commit boundaries and Conventional Commit subjects with full IDs. Follow the commit contract before moving to the next task.

Migration must follow `workflow/REFERENCE_LOCK.md`; project REFERENCE.md and PARITY.md are mandatory, linked from PLAN.md.

Current enforcement overrides earlier CLI examples and commit-boundary descriptions: see ENFORCEMENT.md.

See [UPGRADE.md](UPGRADE.md) for current review format, profiles, recovery and integration commands.
