# Design: analysis cancel test flake

## Problem
`D_ANL_08_G_19_setting_toggled_during_a_change_is_busy_and_cancel_pauses_the_run` failed on the GitHub runner and passes locally. It checks state right after `service.cancelRun()` (cancelled count, paused, pending) and after a fixed `delay(50)`. On a slow runner these are timing dependent.

## Fix
Find which assertion failed and why (reproduce under CPU load, e.g. run with `stress`/parallel busy loops). Fix the cause: wait deterministically (join the cancelled job or await a signal) instead of fixed delays, or fix a real race in the service if it exists. Keep every assertion.

## Out of scope
Other tests, workflow/, AGENTS.md, app behavior, device tests, full lint.
