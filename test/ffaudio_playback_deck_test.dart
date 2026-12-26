import 'dart:async';
import 'dart:math' as math;

import 'package:ffmpeg_kit_flutter_new_audio/ffaudio.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/models/automix_options.dart';
import 'package:mornye/models/equalizer_settings.dart';
import 'package:mornye/services/automix_effect_renderer.dart';
import 'package:mornye/services/ffaudio_playback_deck.dart';
import 'package:mornye/services/playback_clip.dart';
import 'package:mornye/services/playback_deck.dart';
import 'package:mornye/services/playback_equalizer.dart';

import 'support/ffaudio_engine_fake.dart';

Future<void> _settle() => Future<void>.delayed(Duration.zero);

Future<void> _wait([int milliseconds = 40]) =>
    Future<void>.delayed(Duration(milliseconds: milliseconds));

class _RefusesPitch extends FFaudioEngineFake {
  @override
  void setPitch(double factor) => throw const FFaudioException(-2);
}

void main() {
  // FFaudioLifecycleTest renders these graphs on a phone.
  test('the live mix effects build the graphs the phone renders', () {
    String graph(String ramp, String wet) {
      final progress = 'clip((t-1.240000)/$ramp,0,1)';
      final eased = '($progress*$progress*(3-2*$progress))';
      // No layout: a 5.1 song keeps its channels through the effect.
      return 'aresample=48000,aformat=sample_fmts=fltp,'
          'asplit=2[dry][wet];'
          "[dry]volume='1-$eased':eval=frame[clean];"
          "[wet]$wet,volume='$eased':eval=frame[effect];"
          '[clean][effect]amix=inputs=2:normalize=0,'
          'alimiter=limit=0.98:level=false:latency=true';
    }

    String live(AutoMixOptions options, {bool bassHandoff = false}) =>
        autoMixLiveFilters(
          options,
          start: const Duration(seconds: 1),
          duration: const Duration(seconds: 1),
          bassHandoff: bassHandoff,
        );

    expect(
      live(const AutoMixOptions(effect: AutoMixEffect.muffled)),
      graph('0.333333', 'lowpass=f=1200'),
    );
    expect(
      live(const AutoMixOptions(), bassHandoff: true),
      graph('0.260000', 'highpass=f=260'),
    );
    expect(
      live(const AutoMixOptions(effect: AutoMixEffect.echo)),
      graph('0.333333', 'aecho=0.6:0.75:180|360:0.3|0.15'),
    );
    expect(
      live(
        const AutoMixOptions(effect: AutoMixEffect.pitch, pitchSemitones: 3),
      ),
      graph(
        '0.333333',
        'asetrate=57081.941520,aresample=48000,asetpts=PTS*1.189207115,'
            'atempo@fx=0.840896',
      ),
    );
    expect(
      live(const AutoMixOptions(effect: AutoMixEffect.custom, speed: 1.1)),
      graph(
        '0.333333',
        "asendcmd=c='1.000000 atempo@fx tempo 1.100000',atempo@fx=1.000000",
      ),
    );
  });

  late FFaudioEngineFake engine;
  late FFaudioPlaybackDeck deck;
  late List<PlaybackDeckState> states;
  late List<Duration> positions;
  late List<Duration> durations;
  late List<Object> errors;
  late int completed;

  setUp(() {
    engine = FFaudioEngineFake();
    deck = FFaudioPlaybackDeck(playerId: 'music-player', engine: engine);
    states = [];
    positions = [];
    durations = [];
    errors = [];
    completed = 0;
    deck.onPlayerStateChanged.listen(states.add, onError: errors.add);
    deck.onPositionChanged.listen(positions.add);
    deck.onDurationChanged.listen(durations.add);
    deck.onPlayerComplete.listen((_) => completed++);
  });

  tearDown(() async {
    await deck.dispose();
    playbackOutputVolume.value = 1;
    playbackSpeed.value = 1;
    playbackPitch.value = PlaybackPitch.none;
    playbackEqualizer.value = const EqualizerSettings();
    playbackSkipSilence.value = false;
    playbackSpatialAudio.value = true;
  });

  FFaudioPlaybackDeck preview() {
    final other = FFaudioPlaybackDeck(
      playerId: 'preview-player',
      engine: engine,
    );
    addTearDown(other.dispose);
    return other;
  }

  test('loads a local file paused and reports its duration', () async {
    await deck.setFileSource('/song.flac');
    await _settle();
    expect(engine.sources.values, ['/song.flac']);
    expect(engine.paused, isTrue);
    expect(durations, [const Duration(minutes: 3)]);
    expect(await deck.getDuration(), const Duration(minutes: 3));
    expect(await deck.getCurrentPosition(), Duration.zero);
    expect(deck.canQueueNextSource, isTrue);
    expect(deck.tempoSupport, PlaybackTempoSupport.full);
    expect(deck.needsSourceReload, isFalse);
  });

  test('a descriptor lease is read through the engine duplicate', () async {
    await deck.setFileSource('/proc/self/fd/42');
    expect(engine.sources.values, ['fdsource:42']);
  });

  test('https goes through the relay, plain http as it is', () async {
    final asked = <(String, Uri)>[];
    final relayed = FFaudioPlaybackDeck(
      playerId: 'preview-player',
      engine: engine,
      relay: (slot, url) async {
        asked.add((slot, url));
        return Uri.parse('http://127.0.0.1:1/file.mp3');
      },
    );
    addTearDown(relayed.dispose);
    await relayed.setNetworkSource('https://example.com/song.mp3');
    await relayed.setNetworkSource('http://127.0.0.1:2/live.aac');
    expect(engine.sources.values, [
      'http://127.0.0.1:1/file.mp3',
      'http://127.0.0.1:2/live.aac',
    ]);
    expect(asked, [
      ('ffaudio:preview-player:0', Uri.parse('https://example.com/song.mp3')),
    ]);
  });

  test('a DSD file loads like any other, since it plays as PCM', () async {
    await deck.setFileSource('/song.dsf');
    expect(engine.sources.values, ['/song.dsf']);
  });

  test('a newer source supersedes one still opening', () async {
    engine.opens = false;
    final first = deck.setFileSource('/first.flac');
    await _settle();
    engine.opens = true;
    await deck.setFileSource('/second.flac');
    await expectLater(first, completes);

    // Late events of the replaced source change nothing.
    engine.open(1, const Duration(seconds: 1));
    engine.fail(1, -9);
    engine.end(1);
    await _settle();
    expect(await deck.getDuration(), const Duration(minutes: 3));
    expect(durations, [const Duration(minutes: 3)]);
    expect(errors, isEmpty);
    expect(completed, 0);
    await deck.resume();
    expect(deck.state, PlaybackDeckState.playing);
  });

  test(
    'a newer source supersedes one whose engine is still starting',
    () async {
      engine.starting = Completer();
      final first = deck.setFileSource('/first.flac');
      final second = deck.setFileSource('/second.flac');
      engine.starting!.complete();
      await first;
      await second;
      expect(engine.sources.values, ['/second.flac']);
    },
  );

  test('cancelPreparation stops waiting for the source at once', () async {
    engine.opens = false;
    final load = deck.setFileSource('/slow.flac');
    await _settle();
    await deck.cancelPreparation();
    await expectLater(load, completes);
    expect(engine.current, 0);

    engine.open(1, const Duration(seconds: 1));
    await _settle();
    expect(durations, isEmpty);
    expect(deck.canQueueNextSource, isFalse);
    expect(deck.state, PlaybackDeckState.stopped);
  });

  test('transport drives the engine and reports its states', () async {
    await deck.setFileSource('/song.flac');
    await deck.resume();
    expect(engine.paused, isFalse);
    engine.position = const Duration(seconds: 12);
    await deck.pause();
    await _settle();
    expect(engine.paused, isTrue);
    expect(positions.last, const Duration(seconds: 12));

    await deck.seek(const Duration(seconds: 30));
    await _settle();
    expect(engine.position, const Duration(seconds: 30));
    expect(positions.last, const Duration(seconds: 30));

    await deck.stop();
    await _settle();
    expect(engine.current, 0);
    expect(await deck.getCurrentPosition(), Duration.zero);
    expect(states, [
      PlaybackDeckState.playing,
      PlaybackDeckState.paused,
      PlaybackDeckState.stopped,
    ]);

    // A stopped file starts again.
    await deck.resume();
    expect(engine.count('play'), 2);
    expect(deck.state, PlaybackDeckState.playing);
  });

  test('a finished or stopped descriptor number is never reopened', () async {
    await deck.setFileSource('/proc/self/fd/42');
    await deck.resume();
    engine.end(engine.current);
    await deck.resume();
    await deck.stop();
    await deck.resume();
    expect(engine.count('play'), 1);
    expect(deck.state, PlaybackDeckState.stopped);
  });

  test('volume includes the in-app output volume, live, up to full', () async {
    playbackOutputVolume.value = 0.5;
    await deck.setVolume(0.8);
    await deck.setFileSource('/song.flac');
    expect(engine.level(), 0.4);
    playbackOutputVolume.value = 0.25;
    expect(engine.level(), 0.2);
    playbackOutputVolume.value = 1;
    await deck.setVolume(0);
    expect(engine.level(), 0);
    await deck.setVolume(2);
    // A boost goes to the track; the output itself stays at or below full.
    expect(engine.level(), 2);
    expect(engine.volume, 1);
  });

  test('ALAC loads locally, from the network and queued', () async {
    await deck.setFileSource('/track.alac');
    expect(engine.sources[engine.current], '/track.alac');
    const stream = 'http://127.0.0.1/songs/123';
    await deck.setNetworkSource(stream);
    expect(engine.sources[engine.current], stream);
    expect(
      await deck.queueNextSource('/next.alac', volume: 1, onStarted: () {}),
      isTrue,
    );
    expect(engine.sources[engine.queued], '/next.alac');
  });

  test('speed and pitch reach the engine before and during a song', () async {
    playbackSpeed.value = 1.5;
    await deck.setFileSource('/song.flac');
    expect((engine.speed, engine.keepPitch), (1.5, true));
    await deck.setPlaybackRate(2);
    expect(engine.speed, 3);
    playbackPitch.value = const PlaybackPitch(followsRate: true);
    expect(engine.keepPitch, isFalse);
  });

  test('a pitch shift is a factor on top of the rate, in every song', () async {
    playbackPitch.value = const PlaybackPitch(semitones: 12);
    await deck.setFileSource('/song.flac');
    expect(engine.pitch, 2);
    playbackPitch.value = const PlaybackPitch(semitones: -12);
    expect(engine.pitch, 0.5);
    playbackPitch.value = PlaybackPitch.none;
    expect(engine.pitch, 1);
    playbackPitch.value = const PlaybackPitch(semitones: 4);
    await deck.setFileSource('/next.flac');
    expect(engine.pitch, closeTo(1.259921, 1e-6));
  });

  test('a refused pitch leaves the song playing', () async {
    final refusing = _RefusesPitch();
    final other = FFaudioPlaybackDeck(
      playerId: 'preview-player',
      engine: refusing,
    );
    addTearDown(other.dispose);
    playbackPitch.value = const PlaybackPitch(semitones: 3);
    await other.setFileSource('/song.flac');
    await other.resume();
    expect(other.state, PlaybackDeckState.playing);
  });

  test('skip silence and spatial audio go to the engine before the song, then '
      'with each change', () async {
    await deck.setFileSource('/song.flac');
    expect((engine.skipSilence, engine.spatial), (false, true));
    playbackSkipSilence.value = true;
    playbackSpatialAudio.value = false;
    expect((engine.skipSilence, engine.spatial), (true, false));
    final other = FFaudioEngineFake();
    final off = FFaudioPlaybackDeck(playerId: 'preview-player', engine: other);
    addTearDown(off.dispose);
    await off.setFileSource('/song.flac');
    expect((other.skipSilence, other.spatial), (true, false));
    playbackSpatialAudio.value = true;
    expect(other.spatial, isTrue);
  });

  group('equalizer', () {
    const on = EqualizerSettings(enabled: true, gains: [3, 0, 0, 0, -2]);

    test('is sent before the song, resent on a change and reported', () async {
      playbackEqualizer.value = on;
      await deck.setFileSource('/song.flac');
      expect(
        engine.calls.indexOf('setEqualizer'),
        lessThan(engine.calls.indexOf('play')),
      );
      expect(engine.equalizer, engineEqualizer(on.toNative()));
      expect(equalizerApplied('music-player'), isTrue);
      playbackEqualizer.value = const EqualizerSettings();
      expect(engine.equalizer, [0, 0, 0, 0, 10, 150, -18, 3, 1, 1, 0]);
      expect(equalizerApplied('music-player'), isFalse);
      expect(playbackEqualizerError.value, isNull);
    });

    test('a refusal is reported and never claimed as applied', () async {
      engine.equalizerError = const FFaudioException(-2);
      playbackEqualizer.value = on;
      await deck.setFileSource('/song.flac');
      await deck.resume();
      expect(deck.state, PlaybackDeckState.playing);
      expect(equalizerApplied('music-player'), isFalse);
      expect(
        playbackEqualizerError.value,
        startsWith('Equalizer is unavailable on this output: '),
      );
      engine.equalizerError = null;
      playbackEqualizer.value = on.copyWith(balance: 0.5);
      expect(playbackEqualizerError.value, isNull);
      expect(equalizerApplied('music-player'), isTrue);
    });

    test('defaults and limits are those of the Media3 engine', () {
      const bands = {
        'enabled': true,
        'frequencies': [60.0, 230.0, 910.0, 3600.0, 14000.0],
        'gains': [0.0, 0.0, 0.0, 0.0, 0.0],
      };
      expect(engineEqualizer(bands)!.sublist(0, 11), [
        1, 0, 0, 0, 10, 150, -18, 3, 1, 0, 5, //
      ]);
      expect(
        engineEqualizer({
          ...bands,
          'inputGain': 30.0,
          'balance': 2.0,
          'compressor': true,
          'attack': 0.0,
          'release': 5000.0,
          'threshold': -100.0,
          'ratio': 50.0,
          'limiter': false,
        })!.sublist(0, 9),
        [1, 12, 1, 1, 1, 1000, -60, 20, 0],
      );
      expect(
        engineEqualizer({
          ...bands,
          'inputGain': -99.0,
          'balance': -2.0,
          'attack': 500.0,
          'release': 1.0,
          'threshold': 5.0,
          'ratio': 0.0,
        })!.sublist(1, 8),
        [-48, -1, 0, 100, 20, 0, 1],
      );
      // Disabled is neutral whatever else it holds.
      expect(engineEqualizer({'enabled': false, 'gains': 'nonsense'}), [
        0, 0, 0, 0, 10, 150, -18, 3, 1, 1, 0, //
      ]);
    });

    test('band lists that can not be used are refused', () {
      const frequencies = [60.0, 230.0, 910.0, 3600.0, 14000.0];
      const gains = [0.0, 0.0, 0.0, 0.0, 0.0];
      final refused = <Map<String, Object?>>[
        {'frequencies': frequencies},
        {'gains': gains},
        {'frequencies': frequencies, 'gains': gains.sublist(1)},
        {
          'frequencies': frequencies,
          'gains': const [0.0, 0.0, 0.0, 0.0, 25.0],
        },
        {
          'frequencies': const [60.0, 230.0, 230.0, 3600.0, 14000.0],
          'gains': gains,
        },
        {
          'frequencies': const [0.0, 230.0, 910.0, 3600.0, 14000.0],
          'gains': gains,
        },
        {
          'frequencies': const [60.0, 230.0, 910.0, 3600.0, double.infinity],
          'gains': gains,
        },
        {
          'frequencies': frequencies,
          'gains': const [0.0, double.nan, 0.0, 0.0, 0.0],
        },
        {
          'frequencies': frequencies,
          'gains': gains,
          'filters': const [
            {'type': 'notch', 'frequency': 100.0, 'gain': 1.0, 'q': 1.0},
          ],
        },
        {
          'frequencies': frequencies,
          'gains': gains,
          'filters': const [
            {'type': 'peak', 'frequency': 5.0, 'gain': 1.0, 'q': 1.0},
          ],
        },
      ];
      for (final settings in refused) {
        expect(
          engineEqualizer({'enabled': true, ...settings}),
          isNull,
          reason: '$settings',
        );
      }
    });

    test('a parametric curve sends its filters', () {
      const settings = EqualizerSettings(
        enabled: true,
        parametric: true,
        filters: [
          EqualizerFilter(
            type: EqualizerFilterType.lowShelf,
            frequency: 100,
            gain: -4,
            q: 0.707,
          ),
          EqualizerFilter(frequency: 2000, gain: 5, q: 2),
          EqualizerFilter(frequency: 500, gain: 5, enabled: false),
        ],
      );
      final values = engineEqualizer(settings.toNative())!;
      expect(values.sublist(9), [
        1, 2, //
        1, 100, -4, 0.707,
        0, 2000, 5, 2,
      ]);
    });
  });

  group('boost', () {
    test('above full volume goes to the engine, at most 12 dB', () async {
      await deck.setFileSource('/song.flac');
      await deck.setVolume(2);
      expect(engine.level(), 2);
      // The engine takes up to 4 and holds the sound to +12 dB itself.
      await deck.setVolume(9);
      expect(engine.level(), 4);
      expect(deck.maximumAppliedGain, closeTo(3.981072, 1e-6));
      playbackEqualizer.value = const EqualizerSettings(
        enabled: true,
        preamp: 6,
        autoHeadroom: false,
      );
      await deck.setVolume(9);
      expect(
        deck.maximumAppliedGain,
        closeTo(
          math.pow(10, (12 - playbackEqualizer.value.inputGain) / 20),
          1e-9,
        ),
      );
    });

    test('a refused boost leaves full volume and no equalizer error', () async {
      engine.refusesBoost = true;
      await deck.setFileSource('/song.flac');
      await deck.setVolume(2);
      await deck.resume();
      expect(engine.level(), 1);
      expect(deck.state, PlaybackDeckState.playing);
      expect(playbackEqualizerError.value, isNull);
    });

    test('a queued song has its own, set before it is heard', () async {
      await deck.setFileSource('/song.flac');
      await deck.setVolume(2);
      await deck.queueNextSource('/next.flac', volume: 3, onStarted: () {});
      expect(engine.level(), 2);
      expect(engine.level(engine.queued), 3);
      engine.startQueued();
      expect(engine.level(), 3);
    });
  });

  test('a source that fails to load makes resume throw', () async {
    engine.failures['/bad.ac4'] = -11;
    final unsupported = isA<FFaudioException>().having(
      (error) => error.unsupported,
      'unsupported',
      isTrue,
    );
    await expectLater(deck.setFileSource('/bad.ac4'), throwsA(unsupported));
    await expectLater(deck.resume(), throwsA(unsupported));
    expect(errors, isEmpty);
    expect(deck.state, PlaybackDeckState.stopped);

    // The next source plays.
    await deck.setFileSource('/good.flac');
    await deck.resume();
    expect(deck.state, PlaybackDeckState.playing);
  });

  test(
    'an engine that can not start fails the load, then tries again',
    () async {
      engine.startError = const FFaudioException(-9);
      await expectLater(
        deck.setFileSource('/song.flac'),
        throwsA(isA<FFaudioException>()),
      );
      expect(engine.sources, isEmpty);
      engine.startError = null;
      await deck.setFileSource('/song.flac');
      expect(engine.sources.values, ['/song.flac']);
    },
  );

  test('a runtime failure arrives as an error and blocks resume', () async {
    await deck.setFileSource('/song.flac');
    await deck.resume();
    engine.fail(engine.current, -9);
    await _settle();
    expect(errors.single, isA<FFaudioException>());
    expect(errors.single.toString(), isNot(contains('song')));
    expect(deck.state, PlaybackDeckState.paused);
    await expectLater(deck.resume(), throwsA(isA<FFaudioException>()));
    expect(completed, 0);
  });

  test('the end of the last song completes the deck once', () async {
    await deck.setFileSource('/song.flac');
    await deck.resume();
    final handle = engine.current;
    engine.end(handle);
    engine.end(handle);
    await _settle();
    expect(completed, 1);
    expect(deck.state, PlaybackDeckState.completed);
    expect(await deck.getCurrentPosition(), const Duration(minutes: 3));
  });

  test('a file cut short completes like a finished one', () async {
    await deck.setFileSource('/cut.mp3');
    await deck.resume();
    engine.end(engine.current, FFaudioEnd.truncated, -100);
    await _settle();
    expect(errors, isEmpty);
    expect(completed, 1);
    await expectLater(deck.resume(), completes);
  });

  test('duration events update the known duration', () async {
    await deck.setFileSource('/song.mp3');
    engine.reportDuration(engine.current, const Duration(seconds: 200));
    await _settle();
    expect(durations.last, const Duration(seconds: 200));
    expect(await deck.getDuration(), const Duration(seconds: 200));
  });

  test('positions are read on wanted ticks while playing and after '
      'a seek', () async {
    var wanted = false;
    deck.startPositionUpdates(
      const Duration(milliseconds: 5),
      wanted: () => wanted,
    );
    await deck.setFileSource('/ticks.flac');
    await deck.resume();
    await _wait();
    expect(engine.statusReads, 0);
    await deck.seek(const Duration(seconds: 5));
    await _settle();
    expect(positions, [const Duration(seconds: 5)]);
    wanted = true;
    await _wait();
    expect(engine.statusReads, greaterThan(1));
    await deck.pause();
    await _settle();
    final reads = engine.statusReads;
    await _wait();
    expect(engine.statusReads, reads);
  });

  test('position ticks can not overlap: each reads once and ends at '
      'once', () async {
    deck.startPositionUpdates(const Duration(milliseconds: 5));
    await deck.setFileSource('/ticks.flac');
    await deck.resume();
    await _wait();
    await _settle();
    expect(positions, isNotEmpty);
    expect(engine.statusReads, positions.length);
    await deck.pause();
  });

  for (final dispose in [false, true]) {
    test('no late position arrives after the updater is '
        '${dispose ? 'disposed' : 'replaced'}', () async {
      deck.startPositionUpdates(const Duration(milliseconds: 5));
      await deck.setFileSource('/ticks.flac');
      await deck.resume();
      await _wait();
      if (dispose) {
        await deck.dispose();
      } else {
        deck.startPositionUpdates(
          const Duration(milliseconds: 5),
          wanted: () => false,
        );
      }
      await _settle();
      positions.clear();
      await _wait();
      expect(positions, isEmpty);
    });
  }

  test(
    'the position does not step back when the tempo count is corrected',
    () async {
      final engine = FFaudioEngineFake();
      final deck = FFaudioPlaybackDeck(playerId: 'a', engine: engine);
      addTearDown(deck.dispose);
      await deck.setFileSource('/music/a.flac');
      await deck.resume();
      Future<Duration?> at(int milliseconds) {
        engine.position = Duration(milliseconds: milliseconds);
        return deck.getCurrentPosition();
      }

      expect(await at(5000), const Duration(seconds: 5));
      expect(await at(4960), const Duration(seconds: 5));
      expect(await at(5010), const Duration(milliseconds: 5010));
      // A larger step back, as a repeat makes, is taken as it is
      expect(await at(1000), const Duration(seconds: 1));
      await deck.seek(const Duration(milliseconds: 950));
      expect(await at(950), const Duration(milliseconds: 950));
    },
  );

  group('a queued mix', () {
    const mix = DeckMix(
      start: Duration(seconds: 170),
      duration: Duration(seconds: 6),
      incomingStart: Duration(milliseconds: 200),
      rate: 1.02,
      volume: 0.5,
    );
    var started = 0;

    setUp(() async {
      started = 0;
      await deck.setFileSource('/one.flac');
      await deck.setVolume(0.8);
      await deck.resume();
    });

    Future<void> queue([DeckMix value = mix]) async => expect(
      await deck.queueMix('/two.flac', value, onStarted: () => started++),
      isTrue,
    );

    test('plans start, fade, end, rate and level on the engine', () async {
      final current = engine.current;
      await queue();
      expect(engine.mix, (
        start: const Duration(milliseconds: 200),
        fade: const Duration(seconds: 6),
        limitSum: false,
      ));
      expect(engine.trackEnds, {current: const Duration(seconds: 176)});
      expect(engine.trackSpeeds, {engine.queued: 1.02});
      // Each song keeps its own level until the boundary and from it.
      expect(engine.level(), 0.8);
      expect(engine.level(engine.queued), 0.5);
      engine.startQueued();
      await _settle();
      expect(started, 1);
      expect(engine.level(), 0.5);
    });

    test('keeps its length in the song when the speed changes', () async {
      await queue();
      playbackSpeed.value = 2;
      expect(engine.mix!.fade, const Duration(seconds: 3));
      expect(engine.count('queue'), 2);
      expect(engine.trackSpeeds[engine.queued], 1.02);
      expect(engine.level(engine.queued), 0.5);
    });

    test('that began as the speed changed plays once', () async {
      await queue();
      final first = engine.queued;
      playbackSpeed.value = 2;
      expect(engine.queued, isNot(first));
      // The engine had started it before the new one arrived.
      engine.current = first;
      engine.startDropped(first);
      await _settle();
      expect(started, 1);
      expect(engine.queued, 0);
      expect(engine.level(), 0.5);
      deck.finishMix();
      expect(engine.trackSpeeds[first], 1);
    });

    test('taken back leaves the playing song whole', () async {
      final current = engine.current;
      await queue();
      deck.setOutgoingFilters('lowpass=f=800');
      expect(engine.trackFilters[current], 'lowpass=f=800');
      await deck.clearNextSource();
      expect(engine.queued, 0);
      expect(engine.trackEnds[current], Duration.zero);
      expect(engine.trackFilters[current], '');
      expect(started, 0);
    });

    test('that already began is taken over, not taken back', () async {
      await queue();
      // The engine started it; its event is still on the way.
      engine.current = engine.queued;
      engine.queued = 0;
      await deck.clearNextSource();
      expect(started, 1);
      expect(engine.level(), 0.5);
      deck.finishMix();
      expect(engine.count('finishFade'), 1);
      expect(engine.trackSpeeds[engine.current], 1);
    });

    test('that can not open gives the playing song its end back', () async {
      final current = engine.current;
      await queue();
      engine.fail(engine.queued, -5);
      expect(engine.current, current);
      expect(engine.trackEnds[current], Duration.zero);
      engine.end(current);
      await _settle();
      expect(completed, 1);
      expect(started, 0);
    });

    test('a join at a clip end stays on the engine', () async {
      final clipped = ClipPlaybackDeck(deck)
        ..clip = const PlaybackClip(end: Duration(seconds: 100));
      var joined = 0;
      var ended = 0;
      clipped.onPlayerComplete.listen((_) => ended++);
      await clipped.setFileSource('/album.flac');
      await clipped.resume();
      const next = PlaybackClip(end: Duration(seconds: 40));
      // A fade would cut into the clip, and another end would not meet it.
      for (final refused in const [
        DeckMix(
          start: Duration(seconds: 100),
          duration: Duration(seconds: 5),
          volume: 1,
        ),
        DeckMix(start: Duration(seconds: 90), volume: 1),
      ]) {
        expect(
          await clipped.queueMix('/next.flac', refused, onStarted: () {}),
          isFalse,
        );
      }
      expect(engine.queued, 0);
      expect(
        await clipped.queueMix(
          '/next.flac',
          const DeckMix(start: Duration(seconds: 100), volume: 1),
          next: next,
          onStarted: () => joined++,
        ),
        isTrue,
      );
      expect(engine.trackEnds[engine.current], const Duration(seconds: 100));
      // The clip does not end the song itself while the engine holds it.
      engine.position = const Duration(seconds: 101);
      clipped.startPositionUpdates(const Duration(milliseconds: 10));
      await _wait();
      expect(ended, 0);
      engine.startQueued();
      await _settle();
      expect(joined, 1);
      expect(clipped.activeClip, next);
    });
  });

  group('a queued song', () {
    var started = 0;

    setUp(() async {
      started = 0;
      await deck.setFileSource('/one.flac');
      await deck.resume();
      expect(
        await deck.queueNextSource(
          '/two.flac',
          volume: 0.5,
          onStarted: () => started++,
        ),
        isTrue,
      );
    });

    test('takes over with its own volume and duration', () async {
      engine.open(engine.queued, const Duration(seconds: 90));
      engine.end(engine.current);
      engine.startQueued();
      await _settle();
      expect(started, 1);
      expect(completed, 0);
      expect(engine.level(), 0.5);
      expect(durations.last, const Duration(seconds: 90));
      expect(deck.state, PlaybackDeckState.playing);
      engine.end(engine.current);
      await _settle();
      expect(completed, 1);
    });

    test('that can not open lets the current song complete', () async {
      engine.fail(engine.queued, -11);
      engine.end(engine.current);
      await _settle();
      expect(started, 0);
      expect(completed, 1);
      expect(errors, isEmpty);
    });

    test('that fails after the current song ended completes it', () async {
      engine.end(engine.current);
      expect(completed, 0);
      engine.fail(engine.queued, -9);
      await _settle();
      expect(completed, 1);
      expect(deck.state, PlaybackDeckState.completed);
    });

    test('that was taken back and started anyway is stopped', () async {
      final queued = engine.queued;
      await deck.clearNextSource();
      expect(engine.queued, 0);
      engine.queued = queued;
      engine.end(engine.current);
      engine.startQueued();
      await _settle();
      expect(started, 0);
      expect(engine.current, 0);
    });
  });

  // Its event is read up to 40 ms after a song began, and a command reaches
  // the engine a moment after it is sent.
  group('a queued song the engine moved on to', () {
    late int next;
    var started = 0;

    setUp(() async {
      started = 0;
      await deck.setFileSource('/one.flac');
      await deck.resume();
      await deck.queueNextSource(
        '/two.flac',
        volume: 0.5,
        onStarted: () => started++,
      );
      next = engine.queued;
      engine.open(next, const Duration(seconds: 90));
    });

    /// The deck plays the queued song now, and reported it once.
    void expectTakenOver() {
      expect(started, 1);
      expect(completed, 0);
      expect(engine.current, next);
      expect(engine.level(), 0.5);
      expect(engine.count('play'), 1);
      expect(engine.count('stop'), 0);
      expect(durations.last, const Duration(seconds: 90));
    }

    test('unread, is taken over by a clear and by catchUp', () async {
      engine.begin(next);
      await deck.clearNextSource();
      await _settle();
      expectTakenOver();
      deck.catchUp();
      engine.announce(join: true);
      await _settle();
      expectTakenOver();
    });

    test('before the clear arrived, is taken over', () async {
      await deck.clearNextSource();
      engine.begin(next);
      engine.announce(join: true);
      await _settle();
      expectTakenOver();
      expect(deck.state, PlaybackDeckState.playing);
    });

    test('before the clear arrived, stays paused after a pause', () async {
      await deck.clearNextSource();
      await deck.pause();
      engine.begin(next);
      engine.announce(join: true);
      await _settle();
      expectTakenOver();
      expect(deck.state, PlaybackDeckState.paused);
      expect(engine.paused, isTrue);
      await deck.resume();
      expect(engine.paused, isFalse);
      expect(engine.count('play'), 1);
    });

    test('before the clear arrived, takes the place of a newer one', () async {
      await deck.clearNextSource();
      await deck.queueNextSource(
        '/three.flac',
        volume: 1,
        onStarted: () => fail('three was not heard'),
      );
      engine.begin(next);
      engine.announce(join: true);
      await _settle();
      expectTakenOver();
      expect(engine.queued, 0);
    });

    test('before two clears arrived, is still taken over', () async {
      await deck.clearNextSource();
      await deck.queueNextSource('/three.flac', volume: 1, onStarted: () {});
      await deck.clearNextSource();
      engine.begin(next);
      engine.announce(join: true);
      await _settle();
      expectTakenOver();
    });

    test('after a clear, is found by the next catchUp', () async {
      await deck.clearNextSource();
      engine.begin(next);
      deck.catchUp();
      await _settle();
      expectTakenOver();
    });

    test('that is only opening after the last one is not begun', () async {
      engine.end(engine.current);
      engine.current = next;
      engine.queued = 0;
      engine.position = Duration.zero;
      deck.catchUp();
      expect(started, 0);
      engine.position = const Duration(milliseconds: 20);
      deck.catchUp();
      expect(started, 1);
    });

    test('that broke after the clear changes nothing', () async {
      await deck.clearNextSource();
      engine.fail(next, -5);
      deck.catchUp();
      await _settle();
      expect(started, 0);
      expect(completed, 0);
      expect(deck.state, PlaybackDeckState.playing);
    });
  });

  group('while the next song is still opening', () {
    var started = 0;

    setUp(() async {
      started = 0;
      await deck.setFileSource('/one.flac');
      await deck.resume();
      await deck.queueNextSource(
        '/two.flac',
        volume: 1,
        onStarted: () => started++,
      );
      engine.end(engine.current);
    });

    test('pause holds the next song and resume lets it play', () async {
      await deck.pause();
      expect(engine.paused, isTrue);
      expect(deck.state, PlaybackDeckState.paused);
      expect(await deck.getCurrentPosition(), const Duration(minutes: 3));
      await deck.resume();
      expect(engine.paused, isFalse);
      expect(deck.state, PlaybackDeckState.playing);
      engine.startQueued();
      expect(started, 1);
      expect(engine.count('play'), 1);
    });

    test('taking the next song back completes the deck once', () async {
      final queued = engine.queued;
      await deck.clearNextSource();
      expect(completed, 1);
      expect(deck.state, PlaybackDeckState.completed);
      expect(await deck.getCurrentPosition(), const Duration(minutes: 3));
      engine.queued = queued;
      engine.startQueued();
      await _settle();
      expect(completed, 1);
      expect(started, 0);
    });

    test('taken back while paused, completion waits for resume', () async {
      await deck.pause();
      await deck.clearNextSource();
      expect(completed, 0);
      expect(deck.state, PlaybackDeckState.paused);
      await deck.resume();
      expect(completed, 1);
      expect(deck.state, PlaybackDeckState.completed);
    });
  });

  test('a song that ends while the next is being prepared completes', () async {
    for (final clear in [false, true]) {
      final address = Completer<Uri>();
      final other = FFaudioPlaybackDeck(
        playerId: 'other',
        engine: engine,
        relay: (slot, url) => address.future,
      );
      addTearDown(other.dispose);
      var done = 0;
      other.onPlayerComplete.listen((_) => done++);
      await other.setFileSource('/one.flac');
      await other.resume();
      final queueing = other.queueNextSource(
        'https://example.com/two.flac',
        volume: 1,
        onStarted: () {},
      );
      engine.end(engine.current);
      if (clear) await other.clearNextSource();
      address.complete(Uri.parse('http://127.0.0.1:1/two.flac'));
      expect(await queueing, isFalse);
      await _settle();
      expect(done, 1, reason: 'cleared: $clear');
      expect(other.state, PlaybackDeckState.completed);
    }
  });

  test('a queued song that took over is the one that starts again', () async {
    await deck.setFileSource('/one.flac');
    await deck.resume();
    await deck.queueNextSource('/two.flac', volume: 1, onStarted: () {});
    engine.end(engine.current);
    engine.startQueued();
    await deck.stop();
    await deck.resume();
    expect(engine.sources[engine.current], '/two.flac');
  });

  test('a song taken back does not stop the next load', () async {
    await deck.setFileSource('/one.flac');
    await deck.resume();
    await deck.queueNextSource('/two.flac', volume: 1, onStarted: () {});
    final dropped = engine.queued;
    await deck.clearNextSource();
    engine.opens = false;
    var loaded = false;
    final load = deck.setFileSource('/three.flac').then((_) => loaded = true);
    await _settle();
    final third = engine.current;
    engine.current = dropped;
    engine.queued = 0;
    engine.startDropped(dropped);
    await _settle();
    expect(completed, 0);
    engine.open(third);
    await load;
    expect(loaded, isTrue);
    await deck.resume();
    expect(deck.state, PlaybackDeckState.playing);
  });

  test('a load that fails leaves nothing of the old song audible', () async {
    await deck.setFileSource('/one.flac');
    await deck.resume();
    engine.playError = const FFaudioException(-9);
    await expectLater(
      deck.setFileSource('/gone.flac'),
      throwsA(isA<FFaudioException>()),
    );
    expect(engine.current, 0);
  });

  test('a second deck for a mix never takes the engine', () async {
    await deck.setFileSource('/one.flac');
    await deck.resume();
    final second = FFaudioPlaybackDeck(
      playerId: 'music-player-mix',
      engine: engine,
      secondary: true,
    );
    addTearDown(second.dispose);
    await expectLater(
      second.setFileSource('/two.flac'),
      throwsUnsupportedError,
    );
    await second.stop();
    expect(deck.state, PlaybackDeckState.playing);
    expect(engine.count('play'), 1);
    expect(engine.count('stop'), 0);
  });

  group('a preview', () {
    setUp(() async {
      await deck.setFileSource('/proc/self/fd/42');
      await deck.resume();
      engine.position = const Duration(seconds: 61);
    });

    test('parks the song, which loads again from a fresh lease', () async {
      final other = preview();
      await other.setNetworkSource('http://127.0.0.1:1/preview.mp3');
      await other.resume();
      await _settle();
      expect(deck.state, PlaybackDeckState.paused);
      expect(deck.needsSourceReload, isTrue);
      expect(await deck.getCurrentPosition(), const Duration(seconds: 61));

      // Nothing of the parked song is reopened by its old number.
      await deck.resume();
      await deck.pause();
      await deck.stop();
      expect(other.state, PlaybackDeckState.playing);
      expect(engine.sources[engine.current], contains('preview.mp3'));

      await other.stop();
      await deck.setFileSource('/proc/self/fd/43');
      await deck.seek(const Duration(seconds: 61));
      await deck.resume();
      expect(engine.sources[engine.current], 'fdsource:43');
      expect(engine.position, const Duration(seconds: 61));
      expect(deck.needsSourceReload, isFalse);
    });

    test('that fails leaves the song parked at its position', () async {
      final other = preview();
      engine.failures['http://127.0.0.1:1/gone.mp3'] = -9;
      await expectLater(
        other.setNetworkSource('http://127.0.0.1:1/gone.mp3'),
        throwsA(isA<FFaudioException>()),
      );
      expect(deck.needsSourceReload, isTrue);
      expect(await deck.getCurrentPosition(), const Duration(seconds: 61));
      expect(errors, isEmpty);
    });

    test('repeated quickly plays only the last one', () async {
      final other = preview();
      engine.opens = false;
      final first = other.setNetworkSource('http://127.0.0.1:1/a.mp3');
      await _settle();
      engine.opens = true;
      await other.setNetworkSource('http://127.0.0.1:1/b.mp3');
      await first;
      await other.resume();
      expect(engine.sources[engine.current], 'http://127.0.0.1:1/b.mp3');
      expect(await deck.getCurrentPosition(), const Duration(seconds: 61));
    });

    test('is parked itself by a skip, and stays silent', () async {
      final other = preview();
      await other.setNetworkSource('http://127.0.0.1:1/a.mp3');
      await other.resume();
      await deck.setFileSource('/next.flac');
      await deck.resume();
      await _settle();
      expect(other.state, PlaybackDeckState.paused);
      await other.resume();
      await other.stop();
      expect(deck.state, PlaybackDeckState.playing);
      expect(engine.sources[engine.current], '/next.flac');
    });

    test('during a song still opening cancels that load', () async {
      engine.opens = false;
      final load = deck.setFileSource('/slow.flac');
      await _settle();
      engine.opens = true;
      final other = preview();
      await other.setNetworkSource('http://127.0.0.1:1/a.mp3');
      await load;
      expect(deck.needsSourceReload, isTrue);
      await deck.resume();
      expect(engine.sources[engine.current], 'http://127.0.0.1:1/a.mp3');
      expect(errors, isEmpty);
    });
  });

  test('dispose stops the engine once and ignores later events', () async {
    await deck.setFileSource('/song.flac');
    await deck.resume();
    final handle = engine.current;
    await Future.wait([deck.dispose(), deck.dispose()]);
    expect(engine.count('stop'), 1);
    engine.end(handle);
    engine.fail(handle, -9);
    await _settle();
    expect(completed, 0);
    expect(errors, isEmpty);
    expect(states.last, PlaybackDeckState.disposed);
    await deck.resume();
    await deck.setFileSource('/late.flac');
    expect(engine.count('play'), 1);
  });

  test('dispose during preparation ends the load quietly', () async {
    engine.opens = false;
    final load = deck.setFileSource('/song.flac');
    await _settle();
    await deck.dispose();
    await expectLater(load, completes);
  });

  test('a deck never used asks nothing of the engine', () async {
    await preview().dispose();
    expect(engine.calls, isEmpty);
  });
}
