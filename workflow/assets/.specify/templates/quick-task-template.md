# [ALLOCATED_ID] — [reserved title]

- Status: IN_PROGRESS
- Identity: obtained from workflow/work.py task reserve; never hand-assigned.
- Request: [concrete owner request]
- Baseline: [actual starting Git commit]
- Paths: [expected source/test/config/documentation files]
- Acceptance: [observable result and scope boundaries]
- Checks: [targeted commands/evidence; no invented test requirement]

## Map at task start

[Outcome of `code_tools.py update --paths ...`: scope/coverage and boundaries inspected. A failed
refresh is a blocker, not permission to use a stale map. Cache stays ignored.]

## Implementation and checks

[What changed and the actual results/limitations. No spec/plan or planning commit.]

## Review (maximum three rounds)

[Rounds are recorded by `work.py review ... --result`: round, reviewer, implementer, PASS/NEEDS_FIXES/BLOCKED,
issues/fixes. The PASS is bound to the diff hash; edits afterwards need a new round.]

## Completion

[`task complete` only after real checks and an independent PASS, then `validate`. One commit with the
task ID in its message; Git history supplies the commit hash.]
