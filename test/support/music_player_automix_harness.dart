import 'dart:async';
import 'dart:io';
import 'dart:typed_data';

import 'package:audio_service/audio_service.dart';
import 'package:mornye/services/ffaudio_playback_deck.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:mornye/services/automix_analysis.dart';
import 'package:mornye/services/autoplay_history.dart';
import 'package:mornye/services/automix_analyzer.dart';
import 'package:mornye/services/music_player_service.dart';
import 'package:mornye/services/music_haptics.dart';
import 'package:mornye/services/playback_deck.dart';
import 'package:mornye/services/playback_notification.dart';
import 'package:mornye/models/automix_options.dart';
import 'package:mornye/services/automix_effect_renderer.dart';
import 'package:mornye/services/automix_status.dart';

import 'ffaudio_engine_fake.dart';
import 'virtual_time.dart';

class FakeEffectRenderer extends AutoMixEffectRenderer {
  final tails = <RenderedMixTail>[];
  final bassHandoffs = <bool>[];
  bool fail = false;

  @override
  Future<RenderedMixTail?> render(
    String path, {
    required Duration start,
    required Duration duration,
    required AutoMixOptions options,
    bool bassHandoff = false,
  }) async {
    bassHandoffs.add(bassHandoff);
    if (fail) return null;
    final work = await Directory.systemTemp.createTemp('fake-mix-tail-');
    final tail = RenderedMixTail(work, '${work.path}/tail.wav');
    tails.add(tail);
    return tail;
  }
}

class FakeAutoMixAnalyzer extends AutoMixAnalyzer {
  final calls = <String>[];
  Completer<AutoMixBeatGrid?>? pending;
  bool matchBeats = false;
  double confidence = 0.9;

  @override
  Future<AutoMixBeatGrid?> analyze(String path, {double offset = 0}) async {
    calls.add(path);
    if (matchBeats) {
      return AutoMixBeatGrid(
        bpm: offset > 0 ? 120 : 124,
        phase: 0.17,
        confidence: confidence,
        firstSound: 0.1,
      );
    }
    return pending?.future;
  }
}

class FakeHapticsAnalyzer extends MusicHapticsAnalyzer {
  final paths = <String>[];

  @override
  Future<HapticTrack?> analyze(String path) async {
    paths.add(path);
    return HapticTrack(
      Int32List.fromList(List.generate(20, (index) => (index + 1) * 150)),
      Uint8List.fromList(List.filled(20, 255)),
      Uint8List(20),
    );
  }
}

/// The players behind the decks of a test: what each was asked to do, what it
/// holds, and the replies and failures a test stages. Its decks stand in for
/// the FFaudio decks ([PlaybackDependencies.debugDeck]), one player each.
class AudioNative {
  AudioNative([this.newClock = Stopwatch.new]);

  /// Times mix and effect decks.
  final Stopwatch Function() newClock;
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final calls = <(String, String, Map<Object?, Object?>)>[];
  final positions = <String, int>{};
  final live = <String>{};
  final playing = <String>{};
  final sources = <String, String>{};
  final sourceContents = <String, String>{};
  final preparedContents = <String, String>{};
  final sourceGates = <String, Completer<void>>{};
  final releases = <String, int>{};
  final sourceFailures = <String>{};
  final resumeFailures = <String>{};
  bool failResumeMethod = false;
  final resumedSources = <String>[];
  Completer<void>? resumeGate;
  final resumeGates = <String, Completer<void>>{};
  final stalled = <String>{};
  final clocks = <String, Stopwatch>{};
  final rates = <String, double>{};
  final ignoredSeeks = <String>{};
  final missingPositions = <String>{};
  final positionReplies = <String, Completer<int?>>{};

  /// Song lengths in milliseconds by source; a minute otherwise.
  final durations = <String, int>{};

  /// The position of every playing deck at the moment each deck resumed.
  final positionsAtResume = <String, Map<String, int>>{};
  bool emitsDuration = true;
  final _decks = <String, _NativeDeck>{};

  Future<void> complete(String id) => event(id, 'audio.onComplete');

  int currentPosition(String id) =>
      (positions[id] ?? 0) +
      (stalled.contains(id)
          ? 0
          : ((clocks[id]?.elapsedMilliseconds ?? 0) * (rates[id] ?? 1))
                .round());

