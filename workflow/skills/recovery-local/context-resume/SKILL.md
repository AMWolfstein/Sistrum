---
name: context-resume-local
description: Resume the exact reserved task from records without creating another progress file.
---
# Context recovery
Adapted from bundled DeepSeek ds-context-reset and ds-ledger. Use `work resume ID`, `work history --task ID`, the approved ticket, current diff and relevant findings/logs. Read prior recovery strategies, verified evidence, unresolved findings and latest review; establish the exact next action and recheck the real failing command. Keep changes intact; no hard reset, checkout, new task ID, extra commit or separate PROGRESS.md/TSV. OpenBot may supply a fresh session, but the CLI cannot start one. The original task, review history and scope remain binding. If a new strategy is needed use `work context --stage recovery --task ID --role functional|architecture|agent|strategy`, submit the task recovery record and then reverify/review. Record no duplicate progress claims.
