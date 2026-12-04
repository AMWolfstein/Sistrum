# Baseline Link fixtures

The four SQLite files here were created by the app at commit `b757dc3`
(M001-T001), from the real schema code in a temporary `git worktree`:

- `collections.db` — `LibraryCollectionsDatabase.openWithFactory` (v3) with
  one playlist, one playlist track, one loved track, one wishlist track and
  one favorite artist; Link's sync tables and real triggers are included.
- `listening.db` — `ListeningStatisticsStore.openWithFactory` (v2) with one
  play, plus Link's sync table and real triggers.
- `history.db` — `HistorySchema.create` at schema version 19 with one row.
- `library.db` — `LibrarySchema.create` and `onOpen` at schema version 24 with
  one local source and song, plus one legacy `network://` source and song.

`test/link_upgrade_fixture_test.dart` copies them to a temporary directory and
opens them through the app's open/upgrade paths. Do not edit them by hand; the
device upgrade test stays pending under A12.
