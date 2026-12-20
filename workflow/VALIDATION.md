# Validation — Lean Keyless / Fresh Start

## Changes
- Task titles use Conventional Commits followed by the task ID in parentheses. A description with at least two substantive lines is required from the implementing agent; exact message and Workflow-Diff trailer are checked locally and against committed history. Optional co-author attribution must be accurate.
- Approved mission tickets and TOR plans can list exact obsolete test paths with a reason and `file` or `cases` mode. These entries are part of the immutable task contract. Planned removal produces a review warning, not another owner-approval request. Independent PASS requires path-specific evidence of removed behavior and retained coverage. Unplanned removals still trigger the existing implementation guard.
- No compatibility path for old task commit formats or post-reservation batch test-removal authorizations. This is a clean installation, not a migration.

## Automated results
48/48 tests in the final suite passed across separate isolated test processes. The parallel test run passed 47 current tests; one obsolete migration test failed because the removed CLI option was no longer recognized. That obsolete test was replaced with a regression test asserting rejection of the removed option, and the replacement passed separately. The full suite was not rerun in a single invocation after this test-only replacement.

Coverage includes fresh offline setup, AGENTS, mission/cleanup/final lifecycle, independent review evidence, stale review rejection, exact planned test removal, case-only removal, unapproved removal rejection, required commit description, commit history validation, manual override, scope and dependency guard, local commit and explicit push, non-fast-forward rejection, local runtime, router and health metrics.

## Integrity and limitations
All 39 protected CGC hashes and 228 vendor manifest hashes verified; all 65 original full SKILL.md documents match the previous Keyless archive byte-for-byte. Registry, findings and memory are empty. No signing keys, caches or application source included. Local policy documents were updated; vendored skills were not altered. No live migration supported. CGC indexing on Mornye, real OpenBot review independence, hosted CI, and actual Android application builds were not exercised. The guard recognizes test declarations heuristically; reviewers must inspect actual assertions and coverage. The CLI validates the description format and binding, not the factual accuracy of its prose. No cryptographic reviewer authentication or OS sandbox.
