import 'dart:io';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sqflite/sqflite.dart';
import 'package:sqflite_common_ffi/sqflite_ffi.dart'
    show databaseFactoryFfi, sqfliteFfiInit;
import 'package:mornye/services/history_database.dart';
import 'package:mornye/services/library_database.dart';

Map<String, dynamic> _download(String id, String filePath) => {
  'id': id,
  'trackName': 'Song $id',
  'artistName': 'Ana',
  'albumName': 'Album',
  'filePath': filePath,
  'service': 'example-provider',
  'downloadedAt': DateTime.utc(2026, 11, 1).toIso8601String(),
};

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const paths = MethodChannel('plugins.flutter.io/path_provider');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  late Directory root;

  setUp(() async {
    root = await Directory.systemTemp.createTemp('network-rows-hidden-');
    sqfliteFfiInit();
    final previousFactory = databaseFactoryOrNull;
    databaseFactory = databaseFactoryFfi;
    messenger.setMockMethodCallHandler(paths, (_) async => root.path);
    addTearDown(() async {
      await LibraryDatabase.instance.close();
      await HistoryDatabase.instance.close();
      messenger.setMockMethodCallHandler(paths, null);
      databaseFactory = previousFactory;
      await root.delete(recursive: true);
    });
  });

  test(
    'album details never list a legacy network row, which stays stored',
    () async {
      await HistoryDatabase.instance.upsertBatch([
        _download('local', '/downloads/local.flac'),
        _download('nas', 'network://nas/Music/nas.flac'),
      ]);
      final tracks = await HistoryDatabase.instance.getAlbumTracks(
        'Album',
        'Ana',
      );
      expect(tracks.map((track) => track['filePath']), [
        '/downloads/local.flac',
      ]);
      final db = await HistoryDatabase.instance.database;
      final stored = await db.rawQuery(
        "SELECT COUNT(*) AS n FROM history WHERE file_path LIKE 'network://%'",
      );
      expect(stored.single['n'], 1);
    },
  );

  test(
    'identity lookups and album gaps ignore a newer retained NAS row',
    () async {
      final nas = _download('nas', 'network://nas/Music/nas.flac')
        ..['downloadedAt'] = DateTime.utc(2026, 12, 1).toIso8601String();
      final local = _download('local', '/downloads/local.flac')
        ..['trackName'] = 'Same'
        ..['trackNumber'] = 1;
      nas
        ..['trackName'] = 'Same'
        ..['trackNumber'] = 2;
      await HistoryDatabase.instance.upsertBatch([local, nas]);
      final one = await HistoryDatabase.instance.findByTrackAndArtist(
        'Same',
        'Ana',
      );
      expect(one?['filePath'], '/downloads/local.flac');
      final batch = await HistoryDatabase.instance.findExistingTracks([
        const HistoryLookupRequest(
          spotifyId: '',
          trackName: 'Same',
          artistName: 'Ana',
        ),
      ]);
      expect(batch.single?['filePath'], '/downloads/local.flac');
      final slots = await HistoryDatabase.instance.getAlbumSlotRows(
        'album|ana',
      );
      expect(slots.map((row) => row['track_number']), [1]);
      final db = await HistoryDatabase.instance.database;
      final stored = await db.rawQuery(
        "SELECT COUNT(*) AS n FROM history WHERE file_path LIKE 'network://%'",
      );
      expect(stored.single['n'], 1);
    },
  );
}