  PlaybackDeck createDeck(String id) => _decks[id] = _NativeDeck(this, id);

  /// Makes this test's players use these decks.
  void install() {
    PlaybackDependencies.debugDeck = createDeck;
    addTearDown(() => PlaybackDependencies.debugDeck = null);
  }

  Future<Object?> _invoke(
    String id,
    String method, [
    Map<String, Object?> arguments = const {},
  ]) async {
    final args = <Object?, Object?>{'playerId': id, ...arguments};
    calls.add((id, method, args));
    switch (method) {
      case 'create':
        live.add(id);
        positions[id] = 0;
      case 'setSourceUrl':
        final source = args['url']! as String;
        final released = releases[id];
        await sourceGates[source]?.future;
        // A release meanwhile reset the player and its old prepare.
        if (releases[id] != released) return null;
        if (sourceFailures.contains(source)) {
          unawaited(error(id));
          return null;
        }
        // Android caches equal URLs, including recycled SAF descriptors.
        if (sources[id] != source) {
          sources[id] = source;
          preparedContents[id] = sourceContents[source] ?? source;
        }
        unawaited(event(id, 'audio.onPrepared', true));
        if (emitsDuration) {
          unawaited(event(id, 'audio.onDuration', durations[source] ?? 60000));
        }
      case 'seek':
        if (!ignoredSeeks.contains(id)) {
          positions[id] = args['position']! as int;
          clocks[id]?.reset();
        }
        unawaited(event(id, 'audio.onSeekComplete'));
      case 'setPlaybackRate':
        positions[id] = currentPosition(id);
        clocks[id]?.reset();
        rates[id] = (args['playbackRate']! as num).toDouble();
      case 'resume':
        await resumeGate?.future;
        await resumeGates[id]?.future;
        if (failResumeMethod) {
          throw PlatformException(code: 'AndroidAudioError');
        }
        if (resumeFailures.contains(id)) {
          await error(id);
          return null;
        }
        positionsAtResume[id] = {
          for (final other in playing) other: currentPosition(other),
        };
        playing.add(id);
        resumedSources.add(sources[id]!);
        if (id.startsWith('music-mix-') || id.startsWith('music-effect-')) {
          clocks[id] = newClock()..start();
        }
      case 'pause' || 'stop':
        playing.remove(id);
        clocks[id]?.stop();
      case 'release':
        releases[id] = (releases[id] ?? 0) + 1;
        playing.remove(id);
        sources.remove(id);
        preparedContents.remove(id);
      case 'dispose':
        playing.remove(id);
        live.remove(id);
      case 'getDuration':
        return durations[sources[id]] ?? 60000;
      case 'getCurrentPosition':
        if (positionReplies[id] case final reply?) return reply.future;
        if (missingPositions.contains(id)) return null;
        return currentPosition(id);
    }
    return null;
  }

  Future<void> event(String id, String name, [Object? value]) async {
    _decks[id]?._onEvent(name, value);
  }

  Future<void> error(String id, {String details = 'MEDIA_ERROR_SYSTEM'}) async {
    _decks[id]?._onError(
      PlatformException(
        code: 'AndroidAudioError',
        message: 'Audio output failed',
        details: details,
      ),
    );
  }

  String get prepared => live.singleWhere((id) => id != 'music-player');

  double? lastVolume(String id) =>
      calls
              .where((call) => call.$1 == id && call.$2 == 'setVolume')
              .lastOrNull
              ?.$3['volume']
          as double?;
}

/// A deck with a player of its own in [AudioNative]: it prepares, seeks and
/// reports the way a platform player does, so that two decks can sound at once
/// and a test decides when each reply arrives. It queues nothing and applies
/// no equalizer or pitch.
class _NativeDeck implements PlaybackDeck {
  _NativeDeck(this._native, this.id) {
    playbackOutputVolume.addListener(_outputVolumeChanged);
    playbackSpeed.addListener(_speedChanged);
    _created = _native._invoke(id, 'create');
  }

