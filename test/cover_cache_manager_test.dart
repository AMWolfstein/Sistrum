import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:ui' show AppExitResponse, AppLifecycleState;

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter_cache_manager/flutter_cache_manager.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/services/cover_cache_manager.dart';

/// Counts index rewrites: every save writes `<index>.tmp` and renames it.
final class _IndexWrites extends IOOverrides {
  int count = 0;

  @override
  File createFile(String path) {
    if (path.endsWith('.json.tmp')) count++;
    return super.createFile(path);
  }
}

CacheObject _cover(int i) => CacheObject(
  'https://covers.example.invalid/album-$i/cover-1400.jpg',
  relativePath: 'cover-$i.jpg',
  validTill: DateTime(2030),
  eTag: '"etag-$i"',
  length: 1,
  touched: DateTime(2026, 10, 1).add(Duration(seconds: i)),
);

Future<void> _until(bool Function() condition, String what) async {
  final deadline = DateTime.now().add(const Duration(seconds: 10));
  while (!condition()) {
    if (DateTime.now().isAfter(deadline)) {
      throw TimeoutException('Timed out waiting for $what');
    }
    await Future<void>.delayed(const Duration(milliseconds: 5));
  }
}

Future<Map<String, dynamic>> _fakeTrimBudget(
  Map<String, dynamic> request,
) async {
  final directory = Directory(request['directory'] as String);
  final maximum = request['max_bytes'] as int;
  final target = request['target_bytes'] as int;
  final cutoff = DateTime.now().subtract(
    Duration(microseconds: request['minimum_age_us'] as int),
  );
  final files = <(File, FileStat)>[];
  var total = 0;
  await for (final entry in directory.list(
    recursive: true,
    followLinks: false,
  )) {
    if (entry is! File || entry.path.endsWith('.json')) continue;
    final stat = await entry.stat();
    files.add((entry, stat));
    total += stat.size;
  }
  if (total <= maximum) return {'deleted': 0};
  files.sort((a, b) => a.$2.modified.compareTo(b.$2.modified));
  var deleted = 0;
  for (final (file, stat) in files) {
    if (total <= target) break;
    if (stat.modified.isAfter(cutoff)) continue;
    await file.delete();
    total -= stat.size;
    deleted++;
  }
  return {'deleted': deleted};
}

