# Lean keyless workflow validation

This release removes the cryptographic review and owner authorization subsystem from the CLI, setup, doctor, local hooks and history validation. Reviews retain task, diff, verification, round and artifact bindings. Owner exceptions require an explicit `--owner-approved` declaration and reason; the CLI does not authenticate the reviewer or owner. OpenBot must provide separate reviewer sessions.

## Tests run for this release

- AGENTS: 3/3 passed.
- Router and guard: 7/7 passed.
- Runtime: 6/6 passed.
- Hardening: 5/5 passed.
- Core: 9 distinct tests reported PASS before packaging, including keyless setup and manual override, local commit/explicit push and stale review rejection. Full core suite not completed within the available execution window.

Completed core tests:
- test_agents_install
- test_baseline_failure_conservative_comparison
- test_commit_does_not_push_and_explicit_push
- test_commit_lifecycle_and_nonblocking
- test_direct_commit_rejected
- test_failed_verification_and_stale_review
- test_fresh_and_integrity
- test_keyless_setup
- test_manual_override_and_history

## Integrity and limits

All 39 CGC hashes, 228 vendor manifest hashes and 65 original full SKILL.md files verified against the Lean archive. Registry is empty. No keys or detached signature files included. Application source not included. The new workflow does not implement an OS sandbox, prove independent review, or migrate live tasks or prior signed deliveries. Real CGC indexing, OpenBot execution and hosted GitHub CI were not tested. Existing installations must preserve their registry and application edits; see README.
