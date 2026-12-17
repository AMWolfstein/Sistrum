# Workflow integration update
Install on a clean baseline before starting a mission. Existing mission records are not migrated or rewritten. New missions commit STATE.json checkpoints. `recover` restores a missing runtime from a unique active committed HEAD boundary; it cannot restore uncommitted work or legacy missions without checkpoints. `abort --reason ...` requires a clean tree; commit the cancellation STATE.json using the printed suffix, then run complete. It never resets commits. `resume` is an alias for next. `plan-amend --reason ...` permits future checklist and contract edits, requires a new planning-only commit and does not permit changes to completed task blocks or design files.

Review: run check, obtain `fingerprint`, then have the independent reviewer write a UTF-8 Markdown report outside the repo with exactly one each of the following fields and actual findings in the body. Last nonblank line must be Verdict. Submit using review --evidence PATH. Reviewer identity remains an assertion.

```
Task: M001-T001
Reviewer: reviewer-name
Snapshot: <fingerprint>
Findings and verification details go here.
Verdict: PASS
```

Optional contract keys: `paths` (glob patterns for application scope), `profile` (see config.json). Legacy contracts retain baseline checks; FINAL runs full host regression. Explicit commands remain mandatory. `start MODE TITLE --tor` creates TOR001 etc., one task, full host checks, independent review and a single delivery commit. Run complete after committing.

`next` prints selected skills; `graph-context` runs graph update before editing; `check` refreshes graph after changes and records availability/output. Graph errors are reported, not treated as proof of safety. Audit/refactor automatically runs Desloppify at plan-ready and final check. Failed/unavailable scans are explicitly reported, not treated as successful. Use record-knowledge FILE with a JSON array of objects containing kind (memory, decision, lesson, debt), text and evidence; debt additionally requires verification. Records are mission-local, deduplicated within a mission and printed by next/knowledge. Independent review must validate evidence; no automatic deletion or score gate.

Recovery gate: two failed reviews trigger unstick; after two recovery rounds, seek user direction. This counts review failures, not automatically classified root causes.

`setup --analyzers` installs pinned jscpd and ktlint locally and cppcheck through the supported OS package manager (version depends on OS); requires Java and Node. Doctor probes executable versions. Offline mode probes only. Do not install untrusted scripts.

## Maintenance Mode
Workflow upkeep is separate from Missions and TORs. It never allocates an M or TOR number and never writes under workflow/tasks/. One session authorizes exactly one commit.

1. From a clean tree with no active Mission or TOR: `python workflow/cli.py maintenance start --approval "<who approved what>" --message "chore(workflow): subject" --allow workflow/ [--allow AGENTS.md] [--allow .github/workflows/ci.yml]`. Only workflow/ (never tasks/ or runtime/), AGENTS.md and files under .github/workflows/ can be allowed. Application code can never be allowed.
2. Make the changes and stage all of them.
3. `python workflow/cli.py maintenance check` runs the workflow regression tests and prints the fingerprint. The fingerprint binds the base commit, staged tree, commit message, approval text and allowed paths.
4. An independent reviewer writes a report outside the repository containing exactly one each of `Maintenance: <fingerprint>`, `Reviewer: <name>`, and a last nonblank line `Verdict: PASS` or `Verdict: NEEDS_FIXES`.
5. `python workflow/cli.py maintenance review --author A --reviewer B --result PASS --evidence PATH`.
6. `git commit` with the approved subject. Hooks re-check everything; any later change to the index invalidates checks and review. The post-commit hook closes the session and normal protection is back. Push normally.

`maintenance status` shows the session; `maintenance abort` closes it without committing or touching files. Approval text and reviewer identity are operator assertions, not authentication.

## Legacy migration (V3 overlay)

Close any in-flight mission using the old workflow before installing this overlay. Back up the repository and preserve all existing `workflow/tasks/` files. Run `python workflow/cli.py migrate-legacy` for a read-only inventory, then `python workflow/cli.py migrate-legacy --apply` after the old records are committed and no mission is active. The command reports task counts, recorded verdicts and SHA-256 source hashes. It writes only a runtime import receipt; the portable registry is reconstructed from the original tracked records, even after runtime deletion. Old reviews are not revalidated under the new policy. Missing final evidence or unfinished tasks block new missions; restore the old workflow to finish them. No historical files are rewritten. `registry` includes legacy entries automatically. This is not an in-flight migration or a way to override unresolved history. 
### V4 — daily Desloppify verification
Every check (including TOR) compares fresh scans of affected source directories against HEAD; final verification compares against the mission base. Audit/refactor final verification scans all Kotlin/C++ source within the configured quality scope. Baselines are reconstructed from Git, not from mutable runtime state. Reports are fingerprinted in evidence/<task>-quality.json before independent review. No score, automatic fixes or automatic debt acceptance. Missing tools or failed scans are explicitly advisory/incomplete; no false clean result. Scoped scans can miss cross-directory dependencies and can report context-related false positives; reviewer must verify candidates with CGC/compiler/tests and record confirmed debt using existing knowledge mechanism. No historical mission files are modified by installation.

## V5 review findings and debt
See TECHNICAL_DEBT.md. New review reports require a single-line Findings JSON array, including [] for no findings. Committed PASS reviews feed rebuildable active/archive debt views. Relevant and assigned debt requires explicit disposition at review. Legacy reports remain unchanged. No new lifecycle stage or global tracked ledger is required.

## V6 application boundary
Normal Missions and TORs exclude workflow internals and AGENTS.md from application analysis. CGC incremental updates re-filter retained paths. Verification rejects unauthorized workflow edits before running analyzers; evidence and Git guards remain active.
