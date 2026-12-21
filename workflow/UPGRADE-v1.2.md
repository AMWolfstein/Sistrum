# Sistrum Workflow 1.2.0 — maintenance and compact records

## Two commits, no application changes

Apply only the verified delta files. The patch is cumulative from the supplied v1.0.0 archive and also supports an already-applied v1.1.0 delta. Do not copy an empty registry from any installation archive; preserve the repository's existing registry. No CGC files, `state.py`, CGC hash manifest, app source, test code of the application, historic commits, or local `.work` evidence are modified by the maintenance patch. Do not run setup to overwrite existing records or hooks. Root AGENTS.md and the template must match. Stop if the worktree has unrelated changes or the patch manifest does not match the installed files.

1. After overlaying the delta, run `python workflow/work.py workflow-maintenance`, `python workflow/work.py doctor`, and `python workflow/work.py validate`. No application Mission or TOR is reserved. Stage only the paths listed in the patch manifest. Commit `chore(workflow): enforce mission closure and compact records`. Verify this commit does not change `workflow/records/`. If tests fail, stop; do not bypass hooks.
2. From the clean committed worktree, run `python workflow/work.py records collect` to preview all recoverable evidence and ignored workflow files. Review `.work/record-migration/collection-preview/manifest.json`. Run `python workflow/work.py records migrate` (add `--include-raw-evidence` only if owner has reviewed the referenced logs for sensitive information). Migration accepts the original V1 or the earlier split V2 layout with closed Missions and no active task. It checks exact logical equality of every historical field, task, review, finding, counter, and evidence payload. Layout 3 is still logical registry version 2. Old Git revisions remain readable and cannot be downgraded. Verify `python workflow/work.py validate`, stage `git add -A -- workflow/records/`, then commit `chore(workflow): migrate history to mission-local compact records`. Do not mix changes to the workflow runtime with the migration. Run history validation from the commit before maintenance: `python workflow/work.py validate --history --base <original_HEAD> --head HEAD`. Do not push until authorized.

Evidence policy: `.work/record-migration/<digest>/` holds the original index, exact recovered/verified evidence, auxiliary ignored workflow reports, and an inventory. Missing/mismatched files are explicitly reported, never recreated unless exact bytes are embedded in the original registry. The tracked archive lives in each Mission/TOR's `evidence/`; only reviewed matching referenced raw logs are copied there with `--include-raw-evidence`. The archived local files stay local, including workflow-local SQLite backups and reports; graph databases, environments, caches, locks and symlinks are excluded. Never force-add `.work` or delete it. Preserve unknown historical archive entries and their byte hashes when moving a prior split layout. New task review artifacts are losslessly tracked in the owning `objects/` and all test results/hashes in task records; raw future test logs remain local.

## Compact structure

```
workflow/records/
  registry.json                 # counters and current task states; one short closed Mission row
  memory.json
  missions/Mxxx/
    mission.json                # metadata + approved executable contracts
    spec.md                     # exact spec text
    plan.md                     # exact plan text
    decisions.md                # exact decisions, Markdown list of JSON-escaped values
    plan-review.json            # when recorded
    integrity.json              # owning record paths + hashes, indexed by a single hash
    tickets/
      T001.md                   # detailed steps, referenced by the contract
      ...
      non-blockers.json         # single ledger, OPEN/RESOLVED, never duplicated as MD
    tasks/
      T001/
        task.json
        baseline.json           # when applicable
        graph.json
        guard.json
        verification.json
        reviews/round-001.json  # exact review record, no MD projection
        delivery.json
        ...                     # recovery, guard approval, etc. only when recorded
      Tnnn-cleanup/             # automatically scheduled after last implementation ticket
      Tnnn-deadcode/            # deadcode-scan.json and deadcode-report.json
      Tnnn-final/
    objects/                    # scoped hash-addressed repeated data and exact review payloads
    findings/                   # blocking findings not already in the non-blocker ledger
    evidence/                   # migration archive and manifest, if present
  tors/TORxxx/                  # independent task, plan.md, task JSON, reviews, objects, evidence
```

Missing historical planning steps and planning review artifacts are not invented. A historical mission with five implementation deliveries and its sixth final delivery remains six deliveries; it is not assigned new closure tasks. The new three finishing slots apply only to newly approved Missions. `status` reads the compact tracker, while `status --full` and `history --task ID` reconstruct exact logical data. The existing validation still hydrates the full logical history for integrity; split storage does not claim constant-time full validation. The tracker does not store all historical task states or a global file manifest.

