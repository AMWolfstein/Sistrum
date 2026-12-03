---
name: context-budget
description: "On-demand rules for keeping an agent's context small on long or multi-agent work: what to load, what to avoid re-reading, how to hand off. Adds no stage, gate or reviewer."
---

# Context budget

Read at the start of a long task, when a session slows down or repeats itself, or before handing work to
another agent. The aim is fewer tokens for the same evidence, never fewer checks.

- **Load on demand.** Read `AGENTS.md` and `project-policy.md` once. Load a skill only when its trigger
  applies; read the one section of `domain-practices` / `language-review` that matches the task.
- **Map before files.** Use the code map to find the few files that matter, then read those ranges, not
  whole directories or generated/vendor trees. Prefer `rg` with a narrow pattern over dumping files.
- **Cap output.** Write long command output to a log in `.work/`, record the command's own exit code, and only then
  trim what you display with `tail`/`head`/`rg` (a pipe can hide a failing exit code unless `pipefail` is set); keep the
  first real error and the summary line. Do not paste full logs into reviews or messages; point to the file in `.work/`.
- **Do not re-read.** Keep a short note of facts already established (paths, IDs, commit hashes, check results)
  and use it instead of reopening files. Re-read a file only right before editing it or when it may have changed.
- **One writer, small handoffs.** A message to another agent states the goal, scope, paths, what was tried,
  what is forbidden and what a finished result looks like in one block, with links to files rather than
  their contents. Ask for a summary plus evidence paths, not transcripts.
- **Reviews stay bounded.** Give a reviewer the review package (`work.py review`), not the whole history; a
  review reads callers and tests it needs, nothing more.
- **Reset deliberately.** When a thread is long, summarise decisions, open questions, files touched and the
  next step, then continue from that summary instead of dragging the whole transcript. Never drop an
  unresolved failure or an unapproved risky action from the summary.
- **Measure when unsure.** `wc -c AGENTS.md .specify/project-policy.md .agents/skills/*/SKILL.md` shows what a
  session may load; if instruction files keep growing, trim duplicates before adding new text.
