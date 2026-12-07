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
      '5f454cc6e3addbb5b29f51e08ef541a84749ed5bcf9da1a22e43d23bd0f923f2',
  'sort:oldest':
      '177aa1bdba1118287dcd6edda7bd0d115d04d0b778f627ea0425b9e5dda6a442',
  'sort:a-z':
      '6f8f5ecf435ab9dcfdb8c86e670f52e3c8e1a4bbd800565c84691f98ed720ea4',
  'sort:z-a':
      '6f1909c35b1a22a1e0881bbbc241125fde2b28803f7bb08435851e26f72ba88a',
  'sort:artist-asc':
      '8fecbb8f9fdcca1cd7e34f976431e1ff0395c68c4e88cce67bac10f044fc615b',
  'sort:artist-desc':
      'ca4a5ba8cfbe891a71e4aa04c844940a5b40f791ae5b4b1f884f5182c3d036d6',
  'sort:album-asc':
      'c81e79171674234ba4df7ed7da2bbd9ece8ac233bb319a5d094f4512b84171c7',
  'sort:album-desc':
      '9063f4f8a79732c60013aab91a95b91d43c6cc0fa08e1ccf24d257393c6cf6e5',
  'sort:release-oldest':
      '1155228ac5ac814e256634e4181bbc8bf1550bdacbc3499dfe6982efa92cbeb1',
  'sort:release-newest':
      '52f80faa490b78bb6046c2157111b78a6a2d0e056744255e8d069354fae8f833',
  'sort:genre-asc':
      'd844ecb66d6d468c4f1332800f2a112df22bb69c2478f9f0b0646a321eb1c96d',
  'sort:genre-desc':
      '8d16a3bcfc6471912396d1240de0eab1ef06478a7f4c0d3616bf7c25f7090d82',
  'sort:size-asc':
      'f4bdefd7794a3bc8cd57019e5aefc0aef97e60689338c15f86e94381ea8946e6',
  'sort:size-desc':
      '9b8841e028660b08d392dc77d64c1822e1008866385688bd57152a8359afb7be',
  'sort:unknown-sort':
      '5f454cc6e3addbb5b29f51e08ef541a84749ed5bcf9da1a22e43d23bd0f923f2',
  'filter:default':
      'aea04fda260f5ba8f9a6885f31a2bf206d0d92c57d6e645b4d0e6f483a77ac06',
  'filter:source-downloaded':
      '85855b8b20b357d5b70dd00431279646a8177d4c3427b827c773701ef7c57ca7',
  'filter:source-other':
      '50f95fe5f9528dc3c099717ee052c4eb466ff0b04b29b113785eba228f38a815',
  'filter:no-local':
      '0a95ba581225c5c8b6d894b5c7bfc9d8a52c7237e0e2639dbf2702c56f06eca6',
  'filter:singles':
      'ee926c6724cd1b201357a4783cf225ffb5ed8738ecda47a8504d9f52bd724dea',
  'filter:singles-downloaded':
      '5f7d6f74a4e8f1741944c00e9bed9073e5093d000e8d640cee169919759167b8',
  'filter:search':
      'f1bc23c0bcd62c20954d64fc712a4874d9094b1d570e849be4cd282d940e36e8',
  'filter:album-artist':
      '4799e613416b4470b0ce147f34249db6b92f7aa6a973564efbfbc59007cb28a1',
  'filter:quality-hires':
      '123aed60724731b1cb0fc6f2ec6fd59484bd20afdb1abea9704464261ed37ced',
  'filter:quality-cd':
      'dfcc13a3a20d426615ce104f378423ff49222aa6133b104b1315598a1cd2e5d8',
  'filter:quality-lossy':
      'e7cb924925c1fc8ce51647f82e8df150428c02e9b698d3dba79b89de36bb3e5a',
  'filter:format-m4a':
      '26885757944964bbea3bf6270c7337803f59c898bd41f82221794886c71157fb',
  'filter:format-unknown':
      'd344f738f99d6874691657af35a0391624a9c9a65f7abd295de6ab6847a5f17b',
  'filter:metadata-complete':
      '9bab5c62b0c7e91d55cb4a83ac873cf49ddae53cc3a072dfad3f3921ee12525e',
  'filter:metadata-missing-any':
      'e1344f0a4fa3596855e545268fa5b8c2ce7dd9a0e804e6bd90df43ba5cbd8de7',
  'filter:metadata-missing-year':
      'f8f5c36a37ec8721cf465216e8b4aa16f4df864c0830107ba30644f6443ce187',
  'filter:metadata-missing-genre':
      'bce6e3a4b34175d18baf1257486906d526b21d897a2c8f992fc04531d4f9d796',
  'filter:metadata-missing-album-artist':
      '29a376f3c4086834db97e0fea636685fd2d868885127268243f5732a38185080',
  'filter:metadata-missing-track-number':
      'e15b72094bba5ff8177c6585f87479abb6aff0122d3ebe3d30cdbca918e2cb95',
  'filter:metadata-missing-disc-number':
      '11018c776419fe16522e5fdde4c9fddb50c4445b03aed3c9aecf1e951c517a09',
  'filter:metadata-missing-artist':
      '02d61a09278903bd4959e1ee49d235c05f32fbba3d11f60615b0fe2197884c3c',
  'filter:metadata-incorrect-isrc-format':
      '559e5e5dea4f306129a38a354ceb399911aaed6cee252516b79cafd6b856db8f',
  'filter:metadata-missing-isrc':
      'f1fd0ae38a48e72816c555942502742286e4bd961c15643eb2d79d3b59f1112a',
  'filter:metadata-missing-label':
      '18aa1297eabc4fb24d9893097900be0620acd184b89dc81c395edd67c39277ce',
  'filter:metadata-missing-lyrics':
      '77769c05a9c70a610526bab7367deaa9a5ba43537e688ac2d388c39ecdc56d4b',
  'filter:metadata-has-replaygain':
      '38d9c30f1cfcf2dff85cbe988022ba371c9794ec38dc310071bf8f983201beaf',
  'filter:metadata-missing-replaygain':
      '959391ecb9534d408471d815b8e297ca229e1b25f4fb10c1351f2ae67b370ab6',
  'filter:metadata-incomplete-album':
      'fe626e5a42a1585011680aa543bfd0b397293bbfdffb66b41b95664dd9ad6e86',
  'filter:metadata-unknown-album-completeness':
      'c6435c8d1fd8255ac34ae0a1e010b7ea7f9252c936e2a13396f93b98e03c4567',
  'filter:metadata-unknown-metadata':
      '9fbc9dde2dd178d6681800b4af86bc254cde628b08ac0e8402c018a33262570a',
  'filter:single-track-albums':
      '80d7e3b73e30ffa68c45620c9a8cbcfcc350e5ee3ad5a469637c7a9b383d4610',
  'filter:single-track-albums-incomplete':
      'fe626e5a42a1585011680aa543bfd0b397293bbfdffb66b41b95664dd9ad6e86',
  'filter:combined':
      'b3875b2aab893dea4d849518eb63fbb39817c9f6920e59aa8e2c5f43d142599e',
  'filter:source-local':
      '55a4bfa6a9259a3439f96485eb68d2b5e7c6a4e4ddf42d0209b624d44dad6b8e',
  'filter:no-local-source-local':
      '4d34de8b2ad4f934bbaeacd8b1b0f3c2d274600806c835d948d04f53d7aae4c0',
  'filter:combined-local':
      'ab8ee097cba978c97c87022f52e862ee4f99344811ab7bdf6696ef0d9f64e700',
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
