# Technical debt lifecycle (V5)
Every new independent review (Mission task, FINAL, or TOR) must include one single-line `Findings: []` JSON array before its final Verdict. Do not hide findings in prose. Example:

```
Findings: [{"kind":"non-blocking","path":"src/Foo.kt","key":"duplication:foo","summary":"Duplicated mapping","evidence":"Confirmed by source inspection and test X"}]
```

Use `blocking`, `non-blocking`, `out-of-scope`, `false-positive`, `resolved`, `obsolete`, or `deferred`. Blocking findings prohibit PASS. New findings need a repository-relative path, stable lowercase rule:symbol key, summary and evidence. Reuse path/key for repeated findings; IDs are derived deterministically. Confirm Desloppify candidates independently with source/CGC/compiler/tests before reporting them. No score or automatic fixes.

Run `python workflow/cli.py debt --path 'src/**'` during planning. Include relevant IDs in each checks.json task's `debt_ids` array, or document why they are deferred. `next` surfaces related open debt. Review must explicitly dispose of assigned debt and debt matching changed or contracted paths, even when deferring it. Example:

```
Findings: [{"kind":"resolved","id":"TD-0123456789abcdef0123","summary":"Removed duplication","evidence":"Reviewer inspected changed mapping; regression test X passed"}]
```

For `deferred`, `obsolete`, or existing `false-positive`, use the same ID/summary/evidence format. Deferral leaves debt OPEN; resolved, obsolete and false-positive move it to archive. A new confirmed recurrence reopens the same ID. A rejected review is not a delivery record; only committed PASS evidence is imported. Never claim resolution without verification. If unrelated debt accumulates, propose a dedicated TOR or refactor mission to the user; do not start one automatically.

`python workflow/cli.py debt` rebuilds runtime/TECHNICAL_DEBT.json and runtime/TECHNICAL_DEBT_ARCHIVE.json from committed review evidence; `--archive` shows closed items. Active plan assignments are shown as SCHEDULED. These disposable views do not modify old missions, require separate commits, or survive as authoritative state. Legacy unstructured reports are not automatically classified. Existing manually recorded KNOWLEDGE debt remains historical and is not silently converted. The reviewer remains responsible for truthfulness and completeness of the structured findings.
