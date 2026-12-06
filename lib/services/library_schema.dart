import 'package:sqflite/sqflite.dart';
import 'package:mornye/models/library_database_models.dart';
import 'package:mornye/services/sqlite_helpers.dart' as sqlite;
import 'package:mornye/utils/logger.dart';

final _log = AppLogger('LibraryDatabase');

/// Schema lifecycle is independent of collection reads and scan transactions.
abstract final class LibrarySchema {
  static const version = 24;
  static const visibleView = 'library_visible';
  static const searchFtsTable = 'library_search_fts';
  static const lookupSummaryTable = 'library_lookup_summary';

  /// Small key-value state that must stay with the database file.
  static const stateTable = 'library_state';
  static const _legacySourceId = LocalLibraryItem.legacySourceId;

  static Future<bool> create(Database db, int version) async {
    _log.i('Creating library database schema v$version');
    await db.execute('''
      CREATE TABLE library (
        id TEXT PRIMARY KEY,
        source_id TEXT NOT NULL DEFAULT '$_legacySourceId',
        track_name TEXT NOT NULL,
        artist_name TEXT NOT NULL,
        album_name TEXT NOT NULL,
        album_artist TEXT,
        file_path TEXT NOT NULL UNIQUE,
        cover_path TEXT,
        scanned_at TEXT NOT NULL,
        file_mod_time INTEGER,
        isrc TEXT,
        track_number INTEGER,
        total_tracks INTEGER,
        disc_number INTEGER,
        total_discs INTEGER,
        duration INTEGER,
        release_date TEXT,
        bit_depth INTEGER,
        sample_rate INTEGER,
        bitrate INTEGER,
        genre TEXT,
        composer TEXT,
        label TEXT,
        copyright TEXT,
        explicit INTEGER NOT NULL DEFAULT 0,
        has_lyrics INTEGER NOT NULL DEFAULT 0,
        has_replaygain INTEGER NOT NULL DEFAULT 0,
        format TEXT,
        audio_metadata_scan_version INTEGER NOT NULL DEFAULT 4,
        track_name_norm TEXT,
        artist_name_norm TEXT,
        album_name_norm TEXT,
        album_artist_norm TEXT,
        match_key TEXT,
        album_key TEXT,
        search_text TEXT,
        sort_genre TEXT,
        sort_release TEXT,
        sort_added INTEGER
      )
    ''');
    // file_path duplicates the UNIQUE index, but the scan lookup,
    // also in released builds, names it in INDEXED BY.
    for (final index in const {
      'isrc': 'isrc',
      'file_path': 'file_path',
    }.entries) {
      await db.execute(
        'CREATE INDEX idx_library_${index.key} ON library(${index.value})',
      );
    }
    await _createNormalizedIndexes(db);
    await _createQueueIndexes(db);
    await sqlite.createPathKeyTable(db, 'library_path_keys');
    await _createSources(db);
    await _createLookupSummary(db);
    await _createState(db);
    final ftsAvailable = await createSearchFts(db);
    _log.i('Library database schema created with indexes');
    return ftsAvailable;
  }

  static Future<bool> createSearchFts(DatabaseExecutor db) =>
      sqlite.createTrigramFtsIndex(
        db,
        ftsTable: searchFtsTable,
        contentTable: 'library',
        triggerPrefix: 'library_search_fts',
      );

  static Future<void> _createSources(DatabaseExecutor db) async {
    await db.execute('''
      CREATE TABLE IF NOT EXISTS library_sources (
        id TEXT PRIMARY KEY,
        path TEXT NOT NULL UNIQUE,
        display_name TEXT NOT NULL,
        bookmark TEXT,
        volume_id TEXT,
        is_removable INTEGER NOT NULL DEFAULT 0,
        enabled INTEGER NOT NULL DEFAULT 1,
        available INTEGER NOT NULL DEFAULT 1,
        last_scanned_at TEXT,
        last_seen_at TEXT,
        last_scan_error TEXT
      )
    ''');
    await db.execute(
      'CREATE INDEX IF NOT EXISTS idx_library_source_id ON library(source_id)',
    );
    await db.insert('library_sources', {
      'id': _legacySourceId,
      'path': 'legacy://local-library',
      'display_name': 'Music',
      'enabled': 1,
      'available': 1,
    }, conflictAlgorithm: ConflictAlgorithm.ignore);
    await _createCueSplits(db);
    await _createVisibleView(db);
  }

