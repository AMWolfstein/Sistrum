import 'dart:async';

import 'package:ffmpeg_kit_flutter_new_audio/ffaudio.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/services/ffaudio_playback_deck.dart';
import 'package:mornye/services/playback_deck.dart';

import 'support/ffaudio_engine_fake.dart';

Future<void> _settle() => Future<void>.delayed(Duration.zero);

Future<void> _wait([int milliseconds = 40]) =>
    Future<void>.delayed(Duration(milliseconds: milliseconds));

void main() {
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
    expect(deck.isDirect, isFalse);
    expect(deck.tempoSupport, PlaybackTempoSupport.speedOnly);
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
    await deck.setFileSource('/song.dsf', requiresDsd: true);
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
    expect(engine.volume, 0.4);
    playbackOutputVolume.value = 0.25;
    expect(engine.volume, 0.2);
    playbackOutputVolume.value = 1;
    await deck.setVolume(0);
    expect(engine.volume, 0);
    await deck.setVolume(2);
    expect(engine.volume, 1);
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
      expect(engine.volume, 0.5);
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
