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
      'b6af553d353e6151fce33207ba7be218f5594579c926f7fdd4c0768f5abb8fc9',
  'sort:oldest':
      '84276f3612516ca0141bf4109889d972572b80d6a227e51dcc8419a11bb9dd12',
  'sort:a-z':
      '0cb38802cafc4dafb220b9e6ab6821872659c497522ff095bb0179b4a788a8c4',
  'sort:z-a':
      '15a09df435a917c0d14d6ca91fc42d9cce74aeb3eac60473f43b9786b1b83332',
  'sort:artist-asc':
      'cc8053380de6e1170ba21db053e8cd2b7eec6e7a729393beb1e13ed4ce0c4b49',
  'sort:artist-desc':
      'fd76e411de2c120b6179a35b8c2ae64e204d70862791b1ef14003e928bf39d4a',
  'sort:album-asc':
      'f8bacda931644e16d0a31fccf019ed2180a991d0beabfe627eb6e615b333ed85',
  'sort:album-desc':
      '42bbdbb8e6a0637db81f542a1e874ff9d871cafccee349467454445cd19f6306',
  'sort:release-oldest':
      'c9e77a1f2d59214d3f4f6fa2cd7582756aa5722829aade5bb7e44f6231387aa4',
  'sort:release-newest':
      '2bb8c99ca0fa0d77bcbcca7d367aa8366471e8696f1613bd1848965cee01352f',
  'sort:genre-asc':
      'd9ecdd255c41db38606ffe12389744b65049951e11d0ca4a2a406a0a65df1352',
  'sort:genre-desc':
      '1335b576038a497ac2e3b644dc32b72ef58e910c0927e3755172e56a75671ae1',
  'sort:size-asc':
      '90850b1940e4afcfda3dafeb5f80969500742619edc7ee2b2e079e25ece49101',
  'sort:size-desc':
      '70a6f86e5931ed9d13f00ae3ed64926d228a70e9d5500c76ce14f2c9c38aaf0a',
  'sort:unknown-sort':
      'b6af553d353e6151fce33207ba7be218f5594579c926f7fdd4c0768f5abb8fc9',
  'filter:default':
      '46b5212bc435c21d17b51341b16ff5c694dfdcc3632061424ad2d36e547acfd7',
  'filter:source-downloaded':
      'ae2efaa5405c5c0ce9b3c9bf2fcfbceca8694136591a4d20af991e62f3213536',
  'filter:source-other':
      '613610e9cf5b47a4c5564081c7675308b91b6de251d65b48e53c45f533d1e3c9',
  'filter:no-local':
      'eefae378b0505259ec02064f0861a7109c703b8aec50dbef11cb9fb74823adc4',
  'filter:singles':
      '652ac592a6f56bbd4c26d739720f6851d7049e7c5425ccbd4f58e03e820b5fe0',
  'filter:singles-downloaded':
      'e08573f1455cce6a897033846801070f8b5aef12fd30deed1a5135e4a7c2752d',
  'filter:search':
      'aa7b7c17734e99c73d5d2c006667ec4104ce69d6e6e278286437ad17235bc391',
  'filter:album-artist':
      '00ff9ac7cdf8fa527738ca8ec31bc24261b15a5a9dd794c71e6214ddd40d8d4e',
  'filter:quality-hires':
      '62ef24592bd8da32dc98ca7b69d61ab3dfff10060aa731f75effd9e676ef1153',
  'filter:quality-cd':
      '39883606b389d479abca5f722754927892b7f14bb405a652e3b933fe11495be8',
  'filter:quality-lossy':
      'bce3c39833018dca2d8590a4212d52c0b9bdfcd18b5431d06c8cc2d63b2b23ae',
  'filter:format-m4a':
      '529c4f96f2263205a899c96b649faa7ead5ab322562b46e39bf21f0b9ed4e57c',
  'filter:format-unknown':
      'dd0ab4534a466f2f6f6ff147769fd0d08e30687864a6246d9fbe1cbe4c66c316',
  'filter:metadata-complete':
      '2e9abf1a79c64163ace72a734a9252685f09e0aa128e39e51a71ec6d76cb297c',
  'filter:metadata-missing-any':
      '57c1a0013edd5f3e0e1578a48ffe9768644b4ceafa0ade2ccf9151c01b88da6c',
  'filter:metadata-missing-year':
      '6e84421578df83a1d9e01ebea0f8effccb7524d5e0d7a762a3a57cbee2426fc4',
  'filter:metadata-missing-genre':
      'fcfd96184a74be0649e20a3e990dd0f60a6939bf0a8844b5facaf26104537b3c',
  'filter:metadata-missing-album-artist':
      'a5cdcfc262a44a5e035f6062adc3513fb0d1ec95a2c45d81a8cec4bbffaf64ec',
  'filter:metadata-missing-track-number':
      '731b8685d81730744bd38b138d72339f886b393a00af9995569552787f0e96dc',
  'filter:metadata-missing-disc-number':
      '521cb34eab25c95ec4d986a5c191d3d77cb84003959ee53c737da3ac2535acc4',
  'filter:metadata-missing-artist':
      'b866cd89c914eee223e03be824c77fdf4c10c6dc1842b216a4c0f2142e77371f',
  'filter:metadata-incorrect-isrc-format':
      '78b8e8ec48302855d95c1228273fd56ac3a30e7376b179cbeae137b69e60e64a',
  'filter:metadata-missing-isrc':
      '2ac59827a20f3b075268e8c30062fcc93f6983f463f8280d8641d73c7456b405',
  'filter:metadata-missing-label':
      '0ec26cc1cda19867f06e1a3b1d5ff46c6f4add1ab45c1534d9be01a26e625bff',
  'filter:metadata-missing-lyrics':
      '04db0da522ef45f6be9eb4d2ca2a47be463a6fd922be747e869f601c6644a9bb',
  'filter:metadata-has-replaygain':
      '1f21c028abfc1cfa60f99d8b3a05f3887f8bc0797d82a1961dffc86485da89fb',
  'filter:metadata-missing-replaygain':
      '4aafdf1c7d32e610caab479138db4ea0ed4f389dc9826076094277030aed15be',
  'filter:metadata-incomplete-album':
      '8eb8562758610d9bee2b817ff5427fefd1080b6bfc93ef16c4911d97013e129a',
  'filter:metadata-unknown-album-completeness':
      'b5661969150371426dd36eb57ab955a4a348605e4eaaba0876befb4c54213c21',
  'filter:metadata-unknown-metadata':
      '403a3a5451c079a25b23cca2c37e1ca13dd38e086a2702471bddb5f392ed49f4',
  'filter:single-track-albums':
      '7b8a5e33f4fdf9692129b13af74c4db9fe87b7b0861bff9c52a2afd83c117b13',
  'filter:single-track-albums-incomplete':
      '8eb8562758610d9bee2b817ff5427fefd1080b6bfc93ef16c4911d97013e129a',
  'filter:combined':
      '40ef1cd04bdff9e4146150da28543cfb8d39b1f6b059d7eeeaaf6e9809ee34ee',
  'filter:source-local':
      '8d3ee46c63ddd0697ff6eaa0ce04bbc5bbd6dd1f8417254c36dac6740dadc4b3',
  'filter:no-local-source-local':
      'f7a567b7c1de9660ad3d4a36acff816bad6fce3eeaa118e2c4f867e334c4a22f',
  'filter:combined-local':
      '2c7a6f2f7287955b8a6a17d773f15553d7ebcff54b0f4d4755362937ce454921',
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
