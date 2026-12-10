# Commit contract

Adapted from Sistrum workflow/README.md and speckit-implement/SKILL.md.

- Project IDs: M001, M002, ...; task IDs: T001, T002, ... within PLAN.md. Full ID: M001-T001.
- First commit: approved planning documents only, before implementation. Example `docs(planning): plan Android migration [M001]`.
- One atomic commit per completed task, after checks, review and task-done. Include only that task's code, tests, PLAN.md checkbox and relevant evidence. Example `fix(player): stop double seek [M001-T003]`.
- No WIP, separate fix/review/completion commits, generated graph or runtime artifacts. Preserve unrelated changes; stage explicit paths.
- Do not begin the next task before the preceding task commit when commit authorization exists. If remote access fails, continue locally. Attempt to push each approved boundary immediately; no automatic merge or history rewrite.
- Final cumulative review is required; if it changes tracked files, use one final commit, e.g. `fix(validation): resolve final parity findings [M001-FINAL]`. No empty final commit.
- `commit-message KIND SCOPE SUBJECT` prints the message for the most recently completed task; `--planning` or `--final` selects those phases. It does not stage, commit or enforce Git history.
- Use normal Git after inspecting staged changes; the user authorizes commit and push at each approved boundary.

Current enforcement overrides earlier CLI examples and commit-boundary descriptions: see ENFORCEMENT.md.

Mandatory local commit after planning, each task and final review. Immediately invoke `next` (or `complete` after final commit); the CLI validates the commit and attempts a normal push to the same-name branch on the configured remote (origin by default). Push failure or timeout is non-blocking; continue locally and retry automatically at the next approved commit, which includes earlier pending commits. No force push or extra delivery commits. Report pending delivery at project completion; retry normal git push when connectivity returns.