void main() {
  final binding = TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('plugins.flutter.io/path_provider');
  const size = 300;
  late Directory support;
  late File index;

  List<Map<String, dynamic>> rows() =>
      (jsonDecode(index.readAsStringSync()) as List<dynamic>)
          .cast<Map<String, dynamic>>();

  setUpAll(() async {
    support = await Directory.systemTemp.createTemp('cover-manager-');
    binding.defaultBinaryMessenger.setMockMethodCallHandler(
      channel,
      (_) async => support.path,
    );
    // An index and covers left by an earlier build.
    index = File('${support.path}/null.json');
    await index.writeAsString(
      jsonEncode([
        for (var i = 1; i <= size; i++)
          _cover(i).copyWith(id: i).toMap(setTouchedToNow: false),
      ]),
    );
    final covers = await Directory('${support.path}/cover_cache').create();
    for (var i = 1; i <= size; i++) {
      await File('${covers.path}/cover-$i.jpg').writeAsBytes([i % 256]);
    }
  });

  tearDownAll(() async {
    await CoverCacheManager.instance.dispose();
    binding.defaultBinaryMessenger.setMockMethodCallHandler(channel, null);
    await support.delete(recursive: true);
  });

  test('the cover cache works before initialize and stays one', () async {
    final logs = <String>[];
    final print = debugPrint;
    debugPrint = (message, {wrapWidth}) => logs.add(message ?? '');
    addTearDown(() => debugPrint = print);

    final early = CoverCacheManager.instance;
    expect(early, isNot(isA<DefaultCacheManager>()));
    final cached = await early.getFileFromCache(_cover(1).key);
    expect(cached, isNotNull);
    expect(await cached!.file.readAsBytes(), [1]);

    final first = CoverCacheManager.initialize();
    final second = CoverCacheManager.initialize();
    await first;
    expect(CoverCacheManager.instance, same(early));
    await second;
    expect(CoverCacheManager.instance, same(early));
    expect(CoverCacheManager.isInitialized, isTrue);
    expect(logs.where((line) => line.contains('Not initialized')), isEmpty);
    expect(
      logs.where((line) => line.contains('Initialized successfully')),
      hasLength(1),
    );
  });

  test('a scroll over cached covers saves the index once, on pause', () async {
    await CoverCacheManager.flush();
    final before = rows();
    final writes = _IndexWrites();
    await IOOverrides.runWithIOOverrides(() async {
      for (var i = 2; i <= 201; i++) {
        final cached = await CoverCacheManager.instance.getFileFromCache(
          _cover(i).key,
        );
        expect(cached, isNotNull);
      }
      await Future<void>.delayed(const Duration(milliseconds: 1500));
      expect(writes.count, 0);

      for (final state in [
        AppLifecycleState.inactive,
        AppLifecycleState.hidden,
        AppLifecycleState.paused,
      ]) {
        binding.handleAppLifecycleStateChanged(state);
      }
      await _until(() => writes.count == 1, 'the pause save');
      await CoverCacheManager.flush();
      expect(writes.count, 1);
    }, writes);
    for (final state in [
      AppLifecycleState.hidden,
      AppLifecycleState.inactive,
      AppLifecycleState.resumed,
    ]) {
      binding.handleAppLifecycleStateChanged(state);
    }

    final after = rows();
    expect(after, hasLength(size));
    for (var i = 0; i < size; i++) {
      final scrolled = i >= 1 && i <= 200;
      expect(
        after[i]['touched'],
        scrolled
            ? greaterThan(before[i]['touched'] as int)
            : before[i]['touched'],
      );
      expect(
        Map<String, dynamic>.of(after[i])..remove('touched'),
        Map<String, dynamic>.of(before[i])..remove('touched'),
      );
    }
  });

  test('a memory hit whose file is gone is not handed out', () async {
    const url = 'https://covers.example.invalid/removed.jpg';
    final cache = CoverCacheManager.instance;
    final file = await cache.putFile(url, Uint8List.fromList([7]));
    expect(await cache.getFileFromMemory(url), isNotNull);
    await file.delete();
    expect(await cache.getFileFromMemory(url), isNull);
    expect(await cache.getFileFromCache(url), isNull);
  });

  test('the byte budget sweep forgets the covers it deleted', () async {
    const backend = MethodChannel('com.amwolfstein.sistrum/backend');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(backend, (call) async {
      expect(call.method, 'runNativeDataJob');
      final args = call.arguments as Map;
      final request =
          jsonDecode(args['request_json'] as String) as Map<String, dynamic>;
      return _fakeTrimBudget(request);
    });
    addTearDown(() => messenger.setMockMethodCallHandler(backend, null));
    final cache = CoverCacheManager.instance;
    final repository = cache.config.repo;
    final swept = [
      for (var i = 0; i < 3; i++) 'https://covers.example.invalid/old-$i.jpg',
    ];
    const kept = 'https://covers.example.invalid/new.jpg';
    for (final url in swept) {
      final file = await cache.putFile(url, Uint8List(64));
      await file.setLastModified(
        DateTime.now().subtract(const Duration(hours: 1)),
      );
    }
    await cache.putFile(kept, Uint8List(64));
    for (final url in [...swept, kept]) {
      expect(await cache.getFileFromMemory(url), isNotNull);
    }

    await CoverCacheManager.trimForTesting(maxBytes: 0, targetBytes: 0);

    for (final url in swept) {
      expect(await cache.getFileFromMemory(url), isNull);
      expect(cache.store.memoryCacheContainsKey(url), isFalse);
      expect(await repository.get(url), isNull);
      expect(await cache.getFileFromCache(url), isNull);
    }
    final survivor = await cache.getFileFromMemory(kept);
    expect(await survivor!.file.exists(), isTrue);
    expect(await repository.get(kept), isNotNull);
    expect(await repository.get(_cover(size).key), isNotNull);
  });

  test('an exit request saves pending index changes first', () async {
    await CoverCacheManager.flush();
    const url = 'https://covers.example.invalid/before-exit.jpg';
    final writes = _IndexWrites();
    await IOOverrides.runWithIOOverrides(() async {
      await CoverCacheManager.instance.putFile(url, Uint8List.fromList([9]));
      expect(writes.count, 0);
      expect(await binding.handleRequestAppExit(), AppExitResponse.exit);
      expect(writes.count, 1);
    }, writes);
    expect(rows().map((row) => row['key']), contains(url));
  });
}
