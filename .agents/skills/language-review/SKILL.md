---
name: language-review
description: "On-demand review lenses per language (Dart/Flutter, Kotlin/Java, Rust, C/C++, Python). Read only the section for the languages in the diff, inside the existing review round; no extra reviewer, round or gate."
---

# Language review lenses

For the reviewer (`task-reviewer`, `code-auditor`) and the implementer's self-check. Read only the sections
for languages present in the diff. Use them to look for defects the generic review tends to miss; they add
no blockers by themselves. Mark findings with the usual 🔴/🟡/💭 and give file and line. If a configuration
(platform, ABI, feature flag, build variant) was not inspected, list it under unverified configurations.

## Dart / Flutter
- Async: un-awaited futures, `await` then use of `context` or a disposed `State` without a `mounted` check,
  owned resources not released in `dispose` (cancel subscriptions and timers; dispose controllers such as `TextEditingController`; close `StreamController`s the object created), `setState` after dispose.
- Null and types: `!` and `as` on values that can really be null/other, `late` read before init, dynamic
  JSON parsed without validation.
- Build cost: work or allocation inside `build`, missing `const`, unstable keys in lists, rebuilding wide
  subtrees for a small change; heavy work on the UI isolate.
- Platform channels / FFI: channel names, argument types, threading and error mapping agree on both sides.

## Kotlin / Java (Android)
- Lifecycle: leaked `Context`/`Activity`, coroutines in the wrong scope, missing cancellation, work that
  survives process death incorrectly; main-thread I/O.
- Concurrency: shared mutable state without confinement or locks, `runBlocking` on main, swallowed
  `CancellationException`, `lateinit` read too early.
- Null and platform types from Java, exhaustive `when`, resources not closed (Kotlin `use`, Java try-with-resources), `!!` on external data.
- Android: permissions and manifest entries match code, services/receivers registered and released, API-level
  and ABI guards, ProGuard/R8 keep rules for reflection and JNI names.

## Rust
- `unsafe` blocks: stated invariant, lifetime and aliasing reasoning, FFI pointer ownership and free path.
- Panics on external input (`unwrap`, `expect`, indexing, arithmetic overflow); separately, numeric `as` casts that truncate or change sign, errors turned into
  defaults, lost error context.
- Concurrency and async: lock held across `.await`, `Send`/`Sync` assumptions, blocking calls in async code,
  cancellation safety, detached tasks that outlive their owner.
- Drop order and resource release; needless `clone` is a suggestion only unless measured.
- Public API, serialization and UniFFI/JNI surfaces keep their observable behaviour.

## C / C++
- Memory: ownership and lifetime of every pointer, buffer bounds, use after free, double free, uninitialised
  reads, every resource owned by RAII in C++ (an explicit cleanup path in C); leaks on early-return paths.
- Integer width, signedness and overflow; implicit conversions; string/format functions with unchecked sizes.
- Threading: data races, lock order, atomics ordering, callbacks invoked from other threads.
- Build variants: platform `#if` branches, ABI and header/definition mismatches, anything Windows-only or
  not compiled on this host is unverified, not clean.
- Native boundary: JNI/FFI signatures, exceptions never crossing the boundary, string encodings.

## Python
- Mutable default arguments, late-binding closures, broad `except` that hides failures, resources without
  `with`, `subprocess` with shell strings built from input, path handling that follows symlinks or escapes the root.
- Encoding and platform differences (text vs bytes, newline, Windows paths), time zones, locale.
- Concurrency: shared state across threads/processes, unjoined workers, non-atomic file writes.
- Tests that pass without asserting; patches that hide the code under test.
