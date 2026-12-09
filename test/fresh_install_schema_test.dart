import 'package:flutter_test/flutter_test.dart';
import 'package:sqflite_common_ffi/sqflite_ffi.dart';
import 'package:sistrum/services/history_database.dart';
import 'package:sistrum/services/history_schema.dart';
import 'package:sistrum/services/library_schema.dart';

/// A fresh install creates both databases from their real schema code. No
/// upgrade path runs, so this is the only shape the app ever sees.
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  sqfliteFfiInit();

  late Database db;

  setUp(() async {
    db = await databaseFactoryFfi.openDatabase(
      inMemoryDatabasePath,
      options: OpenDatabaseOptions(
        version: LibrarySchema.version,
        onCreate: (db, version) async {
          await LibrarySchema.create(db, version);
        },
      ),
    );
    await db.execute('PRAGMA recursive_triggers = ON');
    await HistorySchema.create(db, HistoryDatabase.schemaVersion);
  });

  tearDown(() => db.close());

  Future<Set<String>> columns(String table) async => {
    for (final row in await db.rawQuery('PRAGMA table_info($table)'))
      row['name'] as String,
  };

  test(
    'fresh Library schema has the tables, columns and view Android reads',
    () async {
      final tables = {
        for (final row in await db.rawQuery(
          "SELECT name FROM sqlite_master WHERE type = 'table'",
        ))
          row['name'] as String,
      };
      expect(
        tables,
        containsAll([
          'library',
          'library_sources',
          'library_path_keys',
          'library_lookup_summary',
          'library_state',
          'library_cue_split_sources',
          'library_cue_split_outputs',
        ]),
      );
      final libraryColumns = await columns('library');
      expect(
        libraryColumns,
        containsAll([
          'source_id',
          'file_path',
          'cover_path',
          'search_text',
          'sort_added',
          'album_key',
          'audio_metadata_scan_version',
          'has_lyrics',
          'has_replaygain',
        ]),
      );
      final views = await db.rawQuery(
        "SELECT sql FROM sqlite_master WHERE type = 'view' AND name = ?",
        [LibrarySchema.visibleView],
      );
      expect(views, hasLength(1));
      await LibrarySchema.onOpen(db);
      await db.insert('library_sources', {
        'id': 'local',
        'path': '/music',
        'display_name': 'Music',
        'enabled': 1,
        'available': 1,
      });
      await db.insert('library', {
        'id': 'track',
        'source_id': 'local',
        'track_name': 'Song',
        'artist_name': 'Artist',
        'album_name': 'Album',
        'file_path': '/music/song.flac',
        'scanned_at': '2026-01-01',
      });
      expect(await db.query(LibrarySchema.visibleView), hasLength(1));
    },
  );

  test('fresh History schema has the columns and indexes it reads', () async {
    final historyColumns = await columns('history');
    expect(
      historyColumns,
      containsAll([
        'file_path',
        'cover_url',
        'match_key',
        'album_key',
        'search_text',
        'lyrics_metadata_scan_version',
        'replaygain_metadata_scan_version',
      ]),
    );
    expect(historyColumns, isNot(contains('origin_file_path')));
    final tables = {
      for (final row in await db.rawQuery(
        "SELECT name FROM sqlite_master WHERE type = 'table'",
      ))
        row['name'] as String,
    };
    expect(tables, contains('history_path_keys'));
  });
}