  static Future<void> _createCueSplits(DatabaseExecutor db) async {
    await db.execute('''
      CREATE TABLE IF NOT EXISTS library_cue_split_sources (
        file_path TEXT NOT NULL PRIMARY KEY,
        cue_path TEXT NOT NULL
      )
    ''');
    await db.execute('''
      CREATE TABLE IF NOT EXISTS library_cue_split_outputs (
        cue_path TEXT NOT NULL,
        file_path TEXT NOT NULL,
        PRIMARY KEY(cue_path, file_path)
      )
    ''');
    await db.execute(
      'CREATE INDEX IF NOT EXISTS idx_cue_split_sources_cue '
      'ON library_cue_split_sources(cue_path)',
    );
  }

  static Future<void> _createVisibleView(DatabaseExecutor db) async {
    // Keep alias records addressable by old playlist IDs. Only suppress a
    // Windows physical-file alias while another available record represents
    // it. The dedicated keys keep converted formats and CUE tracks distinct.
    // The uncorrelated NOT EXISTS guards let SQLite short-circuit both checks
    // once per query on non-Windows libraries and libraries without split CUEs.
    await db.execute('DROP VIEW IF EXISTS $visibleView');
    await db.execute('''
      CREATE VIEW $visibleView AS
      SELECT l.* FROM library l
      JOIN library_sources s ON s.id = l.source_id
      WHERE s.enabled = 1 AND s.available = 1
        AND (
          NOT EXISTS (
            SELECT 1 FROM library_path_keys
            WHERE path_key GLOB 'windows-file:*'
          )
          OR NOT EXISTS (
            SELECT 1 FROM library_path_keys own
            CROSS JOIN library_path_keys other ON other.path_key = own.path_key
            CROSS JOIN library duplicate ON duplicate.id = other.item_id
            CROSS JOIN library_sources ds ON ds.id = duplicate.source_id
            WHERE own.item_id = l.id
              AND own.path_key GLOB 'windows-file:*'
              AND duplicate.id < l.id
              AND ds.enabled = 1 AND ds.available = 1
          )
        )
        AND (
          NOT EXISTS (SELECT 1 FROM library_cue_split_sources)
          OR l.file_path NOT IN (
            SELECT c.file_path FROM library_cue_split_sources c
            JOIN (
              SELECT o.cue_path FROM library_cue_split_outputs o
              LEFT JOIN library t ON t.file_path = o.file_path
              LEFT JOIN library_sources ts ON ts.id = t.source_id
                AND ts.enabled = 1 AND ts.available = 1
              GROUP BY o.cue_path
              HAVING COUNT(*) = COUNT(ts.id)
            ) complete ON complete.cue_path = c.cue_path
          )
        )
    ''');
  }

  static Future<void> _createNormalizedIndexes(DatabaseExecutor db) async {
    for (final column in const {
      'match_key': 'match_key',
      'album_key': 'album_key',
      'album_artist_norm': 'album_artist_norm',
    }.entries) {
      await db.execute(
        'CREATE INDEX IF NOT EXISTS idx_library_${column.key} ON library(${column.value})',
      );
    }
  }

  static Future<void> _createQueueIndexes(DatabaseExecutor db) async {
    for (final order in const {
      'added': 'sort_added DESC, track_name_norm, id',
      'track': 'track_name_norm, artist_name_norm, id',
      'artist': 'artist_name_norm, track_name_norm, id',
      'album': 'album_name_norm, track_name_norm, id',
      'genre': 'sort_genre, track_name_norm, id',
      'release': 'sort_release, track_name_norm, id',
    }.entries) {
      await db.execute(
        'CREATE INDEX IF NOT EXISTS idx_library_queue_${order.key} ON library(${order.value})',
      );
    }
  }

