# Add to existing AGENTS.md
For Android migration and development, read workflow/RULES.md and the relevant workflow/modes/ guide. Preserve original domain and architecture rules; use original Apple code as reference, not a build target. Follow the Workflow lifecycle and record actual verification. Existing mobile/SISTRUM-MOBILE-REFERENCE.md remains applicable.

Read workflow/SKILLS.md when available and load the relevant SKILL.md before each phase.

## Workflow planning integration
Read `workflow/PLANNING.md`: full Superpowers design and detailed planning, then one final PLAN.md execution queue. Use `plan-ready`, `next`, `check`, `review --evidence`, `task-done T001` and repeat; final check/review then `complete`. Resume from the first unchecked task without replanning.


Read `workflow/COMMITS.md` for mandatory planning/task commit boundaries and Conventional Commit subjects with full IDs. Follow the commit contract before moving to the next task.

For migration, read `workflow/REFERENCE_LOCK.md` before planning or implementation. Merge this file into existing project instructions; do not overwrite them.

Read workflow/ENFORCEMENT.md for mandatory CLI gates.

## Mandatory lifecycle
All application changes must follow the CLI lifecycle; no direct implementation before approved planning commit, no skipped tests or review, no manual checkbox or runtime edits. Read the relevant bundled skills before each phase. After three NEEDS_FIXES results for the current task, stop and read ds-unstick/SKILL.md, test the failed assumption and select a different strategy. Record a JSON report with attempts, assumption, probe, result, new_strategy and reason; run `python workflow/cli.py unstick --report <path>`. Never bypass reference lock. No review-round cap; respect the skill's escalation to the user after two unsuccessful recovery rounds.

Git hooks are mandatory after the initial workflow baseline commit. Never use --no-verify, change core.hooksPath, edit runtime state manually or bypass the lifecycle using Git plumbing. Run doctor before starting.

Mandatory local commit after planning, each task and final review. Immediately invoke `next` (or `complete` after final commit); the CLI validates the commit and attempts a normal push to the same-name branch on the configured remote (origin by default). Push failure or timeout is non-blocking; continue locally and retry automatically at the next approved commit, which includes earlier pending commits. No force push or extra delivery commits. Report pending delivery at project completion; retry normal git push when connectivity returns.

## Application analysis boundary
For every normal Mission and TOR, exclude the entire `workflow/` tree and `AGENTS.md` from application code discovery, audits, Desloppify, CGC, lint, duplication checks, refactoring and application findings. Use explicit application paths, never repository-wide scans. Read workflow instructions and skills and write required mission evidence normally; these are control-plane data, not application targets. Do not propose changes to workflow internals from application findings. Workflow maintenance requires explicit approved Maintenance Mode; use dedicated workflow tests there. Never suppress evidence integrity or Git guards.
