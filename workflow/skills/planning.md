# Planning — Superpowers-inspired design and implementation plans + Matt Pocock tickets
Local rules override upstream skill instructions. No new runtime, plugin, remote fetch, issue tracker or upstream commit commands.

1. Read request and existing code; use CGC and pstack impact tracing with manual evidence if unavailable. Inventory entry points, state owners, persistence, dependencies, callers, resources, tests and failure paths. Resolve conflicting/destructive decisions with owner. Present meaningful alternatives for nontrivial work; record the selected design and why.
2. Write one specification (`spec` in the executable mission JSON): goals, non-goals, observable requirements, compatibility, risks and decisions. TOR uses one narrow contract.
3. Use Matt Pocock To-Tickets to identify independently verifiable vertical slices, with only real blocking dependencies. For large refactors use expand–migrate–contract when useful. Split by coherent outcome, testability, risk and reviewability, not a universal LOC ceiling. Keep app buildable between tickets.
4. Every ticket and final contract has exact in-scope paths, explicit `change_kind`, estimated `change_budget` and `budget_rationale`, ordered `steps` (action, files, verification, expected), acceptance, real required checks, dependencies and risk/approval flags. Use TDD for new behavior and characterization tests for refactoring/removal. Enumerate exact test_removals for approved removed features. Audio, storage, FFI, concurrency, authentication and destructive data changes are sensitive. Avoid repository-wide wildcard scopes. Dynamic budgets are explicit estimates, not review limits. If exceeded, split/replan or use existing exact-diff guard approval with reason; implementer cannot silently enlarge approved contract.
5. For Mission get independent read-only planning review from OpenBot; review requirements, architecture, scope, dependencies, steps, budget, testability, risk and integration. Record PASS with zero unresolved plan findings bound to the plan hash. Owner approves only after review. CLI stores spec, plan, decisions and detailed steps as permanent Markdown and the executable contract separately; edit the plan input JSON before approval, never managed records. The CLI automatically schedules cleanup, deadcode and final after the implementation tickets. They are not planner-created implementation tickets. Each needs the approved final required checks; closure scopes/budgets for discovered work are owner-approved when reserved. For TOR owner approval of detailed contract is sufficient. One delivery commit per task; upstream per-step commits are superseded.
6. Reserve only the next approved ticket in strict order. A new Mission or TOR cannot start while a Mission remains unfinished. Read the current task plan first, not all historical records. Do not fabricate missing historical steps or reviews.

## Full bundled skills — on-demand references
- [Local brainstorming adapter (Superpowers method)](superpowers-local/brainstorming/SKILL.md)
- [Local detailed planning adapter (Superpowers method)](superpowers-local/writing-plans/SKILL.md)
- [Matt Pocock To-Tickets](matt-pocock/skills/engineering/to-tickets/SKILL.md)
- [Matt Pocock domain-modeling](matt-pocock/skills/engineering/domain-modeling/SKILL.md)
- [Matt Pocock codebase-design](matt-pocock/skills/engineering/codebase-design/SKILL.md)
- [pstack architect](cursor/harness/pstack/claude-code/skills/architect/SKILL.md)
- [pstack blast-radius](cursor/harness/pstack/claude-code/skills/blast-radius/SKILL.md)
- [gstack plan-eng-review](gstack/plan-eng-review/SKILL.md)
