Task: TOR003-T001
Reviewer: Anubis
Snapshot: 9eb50413947a35eaaa583246541648593d30614bead0208dacb5abd7344c9c79
Findings: []
Notes:
- N1 (minor, non-blocking): the E-02 row cites NativeTagLibPinTest.kt "70-80, 202". The git calls are actually at :47 and :86 (`gitBytes(root, "show", "e03ae81:...")`), with the helper at :201-202. Lines 70-80 are README and CMake text checks.
- N2 (minor, non-blocking): T-02 says "Thread.sleep(80-1500)". The 19 listed sites range from 100 to 1500 ms; none is 80 ms (the 80 ms sleep is T-18 in another file).
- N3 (minor, non-blocking, carried over from round 1 and not raised then): AnalysisServiceParityTest.kt:357 (part of T-23) is `delay(100)` followed by a positive `assertEquals(Done, ...)` on an empty library. Under the report's key that is positive-gating; the risk is low because an empty library reaches Done almost at once. Also, the order #2 wording "cannot flake on a slow runner" is loose for the retry-budget rows T-15/T-16 (2-3 s budgets), which the key itself rates medium as "limited retry budget".
Round-1 fixes verified against the code:
- F1 fixed. T-01 is now only PlaybackCrossfadeTest.kt:1220 (`sleep(350)` before `assertTrue(isCrossfading())`). Sites 277, 479, 713, 970, 1266, 1316 and 1321 were moved into T-02 (medium). T-02 now lists 19 sites, and I confirmed all 19 lines are `Thread.sleep`. T-03 (1 + 19 + 3 = 23) is consistent.
- F2 fixed. T-05, T-06 and T-07 are medium with accurate descriptions (unchanged value or setup wait, decoder stays closed, old lyric stays). T-09 is low with the correct reason (blocked extractor after `eventually { active > 0 }`).
- F3 fixed. E-02 now lists 6 files. NativeAnalysisParityTest.kt:236 (`git show e03ae81:Packages/NativeAnalysis/...`) and :264 (`ProcessBuilder(git -C ...)`) are confirmed. ReferenceHarnessTest.kt:21 is `private val baseline = "e03ae81"`, with uses at :39 and :98 and gitText at :192, all confirmed. The MetadataEdit (:792, :1113), SettingsTranslation (:45, :117) and SmartPlaylist (:736, :760) refs are also confirmed.
- F4 fixed. The paths read sharedLogic/src/test/... (structural table and T-32), and no "shared/test" label remains.
- Totals recounted row by row:
  - Timing: 6 high (T-01, T-11, T-12, T-13, T-19, T-20), 18 medium, 12 low, 36 rows
  - Shared state: 0 high, 2 medium, 1 low
  - Environment: 0 high, 3 medium, 1 low
  - Giant files: 0 high, 1 medium, 0 low
  - Helpers: 0 high, 1 medium, 2 low
  - Weak/meta: 0 high, 0 medium, 5 low
  - Total: 6 high, 25 medium, 21 low = 52. This matches the section 4 table, the top-5 list and the follow-up order.
- Follow-up order: sensible. #1 covers exactly the 6 high rows, #2 is the separate medium "stays the same" batch, and #3 covers device waits plus the low timing clean-up. Every T row appears in exactly one batch.
- Consistency check: T-20 (high) versus T-21 (medium) share a similar `delay(100)` before recordSession. The split is justified. T-20 uses `take(2)`, so a late subscriber hangs until the 5 s timeout. T-21's collector completes on the first snapshot that contains "live", so a late subscriber still passes.
- No tracked file changed. HEAD is 00faafd, `git diff --stat HEAD` is empty, and the only untracked path is workflow/tasks/TOR003/. The fingerprint I recomputed matches.
- No new invented content found. The unchanged parts verified in round 1 (headline counts, Desloppify 5,021/9, S-01, E-01, E-03, T-11/12/13/19) still stand.
Verdict: PASS