  final AudioNative _native;
  final String id;
  late final Future<Object?> _created;
  final _replies = StreamController<String>.broadcast();
  final _states = StreamController<PlaybackDeckState>.broadcast();
  final _durations = StreamController<Duration>.broadcast();
  final _positions = StreamController<Duration>.broadcast();
  final _completions = StreamController<void>.broadcast();
  PlaybackDeckState _state = PlaybackDeckState.stopped;
  ({Object error, StackTrace stackTrace})? _failure;
  Completer<void>? _preparation;
  Duration? _interval;
  bool Function()? _wanted;
  Timer? _timer;
  bool _polling = false;
  bool _disposed = false;
  double _gain = 1;
  double _rate = 1;
  double _rateSent = 1;

  Future<Object?> _send(
    String method, [
    Map<String, Object?> arguments = const {},
  ]) async {
    await _created;
    return _native._invoke(id, method, arguments);
  }

  /// Sends [method] and waits for the player's [reply] as well.
  Future<void> _request(
    String reply,
    String method,
    Map<String, Object?> arguments,
  ) async {
    await _created;
    final replied = _replies.stream
        .firstWhere((name) => name == reply)
        .timeout(const Duration(seconds: 30));
    await Future.wait([_native._invoke(id, method, arguments), replied]);
  }

  void _onEvent(String name, Object? value) {
    if (_disposed) return;
    switch (name) {
      case 'audio.onDuration':
        _durations.add(Duration(milliseconds: value! as int));
      case 'audio.onComplete':
        _setState(PlaybackDeckState.completed);
        _completions.add(null);
        unawaited(_stopUpdates());
      default:
        _replies.add(name);
    }
  }

  void _onError(Object error) {
    if (_disposed) return;
    _failure = (error: error, stackTrace: StackTrace.current);
    _states.addError(error);
    _replies.addError(error);
  }

  void _setState(PlaybackDeckState value) {
    _state = value;
    if (!_disposed) _states.add(value);
  }

  void _throwFailure() {
    if (_failure case final failure?) {
      Error.throwWithStackTrace(failure.error, failure.stackTrace);
    }
  }

  Future<void> _publish() async {
    final position = await getCurrentPosition();
    if (position != null && _interval != null && !_disposed) {
      _positions.add(position);
    }
  }

  Future<void> _stopUpdates() async {
    _timer?.cancel();
    await _publish();
  }

  @override
  PlaybackDeckState get state => _state;
  @override
  PlaybackTempoSupport get tempoSupport => PlaybackTempoSupport.speedOnly;
  @override
  bool get needsSourceReload => false;
  @override
  Stream<PlaybackDeckState> get onPlayerStateChanged => _states.stream;
  @override
  Stream<Duration> get onDurationChanged => _durations.stream;
  @override
  Stream<Duration> get onPositionChanged => _positions.stream;
  @override
  Stream<void> get onPlayerComplete => _completions.stream;

  @override
  void startPositionUpdates(Duration interval, {bool Function()? wanted}) {
    _interval = interval;
    _wanted = wanted;
    _timer?.cancel();
  }

  @override
  Future<void> configureOutput() async {
    await _send('setReleaseMode');
  }

  @override
  Future<void> setVolume(double volume) async {
    _gain = volume;
    await _send('setVolume', {
      'volume': _gain.clamp(0.0, 1.0) * playbackOutputVolume.value,
    });
  }

  void _outputVolumeChanged() => unawaited(setVolume(_gain));

  @override
  Future<void> setPlaybackRate(double rate) async {
    _rate = rate;
    _rateSent = _rate * playbackSpeed.value;
    await _send('setPlaybackRate', {'playbackRate': _rateSent});
  }

  void _speedChanged() => unawaited(setPlaybackRate(_rate));

  @override
  Future<void> setNetworkSource(String url, {bool arriving = false}) =>
      _load(url);

  @override
  Future<void> setFileSource(String path) => _load(path);

  Future<void> _load(String source) async {
    await stop();
    await _release();
    if (_rateSent != _rate * playbackSpeed.value) await setPlaybackRate(_rate);
    _failure = null;
    final abandoned = _preparation = Completer<void>();
    try {
      await Future.any([
        _request('audio.onPrepared', 'setSourceUrl', {
          'url': source,
        }).then((_) => _publish()),
        abandoned.future,
      ]);
    } finally {
      if (identical(_preparation, abandoned)) _preparation = null;
    }
  }

  Future<void> _release() async {
    await stop();
    await _send('release');
  }

