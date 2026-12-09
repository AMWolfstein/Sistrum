import 'dart:convert';

import 'package:crypto/crypto.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sqflite/sqflite.dart';
import 'package:sistrum/models/library_database_models.dart';
import 'package:sistrum/services/album_completeness.dart';
import 'package:sistrum/services/library_queue_store.dart';
import 'package:sistrum/services/sqlite_helpers.dart' as sqlite;

// Whitespace outside literals is insignificant, and no literal in the queue
// SQL contains a whitespace run.
String _normalized(String sql) => sql.replaceAll(RegExp(r'\s+'), ' ').trim();

/// Records every query and returns no rows, so the generated SQL can be pinned
/// without a database.
class _RecordingDatabase implements Database {
  final queries = <String>[];

  @override
  Future<List<Map<String, Object?>>> rawQuery(
    String sql, [
    List<Object?>? arguments,
  ]) async {
    queries.add('${_normalized(sql)}\n${jsonEncode(arguments)}');
    return const [];
  }

  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

const _sortModes = [
  'latest',
  'oldest',
  'a-z',
  'z-a',
  'artist-asc',
  'artist-desc',
  'album-asc',
  'album-desc',
  'release-oldest',
  'release-newest',
  'genre-asc',
  'genre-desc',
  'size-asc',
  'size-desc',
  'unknown-sort',
];

const _cursor4 = QueueLibraryDbCursor(['c0', 'c1', 2, 'c3']);
const _cursor5 = QueueLibraryDbCursor(['c0', 1, 'c2', 'c3', 'c4']);

final _filters =
    <String, QueueLibraryDbQuery Function(String, QueueLibraryDbCursor?)>{
      'default': (sort, cursor) =>
          QueueLibraryDbQuery(sortMode: sort, cursor: cursor),
      'source-downloaded': (sort, cursor) => QueueLibraryDbQuery(
        sortMode: sort,
        cursor: cursor,
        source: 'downloaded',
      ),
      'source-local': (sort, cursor) =>
          QueueLibraryDbQuery(sortMode: sort, cursor: cursor, source: 'local'),
      'source-other': (sort, cursor) =>
          QueueLibraryDbQuery(sortMode: sort, cursor: cursor, source: 'other'),
      'no-local': (sort, cursor) => QueueLibraryDbQuery(
        sortMode: sort,
        cursor: cursor,
        includeLocal: false,
      ),
      'no-local-source-local': (sort, cursor) => QueueLibraryDbQuery(
        sortMode: sort,
        cursor: cursor,
        includeLocal: false,
        source: 'local',
      ),
      'singles': (sort, cursor) => QueueLibraryDbQuery(
        sortMode: sort,
        cursor: cursor,
        filterMode: 'singles',
      ),
      'singles-downloaded': (sort, cursor) => QueueLibraryDbQuery(
        sortMode: sort,
        cursor: cursor,
        filterMode: 'singles',
        source: 'downloaded',
      ),
      'search': (sort, cursor) => QueueLibraryDbQuery(
        sortMode: sort,
        cursor: cursor,
        searchQuery: ' Hello_50% \\ World ',
      ),
      'album-artist': (sort, cursor) => QueueLibraryDbQuery(
        sortMode: sort,
        cursor: cursor,
        albumArtist: 'Some Artist',
      ),
      'quality-hires': (sort, cursor) => QueueLibraryDbQuery(
        sortMode: sort,
        cursor: cursor,
        quality: ' HiRes ',
      ),
      'quality-cd': (sort, cursor) =>
          QueueLibraryDbQuery(sortMode: sort, cursor: cursor, quality: 'cd'),
      'quality-lossy': (sort, cursor) =>
          QueueLibraryDbQuery(sortMode: sort, cursor: cursor, quality: 'lossy'),
      'format-m4a': (sort, cursor) =>
          QueueLibraryDbQuery(sortMode: sort, cursor: cursor, format: 'M4A'),
      'format-unknown': (sort, cursor) =>
          QueueLibraryDbQuery(sortMode: sort, cursor: cursor, format: 'x_y%'),
      for (final metadata in [
        'complete',
        'missing-any',
        'missing-year',
        'missing-genre',
        'missing-album-artist',
        'missing-track-number',
        'missing-disc-number',
        'missing-artist',
        'incorrect-isrc-format',
        'missing-isrc',
        'missing-label',
        'missing-lyrics',
        'has-replaygain',
        'missing-replaygain',
        'incomplete-album',
        'unknown-album-completeness',
        'unknown-metadata',
      ])
        'metadata-$metadata': (sort, cursor) => QueueLibraryDbQuery(
          sortMode: sort,
          cursor: cursor,
          metadata: metadata,
        ),
      'single-track-albums': (sort, cursor) => QueueLibraryDbQuery(
        sortMode: sort,
        cursor: cursor,
        includeSingleTrackAlbums: true,
      ),
      'single-track-albums-incomplete': (sort, cursor) => QueueLibraryDbQuery(
        sortMode: sort,
        cursor: cursor,
        includeSingleTrackAlbums: true,
        metadata: 'incomplete-album',
      ),
      'combined': (sort, cursor) => QueueLibraryDbQuery(
        sortMode: sort,
        cursor: cursor,
        source: 'downloaded',
        filterMode: 'singles',
        searchQuery: 'hello',
        albumArtist: 'Some Artist',
        quality: 'hires',
        format: 'flac',
        metadata: 'missing-genre',
        limit: 7,
        offset: 21,
      ),
      'combined-local': (sort, cursor) => QueueLibraryDbQuery(
        sortMode: sort,
        cursor: cursor,
        source: 'local',
        filterMode: 'singles',
        searchQuery: 'hello',
        albumArtist: 'Some Artist',
        quality: 'cd',
        format: 'ogg',
        metadata: 'unknown-album-completeness',
        limit: 7,
        offset: 21,
      ),
    };

/// SHA-256 of the normalized SQL and bound arguments of every query each case
/// issues. Captured from the reference implementation; a mismatch means the
/// Library order, filter or paging SQL changed.
const _expectedDigests = <String, String>{
  'sort:latest':
      'a2294a950434df69ec0328d1af33b613a462f91de399c03c93df83a9bd0e3a21',
  'sort:oldest':
      'fe1e10764c0fb1bb04e6d827d288a8357e4efd1966b4a4f36a3cf465a31f372b',
  'sort:a-z':
      'acf989e2a255d94bd4aa4140554450492107480c9ba6bca0be020b23df0f529d',
  'sort:z-a':
      '098e494d858cc8fc4d595b5035912f56b1bf59ebc8da7686a9ae6b74c4002c68',
  'sort:artist-asc':
      '7af9669a1b66f874acdbf4f9137e4130380231e0ec15150f5a3d030e19df60a2',
  'sort:artist-desc':
      'e0bafb0dd37628d8fa3476c33083e7f17fde1faf82d07b36642d3165c6d3aa40',
  'sort:album-asc':
      'bf9211e8b9b168b63ba511d52013c4c6e6dd4dff4103b84f695fd7895b578b93',
  'sort:album-desc':
      '6538203210de642ccb6667ff5836b3e41bce8b73524a225e79907187991502cf',
  'sort:release-oldest':
      'c304fa79c14782f7c26794c27bd4a2fc2fcbf64b4c16c1bb91c436787be23cd1',
  'sort:release-newest':
      '5cb963794916e1a3e13b69b5d15e6d696e35487ef3c0981b94b538fa3d34cac4',
  'sort:genre-asc':
      'b37ae64a288b7018a0caa3a47caab73b9974b430ed05df2f88513453d92c8006',
  'sort:genre-desc':
      'e41cf2ace6edf081cd0465e870dfed1f699c63175120b301f9ea54ccae54d604',
  'sort:size-asc':
      '4954b28a1529f4cce26484d74f7b7664d1a160d3e0637edcaf0d7718a525ac8c',
  'sort:size-desc':
      'e01d79e7bf16f691099f911405d7c452ecafa1f8686b17c9d669f3042e83196a',
  'sort:unknown-sort':
      'a2294a950434df69ec0328d1af33b613a462f91de399c03c93df83a9bd0e3a21',
  'filter:default':
      '5b7a8229af2c66fe82a994502cccb18965692bd671a8bff5312a57a68f55bdcf',
  'filter:source-downloaded':
      'a35a47b66f7ae244a56ff54450fccfad0e219c3bf7f587fa734fed7e3994e83d',
  'filter:source-local':
      'c9afa21d4b1828d839b11a53dad45b764bd1d8dc40409b81ae244546e3c60e5d',
  'filter:source-other':
      '4e262be1090e5317bf4cccde0bd1fedd2be751531df671336880ec02bfbd7086',
  'filter:no-local-source-local':
      '4d34de8b2ad4f934bbaeacd8b1b0f3c2d274600806c835d948d04f53d7aae4c0',
  'filter:no-local':
      '85602ed84f52afcd7f4f0d4e9121112d112efc493fcb151f8fbd01677b541eab',
  'filter:singles':
      '9a6f9a7aa709f9f839a261f8a259769e33b26a915700b9d4958be05ff8156204',
  'filter:singles-downloaded':
      '95a5ab05ad0b2475d1d27e2f7a786dc303419f9ccc72d302b4e75ee048514060',
  'filter:search':
      '4078515e17303ddede234be7f1a99d9c74b045a67be5c27f08d013a536ff0400',
  'filter:album-artist':
      '74e56a45440140524447d35ffff20662156996b8ab7f1090279cd26387d27832',
  'filter:quality-hires':
      'b8f14a27a7978ed5aeea7729ccd1715258dc4880f7c2bbb4c3e02e1630e51240',
  'filter:quality-cd':
      '9abc5800bd1e8b71e2ebf258124c019511f77e79b157a104fa2e16bd362467d2',
  'filter:quality-lossy':
      'e8f350eb3f2bc194fc2bcb01594789167a6cd1cd4b11901366ba83fdf33ca7a0',
  'filter:format-m4a':
      'cc38d64eb7dcca9ee5987b584093cf70d6cd28769f952ec724990b2e5b67ca13',
  'filter:format-unknown':
      '9305396d74b747959fc1b87a805c8bc30aeb625fca2faaf3a9d876d12470f153',
  'filter:metadata-complete':
      '28ab672187eec3855f938a6732a2b2079edf0f0c1b9288d47569746c5c855de3',
  'filter:metadata-missing-any':
      '846bbad5af5a89ff1a59d9762fd6b6fc377cb541891b73095859a96a2054d658',
  'filter:metadata-missing-year':
      '54233240f0655a50ab215a22428d83ccb2f9eca1c9f0c5897ba19e2781c854cd',
  'filter:metadata-missing-genre':
      '3ad2d5a7276ffb06ae820dbb4a597511cca95cea3734594d72c24135d3cfeb24',
  'filter:metadata-missing-album-artist':
      '55dededae47bad70f746552153f7ab56ad0b5fd0edde38540b6e247da1cd7ef8',
  'filter:metadata-missing-track-number':
      'b81d6000c16cf7fa22b3960d930590b0b019e8ccd2e8c9257c2cee89a27e9fe2',
  'filter:metadata-missing-disc-number':
      'ce4ed8ea9a20eec3c50464366a7d4feae7eb8f62485bed8acdaa55ca716393df',
  'filter:metadata-missing-artist':
      '547c17a3127f528676ada711a9bdbec9a16bdb8b396c276d4d90c533d45f96c1',
  'filter:metadata-incorrect-isrc-format':
      'b7edbb016b9359355b3b9cb62f1868c685d4aba8def2bdc3d0b06b6480ee6f49',
  'filter:metadata-missing-isrc':
      '4b9ba7d80e6f25f4d0731c8af879d91a5a370f96b0efc776409aa82eed535897',
  'filter:metadata-missing-label':
      '942eedcbb44c181ba68d4d0d6b1296ef9c6f6ce64914cfb4a4ef30fec3cf9a26',
  'filter:metadata-missing-lyrics':
      'e4671208cf10fcc9c250b94cecb3af1fd27a6c91c32fca30cfa413f103f68461',
  'filter:metadata-has-replaygain':
      '709963ca274fe3861ac990e386b1bffb5325a77402b668cb2f09fdaf1d33ffde',
  'filter:metadata-missing-replaygain':
      '3f90e57bc8c5b26222fb957aca1f6ecf1c0e5af03b419befe7fc64724628c80f',
  'filter:metadata-incomplete-album':
      '4aabe13758e1f47de66edb14266bbfe2365998d7e427a265485b851986af8553',
  'filter:metadata-unknown-album-completeness':
      '4b8e065b10e9ccd647c2e7d13b65bffecdbb3fb53847ac97b6a01376cc48468e',
  'filter:metadata-unknown-metadata':
      'f9694cff991454c553ecd68be85d9347a5294ba9354a577f3bab19a693df20b1',
  'filter:single-track-albums':
      '548c0c666aea54190adbe385b24810fce47d8ec3b6b6bd60962be48c851b71eb',
  'filter:single-track-albums-incomplete':
      '4aabe13758e1f47de66edb14266bbfe2365998d7e427a265485b851986af8553',
  'filter:combined':
      '3344b820485aa422c2e2c7ee803bae94aaaa6feef72fbe9ee276b4157c0168a1',
  'filter:combined-local':
      'c69786ac867cfe30611c525631545cc5e5b28112750ac33ac83c84f9cf623545',
};

/// Each shadow check of the snapshot SQL, with the row check it replaces.
final _rowChecks = {
  for (final includeLocal in [true, false])
    _normalized(
      albumInventorySql(includeLocal: includeLocal, shadowSnapshot: true),
    ): _normalized(
      albumInventorySql(includeLocal: includeLocal),
    ),
  for (final alias in ['l', 'candidate'])
    _normalized(sqlite.libraryNotShadowedSql(alias, snapshot: true)):
        _normalized(sqlite.libraryNotShadowedSql(alias)),
};
final _snapshotSql = <String>[];

/// Also issues the shadow-snapshot SQL, which must equal the pinned SQL once
/// each shadow check is put back to its row check.
Future<String> _digest(
  Future<void> Function(LibraryQueueStore store) issue,
) async {
  final queries = <String>[];
  for (final fts in [false, true]) {
    final db = _RecordingDatabase();
    await issue(LibraryQueueStore(db, historyFts: fts, localFts: fts));
    queries.addAll(db.queries);
    final snapshot = _RecordingDatabase();
    await issue(
      LibraryQueueStore(
        snapshot,
        historyFts: fts,
        localFts: fts,
        shadowSnapshot: true,
      ),
    );
    _snapshotSql.addAll(snapshot.queries);
    expect([
      for (final sql in snapshot.queries)
        _rowChecks.entries.fold(
          sql,
          (sql, check) => sql.replaceAll(check.key, check.value),
        ),
    ], db.queries);
  }
  return sha256.convert(utf8.encode(queries.join('\n---\n'))).toString();
}

void main() {
  test(
    'queue SQL is pinned for every sort mode, filter and page shape',
    () async {
      final actual = <String, String>{};
      for (final sort in _sortModes) {
        actual['sort:$sort'] = await _digest((store) async {
          for (final cursor in [null, _cursor4, _cursor5]) {
            final request = QueueLibraryDbQuery(sortMode: sort, cursor: cursor);
            await store.trackPage(request);
            await store.albumPage(request);
          }
          final paged = QueueLibraryDbQuery(
            sortMode: sort,
            limit: 20,
            offset: 40,
          );
          await store.trackPage(paged);
          await store.albumPage(paged);
        });
      }
      for (final MapEntry(key: name, value: build) in _filters.entries) {
        actual['filter:$name'] = await _digest((store) async {
          for (final (sort, cursor) in [
            ('latest', null),
            ('latest', _cursor4),
            ('size-desc', null),
            ('size-desc', _cursor5),
            ('album-asc', _cursor4),
          ]) {
            final request = build(sort, cursor);
            await store.trackPage(request);
            await store.albumPage(request);
            await store.counts(request);
            await store.artistPage(request);
          }
        });
      }
      final mismatches = [
        for (final MapEntry(:key, :value) in actual.entries)
          if (_expectedDigests[key] != value) "    '$key': '$value',",
      ];
      expect(
        mismatches,
        isEmpty,
        reason: 'Changed SQL digests:\n${mismatches.join('\n')}',
      );
      expect(_expectedDigests.keys, unorderedEquals(actual.keys));
      // No snapshot query probes a row's path keys against History.
      expect(
        _snapshotSql.where((sql) => sql.contains('history_path_keys')),
        isEmpty,
      );
      expect(
        _snapshotSql.where((sql) => sql.contains('library_shadowed')),
        isNotEmpty,
      );
    },
  );
}
