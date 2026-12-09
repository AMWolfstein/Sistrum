import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:sistrum/services/preference_blob_store.dart';

int? _blobLength(Map<String, Object?> values) =>
    (values['blob'] as String?)?.length;

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late Directory root;
  late SharedPreferences prefs;
  late PreferenceBlobStore store;
  File file() => File('${root.path}/preference_blobs/test.json');

  setUp(() async {
    root = await Directory.systemTemp.createTemp('preference-blob-');
    SharedPreferences.setMockInitialValues({'user_setting': true});
    prefs = await SharedPreferences.getInstance();
    store = PreferenceBlobStore('test', const {
      'blob': String,
      'timestamp': int,
    }, directory: () async => root);
  });
  tearDown(() => root.delete(recursive: true));

  test(
    'writes exact values and reads them back with their file size',
    () async {
      const values = {'blob': 'Musik 🎵 日本語', 'timestamp': 123};
      await store.write(prefs, values);
      final snapshot = await store.read(prefs);
      expect(snapshot.values, values);
      expect(snapshot.sizeBytes, await file().length());
      expect((await store.read(prefs)).values, values);
      expect(jsonDecode(await file().readAsString()), values);
      expect(prefs.getBool('user_setting'), isTrue);
    },
  );

  test('malformed JSON and wrong value types read as empty', () async {
    for (final contents in [
      '{broken',
      '[]',
      '{"blob":42}',
      '{"unknown":"x"}',
    ]) {
      await file().parent.create(recursive: true);
      await file().writeAsString(contents);
      expect((await store.read(prefs)).values, isEmpty);
    }
  });

  test(
    'failed replacement keeps the old file and leaves later writes usable',
    () async {
      await store.write(prefs, {'blob': 'old'});
      final failing = PreferenceBlobStore(
        'test',
        store.keys,
        directory: store.directory,
        persist: (_, _) async => throw const FileSystemException('Disk full'),
      );
      await expectLater(
        failing.write(prefs, {'blob': 'lost'}),
        throwsA(isA<FileSystemException>()),
      );
      expect(jsonDecode(await file().readAsString()), {'blob': 'old'});
      await store.write(prefs, {'blob': 'new'});
      expect((await store.read(prefs)).values, {'blob': 'new'});
    },
  );

  test('real rename failure cleans staging', () async {
    await Directory(file().path).create(recursive: true);
    await expectLater(
      store.write(prefs, {'blob': 'new'}),
      throwsA(isA<FileSystemException>()),
    );
    expect(
      await file().parent.list().where((entry) => entry is File).toList(),
      isEmpty,
    );
  });

  test('overlapping write and clear remain ordered across instances', () async {
    final gate = Completer<void>();
    final started = Completer<void>();
    final held = PreferenceBlobStore(
      'test',
      store.keys,
      directory: store.directory,
      persist: (file, data) async {
        started.complete();
        await gate.future;
        await store.persist(file, data);
      },
    );
    final writing = held.write(prefs, {'blob': 'updated'});
    await started.future;
    final clearing = store.clear(prefs);
    gate.complete();
    await writing;
    await clearing;
    expect(await file().exists(), isFalse);
    expect((await store.read(prefs)).values, isEmpty);
    expect(prefs.getBool('user_setting'), isTrue);
  });

  group('large blobs encoded in a worker', () {
    final large = {
      'blob': List.generate(9000, (i) => 'Musik 🎵 日本語 "$i"\n').join(),
      'timestamp': 42,
    };

    test('write stores the same bytes as a direct string write', () async {
      await store.write(prefs, large);
      final expected = File('${root.path}/expected.json');
      await expected.writeAsString(jsonEncode(large), flush: true);
      expect(await file().readAsBytes(), await expected.readAsBytes());
      final snapshot = await store.read(prefs);
      expect(snapshot.values, large);
      expect(snapshot.sizeBytes, await file().length());
    });

    test('writeEncoded keeps call order with plain writes', () async {
      final slow = Completer<Uint8List>();
      final first = store.writeEncoded(prefs, slow.future);
      final second = store.write(prefs, {'blob': 'last'});
      slow.complete(PreferenceBlobStore.encode(large));
      await first;
      await second;
      expect((await store.read(prefs)).values, {'blob': 'last'});
    });

    test('readAs converts stored values', () async {
      await store.write(prefs, large);
      expect(
        await store.readAs(prefs, _blobLength),
        (large['blob']! as String).length,
      );
    });

    test('sizeBytes matches read for every file state', () async {
      Future<void> same() async {
        final size = await store.sizeBytes(prefs);
        expect(size, (await store.read(prefs)).sizeBytes);
      }

      await same();
      await store.write(prefs, large);
      await same();
      expect(await store.sizeBytes(prefs), await file().length());
      await file().writeAsString('${jsonEncode(large)}x');
      expect(await store.sizeBytes(prefs), 0);
      await same();
      await store.write(prefs, large);
      await same();
      await store.clear(prefs);
      await same();
    });
  });

  test(
    'metadata updates do not replace a newer body with an old snapshot',
    () async {
      await store.write(prefs, {'blob': 'old', 'timestamp': 1});
      await store.write(prefs, {'blob': 'new', 'timestamp': 2});
      await store.update(prefs, (current) => {...current, 'timestamp': 3});
      expect((await store.read(prefs)).values, {'blob': 'new', 'timestamp': 3});
    },
  );
}