  static Future<void> _createLookupSummary(DatabaseExecutor db) async {
    await db.execute('''
      CREATE TABLE IF NOT EXISTS $lookupSummaryTable (
        source_id TEXT NOT NULL, kind TEXT NOT NULL,
        value TEXT NOT NULL, ref_count INTEGER NOT NULL,
        PRIMARY KEY (source_id, kind, value)
      )
    ''');
    await db.execute(
      'CREATE INDEX IF NOT EXISTS idx_library_lookup_summary_value ON $lookupSummaryTable(kind, value)',
    );
    for (final (kind, column) in const [
      ('isrc', 'isrc'),
      ('match', 'match_key'),
    ]) {
      for (final operation in const ['insert', 'delete', 'update']) {
        await db.execute(
          'DROP TRIGGER IF EXISTS library_lookup_${operation}_$kind',
        );
      }
      await db.execute('''
        CREATE TRIGGER library_lookup_insert_$kind AFTER INSERT ON library
        WHEN NEW.$column IS NOT NULL AND NEW.$column != ''
        BEGIN
          INSERT INTO $lookupSummaryTable(source_id, kind, value, ref_count)
          SELECT NEW.source_id, '$kind', NEW.$column, 0
          -- An outer INSERT OR REPLACE overrides trigger conflict policies.
          -- Avoid a conflicting insert instead of relying on OR IGNORE.
          WHERE NOT EXISTS (
            SELECT 1 FROM $lookupSummaryTable
            WHERE source_id = NEW.source_id AND kind = '$kind' AND value = NEW.$column
          );
          UPDATE $lookupSummaryTable SET ref_count = ref_count + 1
          WHERE source_id = NEW.source_id AND kind = '$kind' AND value = NEW.$column;
        END
      ''');
      await db.execute('''
        CREATE TRIGGER library_lookup_delete_$kind AFTER DELETE ON library
        WHEN OLD.$column IS NOT NULL AND OLD.$column != ''
        BEGIN
          UPDATE $lookupSummaryTable SET ref_count = ref_count - 1
          WHERE source_id = OLD.source_id AND kind = '$kind' AND value = OLD.$column;
          DELETE FROM $lookupSummaryTable
          WHERE source_id = OLD.source_id AND kind = '$kind' AND value = OLD.$column
            AND ref_count <= 0;
        END
      ''');
      await db.execute('''
        CREATE TRIGGER library_lookup_update_$kind AFTER UPDATE OF source_id, $column ON library
        WHEN OLD.source_id IS NOT NEW.source_id OR OLD.$column IS NOT NEW.$column
        BEGIN
          UPDATE $lookupSummaryTable SET ref_count = ref_count - 1
          WHERE OLD.$column IS NOT NULL AND OLD.$column != ''
            AND source_id = OLD.source_id AND kind = '$kind' AND value = OLD.$column;
          DELETE FROM $lookupSummaryTable
          WHERE source_id = OLD.source_id AND kind = '$kind' AND value = OLD.$column
            AND ref_count <= 0;
          INSERT INTO $lookupSummaryTable(source_id, kind, value, ref_count)
          SELECT NEW.source_id, '$kind', NEW.$column, 0
          WHERE NEW.$column IS NOT NULL AND NEW.$column != '' AND NOT EXISTS (
            SELECT 1 FROM $lookupSummaryTable
            WHERE source_id = NEW.source_id AND kind = '$kind' AND value = NEW.$column
          );
          UPDATE $lookupSummaryTable SET ref_count = ref_count + 1
          WHERE NEW.$column IS NOT NULL AND NEW.$column != ''
            AND source_id = NEW.source_id AND kind = '$kind' AND value = NEW.$column;
        END
      ''');
    }
    await db.delete(lookupSummaryTable);
    for (final (kind, column) in const [
      ('isrc', 'isrc'),
      ('match', 'match_key'),
    ]) {
      await db.rawInsert('''
        INSERT INTO $lookupSummaryTable(source_id, kind, value, ref_count)
        SELECT source_id, '$kind', $column, COUNT(*)
        FROM library WHERE $column IS NOT NULL AND $column != ''
        GROUP BY source_id, $column
      ''');
    }
  }

  static Future<void> _createState(DatabaseExecutor db) => db.execute('''
    CREATE TABLE IF NOT EXISTS $stateTable (
      key TEXT PRIMARY KEY,
      value TEXT NOT NULL
    )
  ''');

  static Future<void> onOpen(Database db) async {
    final views = await db.rawQuery(
      "SELECT sql FROM sqlite_master WHERE type = 'view' AND name = ?",
      [visibleView],
    );
    final viewSql = views.isEmpty ? null : views.first['sql'] as String?;
    if (viewSql == null || !viewSql.contains('CROSS JOIN library_path_keys')) {
      await _createVisibleView(db);
    }
  }
}
