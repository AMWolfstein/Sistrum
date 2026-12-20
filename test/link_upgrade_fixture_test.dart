import 'dart:async';
import 'dart:io';

import 'package:audio_session/audio_session.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/models/settings.dart';
import 'package:mornye/models/download_history.dart';
import 'package:mornye/models/download_result.dart';
import 'package:mornye/services/app_state_database.dart';
import 'package:mornye/services/autoplay_personalization.dart';
import 'package:mornye/services/autoplay_ranker.dart';
import 'package:mornye/services/autoplay_taste.dart';
import 'package:mornye/services/download_container_finalizer.dart';
import 'package:mornye/services/history_database.dart';
import 'package:mornye/services/history_row_mapper.dart';
import 'package:mornye/services/library_collections_database.dart';
import 'package:mornye/services/library_database.dart';
import 'package:mornye/services/library_schema.dart';
import 'package:mornye/services/listening_statistics.dart';
import 'package:mornye/services/music_player_service.dart';
import 'package:mornye/services/playback_deck.dart';
import 'package:mornye/services/source_deletion_events.dart';
import 'package:mornye/services/source_metadata_events.dart';
import 'package:mornye/services/suggestion_outcomes.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:sqflite_common_ffi/sqflite_ffi.dart';

const _fixtureDirectory = 'test/fixtures/link_baseline';

