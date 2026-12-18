# Design: split large files

Pure-move refactor. Rules: keep package and public API; new files named after the responsibility (e.g. PlaybackServiceSession.kt, PlaybackServiceLyrics.kt); private members that must cross files become internal and are listed in notes; no logic edits; no reformatting beyond what moving requires (ktlint is TOR009). Verify by compile after each file, then full suites. Reviewer checks that the multiset of moved declarations is identical (diff of sorted non-blank lines before/after per package) and counts of @Test are unchanged.
