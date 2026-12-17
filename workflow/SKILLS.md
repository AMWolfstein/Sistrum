# Bundled skill routing
Read RULES.md first. The upstream skills are reference material, not separate mandatory workflows. Workflow owns the single task record, verification and review. Do not create extra execution queues, worktrees, commits, hooks or agent sessions just because upstream suggests them. Do not invoke unavailable slash commands: read the corresponding local file. Never apply upstream retry caps or automatically execute scripts.

- Understand/plan: `skills/superpowers-main/brainstorming/SKILL.md`, `writing-plans/SKILL.md` in the same directory tree; ECC `search-first`, `documentation-lookup`; DeepSeek `ds-blast-radius`, `ds-blueprint` as needed.
- Implement: Superpowers `executing-plans`, `test-driven-development`; `skills/ponytail/SKILL.md` only during implementation (ignore session-wide activation and review scope); ECC Android/Kotlin/C++ skills relevant to changed code.
- Debug: Superpowers `systematic-debugging`; DeepSeek `ds-unstick` after repeated same-root failures; no fixed retry cap.
- Verify/review: Superpowers `verification-before-completion`, `requesting-code-review`, `receiving-code-review`; ECC `agents/kotlin-reviewer.md`, `security-review`; no fabricated independent review.
- Handoff/context: DeepSeek `ds-ledger`, `ds-context-reset`, `ds-lessons`, `ds-mode`, `ds-principles`; ECC `context-and-decisions`, `unified-memory`. Use Workflow task and MEMORY.md instead of upstream state files.
- Design/refactor: DeepSeek `ds-design-audit`, `ds-sharpen` when relevant. Desloppify optional, native scoring only, no automatic fixes. Run on application scope, not workflow.

ECC and DeepSeek skill directories are under `skills/ECC-main/` and `skills/deepseek-stack-main/`. Source snapshots and licenses are recorded in SOURCES.json and licenses/. Any external reference or helper not bundled is optional and must be reported if required.

## Workflow planning integration
Read `workflow/PLANNING.md`: full Superpowers design and detailed planning, then one final PLAN.md execution queue. Use `plan-ready`, `next`, `check`, `review --evidence`, `task-done T001` and repeat; final check/review then `complete`. Resume from the first unchecked task without replanning.

See [UPGRADE.md](UPGRADE.md) for current review format, profiles, recovery and integration commands.
