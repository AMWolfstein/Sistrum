import 'dart:async';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/services/artist_picture_finder.dart';
import 'package:sistrum/services/artist_picture_store.dart';
import 'package:path/path.dart' as p;

void main() {
  late Directory root;
  late File source;

  ArtistPictureStore store({bool readable = true}) => ArtistPictureStore(
    directory: () async => root,
    resize: (input, output) async {
      if (!readable) return false;
      await File(input).copy(output);
      return true;
    },
  );

  setUp(() async {
    root = await Directory.systemTemp.createTemp('artist_pictures_test_');
    source = File(p.join(root.path, 'picked.png'));
    await source.writeAsBytes([1, 2, 3]);
  });

  tearDown(() => root.delete(recursive: true));

  test('twelve artist rows share one cold index read', () async {
    const url = 'https://img.example.test/five.jpg';
    await store().saveLookup('Artist 5', url);
    final directory = Completer<Directory>();
    var directoryReads = 0;
    final pictures = ArtistPictureStore(
      directory: () {
        directoryReads++;
        return directory.future;
      },
    );
    final rows = Future.wait([
      for (var i = 0; i < 12; i++) pictures.read('Artist $i'),
    ]);
    directory.complete(root);
    final records = await rows;
    expect(records.nonNulls.single.found, url);
    expect(records[5]?.found, url);
    expect(directoryReads, 1);
    expect((await pictures.read('ARTIST 5'))?.found, url);
    expect(directoryReads, 1);
  });

  test('an unreadable index can be replaced by the next update', () async {
    final folder = await Directory(
      p.join(root.path, 'artist_pictures'),
    ).create();
    await File(p.join(folder.path, 'index.json')).writeAsString('{');
    final pictures = store();
    expect(await pictures.read('Artist'), isNull);
    const url = 'https://img.example.test/artist.jpg';
    await pictures.saveLookup('Artist', url);
    expect((await store().read('Artist'))?.found, url);
  });

  test('a failed index write does not block the next change', () async {
    var directoryCalls = 0;
    final pictures = ArtistPictureStore(
      directory: () async {
        directoryCalls++;
        if (directoryCalls == 2) throw const FileSystemException('disk full');
        return root;
      },
      resize: (input, output) async {
        await File(input).copy(output);
        return true;
      },
    );
    const first = 'https://img.example.test/first.jpg';
    const second = 'https://img.example.test/second.jpg';
    await expectLater(
      pictures.saveLookup('First', first),
      throwsA(isA<FileSystemException>()),
    );
    await pictures.saveLookup('Second', second);
    expect((await store().read('Second'))?.found, second);
  });

  test('chosen pictures and the index survive a backup round trip', () async {
    final pictures = store();
    final path = await pictures.setCustom('Nova Lane', source.path);
    final files = await pictures.backupFiles();
    expect(
      files.map((file) => file.name),
      contains('artist_pictures/index.json'),
    );
    final backup = await Directory(p.join(root.path, 'backup')).create();
    for (final file in files) {
      await File(file.path).copy(p.join(backup.path, p.basename(file.path)));
    }
    final restored = store();
    await restored.replaceFromDirectory(backup);
    expect(await restored.customPath('Nova Lane'), isNotNull);
    expect(File(path).existsSync(), isTrue);
  });

  test('a failed restore copy keeps the pictures already chosen', () async {
    final pictures = store();
    final kept = await pictures.setCustom('Kept', source.path);
    final backup = await Directory(p.join(root.path, 'backup')).create();
    await File(p.join(backup.path, 'index.json')).writeAsString('{}');
    await File(p.join(backup.path, 'new.jpg')).writeAsBytes([4, 5, 6]);
    await expectLater(
      pictures.replaceFromDirectory(
        backup,
        copyFile: (_, _) async =>
            throw const FileSystemException('copy failed'),
      ),
      throwsA(isA<FileSystemException>()),
    );
    expect((await pictures.read('Kept'))?.custom, isNotNull);
    expect(File(kept).existsSync(), isTrue);
  });

  test('a restore waits for a pending index write', () async {
    final firstDirectory = Completer<Directory>();
    var directoryCalls = 0;
    final pictures = ArtistPictureStore(
      directory: () {
        directoryCalls++;
        return directoryCalls == 1 ? firstDirectory.future : Future.value(root);
      },
    );
    final pending = pictures.saveLookup(
      'Artist',
      'https://img.example.test/artist.jpg',
    );
    final backup = await Directory(p.join(root.path, 'backup')).create();
    await File(p.join(backup.path, 'index.json')).writeAsString('{}');
    var restored = false;
    final restore = pictures.replaceFromDirectory(backup).then((_) {
      restored = true;
    });
    await Future<void>.delayed(const Duration(milliseconds: 50));
    expect(restored, isFalse);
    firstDirectory.complete(root);
    await pending;
    await restore;
    expect(await pictures.read('Artist'), isNull);
  });

  test(
    'an index write during a restore applies to the restored index',
    () async {
      final backupRoot = await Directory(
        p.join(root.path, 'backup-root'),
      ).create();
      final backup = ArtistPictureStore(
        directory: () async => backupRoot,
        resize: (input, output) async {
          await File(input).copy(output);
          return true;
        },
      );
      await backup.setCustom('Restored', source.path);
      final backupDir = Directory(p.join(backupRoot.path, 'artist_pictures'));
      final pictures = store();
      await pictures.setCustom('Old', source.path);
      const duringUrl = 'https://img.example.test/during.jpg';
      Future<void>? during;
      await pictures.replaceFromDirectory(
        backupDir,
        copyFile: (file, target) async {
          during ??= pictures.saveLookup('During', duringUrl);
          await file.copy(target);
        },
      );
      await during;
      expect((await pictures.read('Restored'))?.custom, isNotNull);
      expect((await pictures.read('During'))?.found, duringUrl);
      expect(await pictures.read('Old'), isNull);
    },
  );

  test('an interrupted restore is cleaned up on the next load', () async {
    final backupRoot = await Directory(
      p.join(root.path, 'backup-root'),
    ).create();
    final backup = ArtistPictureStore(
      directory: () async => backupRoot,
      resize: (input, output) async {
        await File(input).copy(output);
        return true;
      },
    );
    await backup.setCustom('Restored', source.path);
    final old = Directory(p.join(backupRoot.path, 'artist_pictures'));
    await old.rename(p.join(root.path, 'artist_pictures.previous_1'));
    final stray = await Directory(
      p.join(root.path, 'artist_pictures.restore_2'),
    ).create();
    await File(p.join(stray.path, 'unused.jpg')).writeAsBytes([9]);
    final pictures = store();
    expect((await pictures.read('Restored'))?.custom, isNotNull);
    expect(
      Directory(p.join(root.path, 'artist_pictures')).existsSync(),
      isTrue,
    );
    expect(
      Directory(p.join(root.path, 'artist_pictures.previous_1')).existsSync(),
      isFalse,
    );
    expect(
      Directory(p.join(root.path, 'artist_pictures.restore_2')).existsSync(),
      isFalse,
    );
  });

  test('backup files above the restore limits are refused', () async {
    final rootDir = await Directory(
      p.join(root.path, 'artist_pictures'),
    ).create();
    for (var i = 0; i < artistPictureBackupFileLimit; i++) {
      await File(p.join(rootDir.path, '$i.jpg')).writeAsBytes(const [1]);
    }
    await File(p.join(rootDir.path, 'index.json')).writeAsString('{}');
    try {
      await store().backupFiles();
      fail('expected the backup limit to be enforced');
    } on ArtistPictureBackupLimitException catch (error) {
      // The message counts pictures, not the index the limit also counts.
      expect(error.pictures, artistPictureBackupFileLimit);
    }
    for (final file in rootDir.listSync()) {
      await file.delete();
    }
    final big = File(p.join(rootDir.path, 'big.jpg'));
    await big.create();
    final writer = await big.open(mode: FileMode.write);
    await writer.truncate(artistPictureBackupByteLimit + 1);
    await writer.close();
    await expectLater(
      store().backupFiles(),
      throwsA(isA<ArtistPictureBackupLimitException>()),
    );

    await big.delete();
    final large = File(p.join(rootDir.path, 'large.jpg'));
    await large.create();
    final largeWriter = await large.open(mode: FileMode.write);
    await largeWriter.truncate(artistPictureBackupEachByteLimit + 1);
    await largeWriter.close();
    await expectLater(
      store().backupFiles(),
      throwsA(isA<ArtistPictureBackupLimitException>()),
    );
  });

  test('choosing a picture first recovers an interrupted restore', () async {
    final backupRoot = await Directory(
      p.join(root.path, 'backup-root'),
    ).create();
    final backup = ArtistPictureStore(
      directory: () async => backupRoot,
      resize: (input, output) async {
        await File(input).copy(output);
        return true;
      },
    );
    await backup.setCustom('Restored', source.path);
    await Directory(
      p.join(backupRoot.path, 'artist_pictures'),
    ).rename(p.join(root.path, 'artist_pictures.previous_1'));
    final pictures = store();
    final chosen = await pictures.setCustom('New', source.path);
    expect(File(chosen).existsSync(), isTrue);
    expect((await pictures.read('Restored'))?.custom, isNotNull);
    expect((await pictures.read('New'))?.custom, isNotNull);
  });

  test('a failed previous-folder cleanup still refreshes the index', () async {
    final backupRoot = await Directory(
      p.join(root.path, 'backup-root'),
    ).create();
    final backup = ArtistPictureStore(
      directory: () async => backupRoot,
      resize: (input, output) async {
        await File(input).copy(output);
        return true;
      },
    );
    await backup.setCustom('Restored', source.path);
    final backupDir = Directory(p.join(backupRoot.path, 'artist_pictures'));
    final pictures = store();
    await pictures.setCustom('Old', source.path);
    await pictures.read('Old');
    await expectLater(
      pictures.replaceFromDirectory(
        backupDir,
        deletePrevious: (_) async => throw const FileSystemException('busy'),
      ),
      throwsA(isA<FileSystemException>()),
    );
    expect((await pictures.read('Restored'))?.custom, isNotNull);
    expect(await pictures.read('Old'), isNull);
  });

  test('a chosen picture is kept under the name the Artists page groups '
      'by, survives a restart and is replaced by a new file', () async {
    final pictures = store();
    final first = await pictures.setCustom('Nova  Lane', source.path);
    expect(File(first).readAsBytesSync(), [1, 2, 3]);
    expect(await pictures.customPath('nova lane'), first);
    expect(await pictures.customPath('Nova Lanes'), isNull);

    // Another start reads the same index.
    expect(await store().customPath('NOVA LANE'), first);

    await source.writeAsBytes([4, 5]);
    final second = await pictures.setCustom('Nova Lane', source.path);
    expect(second, isNot(first), reason: 'a new name, so no cache serves it');
    expect(File(first).existsSync(), isFalse);
    expect(File(second).readAsBytesSync(), [4, 5]);
    expect(await pictures.customPath('Nova Lane'), second);
  });

  test('removing a chosen picture deletes its file and keeps what was '
      'found by name', () async {
    final pictures = store();
    await pictures.saveLookup('Nova Lane', 'https://img.example.test/n.jpg');
    final path = await pictures.setCustom('Nova Lane', source.path);
    await pictures.removeCustom('Nova Lane');
    expect(File(path).existsSync(), isFalse);
    expect(await pictures.customPath('Nova Lane'), isNull);
    expect(
      (await pictures.read('Nova Lane'))?.found,
      'https://img.example.test/n.jpg',
    );
    // Removing again, or for an artist never seen, changes nothing.
    await pictures.removeCustom('Nova Lane');
    await pictures.removeCustom('Someone Else');
    expect(await pictures.read('Someone Else'), isNull);
  });

  test('an image that cannot be read leaves the artist as it was', () async {
    final pictures = store(readable: false);
    await expectLater(
      pictures.setCustom('Nova Lane', source.path),
      throwsStateError,
    );
    expect(await pictures.customPath('Nova Lane'), isNull);
    expect(await pictures.read('Nova Lane'), isNull);
  });

  test('a name without a result is asked again only after the interval, '
      'and a found picture never', () async {
    final pictures = store();
    final asked = DateTime(2026, 1, 1);
    expect(const ArtistPictureRecord().lookupDue(asked), isTrue);

    await pictures.saveLookup('Nova Lane', null, now: asked);
    final missed = (await pictures.read('Nova Lane'))!;
    expect(missed.found, isNull);
    expect(missed.lookupDue(asked.add(const Duration(days: 29))), isFalse);
    expect(missed.lookupDue(asked.add(artistPictureLookupInterval)), isTrue);

    await pictures.saveLookup(
      'Nova Lane',
      'https://img.example.test/n.jpg',
      now: asked,
    );
    final found = (await store().read('Nova Lane'))!;
    expect(found.found, 'https://img.example.test/n.jpg');
    expect(found.lookupDue(asked.add(const Duration(days: 400))), isFalse);
    // A later miss keeps the picture already found.
    await pictures.saveLookup('Nova Lane', null, now: asked);
    expect(
      (await pictures.read('Nova Lane'))?.found,
      'https://img.example.test/n.jpg',
    );
  });

  group('finding a picture by name', () {
    const one = (id: 'provider-a', filter: 'artist');
    const two = (id: 'provider-b', filter: null);
    const three = (id: 'provider-c', filter: null);

    test('only a result with exactly the same name counts', () async {
      final finder = ArtistPictureFinder(
        sources: const [one],
        search: (source, query) async => [
          {'name': 'Nova Lane Tribute', 'images': 'https://x.test/t.jpg'},
          {
            'name': 'Nova Lane',
            'item_type': 'album',
            'images': 'https://x.test/album.jpg',
          },
          {'name': 'NOVA  lane', 'item_type': 'artist', 'images': ''},
          {'name': 'nova lane', 'cover_url': 'https://x.test/right.jpg'},
        ],
      );
      expect(await finder.find('Nova Lane'), 'https://x.test/right.jpg');
      expect(await finder.find('Nova'), isNull);
      expect(await finder.find('  '), isNull);
    });

    test(
      'the next source is asked when one has no picture, two at most',
      () async {
        final asked = <String>[];
        final finder = ArtistPictureFinder(
          sources: const [one, two, three],
          search: (source, query) async {
            asked.add('${source.id}:${source.filter}:$query');
            return [
              if (source.id == 'provider-b')
                {'name': 'Nova Lane', 'images': 'https://x.test/b.jpg'},
            ];
          },
        );
        expect(await finder.find('Nova Lane'), 'https://x.test/b.jpg');
        expect(asked, [
          'provider-a:artist:Nova Lane',
          'provider-b:null:Nova Lane',
        ]);
        asked.clear();
        expect(await finder.find('Unknown Act'), isNull);
        expect(asked, hasLength(2), reason: 'the third source is never asked');
      },
    );

    test(
      'a failure of every asked source is thrown, one failure is not',
      () async {
        Future<List<Map<String, dynamic>>> failing(
          ArtistPictureSource source,
          String query,
        ) async {
          if (source.id != 'provider-b') throw const SocketException('down');
          return const [];
        }

        await expectLater(
          ArtistPictureFinder(
            sources: const [one, three],
            search: failing,
          ).find('Nova Lane'),
          throwsA(isA<SocketException>()),
        );
        expect(
          await ArtistPictureFinder(
            sources: const [one, two],
            search: failing,
          ).find('Nova Lane'),
          isNull,
        );
      },
    );
  });
}
