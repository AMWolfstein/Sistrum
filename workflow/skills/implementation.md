# Implementation — Ponytail + Karpathy + Matt Pocock TDD
1. Resume the reserved task; read its exact acceptance criteria and scope, the current diff and relevant project rules. Run `graph --task ID` before editing; if unavailable, document manual callers/dependencies and what remains unknown. Read relevant implementations and tests before touching code. Run the narrow baseline check before changes where practical.
2. State material assumptions. Reuse the existing implementation, standard library or already installed dependency first. Choose the smallest complete change, not the shortest clever expression. No new abstractions, options, wrappers, libraries or unrelated cleanup merely for future use. Preserve error handling, validation, accessibility and security. Do not modify protected files or another person's changes. No destructive Git commands.
3. For behavior changes, use existing public seams and vertical slices: one independently meaningful failing test (RED), minimal code to pass (GREEN), then small behavior-preserving cleanup. Test behavior rather than private details; expected results must come from specification, not duplicate the implementation. Explain when TDD cannot apply. Don't mock away the behavior under test or weaken assertions to get green.
4. Trace changed call sites, failure paths, lifecycle and cross-language bindings. Check actual runtime assumptions; a missing graph edge is not proof of dead code. Preserve functionality unless explicitly changed. Check scope and dependencies. Follow verification.md and send the diff to an independent reviewer. Implementer fixes blocking findings and reruns verification, never approves its own work. Non-blocking items stay in backlog; don't expand the task to fix them. Recovery rules apply after repeated failures.

Honor the approved test_removals policy: remove only obsolete feature tests, retain shared coverage and regressions. Other test deletions still require explicit guard approval.

## Full bundled skills — on-demand references
Read the complete selected skills in the routed stage packet. Open additional relevant companions only as needed; do not load all links. Local policy takes precedence.

- [ponytail: ponytail](ponytail/skills/ponytail/SKILL.md)
- [karpathy: karpathy-guidelines](karpathy/skills/karpathy-guidelines/SKILL.md)
- [matt-pocock: tdd](matt-pocock/skills/engineering/tdd/SKILL.md)


Adaptive policy: prefer existing tools and simplest effective implementation; do not build unnecessary verification infrastructure. Detailed steps are guidance, approved checks/scope are binding. Report a needed contract change via task amend with owner authorization. Since v1.4.2, numeric change estimates are advisory only; never stop or request approval solely for estimated or actual size. Scope and safety guards remain hard. Read the routed technology profiles. Before independent review, self-review the actual diff for duplicated responsibility, excessive abstraction, ownership, failure paths, dead/debug code and behavioral test quality. This is part of implementation, not a new gate.
