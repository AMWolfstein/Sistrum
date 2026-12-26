import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/models/settings.dart';
import 'package:mornye/services/ffaudio_playback_deck.dart';
import 'package:mornye/services/media3_playback_deck.dart';
import 'package:mornye/services/music_playback_deck.dart';
import 'package:mornye/services/music_player_runtime.dart';
import 'package:mornye/services/playback_deck.dart';

import 'support/ffaudio_engine_fake.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  setUp(() {
    for (final name in [
      'xyz.luan/audioplayers',
      'xyz.luan/audioplayers.global',
      'xyz.luan/audioplayers.global/events',
    ]) {
      messenger.setMockMethodCallHandler(MethodChannel(name), (call) async {
        final arguments = call.arguments;
        if (call.method == 'create' && arguments is Map) {
          messenger.setMockMethodCallHandler(
            MethodChannel(
              'xyz.luan/audioplayers/events/${arguments['playerId']}',
            ),
            (_) async => null,
          );
        }
        return null;
      });
    }
  });

  tearDown(() {
    debugDefaultTargetPlatformOverride = null;
  });

  // First: the other tests change the value.
  test('FFaudio is the engine unless the build turns it off', () {
    expect(
      playbackFFaudioEngine.value,
      const String.fromEnvironment('FFAUDIO_ENGINE') != 'false',
    );
  });

  test('the runtime creates the Android decks', () async {
    final engine = playbackFFaudioEngine.value;
    playbackFFaudioEngine.value = false;
    addTearDown(() => playbackFFaudioEngine.value = engine);
    const dependencies = PlaybackDependencies();
    final created = <PlaybackDeck>[];
    debugDefaultTargetPlatformOverride = TargetPlatform.android;
    try {
      // The main deck plays through media3 with audioplayers as its first
      // engine. Previews stay on audioplayers.
      created
        ..add(dependencies.createDeck('main'))
        ..add(dependencies.createPreviewDeck('preview'));
      expect(
        created.first,
        isA<Media3EngineDeck>().having(
          (deck) => deck.activeDeck,
          'activeDeck',
          isA<AudioplayersPlaybackDeck>(),
        ),
      );
      expect(created.last, isA<AudioplayersPlaybackDeck>());
    } finally {
      for (final deck in created) {
        await deck.dispose();
      }
    }
  });

  test('with the FFaudio engine every deck is an FFaudio deck', () async {
    playbackFFaudioEngine.value = true;
    addTearDown(() => playbackFFaudioEngine.value = false);
    debugDefaultTargetPlatformOverride = TargetPlatform.android;
    const dependencies = PlaybackDependencies();
    final decks = [
      dependencies.createDeck('music-player'),
      dependencies.createPreviewDeck('preview-player'),
      dependencies.createDeck('automix-1'),
    ];
    addTearDown(() async {
      for (final deck in decks) {
        await deck.dispose();
      }
    });
    // Only the song and the preview may take the engine's one player.
    expect(
      [for (final deck in decks) (deck as FFaudioPlaybackDeck).secondary],
      [false, false, true],
    );
  });

  // With the FFaudio engine there is no routing by source: every one that
  // went to media3 or audioplayers reaches the one engine.
  group('with the FFaudio engine each source reaches the engine', () {
    const token = '0123456789abcdef0123456789abcdef';
    final cases = {
      '/storage/emulated/0/Music/song.flac':
          '/storage/emulated/0/Music/song.flac',
      // A SAF document is handed over as a descriptor.
      '/proc/self/fd/42': 'fdsource:42',
      'http://127.0.0.1:8080/$token/live.aac':
          'http://127.0.0.1:8080/$token/live.aac',
      'http://127.0.0.1:8080/$token/0.m3u8':
          'http://127.0.0.1:8080/$token/0.m3u8',
      'http://127.0.0.2:8080/song.flac': 'http://127.0.0.2:8080/song.flac',
      'http://[::1]:8080/song.flac': 'http://[::1]:8080/song.flac',
      'http://localhost:8080/song.flac': 'http://localhost:8080/song.flac',
      'http://192.168.1.20:4533/rest/stream?id=1':
          'http://192.168.1.20:4533/rest/stream?id=1',
      'http://nas.example.com/song.flac': 'http://nas.example.com/song.flac',
      'HTTP://Media.Example.com/A%2fb.flac':
          'http://Media.Example.com/A%2fb.flac',
      'https://192.168.1.20/song.flac': 'http://127.0.0.1:1/relayed',
      'HttpS://example.com/song.flac': 'http://127.0.0.1:1/relayed',
    };
    for (final MapEntry(key: source, value: given) in cases.entries) {
      test(source, () async {
        final engine = FFaudioEngineFake();
        final deck = FFaudioPlaybackDeck(
          playerId: 'music-player',
          engine: engine,
          relay: (_, _) async => Uri.parse('http://127.0.0.1:1/relayed'),
        );
        addTearDown(deck.dispose);
        if (source.startsWith('/')) {
          await deck.setFileSource(source);
        } else {
          await deck.setNetworkSource(source);
        }
        expect(engine.sources.values, [given]);
      });
    }

    test('without a relay an https scheme is still lower case', () async {
      final engine = FFaudioEngineFake();
      final deck = FFaudioPlaybackDeck(
        playerId: 'music-player',
        engine: engine,
      );
      addTearDown(deck.dispose);
      await deck.setNetworkSource('HTTPS://example.com/song.flac');
      expect(engine.sources.values, ['https://example.com/song.flac']);
    });
  });

  test('the FFaudio engine puts no USB, DoP or DAP setting in force', () {
    final saved = const AppSettings().copyWith(
      usbBitPerfect: true,
      usbDirect: true,
      usbDsdOverPcm: true,
      usbAllowFixedVolume: true,
      usbDitherHighPass: true,
      dapExclusive: true,
    );
    List<bool> output(AppSettings settings) => [
      settings.usbBitPerfect,
      settings.usbDirect,
      settings.usbDsdOverPcm,
      settings.usbAllowFixedVolume,
      settings.usbDitherHighPass,
      settings.dapExclusive,
    ];
    final on = List.filled(6, true), off = List.filled(6, false);

    // Off: everything is as saved.
    final engine = playbackFFaudioEngine.value;
    playbackFFaudioEngine.value = false;
    addTearDown(() => playbackFFaudioEngine.value = engine);
    expect(playbackFFaudioEngine.value, isFalse);
    expect(output(MusicPlayerRuntime(settings: saved).settings), on);

    playbackFFaudioEngine.value = true;
    final runtime = MusicPlayerRuntime(settings: saved);
    expect(output(runtime.settings), off);
    runtime.configure(saved);
    expect(output(runtime.settings), off);
    runtime.overrideSettings((settings) => settings);
    expect(output(runtime.settings), off);
    // What was saved is untouched.
    expect(output(saved), on);
  });
}
