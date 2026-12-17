# Workflow — bundled edition
Copy workflow/ into the target repository and add project rules to its root AGENTS.md. Python 3.11+ and Git required; project build SDKs remain external prerequisites.

Project setup: generic defaults live in `workflow/config.default.json`. Create or edit `workflow/config.json` to override any top-level key: `gradle_root`, `checks`, `profiles` (Gradle targets per profile; empty means only the commands in each task's checks.json run), `quality.roots` / `quality.exclude` (Desloppify scope), `reference` (paths locked during migration missions).

```
python workflow/cli.py setup
python workflow/cli.py doctor
python workflow/cli.py graph update
python workflow/cli.py start migration "Port a desktop feature"
python workflow/cli.py check
python workflow/cli.py review --evidence "Actual review findings and evidence"
python workflow/cli.py complete
```
All selected skills and modified CGC are bundled; setup installs Python dependencies and caches parsers only. `--skills` is accepted but unnecessary. `setup --offline` checks existing environment. `setup --desloppify` optionally installs the bundled source into a separate environment. Desloppify uses OSNL 0.2; read its license before redistribution. Use its own CLI with explicit application scope and exclusions; no custom score. Do not run it over workflow/.

Graph commands: `graph update`, `graph query --symbol NAME`, `graph tests`, `graph status`, `graph compat`. CGC is pinned at 0.6.13 with SQLite and existing speedups. Swift and Lua are **not supported by the supplied inventory**; use source inspection for those languages until a verified adapter exists. No claim of cross-language parity. The old audit CLI is removed. Graph artifacts live in workflow/runtime/. Original upstream CGC documentation and validation are historical evidence, not a test report for this bundle.

Read RULES.md, SKILLS.md, PARITY.md. Commit and push approved boundaries; no deletion of migration reference code before verified parity and approval. The CLI records evidence but does not prove review independence. Full Android and CGC setup must be verified on the target machine. See VALIDATION.md.

## Workflow planning integration
Read `workflow/PLANNING.md`: full Superpowers design and detailed planning, then one final PLAN.md execution queue. Use `plan-ready`, `next`, `check`, `review --evidence`, `task-done T001` and repeat; final check/review then `complete`. Resume from the first unchecked task without replanning.


Read `workflow/COMMITS.md` for mandatory planning/task commit boundaries and Conventional Commit subjects with full IDs. Follow the commit contract before moving to the next task.

Migration must follow `workflow/REFERENCE_LOCK.md`; project REFERENCE.md and PARITY.md are mandatory, linked from PLAN.md.

Current enforcement overrides earlier CLI examples and commit-boundary descriptions: see ENFORCEMENT.md.

### Mandatory local Git hooks
Commit the initial workflow installation as the clean baseline **before** enabling hooks. Setup installs repository-local `core.hooksPath=workflow/hooks`; alternatively run `python workflow/git_guard.py install`. Existing custom hooks are not overwritten. Pre-commit and commit-msg enforce approved planning/task/final boundaries, staged plan and contract hashes, current reviewed application snapshot, evidence and commit ID. Pre-push requires a clean tree, approved active boundary or completed project, current branch only and fast-forward updates. Attempt push at each approved boundary immediately. All changes must be staged before committing. These are local safeguards, not tamper-proof: Git permits `--no-verify`, config changes and plumbing commands. Do not bypass hooks. Reinstall per clone; use server-side rules if adversarial enforcement is required.

Mandatory local commit after planning, each task and final review. Immediately invoke `next` (or `complete` after final commit); the CLI validates the commit and attempts a normal push to the same-name branch on the configured remote (origin by default). Push failure or timeout is non-blocking; continue locally and retry automatically at the next approved commit, which includes earlier pending commits. No force push or extra delivery commits. Report pending delivery at project completion; retry normal git push when connectivity returns.

See [UPGRADE.md](UPGRADE.md) for current review format, profiles, recovery and integration commands.

New review reports must include `Findings: []` (or a structured JSON array) before the final verdict. See `TECHNICAL_DEBT.md` for mandatory debt dispositions.
