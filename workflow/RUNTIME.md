# Local runtime integration

The 65 retained full upstream SKILL.md documents are bundled unchanged; two unused DeepSeek orchestration skills and inactive executable runners were removed. This release retains only selected local adapters. It does **not** install the upstream plugins. Application scope and workflow approval rules continue to take precedence over their instructions.

## Prerequisites

- Python and Git: existing workflow requirements.
- Node.js 22 or newer: required only for deterministic Bug Hunter triage and upstream JSON schema validation. Setup checks availability; it does not download Node, install npm packages, or change the system. Install Node with your OS package manager if missing. Other workflow operations remain usable. Do not falsely report unavailable Bug Hunter operations as completed.
- Existing CGC environment, project toolchains (Flutter, Dart, Rust, Android SDK, etc.) and device/emulator as appropriate. Setup continues to provision the existing pinned CGC dependencies; none of its files or pins have changed.
- OpenBot/owner must provide independent reviewer sessions and isolated Ed25519 signer; OpenSSL 3 is required. No API keys, new agent plugins or remote spawning are required by this workflow; the host still needs to be able to run the AI roles.

## Commands

`work` means `python workflow/work.py` from the project root.

| Command | Actual execution | Output |
|---|---|---|
| `work runtime status` | Detects Python/Git/Node and availability of selected project tools and local adapters | readiness JSON; no source scan |
| `work runtime catalog` | Inventories all bundled skills and literal script/command reference candidates | JSON with local route and limitations per skill; basename matches are not proof a dependency is runnable |
| `work review-analysis TOR001` | Runs the original Code Review Skill Python PR analyzer on the current application-only diff, including new files | `.work/runtime/TOR001-review-analysis.json`, bound to diff hash |
| `work triage --path lib --path rust` | Runs the bundled original Bug Hunter triage engine on a temporary copy of selected Git-visible application files | `.work/runtime/triage.json` with risk-ordered files, budget and coverage limitations |
| `work bug-evidence TOR001 --hunter .work/hunter.json --skeptic .work/skeptic.json --referee .work/referee.json` | Runs original Bug Hunter schema validators and verifies unique IDs, matching claims/responses/verdicts and application finding paths | `.work/runtime/TOR001-bug-evidence.json`, bound to current diff and evidence file hashes |
| `work debt --path lib` | Executes local Ponytail Debt marker scan | Candidate shortcut/ponytail comments; reviewer must assess triggers |
| `work graph --task TOR001` | Existing CGC | Existing task graph record |
| `work baseline TOR001` / `work verify TOR001` | Existing approved checks | Evidence logs and status |
| `work health --path lib` | Existing CGC-backed health scan | Existing health report and coverage; not identical to native gstack health scoring |

Without `--path`, triage and debt select tracked and non-ignored untracked application files. Triage uses an isolated temporary copy, not the real project root. The upstream engine still skips context-only, generated and unsupported files by its own policy. Files over 8 MB are explicitly reported as excluded; some native/build formats are not covered. `coverageComplete` is triage input coverage, not proof the code has no bugs. Local Dart support in `source-config.cjs` adds Dart files, import/export hints and `_test.dart` test detection. This is heuristic triage, not a Dart parser. CGC and host review remain necessary.

The PR analyzer is supplemental evidence, not a review or approval. Bug evidence validation checks JSON shape and matching IDs; it does not prove independent agent execution, coverage, or the truth of findings. Reviewers still evaluate source and submit the existing local review JSON. Keep upstream risk/severity labels confined to raw Bug Hunter artifacts; the workflow verdict and findings use only BLOCKING/NON_BLOCKING. No automatic fixer or source changes occur.

## Local routes

- CGC and scoped verification are unchanged; Ponytail uses the implementation guard and debt report.
- Review signatures and owner authorization use local OpenSSL verification. Private keys and agent execution are external to this workflow; see README.md.
- Bug Hunter: local triage and schema validators only; no upstream runner, network dependency scanner or automatic fixer.
- DeepSeek: recovery skills only, no API, best-of-n or jury.
- Matt Pocock: local Mission/TOR planning, no issue tracker. No external coding-agent CLI integrations.
- gstack: full retained skill/section documents as references, no upstream binaries, browser or telemetry runtime.
- Native Flutter/Rust/Android build and test commands are ordinary approved verification commands; no Android QA adapter.
- `work dependencies` is offline lockfile inventory, no advisory lookup.

See PRUNED-RUNTIME.md for exact omitted runtime files. Full retained skills can mention upstream-only commands, but local policy overrides them.
