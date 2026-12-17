# Implementation
1. Reproduce: run the test class repeatedly under CPU load; capture which line fails.
2. Fix the root cause without weakening assertions.
3. Verify 30 consecutive passes (also loaded), then the checks.json command.
Review focus: no assertion removed or weakened; root cause is evidenced; production behavior unchanged unless a real bug is fixed and explained.
