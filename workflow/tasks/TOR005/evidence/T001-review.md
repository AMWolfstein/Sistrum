Task: TOR005-T001
Reviewer: Anubis
Snapshot: 401f1848cc22cdbc64070215d86acdec99f7bce727a08291faa8af147405aab2
Findings: []
Notes:
Round 3. Fingerprint verified (401f1848...aab2). Nothing is staged and there is no commit. I compared against my round-2 review: the only source files modified since then are PlaybackService.kt and the six named test classes. The other changes are workflow/tasks/TOR005/evidence notes plus workflow runtime and codegraph files written by the official check. No unrelated changes.

Lyrics observer (PlaybackService.onCreate): the whole combine/collectLatest observer is wrapped in try/catch. CancellationException is caught first and rethrown, so cancelling the scope still stops it normally. Any other Exception is logged with Log.w(PlaybackLogTag, "Unable to observe library lyrics", error), so it is not silently swallowed. Errors (Throwable that is not an Exception) still propagate. Production impact: in production the app-lifetime database is never closed under the service, so the closed-pool case only happens in tests. For other unexpected Room failures, the behaviour changes from an uncaught exception on the IO thread (process crash) to a logged warning. The cost is that the lyrics observer stops for the rest of that service instance. That is an acceptable trade-off and does not block. loadLyrics already has its own try/catch, so normal lyric load failures do not end the observer.

awaitDestroyCleanupForTest(): it is a test-only helper. It has no production callers; destroyCleanupJob is only assigned in onDestroy. It now also joins the cancelled service scope Job (SupervisorJob + IO) after the cleanup job. It does not change production behaviour, and onDestroy is unchanged and still non-blocking. Every teardown calls it inside runBlocking { withTimeout(5_000) { ... } }, so a stuck child fails the teardown after 5 s instead of hanging the suite.

Test teardowns: in all six classes the new wait sits between service destroy and app.storage.close(), which is exactly the race described in the notes (non-blocking P-01 destroy returned before the cancelled Room read finished, and the next test closed the pool). Their diff against HEAD shows only these teardown additions and the earlier round-1 seam renames (moodRadioBackendOverride / *ForTest hooks moved to app.playbackDependencies). No @Test, assertion or test body was removed, disabled or weakened. ShellWidgetProcessDeathParityTest awaits every destroyed controller. The root cause and fix are written up correctly in T001-notes.md.

Earlier F1-F4 fixes and the round-1 OK items are unchanged.

Not run by me: Gradle (Ptah reports prod 3x and dev 1x green, 1203 tests each; Horus reports the official check green), lint, CI, device.
Verdict: PASS
