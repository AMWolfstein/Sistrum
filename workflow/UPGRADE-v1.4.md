# Upgrade 1.3.0 → 1.4.0 (Adaptive Lean)

Apply the delta on a clean installed 1.3.0 tree, only after verifying every before/after SHA-256 in the supplied manifest. No migration is required for layout 3. Do not change workflow/records, application files, CGC, hooks or CI templates, or create M002 during installation. Run `python workflow/work.py workflow-maintenance`, `doctor`, `validate`; all must return PASS. Stage exactly the manifest paths and make one maintenance commit. Run `validate --history --base ORIGINAL_HEAD --head HEAD` and check `git diff ORIGINAL_HEAD HEAD -- workflow/records` is empty. Do not push without explicit instruction.

## Adaptive tasks and plans

New 1.4 tasks use adaptive-v1; old committed records retain their historical policy. Plan in separate role packets (`context --stage planning --planning-kind mission --role brainstorming|decomposition|writing|plan-review|architecture`). Plan review requires granularity and simplicity coverage. Scope, acceptance, required commands and permissions are binding; detailed steps are guidance. Prefer existing project tools. Budget overruns are warnings, not authorization to exceed scope. The independent PASS review must provide `budget_evidence` keyed by each exceeded metric (files, lines, new_files, binary_files). All other original gates remain.

Owner-authorized commands (replace example paths/IDs):

```
python workflow/work.py task amend M002-T002 --plan .work/amended-task.json --reason "Use existing equivalent verifier" --owner-approved
python workflow/work.py task reassign M002-T002 --implementer NewWriter --reason "Owner changes implementer" --owner-approved
python workflow/work.py mission amend M002 --plan .work/amended-mission.json --review .work/plan-review.json --reason "Simplify future work" --owner-approved
python workflow/work.py mission merge M002 --tickets ticket-a ticket-b --plan .work/amended-mission.json --review .work/plan-review.json --reason "One coherent outcome" --owner-approved
python workflow/work.py mission cancel-ticket M002 --ticket ticket-c --plan .work/amended-mission.json --review .work/plan-review.json --reason "Redundant future work" --owner-approved
python workflow/work.py mission cancel M002 --reason "Owner stops mission" --owner-approved
```

The task amendment input contains task plan fields (not a task ID/status/reviews, and omit `ticket`; existing `resolves` obligations must be preserved). Full approved scope, acceptance, checks, risk flags, budget, steps are required; existing app changes must fit the replacement scope. A sensitive task cannot downgrade review; final acceptance and checks cannot be weakened. Old contract and evidence are archived, fresh graph/verification/review required. A reserved ordered mission task cannot be skipped/cancelled directly; amend it and deliver, then cancel/merge only future unstarted tickets. Whole-mission cancellation requires no reserved task and clean application worktree; it is CANCELLED, never CLOSED, and unresolved findings remain recorded. Future plan amendments require independent PASS on exact new plan and preserve committed prefix; record these changes in an owner-authorized metadata-only commit before continuing. TOR cancellation requires owner approval and clean app tree. Keyless authorization records a declaration, not identity authentication.

## Maintenance with a reserved task (after installing 1.4)

```
python workflow/work.py maintenance suspend --reason "Owner-approved workflow maintenance" --owner-approved
# Apply and commit workflow-only changes; preserve records and application bytes.
python workflow/work.py maintenance resume --reason "Owner resumes task" --owner-approved
```

Suspension retains a Git stash and recovery ref, plus an ignored marker. Never drop/pop/reset that stash; recover manually if any step reports failure. Resume verifies exact staged/unstaged contents, logical state and metadata-only fast-forward commits, archives previous evidence and binds to new HEAD. Refresh graph, verify, review. No need to suspend when only closed M001 exists. Do not apply the patch to a dirty v1.3 task directly.

## Recovery and verification

`work verify` tracks each required-check attempt with a unique log directory and digest. Two failed attempts without novel progress require a new diagnosis, recorded via `task recovery ID --stage verification --record FILE`. Use category functional/architecture/agent/strategy/contract; record assumption, probe, alternatives (at least three distinct), strategy, verification. Two stalled strategies block; owner may `task restart-verification ID --reason ... --owner-approved`. Review recovery retains the v1.3 progress policy. Commands outside the CLI are not monitored. Never weaken checks to manufacture progress. Use existing exact-input verification reuse when safe. Cleanup/deadcode have owner-approved targeted required checks; final runs full approved integration checks. Risk levels guide review effort; all changed files still reviewed and sensitive work still requires deep review.

## Records and dead code

Per-attempt logs no longer overwrite previous evidence. Read-only compact status and targeted task context/history avoid decoding every historical task; mutations/full integrity checks still reconstruct full records. An interrupted save is blocked by an ignored write-ahead journal; use `work records recover` to restore the previous state only when recorded hashes match. Keep journal backup until recovery is confirmed. This is recoverable multi-file writing, not a database-level transaction.

`deadcode-scan ID` may scope to changed files and direct graph/resource links on a fresh complete CGC graph. Removed lines/files, shared configuration/dependencies/assets, native bridges or missing graph widen to full scan; `--full` explicitly requests full scope. Manual baseline comparison, every candidate and coverage gap still require independent review. Original CGC files unchanged.
