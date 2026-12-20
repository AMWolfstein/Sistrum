import 'dart:convert';

import 'package:crypto/crypto.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sqflite/sqflite.dart';
import 'package:mornye/models/library_database_models.dart';
import 'package:mornye/services/album_completeness.dart';
import 'package:mornye/services/library_queue_store.dart';
import 'package:mornye/services/sqlite_helpers.dart' as sqlite;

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

class _ReadOnlyError extends DatabaseException {
  _ReadOnlyError() : super('readonly database');

  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

class _ReadOnlyDatabase extends _RecordingDatabase {
  final cursor = _PlaybackCursor();
  int? bufferSize;

  @override
  Future<void> execute(String sql, [List<Object?>? arguments]) async {
    throw _ReadOnlyError();
  }

  @override
  Future<QueryCursor> rawQueryCursor(
    String sql,
    List<Object?>? arguments, {
    int? bufferSize,
  }) async {
    this.bufferSize = bufferSize;
    queries.add(_normalized(sql));
    return cursor;
  }
}

class _PlaybackCursor implements QueryCursor {
  int position = -1;
  int closes = 0;

  @override
  Map<String, Object?> get current => {
    'file_path': position == 1 ? '  ' : '/song-$position.flac',
    'id': position,
  };

  @override
  Future<bool> moveNext() async => ++position < 1500;

