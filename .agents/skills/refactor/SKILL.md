---
name: refactor
description: "Opt-in Refactor Mode: blind subjective packet, bound evidence-backed assessment, score and priority plan; normal audit stays score-free."
---

# Refactor Mode

Use only when the owner explicitly asks for Refactor Mode. Read `workflow/README.md`,
`.specify/project-policy.md` and the task record first. Refactor Mode reports and plans; it does not
edit code, create tasks, run tests or invoke a model.

1. Run `python3 workflow/work.py refactor --target N --implementer NAME --write-packet PATH`.
   The packet contains the scope, files, code hash, dimensions, rubric and evidence rules; it must
   not contain a score or target.
2. Give the packet to a different named reviewer. The reviewer scores every dimension 0-100 with at
   least one existing file reference per score. No score may be justified by the implementer's own
   claim.
3. Import with `python3 workflow/work.py refactor --assessment FILE --implementer NAME`.
   A mismatched packet/code hash, stale code, partial dimensions, self-review or missing evidence is
   refused and the score remains provisional.
4. Treat `unnecessary abstractions` as the explicit subjective dimension for single-use wrappers,
   speculative interfaces and indirection. It is not mechanically detected.
5. Use the priority list to plan normal TOR/T tasks; implement, test and independently review through
   the ordinary lifecycle, then resume Refactor Mode. Never force 100 when unsafe or unattainable.
