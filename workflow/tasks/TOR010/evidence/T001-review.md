Task: TOR010-T001
Reviewer: Anubis
Snapshot: 0cb2d5bb76b80b1a63be93ea6c664dfd142af2e57b34affa20918ab89dd7efc2
Findings: []
Notes:
The fingerprint matches. The CI archive shows one failure in 1,203 dev tests and identifies the target method, but its line 86 points to the runBlocking entry. The local timing probe's XML identifies assertFalse(model.retry()). AnalysisSettingsModel sets busy synchronously, launches the command on the test's Dispatchers.Default scope, and clears busy in finally. The old test assumed both rejection assertions would run before the command completed. The timing probe demonstrates that this race can cause the reported failure, although the CI log alone cannot identify the exact assertion.

The delegated repository signals entry to saveAnalysisSettings and suspends until the test releases it. At that point the enable command cannot complete while either rejection assertion runs. Waiting for entry uses the existing 10-second helper. The test releases the gate in finally on success, assertion failure or timeout, including when the service is in its NonCancellable write section. Later saves pass through to the real repository. All 35 assertion calls in the file match HEAD in order. The later persistence, progress, retry and disable checks exercise the same paths and expected values.

The mutation XML shows the fixed test failing at assertFalse(model.retry()) on line 116 with the busy check reported removed. I confirmed that the current production file matches both the saved original and HEAD byte-for-byte, including the recorded hash. The production diff is empty. I reviewed all 50 successful class-run logs and the 25 retained per-run XML reports, each with five tests and no failures, errors or skips. The existing dev and prod suite XML each shows 1,203 tests and zero failures, errors or skips.

Only AnalysisSettingsParityTest.kt and TOR010 plan and evidence files differ. The index is empty, git diff --check is clean, and HEAD and the working tree both have 1,203 unit and 383 device @Test annotations. I spot-checked similar assertions in library relink, search, scan, lyrics and playlist tests. The closest cases use a gate, an explicit completion wait, or a synchronous cancel hook. I found no second instance of this immediate command-rejection race.

PlaylistScreenParityTest has a separate intermittent failure around setting and resetting the global Main dispatcher. The archived failure is consistent with overlapping Main-dispatcher use around teardown, which calls resetMain before closing storage. This change introduces no Main-dispatcher override. The issue predates TOR010 and is non-blocking here. I did not rerun Gradle, the stress loop, device tests or GitHub CI.
Verdict: PASS
