---
name: domain-practices
description: "Short on-demand engineering practices (safe refactoring in Rust, mobile app quality, UI work, developer tooling, clean Git history). Read only the section that matches the current task; none of it is a mandatory role, stage or reviewer."
---

# Domain practices

Adapted from DeepSeek Stack and Agency Agents (MIT; see `workflow/THIRD_PARTY_NOTICES.md`). Read **only**
the section for the task in hand. These refine implementation and review; they add no stage, gate,
role or reviewer, and they never override the owner, `project-policy.md` or Ponytail.

## Rust refactoring and review

- Treat public API shape, errors and their order, side effects, panic conditions, serialization, I/O,
  drop timing, lock scope, `.await` boundaries and cancellation as observable behavior; preserve them
  unless the task authorizes a break (also for FFI/UniFFI surfaces shared with Kotlin and Dart).
- Finish the whole transformation: definitions, callers, imports, re-exports, tests, docs, module
  declarations, macros, build scripts and string-based paths move together; no half-migrations.
- Never add `unsafe` to bypass ownership or lifetimes, never replace an error with an empty value or
  default, never weaken tests to accept new behavior, no speculative traits/generics/macros/dependencies.
- Separate structural evidence ("fewer clones") from measured performance claims; report feature-gated,
  macro-generated and target-specific code you did not inspect as coverage gaps.

## Mobile (Android / Flutter) quality

- Respect lifecycle and process death, background and battery limits, memory pressure, configuration
  changes and offline/slow-network behavior; keep work off the UI thread and cancellable.
- Follow platform conventions for navigation, permissions, storage and accessibility (touch targets,
  contrast, TalkBack/screen-reader labels); check every ABI and API level the app ships for.
- At Dart ↔ Kotlin/Java ↔ Rust boundaries state the contract (types, threading, errors, ownership) and
  verify both sides; platform-channel names and JNI signatures are checked by reading, not assumed.

## UI design and implementation

- Build on the existing design system and tokens before adding a component or color; cover loading,
  empty, error, disabled, dark/light and large-text states for what you touch.
- Keep contrast (WCAG AA), focus order and semantics; avoid layout that breaks on small screens or
  scaled fonts. Verify visually when a device or screenshot is available; otherwise say it was not seen.

## Developer tooling (CLIs, scripts, workflow helpers)

- Errors name what happened, why and the exact next step. Exit codes are an API (0 success, nonzero
  failure, distinct classes). Machine-readable output when piped (JSON, no color), `--help` with
  examples, safe defaults, `--dry-run` or confirmation for destructive actions, fast startup.
- Changing a flag, output format or exit code is a breaking change for callers: update every caller
  and the docs together, or keep the old form working.

## Git history

- Atomic commits that can be reverted alone; conventional prefix plus the task ID
  (`fix(player): stop double seek [M001-T003]`). Branch from the latest target; never force-push shared
  branches; inspect the diff and stage explicit paths so unrelated edits are not swept in.
