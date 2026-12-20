# Planning — local, no Spec Kit or issue tracker
Sources: Matt Pocock grilling, to-spec, to-tickets, domain-modeling; pstack architect/blast-radius; gstack plan-eng-review.

Read the user's request and project rules first. For a TOR, write one narrow plan with scope, observable acceptance criteria and real check commands. For a Mission, establish spec, plan, ordered vertical-slice tickets and decisions; use the local mission JSON template. Resolve only decisions that materially affect implementation; infer ordinary details from code and existing ADRs. Ask the owner about conflicting requirements or destructive/dependency changes. Use domain vocabulary consistently. Every mission ticket and final integration contract must include exact scope, acceptance, checks and risk/dependency approval flags before approval. Reservation enforces equality, not just the ticket ID.

For non-trivial changes, trace affected interfaces, callers, state owners, persistence, failure paths, resources and tests with CGC. Sketch two plausible designs; choose the one with a single owner per state and least caller knowledge. Prefer existing seams, not hypothetical abstraction. Validate critical assumptions by executable probes. Review the plan against missing requirements, risk, dependencies and testability before approval. Do not code before the approved ticket/task is reserved. Each ticket is an independently testable vertical slice with dependency IDs, not separate implementation/test layers. No unapproved changes to dependencies, vendored code, architecture or unrelated files. Record assumptions and accepted decisions in the mission plan. Mark audio, storage, concurrency, FFI, authentication, irreversible data operations and similar high-impact changes as sensitive. Scope never includes workflow/, .work/, .agents/, .specify/ or Git metadata.

For approved feature removal, enumerate exact obsolete test paths in the ticket test_removals array with file/cases mode and feature-specific reason. Approve this once with the plan; never allow blanket test deletion. Preserve tests for retained behavior.

## Full bundled skills — on-demand references
Read the complete selected skills in the routed stage packet. Open additional relevant companions only as needed; do not load all links. Local policy takes precedence.

- [matt-pocock: grilling](matt-pocock/skills/productivity/grilling/SKILL.md)
- [matt-pocock: domain-modeling](matt-pocock/skills/engineering/domain-modeling/SKILL.md)
- [matt-pocock: to-spec](matt-pocock/skills/engineering/to-spec/SKILL.md)
- [matt-pocock: to-tickets](matt-pocock/skills/engineering/to-tickets/SKILL.md)
- [matt-pocock: codebase-design](matt-pocock/skills/engineering/codebase-design/SKILL.md)
- [cursor: architect](cursor/harness/pstack/claude-code/skills/architect/SKILL.md)
- [cursor: blast-radius](cursor/harness/pstack/claude-code/skills/blast-radius/SKILL.md)
- [gstack: plan-eng-review](gstack/plan-eng-review/SKILL.md)
