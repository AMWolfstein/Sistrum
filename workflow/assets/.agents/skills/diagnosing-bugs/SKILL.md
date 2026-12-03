---
name: diagnosing-bugs
description: "On-demand method for finding the cause of a bug, failing test or regression before changing code: reproduce, shrink, hypothesise, prove, then fix with a regression test. Adds no stage, gate or reviewer."
---

# Diagnosing bugs

A guide, not a gate: when a trace or the code already shows the cause clearly, skip ahead and record what you could not run.
Read when a defect's cause is not already obvious, or when a first fix did not hold. It refines the
"Verify by running" and "Regression first" rules of `speckit-implement`; it creates no task, round or gate.

1. **Reproduce.** Aim for a command, test or input that fails every time, and record its exact output. If it
   is flaky, look for what varies (timing, order, data, device, ABI). If you cannot reproduce it, say so, continue
   with the evidence you have (logs, traces, code reading) and label the fix as unreproduced; do not present a guess as proven.
2. **Shrink.** Remove inputs, files, steps and configuration until the failure is as small as it gets.
   Use history (`git log`; `git bisect` only in an isolated, authorized worktree, because it changes the checked-out revision) when "it used to work".
3. **Write hypotheses first.** List two or three possible causes, each with the observation that would
   prove or kill it. Rank by cheapness of the check, not by how likely it feels.
4. **Test one hypothesis at a time.** Add a print, assertion, breakpoint or small experiment that
   discriminates between causes. Read the first real error and the call path that produced it. Use the
   code map (`code_tools.py` callers/callees) to trace who feeds the bad value; read native and platform
   boundaries by hand, because the map does not see them.
5. **Fix the cause, not the symptom.** State the cause in one sentence and name the evidence. No retry,
   catch-and-ignore, sleep or default value that hides the failure. Same fix failing twice means the
   hypothesis is wrong: go back to step 3, do not stack a third patch.
6. **Lock it in.** Keep the smallest test that failed for the bug's reason and now passes; if no cheap
   test target exists, record the closest check used. Remove temporary instrumentation. Run the repro
   and the neighbouring checks again.
7. **Report** the symptom, the cause with its evidence, the fix, the check that now protects it, and
   anything you could not reproduce or verify.