/// Copies one baseline fixture to a temporary file so the test opens it with
/// the app's real open/upgrade path and never mutates the checked-in file.
Future<String> _fixture(String name, Directory directory) async {
  final copy = await File(
    '$_fixtureDirectory/$name',
  ).copy('${directory.path}/$name');
  return copy.path;
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  setUpAll(() {
    sqfliteFfiInit();
    databaseFactory = databaseFactoryFfi;
  });

  late Directory directory;

  setUp(() async {
    directory = await Directory.systemTemp.createTemp('link-upgrade-');
    SharedPreferences.setMockInitialValues({});
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
          const MethodChannel('plugins.flutter.io/path_provider'),
          (call) async =>
              call.method == 'getApplicationDocumentsDirectory' ||
                  call.method == 'getApplicationSupportDirectory' ||
                  call.method == 'getTemporaryDirectory'
              ? directory.path
              : null,
        );
  });

  tearDown(() async {
    HistoryDatabase.debugReplaceDatabaseForTest(null);
    await directory.delete(recursive: true);
  });

  test('baseline collections keep Link data and stop its triggers', () async {
    final path = await _fixture('collections.db', directory);
    final db = await LibraryCollectionsDatabase.openWithFactory(
      databaseFactoryFfi,
      path,
    );
    addTearDown(db.close);

    final triggers = await db.rawQuery(
      "SELECT name FROM sqlite_master WHERE type = 'trigger'",
    );
    expect(
      triggers.where((row) => row['name'].toString().startsWith('link_sync_')),
      isEmpty,
    );
    // The baseline rows and Link change log survive the upgrade.
    expect(await db.query('playlists'), hasLength(1));
    expect(await db.query('playlist_tracks'), hasLength(1));
    expect(await db.query('loved_tracks'), hasLength(1));
    expect(await db.query('link_sync_state'), hasLength(1));
    expect(await db.query('link_sync_changes'), isNotEmpty);

    final collections = LibraryCollectionsDatabase.withDatabase(db);
    await collections.upsertPlaylist(
      id: 'new-mix',
      name: 'New Mix',
      createdAt: '2026-12-04T00:00:00Z',
      updatedAt: '2026-12-04T00:00:00Z',
    );
    expect(await db.query('playlists'), hasLength(2));
  });

  test('baseline listening keeps Link data and accepts new plays', () async {
    final path = await _fixture('listening.db', directory);
    final db = await ListeningStatisticsStore.openWithFactory(
      databaseFactoryFfi,
      path,
    );
    addTearDown(db.close);

    expect(
      await db.rawQuery(
        "SELECT name FROM sqlite_master WHERE type = 'trigger'",
      ),
      isEmpty,
    );
    expect(await db.query('listening'), hasLength(1));
    expect(await db.query('listening_sync'), hasLength(1));

    await writeListeningDeltas(db, [
      ListeningDelta(
        '2026-12-04',
        const ListeningTrack(
          key: 'track-1',
          title: 'Song',
          artist: 'Artist',
          album: 'Album',
        ),
        5000,
        0,
      ),
    ]);
    expect(await db.query('listening'), hasLength(2));
    expect(
      (await db.query(
        'listening',
        where: 'day = ?',
        whereArgs: ['2026-12-01'],
      )).single['milliseconds'],
      30000,
    );
    expect((await db.query('listening_sync')).single['milliseconds'], 30000);
  });

  test('baseline history opens through the app and takes writes', () async {
    final path = await _fixture('history.db', directory);
    await databaseFactory.setDatabasesPath(directory.path);
    // Opening through HistoryDatabase runs the real version check/open path
    // over the baseline file instead of injecting an open connection.
    await HistoryDatabase.instance.upsert({
      'id': 'new-download',
      'trackName': 'Downloaded',
      'artistName': 'Artist',
      'albumName': 'Album',
      'filePath': '${directory.path}/downloaded.flac',
      'service': 'local',
      'downloadedAt': '2026-12-04T00:00:00Z',
    });
    final db = await databaseFactory.openDatabase(path);
    addTearDown(db.close);
    final rows = await db.query('history', orderBy: 'id');
    expect(
      rows.map((row) => row['id']),
      containsAll(['history-1', 'new-download']),
    );
    expect(
      HistoryRowMapper.dbRowToJson(rows.first, '/music/song.flac')['trackName'],
      'Song',
    );
  });

  test('a baseline history song plays from its file', () async {
    await _fixture('history.db', directory);
    await databaseFactory.setDatabasesPath(directory.path);
    final baseline = await HistoryDatabase.instance.getById('history-1');
    expect(baseline?['trackName'], 'Song');
    final song = File('${directory.path}/song.flac')
      ..writeAsBytesSync(List<int>.filled(64, 0));
    await HistoryDatabase.instance.upsert({
      ...baseline!,
      'filePath': song.path,
    });
    final row = await HistoryDatabase.instance.getById('history-1');
    final item = DownloadHistoryItem.fromJson(row!);
    final media = playableFromHistory(item);
    expect(media.source, song.path);

    final deck = _Deck();
    final runtime = _runtime(deck);
    addTearDown(runtime.dispose);
    final handler = await runtime.initialize();
    await handler.setQueueAndPlay([media]);
    expect(deck.sources, [song.path]);
  });

  test(
    'a baseline library hides old network rows and plays a local song',
    () async {
      final path = await _fixture('library.db', directory);
      final db = await databaseFactory.openDatabase(
        path,
        options: OpenDatabaseOptions(
          version: LibraryDatabase.schemaVersion,
          onCreate: (db, version) => LibrarySchema.create(db, version),
          onUpgrade: LibrarySchema.upgrade,
          onOpen: LibrarySchema.onOpen,
        ),
      );
      addTearDown(db.close);
      final library = LibraryDatabase.withDatabase(db);

      // The legacy row remains in the database but is no longer part of the
      // visible Library or its source list.
      expect(
        await db.query('library', where: 'id = ?', whereArgs: ['remote-row']),
        hasLength(1),
      );
      expect(await library.getByIds(['remote-row']), isEmpty);
      expect(await library.getByIds(['local-row']), hasLength(1));
      expect(await library.getCount(), 1);
      expect((await library.getSources()).map((source) => source.path), [
        '/storage/emulated/0/Music',
      ]);

      final song = File('${directory.path}/local.flac')
        ..writeAsBytesSync(List<int>.filled(64, 0));
      await db.update(
        'library',
        {'file_path': song.path},
        where: 'id = ?',
        whereArgs: ['local-row'],
      );
      final row = (await library.getByIds(['local-row'])).single;
      final media = playableFromLocal(LocalLibraryItem.fromJson(row));
      expect(media.source, song.path);

      final deck = _Deck();
      final runtime = _runtime(deck);
      addTearDown(runtime.dispose);
      final handler = await runtime.initialize();
      await handler.setQueueAndPlay([media]);
      expect(deck.sources, [song.path]);
    },
  );

  test('a download completes into the baseline history', () async {
    await _fixture('history.db', directory);
    await databaseFactory.setDatabasesPath(directory.path);
    final source = File('${directory.path}/download.m4a')
      ..writeAsBytesSync(List<int>.filled(32, 3));
    final finalizer = DownloadContainerFinalizer(
      probeCodec: (_) async => null,
      isNativeFlac: (_) async => false,
      ensureFlacExtension: (value) async => value,
      convertToFlac: (value) async {
        final output = value.replaceFirst(RegExp(r'\.m4a$'), '.flac');
        await File(value).copy(output);
        return output;
      },
      replaceSafFile:
          ({
            required uri,
            required treeUri,
            required relativeDir,
            required op,
            avoidOverwrite = false,
            onPublishedFileName,
          }) async => null,
      debug: (_) {},
    );
    final completed = await finalizer.finalize(
      result: DownloadResult.fromMap({}),
      filePath: source.path,
      requestedExtension: '.flac',
      forceConversion: true,
      useSaf: false,
    );
    expect(completed, endsWith('.flac'));
    expect(File(completed!).existsSync(), isTrue);

    await HistoryDatabase.instance.upsert({
      'id': 'downloaded',
      'trackName': 'Downloaded',
      'artistName': 'Artist',
      'albumName': 'Album',
      'filePath': completed,
      'service': 'local',
      'downloadedAt': '2026-12-04T00:00:00Z',
    });
    final row = await HistoryDatabase.instance.getById('downloaded');
    expect(row?['filePath'], completed);
    // The baseline row is still there beside the completed download.
    expect(await HistoryDatabase.instance.getById('history-1'), isNotNull);
  });
}

