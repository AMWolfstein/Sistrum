> Historical v1.1 procedure. For this release use [UPGRADE-v1.2.md](UPGRADE-v1.2.md); do not execute obsolete storage instructions.

# Sistrum Workflow 1.1 — maintenance upgrade and registry migration

This is a delta for the original `Sistrum-Workflow-v1.0.0-Lean-Keyless-Fresh.zip`, not a fresh install or application task. Version 1.1 reads v1 and v2 histories. The v2 planning/review policy activates only after migration. Existing task contracts, verdicts, hashes, IDs, and history are preserved as logical values. Do not copy the empty registry from an installation archive; do not recreate M001 or reserve M002.

## Safety and commit boundary

Stop other agents and any running checks. Require a clean worktree/index, no ACTIVE/READY/BLOCKED task, and a committed v1 registry. Record `BASE=$(git rev-parse HEAD)`. Back up the old registry and preserve `.work/` (if desired, take an additional private full backup outside the repo). Do not use reset --hard, git clean, force-push, bypass hooks, or modify application code. Compare the patch's replaced files against the known v1 original; if the installed workflow was changed locally, reconcile explicitly instead of overwriting. The root AGENTS.md must match the updated template; preserve any local customization intentionally in both, or stop for owner review. Do not rerun setup unnecessarily.

### Commit 1 — workflow infrastructure only

Apply only the files from the delta archive at their exact paths; no `workflow/records/` files are in it. Run:

```sh
python workflow/work.py workflow-maintenance
python workflow/work.py doctor
python workflow/work.py validate
```

`workflow-maintenance` is an explicit workflow-only test command, not a persistent global bypass or switch. Require passing tests and intact CGC. `doctor` checks installed hooks, CI template and AGENTS; CGC environment availability is separately reported. Stage only the delta files (including AGENTS.md). Review the staged list: no application files, no registry/records, no `.work`, no CGC source/manifest/state.py. Commit with:

```sh
git commit -m "chore(workflow): upgrade planning, review and records runtime"
```

Verify `git diff --name-only "$BASE" HEAD -- workflow/records` is empty. Save `UPGRADE=$(git rev-parse HEAD)`. Do not reserve an application task between these commits. The v1 on-disk registry stays unchanged in this commit.

### Commit 2 — records-only migration

Collect a private local preview first:

```sh
python workflow/work.py records collect
```

Inspect `.work/record-migration/collection-preview/manifest.json` and the collected evidence. The collector inventories recorded artifact paths and exact expected hashes; it backs up workflow-related `.work` files and SQLite state locally, excluding rebuildable CGC indices, virtual environments, caches, transient locks/mirrors and symlinks. Original `.work` is not deleted. Missing or overwritten historical files remain reported as such. Exact review bytes are recoverable from embedded base64 only when their recorded SHA-256 matches. Do not publish arbitrary raw logs, machine-specific state, credentials, or private data. If a complete byte backup of excluded directories is needed, preserve them privately outside the repo separately.

Run one of the following **once**, after reviewing the collected evidence:

```sh
# Default: index + structured records + exact review payloads + evidence manifest;
# raw local files remain in the private backup.
python workflow/work.py records migrate

# Alternative (explicit owner authorization after inspecting raw evidence):
# python workflow/work.py records migrate --include-raw-evidence
```

The opt-in copies only hash-verified referenced raw files into tracked `workflow/records/evidence-archive/`. Exact embedded review objects are already tracked once. Extra ignored reports and SQLite are collected locally, not automatically published. Unverified files are never presented as verified. Inspect the output and `workflow/records/evidence-archive/manifest.json`. The old registry byte copy and local data are in `.work/record-migration/<old-registry-sha-prefix>/`. If migration fails, stop; preserve both the local backup and committed registry. Do not run cleanup commands blindly. Generated files are individually atomic and validated as a whole; a sudden process/power failure can require restoring the prior committed record set before retrying.

```sh
python workflow/work.py validate --base "$UPGRADE"
python workflow/work.py status
git add -A -- workflow/records/
git diff --cached --name-only
# Every staged path must be under workflow/records/.
git commit -m "chore(workflow): migrate registry to split records v2"
python workflow/work.py validate --history --base "$BASE" --head HEAD
python workflow/work.py validate --base "$UPGRADE"
python workflow/work.py doctor
git status --short
```