  @override
  Future<void> cancelPreparation() async {
    final preparation = _preparation;
    if (preparation == null) return;
    _preparation = null;
    preparation.complete();
    await _release();
  }

  @override
  Future<void> resume() async {
    _throwFailure();
    await _send('resume');
    _setState(PlaybackDeckState.playing);
    if (_interval case final interval?) {
      _timer?.cancel();
      _timer = Timer.periodic(interval, (_) async {
        if (_polling || !(_wanted?.call() ?? true)) return;
        _polling = true;
        try {
          await _publish();
        } finally {
          _polling = false;
        }
      });
    }
    _throwFailure();
  }

  @override
  Future<void> pause() async {
    await _send('pause');
    _setState(PlaybackDeckState.paused);
    await _stopUpdates();
  }

  @override
  Future<void> seek(Duration position) async {
    await _request('audio.onSeekComplete', 'seek', {
      'position': position.inMilliseconds,
    });
    await _publish();
  }

  @override
  Future<void> stop() async {
    await _send('stop');
    _setState(PlaybackDeckState.stopped);
    await _stopUpdates();
  }

  @override
  Future<bool> setNextDeck(PlaybackDeck? next) async => false;

  @override
  Future<Duration?> getCurrentPosition() async {
    final position = await _send('getCurrentPosition') as int?;
    return position == null ? null : Duration(milliseconds: position);
  }

  @override
  Future<Duration?> getDuration() async {
    final duration = await _send('getDuration') as int?;
    return duration == null ? null : Duration(milliseconds: duration);
  }

  @override
  Future<void> dispose() async {
    if (_disposed) return;
    playbackOutputVolume.removeListener(_outputVolumeChanged);
    playbackSpeed.removeListener(_speedChanged);
    await stop();
    _disposed = true;
    _timer?.cancel();
    await _release();
    _state = PlaybackDeckState.disposed;
    await _send('dispose');
    await _states.close();
    await _durations.close();
    await _positions.close();
    await _completions.close();
  }
}

const testTracks = [
  PlayableMedia(id: 'one', source: '/one.flac', title: 'One', artist: 'Artist'),
  PlayableMedia(id: 'two', source: '/two.flac', title: 'Two', artist: 'Artist'),
  PlayableMedia(
    id: 'three',
    source: '/three.flac',
    title: 'Three',
    artist: 'Artist',
  ),
];

Future<void> waitUntil(bool Function() ready) async {
  for (var i = 0; i < 100; i++) {
    if (ready()) return;
    await Future<void>.delayed(const Duration(milliseconds: 20));
  }
  fail('Playback did not reach the expected state');
}

void configurePlaybackNotification({
  required PlaybackNotification presentation,
  required Future<bool> Function(MediaItem) toggleFavorite,
}) => musicPlayerRuntime.configureNotification(
  presentation: presentation,
  toggleFavorite: toggleFavorite,
);

void setPlaybackAutomationOptions({
  required bool enabled,
  required bool pauseOnMute,
  required bool playOnHeadphonesConnected,
}) => musicPlayerRuntime.configure(
  musicPlayerRuntime.settings.copyWith(
    playerMode: enabled ? 'internal' : 'external',
    pauseOnMute: pauseOnMute,
    headphoneResume: playOnHeadphonesConnected ? 'always' : 'off',
  ),
);

void setAutoMixEnabled(bool enabled) => musicPlayerRuntime.configure(
  musicPlayerRuntime.settings.copyWith(autoMix: enabled),
);

void setAutoMixOptions(AutoMixOptions options) => musicPlayerRuntime.configure(
  musicPlayerRuntime.settings.copyWith(
    autoMixDuration: options.durationSeconds,
    autoMixEffect: options.effect,
    autoMixSpeed: options.speed,
    autoMixPitch: options.pitchSemitones,
    autoMixEcho: options.echo,
    autoMixLowPass: options.lowPass,
    autoMixMatching: options.matching,
  ),
);

void setAutoMixAlbumsStraight(bool enabled) => musicPlayerRuntime.configure(
  musicPlayerRuntime.settings.copyWith(autoMixAlbumsStraight: enabled),
);

void setGaplessEnabled(bool enabled) => musicPlayerRuntime.configure(
  musicPlayerRuntime.settings.copyWith(gaplessPlayback: enabled),
);

