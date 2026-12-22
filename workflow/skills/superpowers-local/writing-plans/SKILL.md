---
name: local-writing-plans
description: Local adaptation of Superpowers detailed execution planning, after Matt Pocock decomposition.
---
# Write executable plans
Start from approved design direction and actual repository. For each coherent ticket describe outcome, bounded subsystem scope and relevant interfaces, prerequisites, acceptance and ordered small actions. Use concise actions, optional file hints, a verification method and expected result; avoid directory inventories. For new behavior define a regression test, demonstrate failure before implementation when feasible, make minimal implementation and prove it passes. For removal/refactoring characterize retained behavior, remove or move only intended code and rerun targeted tests. Don't split test writing from implementation into separate delivery tickets. Don't invent paths or output; inspect code and commands. Avoid placeholders such as “add validation as needed”. Estimate budget from inventory, distinguish mechanical removal/renames from semantic changes, and explain whether further decomposition is useful. Include integration verification. Re-read specification against the plan; identify omitted requirements, conflicting paths, invalid commands and unsafe transitions. Independent planning reviewer signs off on exact Mission JSON; TOR only needs explicit owner approval. Markdown is generated from JSON. Local CLI, not upstream per-step git instructions, controls reservation, verification, review, commit and push.

Source methodology: https://github.com/obra/superpowers/tree/main/skills/writing-plans . This is an original local adaptation, not an unmodified upstream skill.

Adaptive local policy: plan the minimum coherent slices; steps are guidance within the binding contract, not independent commitments. Reuse existing tools before proposing scripts. The owner-approved amendment route is mandatory for changing scope or required checks.