Require one METADATA and one MIGRATION in range validation, no app paths in either commit and no pending changes. If owner requests pushing, use normal `git push` after both commits validate; no force. The migration does not execute prior task checks or validate old app behavior. Git history validation checks recorded evidence and committed-tree gates, not the identity or reasoning of an AI reviewer. Keyless independent sessions are supplied by OpenBot.

## New layout

```text
workflow/records/
  registry.json                  # compact index + SHA-256 manifest
  memory.json
  missions/M001/
    mission.json                 # full authoritative mission contract and state
    spec.md                     # generated specification and decisions
    plan.md                     # generated sequence and final integration contract
    plan-review.md              # actual review, or explicit historical absence
    tickets/001.md              # each planned ticket, before reservation
    tasks/T001/
      task.json                 # task fields + section references
      plan.md                   # detailed task steps (historical absence labeled)
      baseline.json
      verification.json
      reviews.json
      review.md
      implementation-guard.json
      guard-approval.json
      graph.json
      delivery.json
      ...                       # optional recovery/override/approval sections
    final-review.md
  tors/TOR001/                  # same task layout
  backlog/F-....json
  objects/<sha>.json            # deduplicated repeated structured values
  objects/<sha>.review          # exact original review artifact bytes
  evidence-archive/manifest.json
```

The CLI verifies references and reconstructs the original logical state. Generated Markdown is a readable projection, not an independent editable contract; edit the pre-approval JSON instead. `work status` and `work history` are compact in v2; `work status --full` reconstructs all records, `work history --task ID` returns a single record. The CLI still hydrates records for validation; agent context only needs the active plan/selected evidence. Existing v1 commit validation remains supported. The immutable historical archive is maintained as part of the migration, while ongoing raw execution evidence remains under `.work/`; run `work records collect` for later private evidence backups.

## Planning after migration

`work context --stage planning --planning-kind mission|tor` routes the local Superpowers-inspired design and step-writing adapters plus the existing Matt Pocock To-Tickets and gstack planning review for Missions. These local guides are original adaptations, not full unmodified upstream vendored skills. Use CGC and pstack investigation; no external runtime. Each task has exact scope, acceptance, required commands, `change_kind`, explicit `change_budget`, `budget_rationale`, and ordered `steps` with file targets, verification and expected results. Decompose by testable outcome and risk, not fixed lines. Existing exact-diff guard approval allows explicitly justified exceptions; no agent can silently change a contract.

Mission:

```sh
python workflow/work.py mission new --title "..."
# Write .work/mission.json using workflow/templates/mission.json.
python workflow/work.py plan-hash --plan .work/mission.json
# Independent OpenBot planning reviewer writes .work/plan-review.json using template.
python workflow/work.py mission approve M002 --plan .work/mission.json --review .work/plan-review.json --owner-approved
python workflow/work.py records stage
# Optional approved plan-only metadata commit before execution.
# Reserve exact approved ticket, including steps/budget/risk, and implementer identity.
python workflow/work.py task reserve --mission M002 --plan .work/task.json
```

TOR:

```sh
python workflow/work.py tor --plan .work/task.json --owner-approved
```

Cleanup tasks also need `--owner-approved`; final tasks match the approved integration contract. Do not run these illustrative M002/TOR commands as part of the maintenance migration. IDs are retained from the current registry.

## Review after migration

Three imported independent review rounds total by default. After two same-cause failures, record changed strategy with `work task recovery ID --record .work/recovery.json`; max two recovery entries per owner-approved window. Third unsuccessful round blocks; a reviewer BLOCKED also requires intervention. Owner may explicitly extend 1–3 rounds:

```sh
python workflow/work.py task extend-review ID --rounds 1 --reason "Documented owner decision" --owner-approved
```

Override is still `OVERRIDE_PASS`, not normal PASS. Large diffs are grouped by subsystem with targets of up to 20 paths and about 800 source lines of reading per chunk; very large individual files are isolated and must be read in ranges, not omitted. `work review ID` exports group IDs/hashes/paths; `work review ID --chunk C001` exports that group's diff and untracked list. Read actual old/deleted/new code, related callers, tests, and logs. For PASS submit exact `chunk_reviews` (id/hash/paths/result/evidence) for every group plus `integration_review`. No extra review round per group. Sensitive tasks still require the existing Hunter/Skeptic/Referee evidence. Commit still stages one approved task and its generated record set automatically.
