---
name: agent-introspection-local
description: Diagnose repeated agent failures or context drift using existing workflow evidence; local adaptation of ECC.
---
# Agent introspection (local adaptation)
Source: https://github.com/affaan-m/ECC/tree/main/skills/agent-introspection-debugging

Capture the task ID, intended outcome, last successful action, actual failing command/error, repeated pattern and environmental assumptions. Check worktree, branch, scope, available tools and relevant logs without leaking credentials. Distinguish incorrect problem framing, incomplete context, environment failure, tool error, and implementation defects. Check which evidence would falsify the diagnosis.

Choose a contained correction: retrieve only relevant source/records, narrow the failing operation, use a reproducible check, or ask OpenBot for a fresh session with the existing task ID. Do not change harness configuration, install dependencies, spawn a session, modify tests or claim a reset occurred without actual authorized capability. Compare three distinct approaches, record category=agent, the diagnostic probe/result, chosen strategy, evidence and next verification in the existing recovery record. Re-run the approved checks and independent review. An external dependency, missing permission or genuine unsafe change may require owner intervention; report it directly. No separate report or ledger.
