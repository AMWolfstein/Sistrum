# Lean local workflow validation

Current release: signed review/owner approval; no model-host, jury, Android-QA or advisory-network runtime; explicit local commit and push. Tests use temporary Git repositories, locally generated disposable signing keys and real OpenSSL operations. They do not invoke external models or real devices.

## Local automated suite

43/43 passed, no skips or failures. Python 3.13.5, Git 2.47.3, Node.js 22.16.0, OpenSSL 3.5.5. Each of the five test modules was run using `PYTHONDONTWRITEBYTECODE=1 python -m unittest discover -s tests -p 'test_MODULE.py' -v` from the workflow directory. Core: 22 (272.561 s); runtime: 6 (3.545 s); hardening: 5 (2.551 s); guard/router: 7 (3.325 s); AGENTS: 3 (0.020 s).

Tests cover real Ed25519 signed review and signed owner override/guard, wrong key, missing signature, changed/replayed review, pinned key replacement rejection, stale verification/evidence, local-only commit and explicit push to a bare local Git remote, force-push/unauthorized-delivery rejection, two task types, mission cleanup/final, protected paths, full selected skill routing, local Bug Hunter triage/schema validation, offline dependency inventory and Code Health. Historical external runtime tests were removed along with those features, not counted as passes. The final local guide/doc edits did not change executable code.

## Boundaries

- Actual CGC indexing/provisioning, OpenBot role isolation and production reviewer/owner key custody, GitHub-hosted CI/rulesets, real Android devices, Windows, and actual model token consumption were not tested. The fixture keys are disposable and are not shipped. Review independence requires the private keys to be inaccessible to the implementer and trusted enforcement code; signatures alone cannot prove independent reasoning. Existing planning approval remains an owner-policy requirement, not a separate cryptographic plan-signing system.
- No external model API, automatic host orchestration, browser/Android QA adapter, autonomous fixer or OSV network scan. Native test tools are run only through approved checks. Original retained skill documents may refer to upstream-only tools; those are not activated.
- All 39 CGC protected file hashes and all 228 retained vendor-file hashes verified. All 65 retained full SKILL.md files match the preceding archive byte-for-byte. Two unused orchestration skill documents and inactive upstream executable assets were removed. Empty task/mission/finding/memory registry; no private keys, temporary evidence or Python bytecode included.
