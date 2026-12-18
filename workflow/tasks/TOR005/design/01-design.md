# Design: fix app functional findings

Source of truth: `workflow/tasks/TOR004/audit-report.md` sections 3 and 6 (batches 1-5). Re-verify each cited line in current code, apply the suggested fix, add the regression tests named in the batch acceptance.

Order inside the task: P-01 -> P-02/P-03/P-04 -> SEC-01..03 -> L-01/L-02/A-01 -> Y-01..03, S-01, S-02, B-01.

Rest of the user's "fix everything" request, run as follow-up TORs right after this one (the workflow allows one task per TOR):
- TOR006: test findings of TOR003 (orders 1-5, 7, 8).
- TOR007: dead code, unused strings/deps (TOR004 batch 6), large-file splits (batch 7 and TOR003 order 6), ktlint (batch 8 and TOR003 order 9).

Defaults: unused strings removed; license assets, 69 test-only symbols, JNI/Room/Manifest/serialization symbols and `androidsvg-aar` kept; unwired lyrics-source preference reported, not deleted; Desloppify false positives left alone.