void setAutoplayEnabled(bool enabled, {bool includeLocal = true}) =>
    musicPlayerRuntime.configure(
      musicPlayerRuntime.settings.copyWith(
        autoplay: enabled,
        localLibraryEnabled: includeLocal,
      ),
    );

// The player under test and its fakes, rebuilt for every test by the setUp
// that [setUpMusicPlayerHarness] registers.
late AudioNative native;
late FakeAutoMixAnalyzer analyzer;
late FakeEffectRenderer effectRenderer;
late MusicPlayerHandler handler;
late AutoplayLibraryLoader autoplayLoader;
late FakeHapticsAnalyzer hapticsAnalyzer;
late List<String?> hapticSongs;
late VirtualTime time;

/// The engine of the run [setUpMusicPlayerHarness] set up with `ffaudio`.
late FFaudioEngineFake engine;

void _setUpPlayer({required bool ffaudio}) {
  musicPlayerRuntime.configure(
    musicPlayerRuntime.settings.copyWith(
      musicHaptics: false,
      autoplayRandomness: 0,
    ),
  );
  setPlaybackAutomationOptions(
    enabled: true,
    pauseOnMute: false,
    playOnHeadphonesConnected: false,
  );
  setAutoMixEnabled(false);
  setAutoMixOptions(const AutoMixOptions());
  setAutoMixAlbumsStraight(true);
  // Gapless tests opt in; others keep the ordinary transition.
  setGaplessEnabled(false);
  setAutoplayEnabled(false);
  native = AudioNative(time.stopwatch);
  // With `ffaudio` the player makes its own decks, on [engine].
  if (!ffaudio) native.install();
  analyzer = FakeAutoMixAnalyzer();
  effectRenderer = FakeEffectRenderer();
  autoplayLoader = (_) async => testTracks;
  hapticsAnalyzer = FakeHapticsAnalyzer();
  hapticSongs = [];
  handler = MusicPlayerHandler(
    autoMixAnalyzer: analyzer,
    autoMixEffectRenderer: effectRenderer,
    autoplayLibraryLoader: (seed) => autoplayLoader(seed),
    autoplayHistory: AutoplayHistory(
      read: () async => null,
      write: (_) async {},
    ),
    hapticsAnalyzer: hapticsAnalyzer,
    hapticPulse: (_, _) async => hapticSongs.add(handler.mediaItem.value?.id),
  );
}

/// Registers the shared player setUp and tearDown in the calling `main`.
void setUpMusicPlayerHarness({bool ffaudio = false}) {
  TestWidgetsFlutterBinding.ensureInitialized();
  SharedPreferences.setMockInitialValues({});

  setUp(() {
    if (ffaudio) {
      engine = FFaudioEngineFake()..duration = const Duration(minutes: 1);
      FFaudioPlaybackDeck.debugEngine = engine;
      addTearDown(() => FFaudioPlaybackDeck.debugEngine = null);
    }
    time = VirtualTime();
    autoMixStopwatch = time.stopwatch;
    addTearDown(() => autoMixStopwatch = Stopwatch.new);
    // Timers follow the zone of the listener that creates them, so the player
    // is built in the zone that fakeTimeTest can switch to virtual time.
    time.zone.run(() => _setUpPlayer(ffaudio: ffaudio));
  });

  tearDown(() async {
    await handler.dispose();
    configurePlaybackNotification(
      presentation: const PlaybackNotification(),
      toggleFavorite: (_) async => false,
    );
    analyzer.pending?.complete(null);
    setAutoMixEnabled(false);
    setAutoplayEnabled(false);
    await Future<void>.delayed(const Duration(milliseconds: 30));
    expect(native.live, isEmpty);
    expect(native.playing, isEmpty);
    expect(autoMixStatus.value, AutoMixStatus.idle);
    if (ffaudio) {
      expect(engine.current, 0);
      expect(engine.queued, 0);
    }
    for (final tail in effectRenderer.tails) {
      expect(await tail.directory.exists(), isFalse);
    }
  });
}

/// A test whose waits (fades, readiness checks, waits for nothing to
/// happen) run on virtual time instead of the wall clock.
void fakeTimeTest(String description, Future<void> Function() body) =>
    test(description, () => time.run(body));
