import 'dart:async';
import 'dart:math' as math;

import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/models/equalizer_settings.dart';
import 'package:mornye/services/ffaudio_playback_deck.dart';
import 'package:mornye/services/playback_deck.dart';
import 'package:mornye/services/playback_equalizer.dart';

import 'support/ffaudio_engine_fake.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late FFaudioEngineFake engine;

  setUp(() {
    engine = FFaudioEngineFake();
    playbackEqualizer.value = const EqualizerSettings();
    addTearDown(() => playbackEqualizer.value = const EqualizerSettings());
  });

  FFaudioPlaybackDeck newDeck(String playerId) {
    final deck = FFaudioPlaybackDeck(playerId: playerId, engine: engine);
    addTearDown(deck.dispose);
    return deck;
  }

  test(
    'the playing and the queued song receive live EQ and a new source restores '
    'it',
    () async {
      final deck = newDeck('eq');
      await deck.setFileSource('/outgoing.flac');
      expect(
        await deck.queueNextSource(
          '/incoming.flac',
          volume: 1,
          onStarted: () {},
        ),
        isTrue,
      );
      expect(engine.equalizer?.first, 0);
      // The engine has one equalizer for the song heard and the queued one.
      final before = engine.count('setEqualizer');
      playbackEqualizer.value = const EqualizerSettings(enabled: true, bass: 3);
      expect(engine.count('setEqualizer'), before + 1);
      expect(engine.equalizer?.first, 1);
      for (var i = 1; i <= 6; i++) {
        playbackEqualizer.value = EqualizerSettings(
          enabled: true,
          bass: i.toDouble(),
        );
      }
      expect(engine.count('setEqualizer'), before + 7);
      engine.equalizer = null;
      await deck.setFileSource('/next.flac');
      expect(engine.equalizer?.first, 1);
      playbackEqualizer.value = const EqualizerSettings();
      expect(engine.equalizer?.first, 0);
    },
  );

  test('a late native error cannot outlive a disposed deck', () async {
    final deck = newDeck('eq-disposed');
    engine.equalizerError = StateError('Unsupported output');
    engine.starting = Completer<void>();
    playbackEqualizer.value = const EqualizerSettings(enabled: true);
    final preparing = deck.setFileSource('/song.flac');
    await deck.dispose();
    engine.starting!.complete();
    await preparing;
    expect(playbackEqualizerError.value, isNull);
  });

  test('in-app output volume scales the gain of every deck', () async {
    addTearDown(() => playbackOutputVolume.value = 1);
    final deck = newDeck('output-gain');
    await deck.setFileSource('/song.flac');
    await deck.setVolume(0.8);
    expect(engine.level(), 0.8);
    playbackOutputVolume.value = 0.5;
    expect(engine.level(), 0.4);
  });

  test(
    'unsupported effects report an error without breaking playback',
    () async {
      final deck = newDeck('eq-error');
      engine.equalizerError = StateError('Unsupported output');
      playbackEqualizer.value = const EqualizerSettings(enabled: true);
      await deck.setFileSource('/song.flac');
      expect(playbackEqualizerError.value, contains('Unsupported output'));
      await deck.resume();
      expect(engine.calls.last, 'unpause');
      await deck.dispose();
      expect(playbackEqualizerError.value, isNull);
      final count = engine.calls.length;
      playbackEqualizer.value = const EqualizerSettings(bass: 6);
      expect(engine.calls.length, count);
    },
  );

  group('a volume above full', () {
    final gain = math.pow(10, 4.4 / 20).toDouble();

    test('goes to the song and leaves the equalizer flat', () async {
      final deck = newDeck('boost');
      await deck.setFileSource('/song.flac');
      final effects = engine.count('setEqualizer');
      await deck.setVolume(gain);
      expect(engine.level(), closeTo(gain, 1e-9));
      expect(engine.volume, 1);
      expect(engine.count('setEqualizer'), effects);
      expect(engine.equalizer?.first, 0);
      await deck.setVolume(0.5);
      expect(engine.level(), closeTo(0.5, 1e-9));
    });

    test('a fade above full leaves the equalizer alone', () async {
      final deck = newDeck('boost-fade');
      await deck.setFileSource('/song.flac');
      await deck.setVolume(gain);
      final effects = engine.count('setEqualizer');
      for (final level in [0.99, 0.98, 0.97]) {
        await deck.setVolume(gain * level);
      }
      expect(engine.count('setEqualizer'), effects);
      expect(engine.level(), closeTo(gain * 0.97, 1e-9));
    });

    test(
      'adds to the listener\'s equalizer as far as its input goes',
      () async {
        playbackEqualizer.value = const EqualizerSettings(
          enabled: true,
          preamp: 10,
          autoHeadroom: false,
        );
        final deck = newDeck('boost-eq');
        await deck.setFileSource('/song.flac');
        expect(
          deck.maximumAppliedGain,
          closeTo(math.pow(10, 2 / 20).toDouble(), 1e-9),
        );
      },
    );

    test('stays at full volume where the effect is refused', () async {
      final deck = newDeck('boost-refused');
      engine.refusesBoost = true;
      await deck.setFileSource('/song.flac');
      await deck.setVolume(gain);
      expect(engine.level(), 1);
      // A raise the listener's equalizer never asked for reports nothing.
      expect(playbackEqualizerError.value, isNull);
      await deck.setVolume(gain * 1.5);
      expect(engine.level(), 1);
    });

    test('a deck whose filter chain is refused plays at most full', () async {
      final deck = newDeck('boost-none');
      engine.equalizerError = StateError('Unsupported output');
      engine.refusesBoost = true;
      playbackEqualizer.value = const EqualizerSettings(enabled: true);
      await deck.setFileSource('/song.flac');
      await deck.setVolume(gain);
      await deck.resume();
      expect(engine.level(), 1);
      expect(deck.state, PlaybackDeckState.playing);
    });
  });
}
