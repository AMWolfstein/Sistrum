---
name: systematic-debugging-local
description: Diagnose root cause and architecture before another fix; local adaptation of Superpowers.
---
# Systematic debugging (local adaptation)
Source: https://github.com/obra/superpowers/tree/main/skills/systematic-debugging

1. Establish the actual failure, exact command, baseline and current diff. Trace data/control across component boundaries using CGC, actual source and narrowly scoped runtime evidence. Find the first broken invariant rather than patching downstream symptoms. Redact secrets.
2. Compare a working path and failing path, including configuration, lifecycle, caller contracts, dependency versions and native interfaces. Verify rather than assume differences.
3. Form one falsifiable hypothesis. Run the smallest safe experiment that distinguishes it from alternatives; retain the real observed result. If falsified, discard the hypothesis rather than layering more edits. Compare at least three materially different recovery strategies and choose the lowest-risk one within the approved scope.
4. Implement at the causal boundary, add a regression or characterization test when appropriate, run narrow then all approved required checks, and submit independent review. After multiple failed fixes reassess the abstraction or ownership model; replan with owner approval if the contract or scope must change. Do not expand scope, weaken tests, reset the tree or bypass gates.

Write the assumption, probe/result, alternatives, selected strategy, category=architecture and verification command in the existing task recovery record. No external runtime or additional ledger. Local progress policy determines escalation, not upstream round counts.
