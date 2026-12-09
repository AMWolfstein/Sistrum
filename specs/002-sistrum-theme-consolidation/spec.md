# Spec: Sistrum theme consolidation (M002)

Source of requirements: [owner-plan.md](owner-plan.md) (owner's document, kept verbatim). Its design
table, task checklist, acceptance criteria and boundaries are binding and are not restated here.

## Owner decisions on top of the plan (2026-12-09)

- **No physical Android device.** No on-device verification, baseline screenshots or performance
  measurements are possible. The owner tries the APK. Every device or profiling item in the owner plan
  is recorded as "not verified (no device)", never as passed. Baseline for visual comparison is commit
  `110332b1`; a baseline APK can be rebuilt from it at any time.
- **Push to `main` after each task** that has an independent PASS and its commit.

## Acceptance

"Acceptance criteria" in owner-plan.md, minus device-only evidence as above.
