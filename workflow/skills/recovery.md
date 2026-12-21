# Recovery — DeepSeek Unstick + ledger
When two attempts fail for the same cause, stop before trying a third variant. Record the exact failures and shared assumption. Probe that assumption with the cheapest real check (source, version, trace, minimal reproducer). If false, address the new fact. Otherwise compare three materially different approaches and pick the one with the lowest justified cost/risk. Write assumption, probe/result, strategy and verification command in recovery JSON, submit `task recovery ID --record FILE`. Avoid deleting previous work, hard reset, checkout of other changes or force push. Record failed attempts in the task, useful decisions via memory; don't duplicate logs. Reverify and re-review. If two recovery rounds make no progress, stop and mark BLOCKED; owner can redirect or override explicitly. For a context reset, use `resume ID` and re-read the task's plan, findings, current diff, baseline and review history. Do not start another ID to escape a failure.

Version 2 enforces three total review rounds by default and two recorded recovery strategies per owner-authorized window. A repeated strategy or duplicate same-round recovery is rejected. Never loop indefinitely or reset a task to avoid limits. Explicit owner review extension or cancel/override is required when blocked.

## Full bundled skills — on-demand references
Read the complete selected skills in the routed stage packet. Open additional relevant companions only as needed; do not load all links. Local policy takes precedence.

- [deepseek: ds-unstick](deepseek/skills/ds-unstick/SKILL.md)
- [deepseek: ds-ledger](deepseek/skills/ds-ledger/SKILL.md)
- [deepseek: ds-context-reset](deepseek/skills/ds-context-reset/SKILL.md)
- [matt-pocock: diagnosing-bugs](matt-pocock/skills/engineering/diagnosing-bugs/SKILL.md)
