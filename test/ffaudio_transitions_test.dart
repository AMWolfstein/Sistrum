import 'dart:async';
import 'dart:io';

import 'package:audio_service/audio_service.dart';
import 'package:audio_session/audio_session.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/models/automix_options.dart';
import 'package:mornye/models/settings.dart';
import 'package:mornye/services/automix_analysis.dart';
import 'package:mornye/services/automix_status.dart';
import 'package:mornye/services/music_player_service.dart';
import 'package:mornye/services/song_tempo_store.dart';

import 'support/music_player_automix_harness.dart';

// The kept cases of music_player_automix_test.dart and
// music_player_gapless_test.dart on the new engine, under their names there:
// the engine starts the queued transition itself, so they read its start,
// fade, rate and end from what the player planned on it.

/// The queued song's source, or null while nothing is queued.
String? get _queued =>
    engine.queued == 0 ? null : engine.sources[engine.queued];

String? get _playing => engine.sources[engine.current];

String? get _title => handler.mediaItem.value?.id;

bool get _isPlaying => handler.playbackState.value.playing;

/// The end set on the playing song, or null while it plays to its own.
Duration? get _end {
  final end = engine.trackEnds[engine.current];
  return end == Duration.zero ? null : end;
}

/// Where the planned mix starts in the playing song.
Duration get _mixAt => _end! - engine.mix!.fade * engine.speed;

Matcher _near(Duration value) => predicate<Duration>(
  (actual) => (actual - value).abs() < const Duration(milliseconds: 5),
  'within 5 ms of $value',
);

const _four = PlayableMedia(
  id: 'four',
  source: '/four.flac',
  title: 'Four',
  artist: 'Artist',
);

PlayableMedia _albumSong(String id, int track) => PlayableMedia(
  id: id,
  source: '/$id.flac',
  title: id,
  artist: 'Artist',
  album: 'Album',
  trackNumber: track,
);

const _cueAudio = '/music/album.flac';

PlayableMedia _cueTrack(int number) => PlayableMedia(
  id: 'cue-$number',
  source: '/music/album.cue#track0$number',
  title: 'cue-$number',
  artist: 'Artist',
  album: 'Sheet',
  duration: Duration(seconds: number == 1 ? 200 : 130),
  format: 'cue+flac',
);

/// Moves the engine's position on from [position] while it plays.
void _playFrom(Duration position) {
  const step = Duration(milliseconds: 100);
  engine.position = position;
  final timer = Timer.periodic(step, (_) {
    if (!engine.paused && engine.current != 0) {
      engine.position += step * engine.speed;
    }
  });
  addTearDown(timer.cancel);
}

/// Waits for [ready] while the song plays, up to [limit] of its time.
Future<void> _playUntil(bool Function() ready, Duration limit) async {
  for (var waited = Duration.zero; !ready();) {
    if (waited > limit) fail('Playback did not reach the expected state');
    await Future<void>.delayed(const Duration(milliseconds: 100));
    waited += const Duration(milliseconds: 100);
  }
}

/// Fails unless [action] ends within 2 s of the test's time.
Future<void> _within(Future<void> action) async {
  var done = false;
  Object? error;
  unawaited(
    action.then<void>(
      (_) => done = true,
      onError: (Object thrown) {
        error = thrown;
        done = true;
      },
    ),
  );
  await waitUntil(() => done);
  expect(error, isNull);
}

Future<void> _wait([Duration time = const Duration(milliseconds: 600)]) =>
    Future<void>.delayed(time);

Future<void> _play([List<PlayableMedia> songs = testTracks]) async {
  await handler.setQueueAndPlay(songs);
  await waitUntil(() => handler.mediaItem.value?.duration != null);
}

Future<void> _playNearTheEnd([List<PlayableMedia> songs = testTracks]) async {
  await _play(songs);
  await handler.seek(const Duration(seconds: 30));
}

Future<void> _mixQueued([List<PlayableMedia> songs = testTracks]) async {
  setAutoMixEnabled(true);
  await _playNearTheEnd(songs);
  await waitUntil(() => engine.queued != 0);
}

/// Puts a player with [dependencies] in place of the harness's, which goes on
/// with the same engine and fakes.
Future<void> _playerWith(
  PlaybackDependencies dependencies, {
  bool autoMix = false,
  bool gapless = false,
}) async {
  await handler.dispose();
  handler = MusicPlayerHandler(
    runtime: MusicPlayerRuntime(
      settings: musicPlayerRuntime.settings.copyWith(
        autoMix: autoMix,
        gaplessPlayback: gapless,
      ),
      dependencies: dependencies,
    ),
    autoMixAnalyzer: analyzer,
    autoMixEffectRenderer: effectRenderer,
    autoplayLibraryLoader: autoplayLoader,
    hapticsAnalyzer: hapticsAnalyzer,
    hapticPulse: (_, _) async {},
  );
}

/// An audio session whose events a test sends.
class _Session implements AudioSession {
  final interruptions = StreamController<AudioInterruptionEvent>.broadcast();
  final noisy = StreamController<void>.broadcast();

  Future<AudioSession> get() async => this;

  Future<void> dispose() async {
    await interruptions.close();
    await noisy.close();
  }

