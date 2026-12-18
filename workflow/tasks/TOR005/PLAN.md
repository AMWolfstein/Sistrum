# Fix app functional findings (TOR004 batches 1-5)

## Objective and requirements
Implement the functional, privacy and lifecycle findings of `workflow/tasks/TOR004/audit-report.md` (section 3 findings P-01..P-04, SEC-01..SEC-03, L-01, L-02, A-01, Y-01..Y-03, S-01, S-02, B-01; section 6 batches 1-5). Behavior changes only where a finding is a bug. No test is deleted, disabled or weakened. Dead code, test fixes, splits and formatting are separate TORs (see design/01-design.md).

## Design references
- design/01-design.md

## Execution tasks
- [x] T001 — Fix app findings P-01..P-04, SEC-01..SEC-03, L-01, L-02, A-01, Y-01..Y-03, S-01, S-02, B-01.
  - Dependencies: none.
  - Files: `mobile/androidApp/src/main/**` (playback, library, analysis, lyrics HTTP, logging, manifest/network/backup config, release-notes code), their tests, `mobile/**/provision.sh`; named in the report per finding.
  - Steps: design/01-design.md; re-verify each cited file:line first, apply the report's suggested fix and acceptance, in the report's batch order 1 to 5.
  - Tests: add regression tests as each batch's acceptance names (blocked-command destroy, newest-session-wins, cleartext config, HTTPS allowlist, registry eviction, bounded HTTP, redaction); existing tests stay green.
  - Acceptance: every finding above fixed or, if proven a false positive on re-check, listed with evidence in `evidence/T001-notes.md`; full unit suite green.

## Final acceptance
Independent review PASS bound to the fingerprint, full unit suite green, one commit `fix(app): ... [TOR005]`, pushed, GitHub CI green.

## Decisions and evidence
Evidence: `evidence/T001-quality.json`, `evidence/T001-notes.md`.