## New lifecycle

- Create/approve one Mission. The approved implementation order is binding even if two tickets have no dependency. CLI schedules N+1 cleanup, N+2 deadcode, N+3 final. Pending slots are visible immediately. No other Mission or TOR starts while a Mission is unfinished, and only one active task is allowed. A blocked mission task cannot be skipped or cancelled to jump to another; resume it or explicitly extend review. No automatic pushes.
- Ordinary Mission implementation tickets may PASS with NON_BLOCKING findings. The CLI records them in `tickets/non-blockers.json`, scoped by Mission; review history remains in tasks. BLOCKING findings need independent resolution unless the owner explicitly overrides an ordinary implementation task. Even owner-accepted blocking risks must be resolved at closure; no deferral. A TOR or finishing phase with a finding must use NEEDS_FIXES (with root cause and approach), even for NON_BLOCKING. A PASS with any new finding is rejected. Every previous open finding must be independently resolved with `verified_resolutions` and `resolution_evidence` (blocking IDs also `fixed_findings` when from the current task). Override is disabled in TOR/finishing tasks to ensure the strict gate cannot be bypassed. Existing three-round limit and owner extension stay.
- After implementation, reserve `--phase cleanup`. Use a detailed plan in `.work/cleanup.json` and explicit owner approval. Its `resolves` must equal all open Mission finding IDs (empty allowed), its scope must cover affected files, and its required checks must include the approved final required checks. Independently resolve every item, including proof if a finding is already absent/disproven. No source edit needed if none. `work task complete` then `work commit` creates the required delivery. `mission status` gives next phase and open findings.
- Reserve `--phase deadcode` using a detailed owner-approved plan with affected scope and required integration checks. Refresh CGC (`work graph --task ID`), compare the first implementation task's base with all delivered changes through cleanup and inspect callers, dynamic/plugin/FFI references, generated files and tests. Run `work deadcode-scan ID` (original application-only dead-code audit; never the workflow directory). This runs the local CGC/native diagnostic adapter on the application, and records the scan hash, scope, candidates and tool gaps. The scanner may be incomplete or expensive; independently document every gap or return BLOCKED, never claim unrun tools ran. Audit candidates may include pre-existing debt, but only mission-induced dead code should be removed. If repairs change the diff, refresh graph, rerun scan and verify. `work review ID` returns the exact `deadcode_request` and `deadcode_scan`. Include the following **inside independent review JSON** (not a duplicate human report):

```json
{
  "deadcode_report": {
    "request": "REPLACE with exact deadcode_request object",
    "scan_hash": "REPLACE with deadcode_scan.record_hash",
    "coverage": {
      "files": "actual evidence", "symbols": "actual evidence",
      "imports_exports": "actual evidence", "dependencies": "actual evidence",
      "assets": "actual evidence", "localization": "actual evidence",
      "branches": "actual evidence", "native_bridges": "actual evidence",
      "configuration": "actual evidence", "tests": "actual evidence"
    },
    "tools": ["actual commands and baseline comparison"],
    "candidate_dispositions": {},
    "gap_evidence": {},
    "removed": [], "retained": [], "preexisting": [], "unresolved": []
  }
}
```

Populate `candidate_dispositions` with **every** scanner finding id, mapping to `{ "status": "PREEXISTING|FALSE_POSITIVE|REMOVED", "evidence": "specific baseline/reference proof" }` (actual one status only). Populate `gap_evidence` with every exact gap key and real independent manual evidence. `unresolved` must be empty. `coverage` must have concrete evidence, not generic placeholder. The CLI validates binding and coverage shape, not independent reasoning or semantic truth. It does not automatically delete code. Original native build/analysis tools may be unavailable in fixtures; do not mark unverified coverage PASS.
- Reserve `--phase final` with exact previously approved final contract. If it modifies source, repeat the dead-code scan and review on that diff. Independently verify all integrated behaviors. `work task complete` and `work commit` automatically set Mission CLOSED and compact its registry row in the same final commit. No extra close commit, no fake history. Each mandatory phase produces a delivery even if metadata-only. Git gates and history validation reject order/closure violations; local reviewer identity remains OpenBot's responsibility, not cryptographic authentication.
