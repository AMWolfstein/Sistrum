import 'dart:io';
import 'dart:convert';

import 'package:archive/archive_io.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/services/history_database.dart';
import 'package:sqflite/sqflite.dart' show Database;
import 'package:path/path.dart' as p;
import 'package:sistrum/services/backup_service.dart';

import 'support/native_backup_fixture.dart';

class _UnreadableArchiveFile extends ArchiveFile {
  _UnreadableArchiveFile(this.failure) : super('history.ndjson', 0, <int>[]);

  final FormatException failure;

  @override
  void writeContent(OutputStream output, {bool freeMemory = true}) {
    output.writeBytes([1, 2, 3]);
    throw failure;
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('com.amwolfstein.sistrum/backend');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  Database? historyDatabase;

  setUp(() async {
    historyDatabase = await openBackupHistoryDatabase();
  });
  tearDown(() async {
    messenger.setMockMethodCallHandler(channel, null);
    HistoryDatabase.debugReplaceDatabaseForTest(null);
    await historyDatabase?.close();
  });

  NativeBackupFixture installBackup(List<Map<String, dynamic>> history) {
    final fixture = NativeBackupFixture(historyRows: history);
    installNativeBackupFixture(fixture, channel, messenger);
    return fixture;
  }

  test('archive output closes when reading its payload throws', () async {
    final root = await Directory.systemTemp.createTemp('unreadable-backup-');
    addTearDown(() => root.delete(recursive: true));
    final path = p.join(root.path, 'history.ndjson');
    final output = OutputFileStream(path);
    const failure = FormatException('Invalid compressed archive payload');

    expect(
      () => BackupService.writeArchiveEntry(
        _UnreadableArchiveFile(failure),
        output,
      ),
      throwsA(same(failure)),
    );

    expect(output.isOpen, isFalse);
    expect(await File(path).readAsBytes(), [1, 2, 3]);
  });

  test('ZIP backup streams history and cover files during restore', () async {
    final root = await Directory.systemTemp.createTemp('sistrum-backup-test-');
    addTearDown(() async {
      if (await root.exists()) await root.delete(recursive: true);
    });
    final output = await Directory(p.join(root.path, 'output')).create();
    final temporary = await Directory(p.join(root.path, 'temporary')).create();
    final cover = File(p.join(root.path, 'cover.jpg'));
    await cover.writeAsBytes([0xff, 0xd8, 0xff, 0xd9]);
    final portrait = File(p.join(root.path, 'portrait.jpg'));
    await portrait.writeAsBytes([0xff, 0xd8, 0x01]);
    final pictureIndex = File(p.join(root.path, 'index.json'));
    await pictureIndex.writeAsString('{"nova":{}}');
    final history = List.generate(
      1203,
      (index) => <String, dynamic>{'id': 'item-$index', 'value': index},
    );
    installBackup(history);

    final file = await BackupService.writeBackupArchive(
      settings: const {'theme': 'dark'},
      loadHistoryPage: (_, _) async => const [],
      collections: const {
        'loved': <dynamic>[],
        'wishlist': <dynamic>[],
        'playlists': <dynamic>[],
      },
      playlistCoverFiles: {
        'playlist-1': {'ext': '.jpg', 'path': cover.path},
      },
      extensions: const {'items': <dynamic>[]},
      outputDirectory: output,
      temporaryDirectory: temporary,
      artistPictures: [
        (path: portrait.path, name: 'artist_pictures/portrait.jpg'),
        (path: pictureIndex.path, name: 'artist_pictures/index.json'),
      ],
    );

    expect(file.path, endsWith('.${BackupService.fileExtension}'));
    final bundle = await BackupService.parseFile(
      file.path,
      temporaryDirectory: temporary,
    );
    expect(bundle, isNotNull);
    expect(bundle!.formatVersion, 3);
    expect(bundle.historyCount, history.length);
    final restoredHistory = await bundle.streamHistory().toList();
    expect(restoredHistory, hasLength(history.length));
    expect(restoredHistory.last['id'], 'item-1202');
    final restoredCover = bundle.playlistCovers['playlist-1'];
    expect(restoredCover, isA<Map<Object?, Object?>>());
    final restoredCoverPath =
        (restoredCover! as Map<Object?, Object?>)['path'] as String;
    expect(await File(restoredCoverPath).readAsBytes(), [
      0xff,
      0xd8,
      0xff,
      0xd9,
    ]);
    final artistPictures = Directory(bundle.artistPicturesPath!);
    expect(
      await File(p.join(artistPictures.path, 'portrait.jpg')).readAsBytes(),
      [0xff, 0xd8, 0x01],
    );
    expect(
      await File(p.join(artistPictures.path, 'index.json')).readAsString(),
      '{"nova":{}}',
    );

    await bundle.cleanup();
    expect(await File(restoredCoverPath).exists(), isFalse);
  });

  test('selective backups round trip every category combination', () async {
    final root = await Directory.systemTemp.createTemp('selective-backup-');
    addTearDown(() => root.delete(recursive: true));
    for (var mask = 1; mask < 16; mask++) {
      final settings = mask & 1 != 0;
      final history = mask & 2 != 0;
      final collections = mask & 4 != 0;
      final extensions = mask & 8 != 0;
      final fixture = installBackup(
        history
            ? [
                {'id': 'download-1'},
              ]
            : const [],
      );
      final file = await BackupService.writeBackupArchive(
        settings: settings ? {'theme': 'dark'} : null,
        includeHistory: history,
        loadHistoryPage: (_, _) async => const [],
        collections: collections
            ? {
                'loved': ['track-1'],
              }
            : {},
        playlistCoverFiles: {},
        extensions: extensions
            ? {
                'items': [
                  {'id': 'example-extension'},
                ],
              }
            : {},
        outputDirectory: root,
        temporaryDirectory: root,
      );
      final archive = ZipDecoder().decodeBytes(await file.readAsBytes());
      final metadata =
          jsonDecode(utf8.decode(archive.find('metadata.json')!.content))
              as Map<String, dynamic>;
      final data = metadata['data'] as Map<String, dynamic>;
      expect(data.containsKey('settings'), settings);
      expect(data.containsKey('collections'), collections);
      expect(data.containsKey('extensions'), extensions);
      expect(archive.find('history.ndjson') != null, history);
      expect(fixture.historyExports, history ? 1 : 0);
      final bundle = (await BackupService.parseFile(
        file.path,
        temporaryDirectory: root,
      ))!;
      expect(bundle.hasSettings, settings);
      expect(bundle.profile, isNull);
      expect(bundle.hasHistory, history);
      expect(bundle.hasCollections, collections);
      expect(bundle.hasExtensions, extensions);
      expect(
        await bundle.streamHistory().toList(),
        history
            ? [
                {'id': 'download-1'},
              ]
            : isEmpty,
      );
      await bundle.cleanup();
    }
  });

  test('profile archive rejects foreign paths and missing photos', () async {
    installBackup(const []);
    final root = await Directory.systemTemp.createTemp('profile-backup-');
    addTearDown(() => root.delete(recursive: true));
    for (final photo in ['../avatar.png', 'profile/avatar.png']) {
      final metadata = utf8.encode(
        jsonEncode({
          'magic': BackupService.magic,
          'format_version': BackupService.formatVersion,
          'data': {
            'profile': {'name': 'Listener', 'photo': photo},
          },
        }),
      );
      final archive = Archive()
        ..addFile(ArchiveFile('metadata.json', metadata.length, metadata));
      final file = File(p.join(root.path, 'invalid.sflb'));
      await file.writeAsBytes(ZipEncoder().encode(archive));
      expect(
        await BackupService.parseFile(file.path, temporaryDirectory: root),
        isNull,
      );
      expect(
        await root.list().where((entry) => entry is Directory).isEmpty,
        isTrue,
      );
    }
  });

  test('old JSON backup formats are rejected', () {
    expect(
      BackupService.parse(
        jsonEncode({
          'magic': 'spotiflac-backup',
          'format_version': 1,
          'data': <String, dynamic>{},
        }),
      ),
      isNull,
    );
    expect(
      BackupService.parse(
        jsonEncode({
          'magic': BackupService.magic,
          'format_version': 2,
          'data': <String, dynamic>{},
        }),
      ),
      isNull,
    );
  });

  test('listening learning travels in its own entry when chosen', () async {
    installBackup(const []);
    final root = await Directory.systemTemp.createTemp('sistrum-learning-');
    addTearDown(() => root.delete(recursive: true));
    const learning = '{"version":1}\n{"model":"m"}\n';
    for (final included in [true, false]) {
      final file = await BackupService.writeBackupArchive(
        settings: const {'theme': 'dark'},
        includeHistory: false,
        loadHistoryPage: (_, _) async => const [],
        collections: const {},
        playlistCoverFiles: const {},
        extensions: const {},
        writeLearning: included
            ? (path) => File(path).writeAsString(learning)
            : null,
        outputDirectory: root,
        temporaryDirectory: root,
      );
      final archive = ZipDecoder().decodeBytes(await file.readAsBytes());
      expect(archive.find(BackupService.learningEntry) != null, included);
      final bundle = (await BackupService.parseFile(
        file.path,
        temporaryDirectory: root,
      ))!;
      expect(bundle.hasLearning, included);
      if (included) {
        expect(await File(bundle.learningPath!).readAsString(), learning);
      }
      await bundle.cleanup();
      await file.delete();
    }
  });
}