  @override
  Future<void> close() async {
    closes++;
  }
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
/// issues. Captured from 3dcbae367 before changing full queue reads. A
/// mismatch means the Library order, filter or paging SQL changed.
const _expectedDigests = <String, String>{
  'sort:latest':
      '03d11e970636c6c83e5b6adff1de50da906dcb068eb9f2acc536bc474b9b7c11',
  'sort:oldest':
      '7f0ce394c60baa57bdb0c12859a95154b322dcc9b3f3f0ab9f87517cb126e0ac',
  'sort:a-z':
      '0d4ecfc160c617b294016487bcb2300b527f0e1be4fe8760d0d908fd0e7f96be',
  'sort:z-a':
      '4e99d53cb0b6a0fc7afda71144ca785fcb3d528e73dcb1b6c5576db00a064e18',
  'sort:artist-asc':
      '7c6b454d6c1b0d61f37e48b354ba94d26bf4fb0b328fc6250058f1110582e8e5',
  'sort:artist-desc':
      'ebc7cb65053a8707948999b7e299a6d7fa685a65bf5c9ec5b7d8131a428da384',
  'sort:album-asc':
      'dcc93e77a8c71241600ec63f3ea0537ffe82cc851c4672d82eca22a6ef8b0993',
  'sort:album-desc':
      '02dda0c3b900d90b953db2558eb35741060019af1ced98ddfa758c09f8fa99cf',
  'sort:release-oldest':
      '9ee536f7da8b8c1e9d8ca47968028a570237b1779774d945395472e7e98062e2',
  'sort:release-newest':
      '85899f7ca803c2a1c60045ab0c89589e93a1da305eab7106397f271a91095361',
  'sort:genre-asc':
      '17f40fc8090ad57301cd92598d3e5751ce91c7d7026e10bd1da3b321dfa14e7c',
  'sort:genre-desc':
      '7738f0b5f5a723c3c7afdb4641d696694a23b63c7c4fd0ec1ac567cb8d70fe60',
  'sort:size-asc':
      'ff24009556123576d828d549e11fe3bc5acdcd5b42a0024f807aea1f14cb524d',
  'sort:size-desc':
      '8e0ac3a54294c1a9ca0bb7815194f5801bf2f91464faca7ad47af0be86d03df1',
  'sort:unknown-sort':
      '03d11e970636c6c83e5b6adff1de50da906dcb068eb9f2acc536bc474b9b7c11',
  'filter:default':
      'c1aa4dcbf7e6d110e5df100d94e06fc6152b0437bf2ce072973642c88f18f85a',
  'filter:source-downloaded':
      '7a41737d873c59f0f8f282964aa9c950e95d69b54b401dbffa0c81dfed322425',
  'filter:source-local':
      'de5da2a36cacc6e1f0fa0c69222c467de460e8462c486e2227775d757d22351b',
  'filter:source-other':
      'aba45e8864c61f5c85f818262f42cbee61d06589df4d48ef746fdc6e70903722',
  'filter:no-local':
      '7a41737d873c59f0f8f282964aa9c950e95d69b54b401dbffa0c81dfed322425',
  'filter:no-local-source-local':
      'bc2302a433701952fbf54fd6b51d5465fc6f381caa9e0c6a142b9ac670547e3a',
  'filter:singles':
      '845569d0d03ca7250ebcbaf81531f58e039c6bd6734ebf9616f09ebf5b6def3b',
  'filter:singles-downloaded':
      '1fd9f76b0d81d42721979e430e85b2327e687e9b8b9914a05c652772f0d6b331',
  'filter:search':
      '9ea648f0d42fda6cf2e5ee380bc4ebb12fc3a9e1031e597a8bef504c84a8d4f1',
  'filter:album-artist':
      '9a22d27b96dd6f748c6dc7c8c47970d7bd80bb921069a833dcb2564c83a2a8a3',
  'filter:quality-hires':
      'ce1520138b63d8564fe8297c331bf538d66e1dd70199794cd2726377a3837334',
  'filter:quality-cd':
      'bf61f87cce797d6245ea76696f52515095b7e6c1fd735a82015818f7f64b4968',
  'filter:quality-lossy':
      'c8a2ae7cbc7be2bde6c4a3ed1aefcccc7894abebb961b1af4c14c610c6814c22',
  'filter:format-m4a':
      'e634db428c66ea03280be751ce5bbf277ee9b6a2f336a6d0052ca194a7339e7b',
  'filter:format-unknown':
      '7cbd684ef4588316bdb78128ce21db1e19a30eb8e0a0cec46c10a8d78bb661ea',
  'filter:metadata-complete':
      'aa7b49cdef286a2840b08e9db8bf3f0aedaef6002b5ee8ac3b694726f6cfbff6',
  'filter:metadata-missing-any':
      '7608f76a27609916044822e2e2e0370ef08a691c703821084dde1ee15c9b3d7d',
  'filter:metadata-missing-year':
      'c81abfa75ec672653347502a0d462d1df4b78001621326b8e88693dedfdd9185',
  'filter:metadata-missing-genre':
      '0b41e68b3d8e57dd2d233adf7c6242bbba23a5397490f2a2771e4041b79db260',
  'filter:metadata-missing-album-artist':
      '79a07b8500d9c28c829c0d2ed99d7415412cb32dc7a51c4ce2fdd932e2fc554d',
  'filter:metadata-missing-track-number':
      '3039021aca083b09f6f3b3ad9c80053739a43813f2c9abb9eff34f4461f84ce6',
  'filter:metadata-missing-disc-number':
      'ab17255f41844492f5da9049426c0448aba67da88719327114967c1129344d45',
  'filter:metadata-missing-artist':
      'e58cf40cda88c190a20c4ae79176d86b25225468172c18bf7d35970d320220c6',
  'filter:metadata-incorrect-isrc-format':
      '178614b66a658ae761bf03225771535a64a6e59fe94019e6cb309b2947d21aa5',
  'filter:metadata-missing-isrc':
      'b533396330461d20be65deaea7b6fee8d1cc2cff71b2cd8a40a1678c01b406a7',
  'filter:metadata-missing-label':
      '2a2f253cbb79163d14bf2ae7a263c4c095fca51ae2e23b123b9ad829a00b0f52',
  'filter:metadata-missing-lyrics':
      '6f6f318435abe8db092c2dc0c170a01d0365ea40fe872cc704aa73ae37993bfe',
  'filter:metadata-has-replaygain':
      'b537ef00c31f74870ba999136ea2314e1e660da8106b1571820628de8bc2e9bc',
  'filter:metadata-missing-replaygain':
      '759957ac582b98dd82054a99257d3d298909fdfadaee464ba44144e63efb1b7f',
  'filter:metadata-incomplete-album':
      'dde9123e23ffcd80e9134c81acb09152e461b396d749c17515b2ecf94239d2db',
  'filter:metadata-unknown-album-completeness':
      '8d83cafc95dacdd838d3fe7c784c86a23c7d0bee0c95ad8728679d5d9064c273',
  'filter:metadata-unknown-metadata':
      '4c0ae3e6a68617d685c308b9ef808475f99f185e9dfe0ba165da9da4df350b38',
  'filter:single-track-albums':
      '0c4a2a65e69f94023f1adc50087721368e7fc855529bf242a2342d2ba6c28237',
  'filter:single-track-albums-incomplete':
      'dde9123e23ffcd80e9134c81acb09152e461b396d749c17515b2ecf94239d2db',
  'filter:combined':
      '784dfafeb9f7104f7af734f4d38380cffe497f2fb68e45915930d89c2d7ec847',
  'filter:combined-local':
      '821fca555f14c97030432e9a441f878aef02715f14c58db50bc13597d05c8c4e',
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
  group('read-only playback cursor fallback', () {
    late _ReadOnlyDatabase db;
    late LibraryQueueStore store;
    const request = QueueLibraryDbQuery(sortMode: 'artist-asc');

    setUp(() {
      db = _ReadOnlyDatabase();
      store = LibraryQueueStore(db, historyFts: false, localFts: false);
    });

    test('sorts once, reads bounded batches and skips blank paths', () async {
      final ids = await store.playbackTracks(
        request,
        (row) => row['id'] as int,
      );
      expect(ids, [
        for (var i = 0; i < 1500; i++)
          if (i != 1) i,
      ]);
      expect(db.bufferSize, inInclusiveRange(1, 1499));
      expect(db.queries.single.split('ORDER BY'), hasLength(2));
      expect(db.queries.single, isNot(contains(' LIMIT ')));
      expect(db.cursor.closes, 1);
    });

    test(
      'a cancelled read releases the cursor and drops partial results',
      () async {
        var cancelled = true;
        Future<List<int>> read() => store.playbackTracks(request, (row) {
          final id = row['id'] as int;
          if (id == 520) cancelled = true;
          return id;
        }, isCancelled: () => cancelled);
        expect(await read(), isEmpty);
        expect(db.queries, isEmpty);
        cancelled = false;
        expect(await read(), isEmpty);
        expect(db.cursor.position, lessThan(522));
        expect(db.cursor.closes, 1);
      },
    );

    test('a failed decode also releases the cursor', () async {
      await expectLater(
        store.playbackTracks<int>(request, (_) => throw StateError('bad row')),
        throwsStateError,
      );
      expect(db.cursor.closes, 1);
    });
  });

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
