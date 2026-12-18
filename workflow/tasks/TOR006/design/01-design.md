# Design: fix test findings

Source of truth: `workflow/tasks/TOR003/audit-report.md` sections 3-5. Re-verify each cited line first.

Order: 1 positive-gating timing (T-19, T-20, T-11, T-12, T-13, T-01) -> 2 negative waits (T-02 etc.) -> 3 device/low timing -> 4 isolation (S-01, S-02) -> 5 environment/skips (E-01..E-04) -> 7 duplicated helpers -> 8 weak assertions.

Rules: replace sleeps with condition/gate waits with generous deadlines; keep negative assertions; bounded join/await; no wall-clock threshold tighter than the test timeout; no production change; do not touch order 6 (splits) or 9 (ktlint), those are TOR007. Device tests (androidTest) cannot be run here: change them carefully and report as not run.