  @override
  Stream<AudioInterruptionEvent> get interruptionEventStream =>
      interruptions.stream;
  @override
  Stream<void> get becomingNoisyEventStream => noisy.stream;
  @override
  Stream<AudioDevicesChangedEvent> get devicesChangedEventStream =>
      const Stream.empty();
  @override
  Future<Set<AudioDevice>> getDevices({
    bool includeInputs = true,
    bool includeOutputs = true,
  }) async => {};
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
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

/// The engine's mix becomes audible.
Future<String> _startMix() async {
  await _mixQueued();
  engine.startQueued();
  await waitUntil(() => _title == 'two');
  return 'two';
}

void main() {
  setUpMusicPlayerHarness(ffaudio: true);

  group('AutoMix', () {
    fakeTimeTest('a mix is one queued transition on the engine', () async {
      await _mixQueued();
      final mix = engine.mix!;
      expect(mix.fade, greaterThan(Duration.zero));
      expect(_end, const Duration(minutes: 1));
      expect(engine.count('play'), 1);
      expect(engine.count('queue'), 1);
      expect(native.live, isEmpty);
      final seeks = engine.count('seek');

      engine.startQueued();
      await waitUntil(() => _title == 'two');
      await _wait(mix.fade + const Duration(seconds: 9));
      expect(engine.count('seek'), seeks);
      expect(engine.count('play'), 1);
      expect(engine.trackSpeeds[engine.current] ?? 1, 1);
      expect(_isPlaying, isTrue);
    });

    fakeTimeTest('the end-of-song sleep timer drops a prepared mix', () async {
      await _mixQueued();
      handler.setSleepTimerEndOfSong();
      await waitUntil(() => engine.queued == 0);
      expect(_end, isNull);
      await _wait();
      expect(engine.queued, 0);
      engine.end(engine.current);
      await waitUntil(() => _title == 'two');
      await waitUntil(() => !_isPlaying);
      expect(engine.paused, isTrue);
      expect(handler.sleepAtEndOfSong, isFalse);
    });

    fakeTimeTest(
      'the end-of-chapter sleep timer drops a prepared mix',
      () async {
        await _mixQueued();
        // A song has no chapter end to wait for: its own end is the one.
        handler.setSleepTimerEndOfChapter();
        await waitUntil(() => engine.queued == 0);
        expect(_end, isNull);
        await _wait();
        expect(engine.queued, 0);
        engine.end(engine.current);
        await waitUntil(() => _title == 'two');
        await waitUntil(() => !_isPlaying);
        expect(engine.paused, isTrue);
        expect(handler.sleepTimerMode.value, SleepTimerMode.off);
      },
    );

    fakeTimeTest(
      'a crossfade under way finishes; the song it brought in ends the session',
      () async {
        await _startMix();
        handler.setSleepTimerEndOfSong();
        await _wait(const Duration(milliseconds: 80));
        expect(engine.count('finishFade'), 0);
        expect(_title, 'two');
        engine.end(engine.current);
        await waitUntil(() => _title == 'three');
        await waitUntil(() => !_isPlaying);
        expect(handler.sleepAtEndOfSong, isFalse);
      },
    );

    fakeTimeTest(
      'haptics survives an AutoMix handoff followed by a manual skip',
      () async {
        musicPlayerRuntime.configure(
          musicPlayerRuntime.settings.copyWith(musicHaptics: true),
        );
        await _startMix();
        await waitUntil(() => hapticsAnalyzer.paths.contains('/two.flac'));
        await handler.skipToNext();
        await waitUntil(() => hapticsAnalyzer.paths.contains('/three.flac'));
        expect(
          hapticsAnalyzer.paths,
          containsAllInOrder(['/one.flac', '/two.flac', '/three.flac']),
        );
      },
    );

    fakeTimeTest(
      'Previous after AutoMix handoff reloads the preceding audio',
      () async {
        await _startMix();
        await handler.seek(Duration.zero);
        await handler.skipToPrevious();
        expect(_title, 'one');
        expect(_playing, '/one.flac');
        expect(engine.paused, isFalse);
      },
    );

    fakeTimeTest(
      'AutoMix prepares and plays the next entry in the shuffled queue',
      () async {
        await handler.setShuffleMode(AudioServiceShuffleMode.all);
        await _mixQueued();
        final planned = handler.queue.value.map((item) => item.id).toList();
        expect(_queued, '/${planned[1]}.flac');
        engine.startQueued();
        await waitUntil(() => _title == planned[1]);
        expect(handler.queue.value.map((item) => item.id), planned);
        expect(handler.playbackState.value.queueIndex, 1);
      },
    );

    fakeTimeTest(
      'AutoMix into a repeat-all wrap opens the newly shuffled pass',
      () async {
        final songs = [
          for (var i = 0; i < 8; i++)
            PlayableMedia(
              id: 's$i',
              source: '/s$i.flac',
              title: 's$i',
              artist: 'Artist',
            ),
        ];
        await handler.setShuffleMode(AudioServiceShuffleMode.all);
        await handler.setRepeatMode(AudioServiceRepeatMode.all);
        await _play(songs);
        final planned = handler.queue.value.map((item) => item.id).toList();
        await handler.skipToQueueItem(planned.length - 1);
        setAutoMixEnabled(true);
        await waitUntil(() => engine.queued != 0);
        final opener = _queued;
        expect(opener, isNot('/${planned.last}.flac'));
        engine.startQueued();
        await waitUntil(() => handler.playbackState.value.queueIndex == 0);
        final pass = handler.queue.value.map((item) => item.id).toList();
        expect('/${pass.first}.flac', opener);
        expect(_title, pass.first);
        expect(pass.toSet(), planned.toSet());
        expect(pass, isNot(orderedEquals(planned)));
      },
    );

    fakeTimeTest(
      'disabled AutoMix uses only the ordinary player and no analysis',
      () async {
        await _playNearTheEnd();
        await _wait();
        expect(analyzer.calls, isEmpty);
        expect(engine.count('probe'), 0);
        expect(engine.mix, isNull);
        expect(engine.queued, 0);
        expect(_title, 'one');
      },
    );

    fakeTimeTest(
      'the next track of an album plays straight, without analysis',
      () async {
        setAutoMixEnabled(true);
        await _playNearTheEnd([
          _albumSong('a1', 1),
          _albumSong('a2', 2),
          _albumSong('a3', 3),
        ]);
        await _wait();
        expect(analyzer.calls, isEmpty);
        expect(engine.queued, 0);
        expect(autoMixPreparing.value, isFalse);
        expect(autoMixStatus.value, AutoMixStatus.idle);
        engine.end(engine.current);
        await waitUntil(() => _title == 'a2');
        expect(_playing, '/a2.flac');
        await _wait();
        expect(analyzer.calls, isEmpty);
      },
    );

    fakeTimeTest(
      'a mix into an album finishes before gapless joins its next track',
      () async {
        setGaplessEnabled(true);
        await _mixQueued([
          testTracks.first,
          _albumSong('a1', 1),
          _albumSong('a2', 2),
        ]);
        engine.startQueued();
        await waitUntil(() => _title == 'a1');
        _playFrom(const Duration(seconds: 45));
        expect(autoMixStatus.value, isNot(AutoMixStatus.idle));
        await _wait(const Duration(milliseconds: 200));
        // Nothing queued while the mix is audible.
        expect(engine.queued, 0);
        await _playUntil(
          () => _queued == '/a2.flac',
          const Duration(seconds: 14),
        );
        expect(autoMixStatus.value, AutoMixStatus.idle);
        expect(engine.trackSpeeds[engine.current] ?? 1, 1);
        expect(engine.count('queue'), 2);
        expect(analyzer.calls, hasLength(2));
        engine.startQueued();
        await waitUntil(() => _title == 'a2');
        expect(_isPlaying, isTrue);
        expect(engine.count('play'), 1);
      },
    );

    fakeTimeTest(
      'handoff publishes native duration and ignores outgoing completion',
      () async {
        await _mixQueued();
        final outgoing = engine.current;
        engine.open(engine.queued, const Duration(seconds: 61));
        engine.startQueued();
        await waitUntil(() => _title == 'two');
        expect(handler.playbackState.value.queueIndex, 1);
        await waitUntil(
          () =>
              handler.mediaItem.value?.duration == const Duration(seconds: 61),
        );
        engine.end(outgoing);
        await _wait(const Duration(milliseconds: 80));
        expect(_title, 'two');
        expect(_isPlaying, isTrue);
      },
    );

    fakeTimeTest(
      'pause during overlap stops both decks and restores incoming gain',
      () async {
        await _startMix();
        expect(autoMixStatus.value, AutoMixStatus.crossfading);
        await handler.pause();
        expect(engine.count('finishFade'), 1);
        expect(engine.paused, isTrue);
        expect(engine.level(), 1);
        expect(_isPlaying, isFalse);
        expect(autoMixStatus.value, AutoMixStatus.idle);
      },
    );

    fakeTimeTest(
      'matched transition releases outgoing and restores tempo after the fade',
      () async {
        analyzer.matchBeats = true;
        await _startMix();
        expect(autoMixStatus.value, AutoMixStatus.mixing);
        expect(handler.playbackState.value.speed, closeTo(120 / 124, 0.0001));
        expect(engine.trackSpeeds[engine.current], closeTo(120 / 124, 0.0001));
        await _wait(const Duration(milliseconds: 4200));
        expect(autoMixStatus.value, AutoMixStatus.idle);
        expect(engine.level(), closeTo(1, 0.0001));
        // Half way through the 8 s return the tempo is between the two.
        await _wait(const Duration(seconds: 4));
        expect(
          engine.trackSpeeds[engine.current],
          inExclusiveRange(120 / 124, 1),
        );
        await _wait(const Duration(seconds: 5));
        expect(handler.playbackState.value.speed, 1);
        expect(engine.trackSpeeds[engine.current], 1);
      },
    );

    fakeTimeTest(
      'matched transition starts the incoming song on the outgoing beat',
      () async {
        analyzer.matchBeats = true;
        await _mixQueued();
        expect(_mixAt, _near(const Duration(milliseconds: 55670)));
        expect(engine.mix!.start, const Duration(milliseconds: 170));
        expect(engine.trackSpeeds[engine.queued], closeTo(120 / 124, 1e-9));
      },
    );

    fakeTimeTest(
      'uncertain measured beats execute a bass handoff at unchanged tempo',
      () async {
        analyzer.matchBeats = true;
        analyzer.confidence = 0.4;
        await _mixQueued();
        expect(engine.trackSpeeds[engine.queued] ?? 1, 1);
        final outgoing = engine.current;
        engine.position = _mixAt - const Duration(seconds: 1);
        await waitUntil(() => engine.trackFilters[outgoing] != null);
        expect(engine.trackFilters[outgoing], contains('highpass=f=260'));
        expect(effectRenderer.tails, isEmpty);
        engine.startQueued();
        await waitUntil(() => _title == 'two');
        expect(autoMixStatus.value, AutoMixStatus.crossfading);
        await handler.pause();
        expect(engine.count('finishFade'), 1);
      },
    );

    fakeTimeTest(
      'a late Auto timer still overlaps within the remaining outro',
      () async {
        analyzer.matchBeats = true;
        analyzer.pending = null;
        setAutoMixEnabled(true);
        await _play();
        await handler.seek(const Duration(milliseconds: 58500));
        await waitUntil(() => engine.queued != 0);
        expect(_mixAt, _near(const Duration(milliseconds: 58700)));
        expect(engine.mix!.fade, _near(const Duration(milliseconds: 1300)));
      },
    );

    fakeTimeTest(
      'seek during overlap cancels fade and seeks only the active deck',
      () async {
        await _startMix();
        final before = engine.calls.length;
        await handler.seek(const Duration(seconds: 12));
        final after = engine.calls.sublist(before);
        expect(after.indexOf('finishFade'), lessThan(after.indexOf('seek')));
        expect(engine.position, const Duration(seconds: 12));
        expect(engine.level(), 1);
        expect(_title, 'two');
      },
    );

    for (final (name, options, filter) in [
      (
        'speed',
        const AutoMixOptions(effect: AutoMixEffect.custom, speed: 1.1),
        'atempo@fx',
      ),
      (
        'pitch',
        const AutoMixOptions(effect: AutoMixEffect.pitch, pitchSemitones: 2),
        'asetrate',
      ),
      ('echo', const AutoMixOptions(effect: AutoMixEffect.echo), 'aecho'),
      (
        'muffled',
        const AutoMixOptions(effect: AutoMixEffect.muffled),
        'lowpass',
      ),
    ]) {
      // In place of the rendered tail and effect deck of the old engine.
      fakeTimeTest('the $name effect goes on the outgoing song and pause '
          'leaves none', () async {
        setAutoMixOptions(options);
        await _mixQueued();
        final outgoing = engine.current;
        expect(engine.trackFilters[outgoing], isNull);
        engine.position = _mixAt - const Duration(seconds: 1);
        await waitUntil(() => engine.trackFilters[outgoing] != null);
        expect(engine.trackFilters[outgoing], contains(filter));
        await handler.pause();
        expect(engine.trackFilters[outgoing], '');
        expect(engine.queued, 0);
        expect(_end, isNull);
        expect(effectRenderer.tails, isEmpty);
      });
    }

    fakeTimeTest(
      'Auto waits for advancing audio before fading the current song',
      () async {
        await _mixQueued();
        // The queued song is still opening: the current one keeps its level
        // and its title until the engine says the next one is heard.
        engine.position = _mixAt + const Duration(milliseconds: 100);
        await _wait();
        expect(engine.level(), 1);
        expect(_title, 'one');
        engine.startQueued();
        await waitUntil(() => _title == 'two');
        expect(engine.level(), 1);
      },
    );

    fakeTimeTest(
      'a stalled Auto standby leaves the current song playing',
      () async {
        await _mixQueued();
        engine.position = _mixAt + const Duration(milliseconds: 100);
        await _wait(const Duration(milliseconds: 1900));
        expect(_title, 'one');
        expect(_isPlaying, isTrue);
        expect(engine.level(), 1);
        expect(analyzer.calls, hasLength(2));
      },
    );

    fakeTimeTest(
      'pausing while Auto waits for audio cancels the pending handoff',
      () async {
        await _mixQueued();
        engine.position = _mixAt + const Duration(milliseconds: 100);
        await handler.pause();
        await _wait();
        expect(_title, 'one');
        expect(_isPlaying, isFalse);
        expect(engine.paused, isTrue);
        expect(engine.level(), 1);
      },
    );

    // Nothing is rendered for the new engine, so a failing renderer is moot.
    fakeTimeTest(
      'effect rendering failure retains ordinary crossfade',
      () async {
        effectRenderer.fail = true;
        setAutoMixOptions(
          const AutoMixOptions(effect: AutoMixEffect.pitch, pitchSemitones: 2),
        );
        await _mixQueued();
        expect(engine.mix!.fade, greaterThan(Duration.zero));
        expect(effectRenderer.tails, isEmpty);
      },
    );

    fakeTimeTest(
      'turning AutoMix off releases the standby player without changing song',
      () async {
        await _mixQueued();
        setAutoMixEnabled(false);
        await waitUntil(() => engine.queued == 0);
        expect(_end, isNull);
        expect(_title, 'one');
        expect(_isPlaying, isTrue);
      },
    );

    fakeTimeTest(
      'queue edit never starts the previously prepared next song',
      () async {
        await _mixQueued();
        final stale = engine.queued;
        await handler.enqueue(testTracks[2], playNext: true);
        await waitUntil(() => engine.queued != stale);
        await waitUntil(() => _queued == '/three.flac');
        expect(analyzer.calls.length, greaterThanOrEqualTo(4));
        engine.startQueued();
        await waitUntil(() => _title == 'three');
      },
    );

    fakeTimeTest(
      'manual skip invalidates an analysis still in flight',
      () async {
        analyzer.pending = Completer<AutoMixBeatGrid?>();
        setAutoMixEnabled(true);
        await _play();
        await waitUntil(() => analyzer.calls.isNotEmpty);
        await handler.skipToNext();
        await handler.pause();
        analyzer.pending!.complete(null);
        analyzer.pending = null;
        await _wait();
        expect(engine.queued, 0);
        expect(_title, 'two');
        expect(engine.paused, isTrue);
      },
    );

    fakeTimeTest(
      'network playback uses URL transport and does not analyze remote files',
      () async {
        setAutoMixEnabled(true);
        const remote = PlayableMedia(
          id: 'remote',
          source: 'https://music.test/song.mp3',
          title: 'Remote',
          artist: 'Server',
        );
        await _play([remote, testTracks.first]);
        await _wait();
        expect(_playing, remote.source);
        expect(analyzer.calls, isEmpty);
        expect(engine.queued, 0);
        await handler.skipToNext();
        await handler.skipToPrevious();
        expect(_title, remote.id);
        expect(_playing, remote.source);
      },
    );

    fakeTimeTest('a next song still arriving is not mixed in', () async {
      final arrived = Completer<void>();
      addTearDown(arrived.complete);
      musicPlayerRuntime.streamWhileArriving(
        '/two.flac',
        url: 'http://127.0.0.1:1/two.flac',
        done: arrived.future,
      );
      setAutoMixEnabled(true);
      await _play();
      await _wait();
      expect(engine.queued, 0);
      expect(analyzer.calls, isEmpty);
    });

    fakeTimeTest('repeat one never prepares another deck', () async {
      setAutoMixEnabled(true);
      await handler.setRepeatMode(AudioServiceRepeatMode.one);
      await _play();
      await _wait();
      expect(engine.queued, 0);
      expect(engine.count('probe'), 0);
      expect(analyzer.calls, isEmpty);
    });

    fakeTimeTest(
      'a long song prepares its mix only in its last 150 s',
      () async {
        engine.duration = const Duration(minutes: 4);
        setAutoMixEnabled(true);
        await _play();
        _playFrom(const Duration(seconds: 87));
        await _wait(const Duration(seconds: 2));
        expect(analyzer.calls, isEmpty);
        expect(engine.count('probe'), 0);
        expect(autoMixPreparing.value, isFalse);
        await _playUntil(() => engine.queued != 0, const Duration(seconds: 3));
        expect(analyzer.calls, ['/one.flac', '/two.flac']);
        expect(_mixAt, _near(const Duration(seconds: 235)));
      },
    );

    fakeTimeTest(
      'songs skipped before their last 150 s decode and open nothing',
      () async {
        engine.duration = const Duration(minutes: 4);
        setAutoMixEnabled(true);
        await _play([...testTracks, _four]);
        _playFrom(const Duration(seconds: 10));
        await _wait(const Duration(seconds: 1));
        await handler.skipToNext();
        engine.position = const Duration(seconds: 60);
        await _wait(const Duration(seconds: 1));
        await handler.skipToNext();
        engine.position = const Duration(seconds: 85);
        await _wait(const Duration(seconds: 1));
        expect(_title, 'three');
        expect(analyzer.calls, isEmpty);
        expect(engine.count('probe'), 0);
        expect(engine.count('queue'), 0);
        await handler.seek(const Duration(seconds: 200));
        await waitUntil(() => _queued == '/four.flac');
        expect(analyzer.calls, ['/three.flac', '/four.flac']);
        engine.startQueued();
        await waitUntil(() => _title == 'four');
        expect(engine.count('queue'), 1);
      },
    );

    fakeTimeTest('a short song still prepares in its first seconds', () async {
      engine.duration = const Duration(seconds: 150);
      setAutoMixEnabled(true);
      await _play();
      await waitUntil(() => engine.queued != 0);
      expect(analyzer.calls, ['/one.flac', '/two.flac']);
    });

    fakeTimeTest(
      'a shorter duration brings the preparation lead forward',
      () async {
        engine.duration = const Duration(minutes: 4);
        setAutoMixEnabled(true);
        await _play();
        _playFrom(const Duration(seconds: 60));
        await _wait();
        expect(analyzer.calls, isEmpty);
        engine.reportDuration(engine.current, const Duration(seconds: 200));
        await _playUntil(() => engine.queued != 0, const Duration(seconds: 2));
        expect(_mixAt, _near(const Duration(seconds: 195)));
      },
    );

    fakeTimeTest('a longer duration postpones the preparation lead', () async {
      engine.duration = const Duration(minutes: 4);
      setAutoMixEnabled(true);
      await _play();
      _playFrom(const Duration(seconds: 80));
      await _wait();
      expect(analyzer.calls, isEmpty);
      engine.reportDuration(engine.current, const Duration(seconds: 300));
      engine.position = const Duration(seconds: 100);
      await _wait(const Duration(seconds: 1));
      expect(analyzer.calls, isEmpty);
      engine.position = const Duration(seconds: 149);
      await _wait();
      expect(analyzer.calls, isEmpty);
      await _playUntil(() => engine.queued != 0, const Duration(seconds: 3));
      expect(_mixAt, _near(const Duration(seconds: 295)));
    });

    fakeTimeTest(
      'preparation is reported until it ends or is dropped',
      () async {
        analyzer.pending = Completer<AutoMixBeatGrid?>();
        setAutoMixEnabled(true);
        await _play();
        await waitUntil(() => analyzer.calls.isNotEmpty);
        expect(autoMixPreparing.value, isTrue);
        analyzer.pending!.complete(null);
        analyzer.pending = null;
        await waitUntil(() => engine.queued != 0);
        await waitUntil(() => !autoMixPreparing.value);

        analyzer.pending = Completer<AutoMixBeatGrid?>();
        await handler.skipToNext();
        await waitUntil(() => analyzer.calls.length == 3);
        expect(autoMixPreparing.value, isTrue);
        await handler.skipToNext();
        expect(autoMixPreparing.value, isFalse);
        await handler.skipToPrevious();
        await waitUntil(() => analyzer.calls.length == 4);
        expect(autoMixPreparing.value, isTrue);
        await handler.dispose();
        expect(autoMixPreparing.value, isFalse);
      },
    );

    fakeTimeTest('a pending mix sets its start timer once per song', () async {
      // The engine holds the start: the player queues it once and sets no
      // timer however many positions it reads.
      var arms = 0;
      time.onTimer = (_) {
        if (StackTrace.current.toString().contains(
          '_MusicAutoMix.onPosition',
        )) {
          arms++;
        }
      };
      addTearDown(() => time.onTimer = null);
      setAutoMixEnabled(true);
      await _play();
      _playFrom(Duration.zero);
      await _wait(const Duration(seconds: 50));
      expect(_mixAt, _near(const Duration(seconds: 55)));
      expect(engine.count('queue'), 1);
      expect(arms, 0);
    });

    for (final action in ['pause', 'stop', 'queue replacement']) {
      fakeTimeTest('$action cancels a pending mix start', () async {
        setAutoMixEnabled(true);
        await _play();
        _playFrom(Duration.zero);
        await waitUntil(() => engine.queued != 0);
        await _wait(const Duration(seconds: 1));
        final outgoing = engine.current;

        switch (action) {
          case 'pause':
            await handler.pause();
          case 'stop':
            await handler.stop();
          default:
            engine.duration = const Duration(minutes: 4);
            await handler.setQueueAndPlay([_four, testTracks[2]]);
        }
        await _wait(const Duration(seconds: 60));
        expect(engine.queued, 0);
        if (action == 'pause') {
          expect(engine.trackEnds[outgoing], Duration.zero);
        }
        expect(engine.count('queue'), 1);
        expect(autoMixPreparing.value, isFalse);
        expect(autoMixStatus.value, AutoMixStatus.idle);
      });
    }

    fakeTimeTest('a long song mixes at its planned moment', () async {
      engine.duration = const Duration(seconds: 200);
      setAutoMixEnabled(true);
      await _play();
      _playFrom(Duration.zero);
      await _playUntil(() => engine.queued != 0, const Duration(seconds: 60));
      expect(_mixAt, _near(const Duration(seconds: 195)));
      expect(engine.mix!.start, Duration.zero);
      expect(engine.trackSpeeds[engine.queued] ?? 1, 1);
    });

    group('at double speed', () {
      setUp(
        () => musicPlayerRuntime.configure(
          musicPlayerRuntime.settings.copyWith(playbackSpeed: 2),
        ),
      );
      tearDown(
        () => musicPlayerRuntime.configure(
          musicPlayerRuntime.settings.copyWith(playbackSpeed: 1),
        ),
      );

      fakeTimeTest('a song mixes at its planned moment in song time', () async {
        engine.duration = const Duration(seconds: 200);
        setAutoMixEnabled(true);
        await _play();
        expect(engine.speed, 2);
        await handler.seek(const Duration(seconds: 100));
        await waitUntil(() => engine.queued != 0);
        expect(_end, const Duration(seconds: 200));
        // The 5 s fade covers 5 s of song, which take 2.5 s.
        expect(engine.mix!.fade, _near(const Duration(milliseconds: 2500)));
        expect(_mixAt, _near(const Duration(seconds: 195)));
        engine.startQueued();
        await waitUntil(() => _title == 'two');
        expect(handler.playbackState.value.speed, 2);
        await _wait(const Duration(milliseconds: 2400));
        expect(autoMixStatus.value, AutoMixStatus.crossfading);
        await _wait(const Duration(milliseconds: 200));
        expect(autoMixStatus.value, AutoMixStatus.idle);
      });

      fakeTimeTest('the preparation lead grows with the speed', () async {
        engine.duration = const Duration(minutes: 6);
        setAutoMixEnabled(true);
        await _play();
        _playFrom(const Duration(seconds: 56));
        await _wait(const Duration(seconds: 1));
        expect(analyzer.calls, isEmpty);
        await _playUntil(
          () => analyzer.calls.isNotEmpty,
          const Duration(seconds: 3),
        );
      });
    });

    fakeTimeTest(
      'a long beat-matched song mixes on its planned beat',
      () async {
        analyzer.matchBeats = true;
        engine.duration = const Duration(seconds: 200);
        setAutoMixEnabled(true);
        await _play();
        _playFrom(Duration.zero);
        await _playUntil(() => engine.queued != 0, const Duration(seconds: 60));
        expect(_mixAt, _near(const Duration(milliseconds: 195670)));
        expect(engine.mix!.start, const Duration(milliseconds: 170));
        expect(engine.trackSpeeds[engine.queued], closeTo(120 / 124, 1e-9));
      },
    );

    fakeTimeTest(
      'a seek into the last 150 s prepares and mixes on time',
      () async {
        engine.duration = const Duration(minutes: 4);
        setAutoMixEnabled(true);
        await _play();
        _playFrom(Duration.zero);
        await _wait(const Duration(seconds: 1));
        await handler.seek(const Duration(seconds: 200));
        await _playUntil(() => engine.queued != 0, const Duration(seconds: 5));
        expect(_mixAt, _near(const Duration(seconds: 235)));
      },
    );

    fakeTimeTest(
      'a seek back out of the last 150 s drops the mix until it returns',
      () async {
        engine.duration = const Duration(minutes: 4);
        setAutoMixEnabled(true);
        await _play();
        _playFrom(const Duration(seconds: 100));
        await waitUntil(() => engine.queued != 0);
        await handler.seek(const Duration(seconds: 30));
        await _wait(const Duration(seconds: 2));
        expect(engine.queued, 0);
        expect(analyzer.calls, hasLength(2));
        await handler.seek(const Duration(seconds: 88));
        await _wait();
        expect(analyzer.calls, hasLength(2));
        await _playUntil(() => engine.queued != 0, const Duration(seconds: 3));
        expect(analyzer.calls, hasLength(4));
        expect(_mixAt, _near(const Duration(seconds: 235)));
      },
    );

    fakeTimeTest('a mix after a beat-matched one starts on time', () async {
      analyzer.matchBeats = true;
      setAutoMixEnabled(true);
      await _play();
      _playFrom(Duration.zero);
      await waitUntil(() => engine.queued != 0);
      expect(_mixAt, _near(const Duration(milliseconds: 55670)));
      await _playUntil(
        () => engine.position >= _mixAt,
        const Duration(seconds: 60),
      );
      engine.startQueued();
      await waitUntil(() => _title == 'two');
      expect(handler.playbackState.value.speed, closeTo(120 / 124, 1e-9));
      // The second song recovers its tempo before its own mix is prepared.
      await _playUntil(() => engine.queued != 0, const Duration(seconds: 20));
      expect(handler.playbackState.value.speed, 1);
      expect(_mixAt, _near(const Duration(milliseconds: 55670)));
      expect(analyzer.calls, hasLength(4));
    });

    fakeTimeTest(
      'a queue edit before the last 150 s costs no preparation',
      () async {
        engine.duration = const Duration(minutes: 4);
        setAutoMixEnabled(true);
        await _play();
        _playFrom(Duration.zero);
        await _wait(const Duration(seconds: 10));
        await handler.enqueue(_four, playNext: true);
        await _wait(const Duration(seconds: 5));
        expect(analyzer.calls, isEmpty);
        await handler.seek(const Duration(seconds: 100));
        await waitUntil(() => _queued == '/four.flac');
        expect(analyzer.calls, ['/one.flac', '/four.flac']);
        expect(_mixAt, _near(const Duration(seconds: 235)));
      },
    );

    fakeTimeTest('repeat all prepares the wrap in the last 150 s', () async {
      engine.duration = const Duration(minutes: 4);
      setAutoMixEnabled(true);
      await handler.setRepeatMode(AudioServiceRepeatMode.all);
      await _play(testTracks.take(2).toList());
      await handler.skipToNext();
      _playFrom(const Duration(seconds: 60));
      await _wait(const Duration(seconds: 1));
      expect(analyzer.calls, isEmpty);
      await handler.seek(const Duration(seconds: 200));
      await waitUntil(() => _queued == '/one.flac');
      expect(analyzer.calls, ['/two.flac', '/one.flac']);
      engine.startQueued();
      await waitUntil(() => _title == 'one');
    });

    fakeTimeTest(
      'a next song that arrives before the last 150 s is mixed in',
      () async {
        engine.duration = const Duration(minutes: 4);
        final arrived = Completer<void>();
        musicPlayerRuntime.streamWhileArriving(
          '/two.flac',
          url: 'http://127.0.0.1:1/two.flac',
          done: arrived.future,
        );
        setAutoMixEnabled(true);
        await _play();
        _playFrom(const Duration(seconds: 10));
        await _wait(const Duration(seconds: 1));
        arrived.complete();
        await handler.seek(const Duration(seconds: 200));
        await waitUntil(() => _queued == '/two.flac');
      },
    );

    fakeTimeTest('a speed change times the queued fade again', () async {
      await _mixQueued();
      final fade = engine.mix!.fade;
      musicPlayerRuntime.configure(
        musicPlayerRuntime.settings.copyWith(playbackSpeed: 2),
      );
      addTearDown(
        () => musicPlayerRuntime.configure(
          musicPlayerRuntime.settings.copyWith(playbackSpeed: 1),
        ),
      );
      await waitUntil(
        () => engine.queued != 0 && engine.mix!.fade == fade * 0.5,
      );
      expect(_end, const Duration(minutes: 1));
    });
  });

  group('gapless', () {
    Future<void> queued([List<PlayableMedia> songs = testTracks]) async {
      await _play(songs);
      await handler.seek(const Duration(seconds: 45));
      await waitUntil(() => engine.queued != 0);
    }

    setUp(() => setGaplessEnabled(true));

    fakeTimeTest(
      'the next song loads before the end and starts on completion',
      () async {
        await queued();
        expect(_queued, '/two.flac');
        expect(engine.mix, isNull);
        expect(_title, 'one');
        engine.startQueued();
        await waitUntil(() => _title == 'two');
        expect(engine.count('play'), 1);
        expect(_isPlaying, isTrue);
        expect(handler.queue.value.map((item) => item.id), [
          'one',
          'two',
          'three',
        ]);
      },
    );

    fakeTimeTest('repeat all joins the last song to the first', () async {
      await handler.setRepeatMode(AudioServiceRepeatMode.all);
      await handler.setQueueAndPlay(testTracks, initialIndex: 2);
      await waitUntil(() => handler.mediaItem.value?.duration != null);
      await handler.seek(const Duration(seconds: 45));
      await waitUntil(() => _queued == '/one.flac');
      engine.startQueued();
      await waitUntil(() => _title == 'one');
    });

    fakeTimeTest(
      'Gapless playback is on by default and persists when turned off',
      () async {
        expect(const AppSettings().gaplessPlayback, isTrue);
        final off = const AppSettings().copyWith(gaplessPlayback: false);
        expect(AppSettings.fromJson(off.toJson()).gaplessPlayback, isFalse);
      },
    );

    fakeTimeTest(
      'a queue change drops the prepared song and its link',
      () async {
        await queued();
        await handler.setRepeatMode(AudioServiceRepeatMode.one);
        await waitUntil(() => engine.queued == 0);
        engine.end(engine.current);
        await waitUntil(() => engine.count('play') == 2);
        expect(_title, 'one');
        expect(_playing, '/one.flac');
        await _wait();
        expect(engine.queued, 0);
      },
    );

    fakeTimeTest('a queue edit replaces the queued song at once', () async {
      await queued();
      final stale = engine.queued;
      await handler.enqueue(testTracks[2], playNext: true);
      // Before any position tick could notice.
      await _wait(Duration.zero);
      expect(engine.queued, isNot(stale));
      await waitUntil(() => _queued == '/three.flac');
    });

    fakeTimeTest('turning gapless off drops the prepared song', () async {
      await queued();
      setGaplessEnabled(false);
      await waitUntil(() => engine.queued == 0);
      engine.end(engine.current);
      await waitUntil(() => _title == 'two');
      expect(_playing, '/two.flac');
      expect(engine.count('play'), 2);
    });

    fakeTimeTest('AutoMix replaces gapless playback', () async {
      await _mixQueued();
      expect(engine.mix!.fade, greaterThan(Duration.zero));
      await _wait();
      expect(engine.count('queue'), 1);
    });

    group('albums played straight through with AutoMix on', () {
      setUp(() => setAutoMixEnabled(true));

      fakeTimeTest(
        'the next track of the album plays gapless, unmixed',
        () async {
          await queued([_albumSong('a1', 1), _albumSong('a2', 2)]);
          expect(_queued, '/a2.flac');
          expect(engine.mix, isNull);
          expect(analyzer.calls, isEmpty);
          engine.startQueued();
          await waitUntil(() => _title == 'a2');
          expect(analyzer.calls, isEmpty);
          expect(engine.count('play'), 1);
        },
      );

      fakeTimeTest('a song out of album order is left to AutoMix', () async {
        await queued([_albumSong('a1', 1), _albumSong('a3', 3)]);
        expect(analyzer.calls, hasLength(2));
        expect(engine.mix!.fade, greaterThan(Duration.zero));
      });

      fakeTimeTest('turned off, AutoMix mixes the album as before', () async {
        setAutoMixAlbumsStraight(false);
        await queued([_albumSong('a1', 1), _albumSong('a2', 2)]);
        expect(analyzer.calls, hasLength(2));
        expect(engine.mix!.fade, greaterThan(Duration.zero));
      });

      fakeTimeTest(
        'turning it on drops a prepared mix for gapless playback',
        () async {
          setAutoMixAlbumsStraight(false);
          await queued([_albumSong('a1', 1), _albumSong('a2', 2)]);
          final mix = engine.queued;
          setAutoMixAlbumsStraight(true);
          await waitUntil(() => engine.queued != mix && engine.queued != 0);
          expect(_queued, '/a2.flac');
          expect(_end, isNull);
          expect(_title, 'a1');
        },
      );

      fakeTimeTest('the boundary after the album mixes again', () async {
        await queued([
          _albumSong('a1', 1),
          _albumSong('a2', 2),
          const PlayableMedia(
            id: 'other',
            source: '/other.flac',
            title: 'Other',
            artist: 'Someone',
            album: 'Another',
            trackNumber: 3,
          ),
        ]);
        engine.open(engine.queued);
        engine.startQueued();
        await waitUntil(() => _title == 'a2');
        await waitUntil(() => _queued == '/other.flac');
        expect(analyzer.calls, ['/a2.flac', '/other.flac']);
        expect(engine.mix!.fade, greaterThan(Duration.zero));
      });
    });

    fakeTimeTest(
      'a song far from its end does not load the next one',
      () async {
        await _play();
        await _wait();
        expect(engine.queued, 0);
        expect(engine.count('queue'), 0);
      },
    );

    fakeTimeTest('every tick close to the lead reads the position', () async {
      await _play();
      _playFrom(const Duration(seconds: 29));
      await handler.seek(const Duration(seconds: 29));
      await _wait(const Duration(milliseconds: 100));
      final before = engine.statusReads;
      await _wait();
      expect(engine.statusReads - before, greaterThanOrEqualTo(3));
      expect(engine.queued, 0);
      await _playUntil(() => engine.queued != 0, const Duration(seconds: 2));
    });
  });

  group('CUE tracks', () {
    /// A player that reads one sheet of three parts of [_cueAudio].
    Future<void> player({bool autoMix = false}) async {
      await _playerWith(
        PlaybackDependencies(
          parseCueSheet: (_) async => {
            'audio_path': _cueAudio,
            'tracks': [
              {'number': 1, 'start_sec': 0.0, 'end_sec': 200.0},
              {'number': 2, 'start_sec': 200.0, 'end_sec': 330.0},
              {'number': 3, 'start_sec': 330.0, 'end_sec': -1.0},
            ],
          },
        ),
        autoMix: autoMix,
        gapless: true,
      );
      engine.duration = const Duration(seconds: 330);
    }

    fakeTimeTest('the next part of the file plays on without a seek', () async {
      await player();
      await _play([_cueTrack(1), _cueTrack(2)]);
      expect(_playing, _cueAudio);
      await handler.seek(const Duration(seconds: 185));
      await _wait();
      // The same file goes on, so nothing is queued on the engine.
      expect(engine.queued, 0);
      final seeks = engine.count('seek');
      engine.position = const Duration(seconds: 200, milliseconds: 20);
      await waitUntil(() => _title == 'cue-2');
      expect(engine.count('play'), 1);
      expect(engine.count('queue'), 0);
      expect(engine.count('seek'), seeks);
      expect(_isPlaying, isTrue);
      expect(handler.mediaItem.value?.duration, const Duration(seconds: 130));
    });

    fakeTimeTest('the end of a part joins the next song natively', () async {
      await player(autoMix: true);
      await _play([_cueTrack(2), testTracks[1]]);
      await handler.seek(const Duration(seconds: 100));
      await waitUntil(() => engine.queued != 0);
      // A CUE track is never mixed: the join has no fade.
      expect(engine.mix!.fade, Duration.zero);
      expect(
        engine.mix!.start,
        Duration.zero,
        reason: 'two begins at its start',
      );
      expect(_end, const Duration(seconds: 330));
      expect(_queued, '/two.flac');
      expect(analyzer.calls, isEmpty);
      engine.startQueued();
      await waitUntil(() => _title == 'two');
      expect(engine.count('play'), 1);
    });

    fakeTimeTest('a song joins the first part of a file natively', () async {
      await player();
      await _play([testTracks.first, _cueTrack(1)]);
      engine.duration = const Duration(seconds: 330);
      await handler.seek(const Duration(seconds: 320));
      await waitUntil(() => _queued == _cueAudio);
      engine.startQueued();
      await waitUntil(() => _title == 'cue-1');
      expect(engine.count('play'), 1);
    });

    for (final timing in ['unread', 'arriving']) {
      for (final action in ['pause', 'stop', 'seek', 'Next', 'a queue item']) {
        Future<void> act() => switch (action) {
          'pause' => handler.pause(),
          'stop' => handler.stop(),
          'seek' => handler.seek(const Duration(seconds: 9)),
          'Next' => handler.skipToNext(),
          _ => handler.skipToQueueItem(2),
        };

        /// [title] has begun, and the action that met its start still counts.
        void expectApplied(String title) {
          expect(_isPlaying, action != 'pause' && action != 'stop');
          expect(_title, switch (action) {
            'stop' => null,
            'Next' when timing == 'arriving' => title,
            'Next' || 'a queue item' => 'three',
            _ => title,
          });
          if (action == 'pause') expect(engine.paused, isTrue);
          if (action == 'stop') expect(engine.current, 0);
        }

        fakeTimeTest('$action meets a join after a part, $timing', () async {
          await player();
          await _play([_cueTrack(2), testTracks[1], testTracks[2]]);
          await handler.seek(const Duration(seconds: 115));
          await waitUntil(() => engine.queued != 0);
          final next = engine.queued;
          engine.open(next, const Duration(minutes: 1));
          if (timing == 'unread') engine.begin(next);
          final done = act();
          if (timing == 'arriving' && engine.current != next) {
            engine.begin(next);
            engine.announce(join: true);
          }
          await _within(done);
          await _wait();
          expectApplied('two');
        });

        // No event tells of a part's start: its position has passed or not.
        if (timing == 'arriving') continue;
        fakeTimeTest('$action meets the next part of the file', () async {
          await player();
          await _play([_cueTrack(1), _cueTrack(2), testTracks[2]]);
          await handler.seek(const Duration(seconds: 199));
          await _wait();
          const past = Duration(seconds: 200, milliseconds: 20);
          engine.position = past;
          final done = act();
          await _within(done);
          await _wait();
          // The part shown when the action came is the one it applies to.
          expect(_title, switch (action) {
            'pause' || 'seek' => 'cue-1',
            'Next' => 'cue-2',
            'stop' => null,
            _ => 'three',
          });
          expect(_isPlaying, action != 'pause' && action != 'stop');
          if (action != 'pause') return;
          expect(engine.paused, isTrue);
          await _within(handler.play());
          await waitUntil(() => _title == 'cue-2');
          expect(_isPlaying, isTrue);
        });
      }
    }
  });

  // The player reads the engine's events every 40 ms, and its commands reach
  // the engine a moment later: a queued song can start just before, during or
  // just after an action that takes it back. The song that really started is
  // the current one then, and the action still counts.
  group('a start that meets', () {
    Future<void> gaplessQueued([List<PlayableMedia> songs = testTracks]) async {
      setGaplessEnabled(true);
      await _play(songs);
      await handler.seek(const Duration(seconds: 45));
      await waitUntil(() => engine.queued != 0);
      engine.open(engine.queued);
    }

    for (final (kind, join, queue) in [
      ('an AutoMix mix', false, _mixQueued),
      ('a gapless join', true, gaplessQueued),
    ]) {
      /// Runs [action] around the start of the queued song.
      Future<void> meet(String timing, Future<void> Function() action) async {
        final next = engine.queued;
        if (timing == 'unread') {
          engine.begin(next);
          final done = action();
          await _within(done);
          await _wait(const Duration(milliseconds: 40));
          engine.startDropped(next);
        } else {
          final current = engine.current;
          final done = action();
          if (timing == 'after') await _within(done);
          if (engine.current == current) {
            engine.begin(next);
            engine.announce(join: join);
          } else {
            engine.startDropped(next);
          }
          await _within(done);
        }
        await _wait();
      }

      for (final timing in ['unread', 'arriving', 'after']) {
        group('$kind, $timing,', () {
          fakeTimeTest('a pause', () async {
            await queue();
            await meet(timing, handler.pause);
            expect(_title, 'two');
            expect(_playing, '/two.flac');
            expect(_isPlaying, isFalse);
            expect(engine.paused, isTrue);
            expect(engine.queued, 0);
            // Play goes on with the same song, without loading it again.
            await _within(handler.play());
            expect(_isPlaying, isTrue);
            expect(engine.paused, isFalse);
            expect(engine.count('play'), 1);
            await handler.seek(const Duration(seconds: 45));
            await waitUntil(() => _queued == '/three.flac');
          });

          fakeTimeTest('the sleep timer', () async {
            await queue();
            await meet(timing, () async {
              handler.setSleepTimer(const Duration(milliseconds: 1));
              await _wait(const Duration(milliseconds: 1));
            });
            expect(_title, 'two');
            expect(_isPlaying, isFalse);
            expect(engine.paused, isTrue);
          });

          fakeTimeTest('a stop', () async {
            await queue();
            await meet(timing, handler.stop);
            expect(_title, isNull);
            expect(_isPlaying, isFalse);
            expect(engine.current, 0);
          });

          fakeTimeTest('a chosen queue item', () async {
            await queue();
            await meet(timing, () => handler.skipToQueueItem(2));
            expect(_title, 'three');
            expect(_playing, '/three.flac');
            expect(_isPlaying, isTrue);
            expect(handler.playbackState.value.queueIndex, 2);
          });

          fakeTimeTest('a new queue', () async {
            await queue();
            await meet(timing, () => handler.setQueueAndPlay([_four]));
            expect(_title, 'four');
            expect(_playing, '/four.flac');
            expect(_isPlaying, isTrue);
            expect(handler.queue.value.map((item) => item.id), ['four']);
          });

          fakeTimeTest('a seek', () async {
            await queue();
            await meet(timing, () => handler.seek(const Duration(seconds: 9)));
            expect(_title, 'two');
            expect(_playing, '/two.flac');
            expect(_isPlaying, isTrue);
            // The seek after the clear reached the engine before the start.
            if (timing != 'after') {
              expect(engine.position, const Duration(seconds: 9));
              expect(
                handler.playbackState.value.position,
                greaterThanOrEqualTo(const Duration(seconds: 9)),
              );
            }
            await handler.seek(const Duration(seconds: 45));
            await waitUntil(() => _queued == '/three.flac');
          });

          fakeTimeTest('Next', () async {
            await queue();
            await meet(timing, handler.skipToNext);
            // The song had begun when Next was pressed, or Next came first.
            final expected = timing == 'unread' ? 'three' : 'two';
            expect(_title, expected);
            expect(_playing, '/$expected.flac');
            expect(_isPlaying, isTrue);
          });

          fakeTimeTest('Previous', () async {
            await queue();
            await meet(timing, handler.skipToPrevious);
            final expected = timing == 'after' ? 'two' : 'one';
            expect(_title, expected);
            expect(_playing, '/$expected.flac');
            expect(_isPlaying, isTrue);
          });

          fakeTimeTest('Play next', () async {
            await queue();
            await meet(timing, () => handler.enqueue(_four, playNext: true));
            final queued = [for (final item in handler.queue.value) item.id];
            // Whichever comes first, the chosen song is the next one heard.
            if (timing == 'unread') {
              expect(_title, 'two');
              expect(queued, ['one', 'two', 'four', 'three']);
              expect(engine.count('play'), 1);
            } else {
              expect(_title, 'four');
              expect(_playing, '/four.flac');
              expect(queued, ['one', 'four', 'two', 'three']);
            }
            expect(_isPlaying, isTrue);
          });

          fakeTimeTest('the removal of that song', () async {
            await queue();
            final two = handler.queue.value[1];
            await meet(timing, () async => handler.removeQueuedItem(two));
            // A song that already plays is not removed.
            final expected = timing == 'unread' ? 'two' : 'three';
            expect(_title, expected);
            expect(_playing, '/$expected.flac');
            expect(_isPlaying, isTrue);
          });

          fakeTimeTest('the removal of that song, the last one', () async {
            await queue(testTracks.sublist(0, 2));
            final two = handler.queue.value[1];
            await meet(timing, () async => handler.removeQueuedItem(two));
            await handler.seek(const Duration(seconds: 9));
            await _within(handler.play());
            await _wait(const Duration(milliseconds: 100));
            // The song heard is the one shown, also where it was removed.
            expect(_playing, '/$_title.flac');
            expect(_isPlaying, isTrue);
            expect(engine.paused, isFalse);
          });

          fakeTimeTest('repeat one', () async {
            await queue();
            await meet(
              timing,
              () => handler.setRepeatMode(AudioServiceRepeatMode.one),
            );
            expect(_title, 'two');
            expect(_playing, '/two.flac');
            expect(_isPlaying, isTrue);
            await _wait();
            expect(engine.queued, 0);
          });

          fakeTimeTest('shuffle', () async {
            await queue();
            await meet(
              timing,
              () => handler.setShuffleMode(AudioServiceShuffleMode.all),
            );
            // Taken as heard before the new order, or after it where it is
            // no longer next.
            expect(_playing, '/$_title.flac');
            expect(_isPlaying, isTrue);
            final state = handler.playbackState.value;
            expect(handler.queue.value[state.queueIndex!].id, _title);
          });

          fakeTimeTest('the end-of-song sleep timer', () async {
            await queue();
            await meet(timing, () async => handler.setSleepTimerEndOfSong());
            expect(_title, 'two');
            expect(_isPlaying, isTrue);
            expect(handler.sleepAtEndOfSong, isTrue);
            engine.end(engine.current);
            await waitUntil(() => _title == 'three' && !_isPlaying);
          });

          fakeTimeTest('the setting turned off', () async {
            await queue();
            await meet(timing, () async {
              setAutoMixEnabled(false);
              setGaplessEnabled(false);
            });
            expect(_title, 'two');
            expect(_playing, '/two.flac');
            expect(_isPlaying, isTrue);
            expect(autoMixStatus.value, AutoMixStatus.idle);
          });

          for (final cause in ['a lost focus', 'unplugged headphones']) {
            fakeTimeTest(cause, () async {
              final session = _Session();
              addTearDown(session.dispose);
              await _playerWith(
                PlaybackDependencies(audioSession: session.get),
                autoMix: !join,
                gapless: join,
              );
              await queue();
              await meet(timing, () async {
                cause == 'a lost focus'
                    ? session.interruptions.add(
                        AudioInterruptionEvent(
                          true,
                          AudioInterruptionType.pause,
                        ),
                      )
                    : session.noisy.add(null);
                await _wait(const Duration(milliseconds: 1));
              });
              expect(_title, 'two');
              expect(_isPlaying, isFalse);
              expect(engine.paused, isTrue);
              if (cause != 'a lost focus') return;
              // Focus that comes back resumes the song that really plays.
              session.interruptions.add(
                AudioInterruptionEvent(false, AudioInterruptionType.pause),
              );
              await waitUntil(() => _isPlaying);
              expect(_title, 'two');
              expect(engine.count('play'), 1);
            });
          }

          fakeTimeTest('the last song moved next', () async {
            await queue();
            await meet(timing, () async => handler.moveQueueItem(2, 1));
            final order = [for (final item in handler.queue.value) item.id];
            expect(order, ['one', 'three', 'two']);
            expect(_isPlaying, isTrue);
            expect(_playing, '/$_title.flac');
            final index = handler.playbackState.value.queueIndex!;
            expect(order[index], _title);
          });

          fakeTimeTest('the songs after this one cleared', () async {
            await queue();
            final later = handler.queue.value.sublist(1);
            await meet(timing, () async => handler.removeQueuedItems(later));
            // A song that already plays stays; one removed first is stopped.
            final order = [for (final item in handler.queue.value) item.id];
            expect(order, timing == 'unread' ? ['one', 'two'] : ['one']);
            expect(_isPlaying, timing == 'unread');
            expect(order, contains(_title));
          });

          fakeTimeTest('another normalization', () async {
            await queue();
            await meet(timing, () async => handler.reapplyNormalization());
            expect(_title, 'two');
            expect(_playing, '/two.flac');
            expect(_isPlaying, isTrue);
            expect(engine.level(), 1);
          });

          fakeTimeTest('another tempo for this song', () async {
            final tempos = SongTempoStore(
              read: () async => null,
              write: (_) async {},
            );
            await _playerWith(
              PlaybackDependencies(songTempoStore: tempos),
              autoMix: !join,
              gapless: join,
            );
            await queue();
            final current = handler.mediaItem.value!.id;
            await meet(
              timing,
              () => handler.setSongTempo(const SongTempo(speed: 1.5)),
            );
            expect(_title, 'two');
            expect(_playing, '/two.flac');
            expect(_isPlaying, isTrue);
            // The tempo went to the song shown; the next one keeps its own.
            expect(current, 'one');
            expect(engine.speed, 1);
          });

          fakeTimeTest('the deletion of its file', () async {
            await queue();
            await meet(
              timing,
              () => handler.prepareSourceDeletion('/two.flac'),
            );
            if (timing == 'unread') {
              // The song that plays lets go of the file.
              expect(engine.current, 0);
              expect(_isPlaying, isFalse);
            }
            expect(_queued, isNot('/two.flac'));
          });

          fakeTimeTest(
            'a pause on the last song of a repeated queue',
            () async {
              await queue([_four, testTracks.first]);
              engine.startQueued();
              await waitUntil(() => _title == 'one');
              await handler.setRepeatMode(AudioServiceRepeatMode.all);
              engine.open(engine.current);
              await handler.seek(const Duration(seconds: 45));
              await waitUntil(() => _queued == '/four.flac');
              await meet(timing, handler.pause);
              expect(_title, 'four');
              expect(_isPlaying, isFalse);
              expect(engine.paused, isTrue);
              expect(handler.playbackState.value.queueIndex, 0);
            },
          );

          fakeTimeTest('shutdown', () async {
            await queue();
            await meet(timing, handler.dispose);
            expect(engine.current, 0);
          });
        });
      }
    }
  });

  // Every case here ends within the 2 s of [waitUntil], or the time named.
  group('failures', () {
    fakeTimeTest(
      'a queued song that breaks leaves the current one whole, then reports '
      'itself',
      () async {
        final folder = Directory.systemTemp.createTempSync('broken-song-');
        addTearDown(() => folder.deleteSync(recursive: true));
        final broken = File('${folder.path}/broken.flac')
          ..writeAsStringSync('not audio');
        await _mixQueued([
          testTracks.first,
          PlayableMedia(
            id: 'broken',
            source: broken.path,
            title: 'Broken',
            artist: 'Artist',
          ),
          testTracks[2],
        ]);
        final current = engine.current;
        final notices = <String>[];
        final listening = musicPlayerRuntime.unplayableSongs.listen(
          (song) => notices.add('${song.format} ${song.skipped}'),
        );
        addTearDown(listening.cancel);
        engine.failures[broken.path] = -11;
        engine.opens = false;
        engine.fail(engine.queued, -11);
        await _wait();
        expect(engine.current, current);
        expect(_end, isNull);
        expect(_title, 'one');
        expect(_isPlaying, isTrue);
        expect(notices, isEmpty);
        engine.opens = true;
        engine.end(current);
        // Then the message, and the good song after it.
        await _playUntil(
          () => _title == 'three' && _isPlaying,
          const Duration(seconds: 20),
        );
        expect(notices, ['FLAC true']);
      },
    );

    fakeTimeTest('a next song missing at preparation is not queued', () async {
      engine.failures['/two.flac'] = -2;
      setAutoMixEnabled(true);
      await _playNearTheEnd();
      await waitUntil(() => engine.count('probe') == 1);
      await _wait();
      expect(engine.queued, 0);
      expect(engine.trackEnds, isEmpty);
      expect(_title, 'one');
      expect(_isPlaying, isTrue);
      expect(autoMixPreparing.value, isFalse);
    });

    fakeTimeTest('a queue the engine refuses changes nothing', () async {
      engine.queueError = StateError('refused');
      setAutoMixEnabled(true);
      await _playNearTheEnd();
      await waitUntil(() => engine.count('queue') == 1);
      await _wait();
      expect(engine.queued, 0);
      expect(_end, isNull);
      expect(_isPlaying, isTrue);
      expect(autoMixStatus.value, AutoMixStatus.idle);
    });

    for (final action in ['pause', 'seek', 'skip', 'stop']) {
      fakeTimeTest('$action works while the next song hangs opening', () async {
        engine.probing = Completer<void>();
        addTearDown(() => engine.probing?.complete());
        setAutoMixEnabled(true);
        await _play();
        await waitUntil(() => engine.count('probe') == 1);
        final done = switch (action) {
          'pause' => handler.pause(),
          'seek' => handler.seek(const Duration(seconds: 10)),
          'skip' => handler.skipToNext(),
          _ => handler.stop(),
        };
        await _within(done);
        if (action == 'skip') expect(_title, 'two');
        if (action == 'seek') {
          expect(engine.position, const Duration(seconds: 10));
        }
      });

      fakeTimeTest('$action works while a started mix stalls', () async {
        await _startMix();
        // The engine sends nothing more and its position stands still.
        await _wait(const Duration(seconds: 1));
        final done = switch (action) {
          'pause' => handler.pause(),
          'seek' => handler.seek(const Duration(seconds: 10)),
          'skip' => handler.skipToNext(),
          _ => handler.stop(),
        };
        await _within(done);
        expect(engine.count('finishFade'), 1);
        expect(autoMixStatus.value, AutoMixStatus.idle);
        if (action == 'skip') expect(_title, 'three');
      });

      fakeTimeTest(
        '$action works when the song ended and the queued one hangs',
        () async {
          await _mixQueued();
          engine.end(engine.current);
          await _wait();
          expect(_title, 'one');
          final done = switch (action) {
            'pause' => handler.pause(),
            'seek' => handler.seek(const Duration(seconds: 10)),
            'skip' => handler.skipToNext(),
            _ => handler.stop(),
          };
          await _within(done);
          await _wait();
          expect(autoMixStatus.value, AutoMixStatus.idle);
          if (action == 'skip') expect(_playing, '/two.flac');
          if (action == 'pause') {
            expect(_isPlaying, isFalse);
            expect(engine.current == 0 || engine.paused, isTrue);
          }
          if (action == 'seek') expect(_isPlaying, isTrue);
          if (action == 'stop') expect(engine.current, 0);
        },
      );
    }

    fakeTimeTest('an incoming song that drops mid-fade pauses', () async {
      await _startMix();
      engine.fail(engine.current, -5);
      await waitUntil(() => !_isPlaying || _title == 'three');
      await _wait(const Duration(seconds: 8));
      expect(autoMixStatus.value, AutoMixStatus.idle);
    });

    fakeTimeTest('rapid queue edits queue only the song now next', () async {
      await _mixQueued();
      final edits = [
        handler.enqueue(testTracks[2], playNext: true),
        handler.enqueue(_four, playNext: true),
        handler.enqueue(testTracks[1], playNext: true),
        handler.enqueue(_four, playNext: true),
      ];
      await _within(Future.wait(edits));
      await waitUntil(() => _queued == '/four.flac');
      await _wait(const Duration(seconds: 1));
      expect(_queued, '/four.flac');
      engine.startQueued();
      await waitUntil(() => _title == 'four');
    });

    for (final (name, started) in [('queued', false), ('running', true)]) {
      fakeTimeTest('shutdown with a mix $name leaves nothing behind', () async {
        await _mixQueued();
        if (started) {
          engine.startQueued();
          await waitUntil(() => _title == 'two');
        }
        await _within(handler.dispose());
        expect(engine.current, 0);
        expect(engine.queued, 0);
        expect(autoMixStatus.value, AutoMixStatus.idle);
      });
    }
  });
}
