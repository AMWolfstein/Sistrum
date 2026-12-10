# Search (`D-SRC`)

Sources: `Airmedy/Domain/Search/Search.swift`,
`Airmedy/Application/Search/SearchService.swift`,
`Airmedy/Infrastructure/SQLite/SQLiteSearch.swift`,
`Airmedy/Infrastructure/SQLite/SQLiteMigrations.swift` (V007), `catalog/search`.
Tests: `SearchTests`.

## Query semantics

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-SRC-01 | Search is a local database query over a maintained index; there is no network call and no remote search. | `SQLiteSearch`, `SearchService` | MUST. Offline-first. |
| D-SRC-02 | Text is folded with `LibraryPolicy.fold` (lowercase, accent-stripped, `đ→d`), so `Đêm` matches `dem`. | `SearchService`, `LibraryPolicy.fold` | MUST. |
| D-SRC-03 | Query terms are split on whitespace, folded, and used as **prefix** terms; every term must match (AND), not any. | `SearchTests.testFoldedPrefixTermsMustAllMatchAndPhraseRanksFirst` | MUST. |
| D-SRC-04 | Stop words are **not** removed: `more than` still matches "More Than You Know". | `SearchTests.testDesktopRegressionTitleArtistAndStopWords` | MUST. This is an explicit desktop regression test. |
| D-SRC-05 | A phrase query ranks exact-phrase matches first, then all-terms matches. Phrase detection is on the folded query text. | `SearchTests.testFoldedPrefixTermsMustAllMatchAndPhraseRanksFirst` | MUST. |
| D-SRC-06 | Result types include at least track and artist; artist search for `Queen` returns non-empty even when no title matches. | `SearchTests.testDesktopRegressionTitleArtistAndStopWords` | MUST. |
| D-SRC-07 | A title match ranks the track first for a single distinctive title token (`Bohemian` → the Bohemian Rhapsody track, type `.track`). | `SearchTests` | MUST. |
| D-SRC-08 | Search results carry `id` + `type`; the caller resolves display rows from the library, so a stale hit must not crash. | `SearchHit` | MUST. |
| D-SRC-09 | The index is updated in the same transaction as track insert/update/delete and on delimiter re-split; a failed index update fails the transaction. | `SQLiteStore`, `SQLiteMigrations` V007 | MUST. |
| D-SRC-10 | Metadata edits update the index (old tokens removed, new tokens added) within the same save path. | `MetadataEditTests.testSaveUpdatesRelationshipsSearchAndClearsLyricsPreservingUserData` | MUST. |
| D-SRC-11 | The index stores folded, tokenized text plus the original display fields; it does not store raw audio or artwork. | `SQLiteSearch` | MUST. |
| D-SRC-12 | Empty or whitespace-only queries return no results (not the whole library). | `SearchService` | MUST. |
| D-SRC-13 | Query terms are bound parameters; wildcard/quote characters in user input are escaped so they cannot change query structure. | `SQLiteSearch` | MUST. Injection and correctness. |
| D-SRC-14 | Result ordering is deterministic: phrase/exact first, then prefix score, then a stable tie-break (type order, then name/id). | `SQLiteSearch` | SHOULD. Android must match observable order for the same data. |