MusicPlayerRuntime _runtime(_Deck deck) => MusicPlayerRuntime(
  settings: const AppSettings(pauseOnMute: false),
  dependencies: PlaybackDependencies(
    createPersonalization: AutoplayPersonalization.new,
    createTaste: AutoplayTaste.new,
    createRanker: AutoplayRanker.new,
    createSuggestionOutcomes: SuggestionOutcomes.new,
    createDeck: (_) => deck,
    createCastDeck: (_, _) => _Deck(),
    audioSession: () async => _Session(),
    initializeHandler: (builder) async => builder(),
    synchronizePlaybackState: () async {},
    readMetadata: (_, {displayName}) async => const {},
    recoverMissingFile: (_) async => null,
    recoverMovedDownload: (_, _, _) async => null,
    openPlaybackLease: (_) async => null,
    offlineCopy: (_) async => null,
    callActive: () async => false,
    sessionDatabase: _SessionStore(),
    recorder: ListeningRecorder(
      write: (_) async {},
      elapsed: () => Duration.zero,
      now: () => DateTime(2026),
    ),
    volumeChanges: const Stream.empty(),
    sourceDeletionEvents: SourceDeletionEvents(),
    sourceMetadataEvents: SourceMetadataEvents(),
    isAndroid: false,
    isIOS: false,
  ),
);

class _Deck implements PlaybackDeck {
  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
  @override
  PlaybackDeckState state = PlaybackDeckState.stopped;
  final sources = <String>[];
  Duration position = Duration.zero;

  @override
  bool isDirect = false;
  @override
  PlaybackTempoSupport get tempoSupport => PlaybackTempoSupport.full;
  @override
  bool get needsSourceReload => false;
  @override
  Stream<PlaybackDeckState> get onPlayerStateChanged => const Stream.empty();
  @override
  Stream<Duration> get onPositionChanged => const Stream.empty();
  @override
  Stream<Duration> get onDurationChanged => const Stream.empty();
  @override
  Stream<void> get onPlayerComplete => const Stream.empty();
  @override
  void startPositionUpdates(Duration interval, {bool Function()? wanted}) {}
  @override
  Future<void> configureOutput() async {}
  @override
  Future<void> setVolume(double volume) async {}
  @override
  Future<void> cancelPreparation() async {}
  @override
  Future<void> stop() async => state = PlaybackDeckState.stopped;
  @override
  Future<void> pause() async => state = PlaybackDeckState.paused;
  @override
  Future<void> resume() async => state = PlaybackDeckState.playing;
  @override
  Future<void> seek(Duration value) async => position = value;
  @override
  Future<Duration?> getDuration() async => const Duration(seconds: 60);
  @override
  Future<Duration?> getCurrentPosition() async => position;
  @override
  Future<void> dispose() async {}
  @override
  Future<void> setFileSource(
    String path, {
    bool preferBitPerfect = false,
    bool directUsb = false,
    bool allowDop = false,
    bool requiresDsd = false,
    bool allowFixedVolume = false,
    bool dapExclusive = false,
    int usbMaxSampleRate = 0,
    bool usbDitherHighPass = false,
  }) async => sources.add(path);
  @override
  Future<void> setNetworkSource(String url, {bool arriving = false}) async =>
      sources.add(url);
}

class _Session implements AudioSession {
  @override
  Future<void> configure(AudioSessionConfiguration configuration) async {}
  @override
  Future<bool> setActive(
    bool active, {
    AVAudioSessionSetActiveOptions? avAudioSessionSetActiveOptions,
    AndroidAudioFocusGainType? androidAudioFocusGainType,
    AndroidAudioAttributes? androidAudioAttributes,
    bool? androidWillPauseWhenDucked,
    AudioSessionConfiguration fallbackConfiguration =
        const AudioSessionConfiguration.music(),
  }) async => true;
  @override
  Stream<AudioInterruptionEvent> get interruptionEventStream =>
      const Stream.empty();
  @override
  Stream<void> get becomingNoisyEventStream => const Stream.empty();
  @override
  Stream<AudioDevicesChangedEvent> get devicesChangedEventStream =>
      const Stream.empty();
  @override
  Future<Set<AudioDevice>> getDevices({
    bool includeInputs = true,
    bool includeOutputs = true,
  }) async => const {};
  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

class _SessionStore implements AppStateDatabase {
  @override
  Future<Map<String, dynamic>?> getPlaybackSession() async => null;
  @override
  Future<void> savePlaybackSession({
    required Uint8List mediaJson,
    required int index,
    required int positionMs,
    required bool shuffle,
    required String repeatMode,
  }) async {}
  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}
