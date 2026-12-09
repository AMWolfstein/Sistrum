import 'package:flutter_test/flutter_test.dart';
import 'package:sqflite/sqflite.dart';
import 'package:sistrum/models/library_database_models.dart';
import 'package:sistrum/services/library_row_mapper.dart';
import 'package:sistrum/services/library_schema.dart';

import 'support/sqlite_process_database.dart';

Map<String, dynamic> _track(String id, {String isrc = 'same'}) =>
    LocalLibraryItem(
      id: id,
      trackName: ' Song ',
      artistName: 'ARTIST',
      albumName: 'Album',
      filePath: '/music/$id.flac',
      scannedAt: DateTime.utc(2026),
      isrc: isrc,
      trackNumber: 1,
      totalTracks: 2,
      hasLyrics: true,
      hasReplayGain: true,
    ).toJson();

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late SqliteProcessDatabase db;
  setUp(() async {
    db = await SqliteProcessDatabase.open();
    await db.execute('PRAGMA recursive_triggers = ON');
  });
  tearDown(() => db.close());

  test(
    'fresh schema maintains lookup counts across replace, source move and deletion',
    () async {
      await LibrarySchema.create(db, LibrarySchema.version);
      for (final id in ['a', 'b']) {
        await db.insert(
          'library',
          LibraryRowMapper.encode(_track(id)),
          conflictAlgorithm: ConflictAlgorithm.replace,
        );
      }
      Future<List<Map<String, Object?>>> counts() => db.query(
        LibrarySchema.lookupSummaryTable,
        orderBy: 'source_id, kind, value',
      );
      expect((await counts()).map((row) => row['ref_count']), [2, 2]);
      await db.insert(
        'library',
        LibraryRowMapper.encode(_track('a', isrc: 'new')),
        conflictAlgorithm: ConflictAlgorithm.replace,
      );
      expect((await counts()).map((row) => row['ref_count']), [1, 1, 2]);
      await db.insert('library_sources', {
        'id': 'external',
        'path': '/nas/music',
        'display_name': 'External',
      });
      await db.update(
        'library',
        {'source_id': 'external'},
        where: 'id = ?',
        whereArgs: ['a'],
      );
      expect((await db.query(LibrarySchema.visibleView)).length, 2);
      await db.update(
        'library_sources',
        {'available': 0},
        where: 'id = ?',
        whereArgs: ['external'],
      );
      expect((await db.query(LibrarySchema.visibleView)).single['id'], 'b');
      await db.delete('library', where: 'id = ?', whereArgs: ['a']);
      expect((await counts()).map((row) => row['ref_count']), [1, 1]);
      await db.delete('library');
      expect(await counts(), isEmpty);
    },
  );

  test('row mapping round-trips metadata and preserves unknown scan flags', () {
    final track = _track('full');
    expect(LibraryRowMapper.decode(LibraryRowMapper.encode(track)), track);
    final filename = LibraryRowMapper.encode({
      ...track,
      'sourceId': 'nas',
      'metadataFromFilename': true,
      'hasReplayGain': false,
    });
    expect(filename['source_id'], 'nas');
    expect(filename['audio_metadata_scan_version'], 0);
    expect(filename['has_replaygain'], 0);
    final tagged = LibraryRowMapper.encode({
      ...track,
      'hasReplayGain': false,
      'replaygain_track_gain': '-4.5 dB',
      'explicit': 1,
      'audioMetadataScanVersion': 3,
    });
    expect(tagged['has_replaygain'], 1);
    expect(tagged['audio_metadata_scan_version'], 3);
    expect(LibraryRowMapper.decode(tagged)['explicit'], true);
  });
}
