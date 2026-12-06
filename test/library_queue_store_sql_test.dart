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
      '1562766ede19be00dc0e3fa25091c68f3c07ca7d4945136c310818bdc11e5b3b',
  'sort:artist-desc':
      'ca51fb3704293dec8f8f52cf2b00c44d5891692979d40c863679cfda20fd5fc7',
  'sort:album-asc':
      '94c67dba17c1f3d5c973ddef50a16b44eeffe6cb70773132bebd0f368dc9580d',
  'sort:album-desc':
      '834bf90b6bf758b8957758ff5bdbd79e4004c927cbf4d7fe4900b49c42f91fc5',
  'sort:release-oldest':
      '5402b62e502a8ccbd0ec8b8bfe9815ef02123bd98b9131f057789df3f5fcd419',
  'sort:release-newest':
      '86d20ec2fe3b0a32ababbc8082bcfc16e4367a8d7dedf49730a46a64653a390f',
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
      '00948a376b76ec7ca3d324f4c1866530a7a0473501ab858c9d86672d704852da',
  'filter:source-downloaded':
      'a0e1565802e9e33c62b0d09a91d8a729a32711baa997f18f268010e2fc7fecab',
  'filter:source-other':
      'ad46ea52b768a7b7979e6d41a07ebb6662b1352dd0c9356015c4516326264bc2',
  'filter:no-local':
      '6c24eb1a45a08ea50312b11f08d01d08afb8df64b5f03e9cedd618f02c9707c6',
  'filter:singles':
      'ffc7c716454b0fa9b72f428789c301e0a9e596427feb1d097025a8431b696c63',
  'filter:singles-downloaded':
      'c12fc6da5df96004f9c40c506c2ab9a460401041369ed4e7d215c8ea61d68d0e',
  'filter:search':
      '88b17219f2eb0d4c008beaf1d566cd75e4b1f4b4107963e322089c6d056ff8bd',
  'filter:album-artist':
      '9d5d25d3cea958a3ebd7fddef7289a891e0bf2fe853ad66d0f1c04d567640608',
  'filter:quality-hires':
      'c89c7fc9a4cc29f3cec9df4fb3e563e8c33e60033672d9bb868591edef5c073b',
  'filter:quality-cd':
      'f642ba8adee5cdbb48ae85b63eb04e96d8366e3838af0a30c93dd319d3099ccd',
  'filter:quality-lossy':
      'a0dc6cd9284dedcf1e37ab82f18a9bd4194e9159a9c4032d635bb9989690071a',
  'filter:format-m4a':
      'deb3faa36192ef2a9bae0d63abb362d1047924360bcc7d2b704fe1e99e789845',
  'filter:format-unknown':
      'b1d8723db7de771aaa8a65488efe1d1a202cc739beeee0511a9d99a2735ab96b',
  'filter:metadata-complete':
      'dfd6976214fe0e350b5959a16478c7b9423d5617158d573e55334e1a5af3e073',
  'filter:metadata-missing-any':
      '561706efcecdbb994ad9420f7ddd336832902725fe8c4f52e19137a740211761',
  'filter:metadata-missing-year':
      '3710c27b5adeab895c4c2b76ec147b3fd4a0af6ba0804e2b6177fbe15265d722',
  'filter:metadata-missing-genre':
      'a6514ec34db55e65e1ac0f8675a1662eefdaa3f39ec2f51438e258c7aaba8339',
  'filter:metadata-missing-album-artist':
      'c576eceedb1f7e686527beaece874ec2ee77d2d93e7110abe1d686fd50b0ae20',
  'filter:metadata-missing-track-number':
      '53bfa68a25129a7e933a1297d1fc395e00d6a83ba212dff1b2648f00258fbb77',
  'filter:metadata-missing-disc-number':
      '68edb2b3110782b3a9d7ec58553f372aa8fbf04b92fa973c798c975976a8126a',
  'filter:metadata-missing-artist':
      'bcb9f52aa55289b3a94c196d7b602595668fb6cca470aa67318a7190ecce030b',
  'filter:metadata-incorrect-isrc-format':
      '7fcc9ddcc32e20f573a29964e6d5760fb4dff15576f56467a79c92e48964f4ce',
  'filter:metadata-missing-isrc':
      '685fdf4f0419570f69481cf3779b2121dfc25d22c77f14ab3d0a6d218509ca40',
  'filter:metadata-missing-label':
      'a02d71562320c9250ccb3e638e9833c66fa415dd05b05abfe3b0a76829bd9244',
  'filter:metadata-missing-lyrics':
      '9746f9fd578b337d85346a32ba1ec19494148526a3858984a2229016ef4db85a',
  'filter:metadata-has-replaygain':
      '9fc349bb2c219c33c5cf589f7710509594b97215707e0541e4d7c1f5d62152e5',
  'filter:metadata-missing-replaygain':
      '99a1c37f889c73f53e8fe90471a50d990cebc905566180f8829b77c98e4e6683',
  'filter:metadata-incomplete-album':
      '7d865a7fa6ba9f4b9fe105eac8d5992864ee36554dbc2833632fa7c39e927d43',
  'filter:metadata-unknown-album-completeness':
      '7e459076b98e3a640a35a7efbbf8604c1929c3abaaafc90d9ce1a1cb917314de',
  'filter:metadata-unknown-metadata':
      'c8b8867f8d715226648c5c487af8583eef4323df294d690d47c89319fc323254',
  'filter:single-track-albums':
      'c51a65b80120b4e3f2e3b57c251a0760a46c729a62f338def737b9f2b87cb443',
  'filter:single-track-albums-incomplete':
      '7d865a7fa6ba9f4b9fe105eac8d5992864ee36554dbc2833632fa7c39e927d43',
  'filter:combined':
      '7882a9e52a417bdb91eb57dd4cb554ad10b1e1a6ba4553f9ea49e50fd0eb1851',
  'filter:source-local':
      '27f7302aaaff15e0069fd8c9246be06264aec52af94cc4ba8c578ad07ffc06ae',
  'filter:no-local-source-local':
      '4d34de8b2ad4f934bbaeacd8b1b0f3c2d274600806c835d948d04f53d7aae4c0',
  'filter:combined-local':
      '9b29048237cff4fe7114888796c1417642ccd9bc38489bc213f57908e9c15920',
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
