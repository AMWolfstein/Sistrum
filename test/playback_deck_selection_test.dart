import 'package:ffmpeg_kit_flutter_new_audio/ffaudio.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/models/settings.dart';
import 'package:mornye/services/ffaudio_playback_deck.dart';
import 'package:mornye/services/music_player_runtime.dart';

import 'support/ffaudio_engine_fake.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  tearDown(() {
    debugDefaultTargetPlatformOverride = null;
  });

  test('the runtime creates the Android decks', () async {
    debugDefaultTargetPlatformOverride = TargetPlatform.android;
    const dependencies = PlaybackDependencies();
    final decks = [
      dependencies.createDeck('main'),
      dependencies.createPreviewDeck('preview'),
    ];
    addTearDown(() async {
      for (final deck in decks) {
        await deck.dispose();
      }
    });
    expect(decks, everyElement(isA<FFaudioPlaybackDeck>()));
  });

  test('with the FFaudio engine every deck is an FFaudio deck', () async {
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

  // There is no routing by source: every one that the removed engines took
  // reaches the one engine.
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

  test('an AC-4 song is refused as unsupported', () async {
    final engine = FFaudioEngineFake()..failures['/track.ac4'] = -11;
    final deck = FFaudioPlaybackDeck(playerId: 'music-player', engine: engine);
    addTearDown(deck.dispose);
    await expectLater(
      deck.setFileSource('/track.ac4'),
      throwsA(
        isA<FFaudioException>().having(
          (error) => error.unsupported,
          'unsupported',
          isTrue,
        ),
      ),
    );
  });

  test('a newer source during a switch wins', () async {
    final engine = FFaudioEngineFake()..opens = false;
    final deck = FFaudioPlaybackDeck(playerId: 'music-player', engine: engine);
    addTearDown(deck.dispose);
    final first = deck.setFileSource('/one.flac');
    engine.opens = true;
    final second = deck.setFileSource('/two.flac');
    await Future.wait([first, second]);
    await deck.resume();
    expect(engine.sources[engine.current], '/two.flac');
  });

  test('saved settings of removed features load without an error', () {
    final saved = {
      ...const AppSettings().toJson(),
      'media3Engine': true,
      'windowsDolbyEngine': false,
      'windowsDolbyLoudness': 'homeTheater',
      'skipSilence': true,
    };
    final loaded = AppSettings.fromJson(saved);
    // The settings that stay keep their saved values.
    expect(loaded.skipSilence, isTrue);
    expect(loaded.toJson().keys, isNot(contains('media3Engine')));
    expect(loaded.toJson().keys, isNot(contains('windowsDolbyEngine')));
    expect(loaded.toJson().keys, isNot(contains('windowsDolbyLoudness')));
  });
}
