import 'dart:async';
import 'dart:math' as math;

import 'package:ffmpeg_kit_flutter_new_audio/ffaudio.dart';
import 'package:flutter/foundation.dart';
import 'package:mornye/services/playback_deck.dart';
import 'package:mornye/services/playback_equalizer.dart';
import 'package:mornye/utils/logger.dart';

final _log = AppLogger('FFaudioDeck');

/// Gives the loopback address of an https source, which the engine can not
/// open itself. A [slot] keeps one address at a time.
typedef HttpsRelay = Future<Uri> Function(String slot, Uri url);

/// [settings] ([EqualizerSettings.toNative]) as the engine takes them, with the
/// limits of the Media3 engine; null for band lists it refuses.
List<double>? engineEqualizer(Map<String, Object?> settings) {
  double number(String key, double fallback, double min, double max) {
    final value = settings[key];
    return value is num && value.isFinite
        ? value.toDouble().clamp(min, max)
        : fallback;
  }

  if (settings['enabled'] != true) {
    return const [0, 0, 0, 0, 10, 150, -18, 3, 1, 1, 0];
  }
  List<double>? numbers(Object? list) =>
      list is List && list.every((value) => value is num && value.isFinite)
      ? [for (final value in list) (value as num).toDouble()]
      : null;
  final frequencies = numbers(settings['frequencies']);
  final gains = numbers(settings['gains']);
  if (frequencies == null ||
      gains == null ||
      frequencies.length != gains.length ||
      !const [5, 10, 15, 31].contains(gains.length) ||
      gains.any((gain) => gain.abs() > 24)) {
    return null;
  }
  for (var i = 0; i < frequencies.length; i++) {
    if (frequencies[i] <= (i == 0 ? 0 : frequencies[i - 1])) return null;
  }
  final filters = settings['filters'];
  final bands = <double>[];
  if (filters == null) {
    for (var i = 0; i < gains.length; i++) {
      bands.addAll([0, frequencies[i], gains[i], 1]);
    }
  } else {
    if (filters is! List || filters.length > 20) return null;
    for (final filter in filters) {
      if (filter is! Map) return null;
      final type = const [
        'peak',
        'lowshelf',
        'highshelf',
      ].indexOf('${filter['type']}');
      final values = numbers([
        filter['frequency'],
        filter['gain'],
        filter['q'],
      ]);
      if (type < 0 || values == null) return null;
      final [frequency, gain, q] = values;
      if (frequency < 10 ||
          frequency > 24000 ||
          gain.abs() > 24 ||
          q < .05 ||
          q > 40) {
        return null;
      }
      bands.addAll([type.toDouble(), frequency, gain, q]);
    }
  }
  return [
    1,
    number('inputGain', 0, -48, 12),
    number('balance', 0, -1, 1),
    settings['compressor'] == true ? 1 : 0,
    number('attack', 10, 1, 100),
    number('release', 150, 20, 1000),
    number('threshold', -18, -60, 0),
    number('ratio', 3, 1, 20),
    settings['limiter'] == false ? 0 : 1,
    filters == null ? 0 : 1,
    bands.length / 4,
    ...bands,
  ];
}

/// A [PlaybackDeck] on the FFaudio engine, which plays one track at a time.
///
/// The engine belongs to the deck that loaded last. The deck that loses it is
/// parked: it keeps its position, reports a pause and sets
/// [needsSourceReload], so its owner loads it again, from a fresh lease,
/// before it plays. Nothing is reopened from a remembered descriptor number.
class FFaudioPlaybackDeck implements MixingPlaybackDeck {
  FFaudioPlaybackDeck({
    required this.playerId,
    FFaudioEngine? engine,
    this.relay,
    this.secondary = false,
  }) : _engine = engine ?? debugEngine ?? FFaudioEngine.instance {
    playbackOutputVolume.addListener(_applyVolume);
    playbackSpeed.addListener(_applySpeed);
    playbackPitch.addListener(_applySpeed);
    playbackEqualizer.addListener(_applyEqualizer);
    playbackSkipSilence.addListener(_applySkipSilence);
    playbackSpatialAudio.addListener(_applySpatialAudio);
  }

  /// Stands in for the native engine in decks the player makes itself.
  @visibleForTesting
  static FFaudioEngine? debugEngine;

  /// The deck each engine plays for.
  static final _owners = Expando<FFaudioPlaybackDeck>();

  final String playerId;
  final HttpsRelay? relay;

  /// A second deck for a mix or a gapless handover. The engine has one player,
  /// so it must not take it from the song that is playing: loading throws.
  final bool secondary;

  final FFaudioEngine _engine;
  final _states = StreamController<PlaybackDeckState>.broadcast();
  final _durations = StreamController<Duration>.broadcast();
  final _positions = StreamController<Duration>.broadcast();
  final _completions = StreamController<void>.broadcast();
  StreamSubscription<FFaudioEvent>? _events;

  PlaybackDeckState _state = PlaybackDeckState.stopped;
  String? _source;

  /// Changes with every source and every stop; late results compare it.
  int _token = 0;

  /// The engine's track, 0 when this deck has none.
  int _handle = 0;
  Completer<void>? _loading;
  _Queued? _queued;

  /// Queued tracks that were taken back and may be starting all the same: the
  /// engine carries out its commands a moment later.
  final _dropped = <_Queued>[];

  /// The current track ended and the queued one has not started yet.
  bool _awaitingQueued = false;
  Duration? _duration;

  /// The position while the engine holds no track of this deck.
  Duration _position = Duration.zero;

  /// The position last read from the engine for [_handle].
  ({int handle, Duration position})? _read;

  /// The engine counts a position through a changing tempo, and corrects the
  /// count by some tens of milliseconds when the tempo is normal again. A step
  /// back no larger than this is that correction: the position waits.
  static const _correction = Duration(milliseconds: 100);
  ({Object error, StackTrace stackTrace})? _failure;
  bool _needsReload = false;
  int _relaySlot = 0;
  double _gain = 1;
  double _rate = 1;
  Timer? _positionTimer;
  Duration? _positionInterval;
  bool Function()? _positionWanted;
  bool _disposed = false;

  bool get _owns => identical(_owners[_engine], this);

  @override
  PlaybackDeckState get state => _state;
  @override
  bool get isDirect => false;
  @override
  PlaybackTempoSupport get tempoSupport => PlaybackTempoSupport.full;
  @override
  bool get needsSourceReload => _needsReload;
  @override
  bool get canQueueNextSource =>
      !_disposed && _owns && _handle != 0 && _loading == null;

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
    _positionInterval = interval;
    _positionWanted = wanted;
    _positionTimer?.cancel();
    _positionTimer = null;
    _syncPositionTimer();
  }

  /// Positions are read only while playing.
  void _syncPositionTimer() {
    final interval = _positionInterval;
    if (_disposed || interval == null || _state != PlaybackDeckState.playing) {
      _positionTimer?.cancel();
      _positionTimer = null;
      return;
    }
    _positionTimer ??= Timer.periodic(interval, (_) {
      if (_positionWanted?.call() ?? true) _positions.add(_currentPosition());
    });
  }

  @override
  Future<void> configureOutput() async {}

  @override
  Future<void> setVolume(double volume) async {
    _gain = volume;
    _applyVolume();
  }

  @override
  Future<void> setPlaybackRate(double rate) async {
    if (rate <= 0) return;
    _rate = rate;
    _applySpeed();
  }

  /// The engine's volume is the in-app output volume; each song's own gain
  /// goes with its track, so a queued one has it from its first sample.
  void _applyVolume() {
    if (_disposed || !_owns || _handle == 0) return;
    _engine.setVolume(playbackOutputVolume.value.clamp(0.0, 1.0));
    _setGain(_handle, _gain);
  }

  /// [gain] above 1 is a normalization boost. A refused one leaves the song at
  /// full volume.
  void _setGain(int handle, double gain) => _onTrack(() {
    try {
      _engine.setTrackGain(handle, gain.clamp(0.0, 4.0));
    } catch (_) {
      if (gain <= 1) rethrow;
      _engine.setTrackGain(handle, 1);
    }
  });

  /// The largest of a track's gain that is heard: a boost stays within +12 dB
  /// together with the equalizer's input gain.
  double get maximumAppliedGain {
    final settings = playbackEqualizer.value;
    final room = 12 - (settings.enabled ? settings.inputGain : 0);
    return math.max(1, math.pow(10, room / 20).toDouble());
  }

  /// The engine keeps these across songs, but not across its own restarts.
  bool get _listens => !_disposed && _owns && (_handle != 0 || _awaitingQueued);

  void _applyEqualizer() {
    if (_listens) _sendEqualizer();
  }

  void _sendEqualizer() {
    final settings = playbackEqualizer.value;
    try {
      final values = engineEqualizer(settings.toNative());
      if (values == null) throw const FormatException('bands');
      _engine.setEqualizer(values);
      reportAppliedEqualizer(playerId, settings);
      reportEqualizerError(playerId, null);
    } catch (error) {
      _log.w('Equalizer refused: ${error.runtimeType}');
      // Never claim an equalizer that is not in force.
      reportAppliedEqualizer(playerId, null);
      if (settings.enabled) {
        reportEqualizerError(
          playerId,
          'Equalizer is unavailable on this output: $error',
        );
      }
    }
  }

  void _applySkipSilence() {
    if (_listens) {
      _onTrack(() => _engine.setSkipSilence(playbackSkipSilence.value));
    }
  }

  void _applySpatialAudio() {
    if (_listens) {
      _onTrack(() => _engine.setSpatial(playbackSpatialAudio.value));
    }
  }

  void _applySpeed() {
    if (_disposed || !_owns || _handle == 0) return;
    _engine.setSpeed(
      _rate * playbackSpeed.value,
      keepPitch: !playbackPitch.value.followsRate,
    );
    _onTrack(_sendPitch);
    _requeueFade();
  }

  /// The shift on top of the rate, which the engine follows by itself.
  void _sendPitch() => _engine.setPitch(
    math.pow(2, playbackPitch.value.semitones / 12).toDouble(),
  );

  /// A track may have ended in the engine before its event arrives here.
  void _onTrack(void Function() call) {
    try {
      call();
    } catch (error) {
      _log.w('Track setting refused: ${error.runtimeType}');
    }
  }

  @override
  Future<void> setNetworkSource(String url, {bool arriving = false}) =>
      _load(url);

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
  }) => _load(path);

  Future<void> _load(String source) async {
    if (_disposed) return;
    if (secondary) {
      throw UnsupportedError('The engine plays one song at a time');
    }
    final token = ++_token;
    // A load that fails must not leave the old song playing.
    if (_owns && (_handle != 0 || _awaitingQueued)) _engine.stop();
    _reset();
    _source = source;
    _position = Duration.zero;
    _duration = null;
    _setState(PlaybackDeckState.stopped);
    _take();
    await _open(token);
  }

  /// Opens [_source] paused at its start. Returns without an error when
  /// another source, a stop or another deck replaced this one meanwhile.
  Future<void> _open(int token) async {
    bool stale() => _disposed || token != _token || !_owns;
    final loading = _loading = Completer<void>();
    unawaited(_start(token, loading, stale));
    try {
      await loading.future;
    } catch (error, stackTrace) {
      if (!stale()) _failure = (error: error, stackTrace: stackTrace);
      rethrow;
    } finally {
      if (identical(_loading, loading)) _loading = null;
    }
  }

  Future<void> _start(
    int token,
    Completer<void> loading,
    bool Function() stale,
  ) async {
    try {
      await _engine.start();
      if (stale()) return _finish(loading);
      final input = await _input(_source!, _relaySlot);
      if (stale()) return _finish(loading);
      _events ??= _engine.events.listen(_onEvent);
      _engine.clearQueue();
      // Before the song: it starts with these.
      _sendEqualizer();
      _onTrack(() => _engine.setSkipSilence(playbackSkipSilence.value));
      _onTrack(() => _engine.setSpatial(playbackSpatialAudio.value));
      _handle = _engine.play(input);
      _engine.pause(true);
      _applyVolume();
      _applySpeed();
    } catch (error, stackTrace) {
      if (stale()) return _finish(loading);
      if (!loading.isCompleted) loading.completeError(error, stackTrace);
    }
  }

  static void _finish(Completer<void> loading) {
    if (!loading.isCompleted) loading.complete();
  }

  Future<String> _input(String source, int slot) async {
    final url = Uri.tryParse(source);
    final relay = this.relay;
    if (url != null && url.scheme == 'https' && relay != null) {
      return (await relay('ffaudio:$playerId:$slot', url)).toString();
    }
    // FFmpeg knows its protocols by their lower case names only.
    if (url != null && (url.scheme == 'http' || url.scheme == 'https')) {
      return '${url.scheme}${source.substring(url.scheme.length)}';
    }
    return FFaudioEngine.source(source);
  }

  /// Takes the engine, parking the deck that had it.
  void _take() {
    final owner = _owners[_engine];
    // Parked first: it reads its position while the engine is still its own.
    if (owner != null && !identical(owner, this)) owner._park();
    _owners[_engine] = this;
  }

  void _park() {
    final held = _handle != 0 || _loading != null || _awaitingQueued;
    if (!held) return;
    _position = _currentPosition();
    _token++;
    _engine.stop();
    _reset();
    _needsReload = _source != null;
    if (_state == PlaybackDeckState.playing) {
      _positions.add(_position);
      _setState(PlaybackDeckState.paused);
    }
  }

  /// Forgets the engine's tracks and ends a load that is under way.
  void _reset() {
    final loading = _loading;
    _loading = null;
    if (loading != null) _finish(loading);
    _handle = 0;
    _queued = null;
    _dropped.clear();
    _awaitingQueued = false;
    _failure = null;
    _needsReload = false;
  }

  @override
  Future<void> cancelPreparation() async {
    if (_loading == null) return;
    _token++;
    if (_owns && _handle != 0) _engine.stop();
    _reset();
  }

  void _throwFailure() {
    final failure = _failure;
    if (failure != null) {
      Error.throwWithStackTrace(failure.error, failure.stackTrace);
    }
  }

  @override
  Future<void> resume() async {
    _throwFailure();
    final source = _source;
    // A parked deck waits for its owner to load it again.
    if (_disposed || source == null || _needsReload || _loading != null) return;
    if (_awaitingQueued) {
      // The next song is still opening, or was taken back during the pause.
      if (_queued == null) return _complete();
      _engine.pause(false);
      _setState(PlaybackDeckState.playing);
      return;
    }
    if (_handle == 0) {
      // A completed or stopped source starts again. A descriptor number may
      // name another file by now, so only its owner may reopen it.
      if (source.startsWith('/proc/self/fd/')) return;
      final position = _position;
      final token = ++_token;
      _take();
      await _open(token);
      if (_disposed || token != _token || _handle == 0) return;
      if (position > Duration.zero) _engine.seek(position);
    }
    _engine.pause(false);
    _setState(PlaybackDeckState.playing);
  }

  @override
  Future<void> pause() async {
    if (_disposed || !_owns || (_handle == 0 && !_awaitingQueued)) return;
    _engine.pause(true);
    if (_state != PlaybackDeckState.playing) return;
    _setState(PlaybackDeckState.paused);
    _positions.add(_currentPosition());
  }

  @override
  Future<void> seek(Duration position) async {
    if (_disposed) return;
    final duration = _duration;
    _read = null;
    if (_handle != 0 && _owns) {
      _engine.seek(position);
    } else {
      _position = duration != null && position > duration ? duration : position;
    }
    _positions.add(position);
  }

  @override
  Future<void> stop() async {
    if (_disposed) return;
    _token++;
    if (_owns && (_handle != 0 || _loading != null || _awaitingQueued)) {
      _engine.stop();
    }
    _reset();
    _position = Duration.zero;
    _setState(PlaybackDeckState.stopped);
  }

  @override
  Future<bool> queueNextSource(
    String source, {
    required double volume,
    required void Function() onStarted,
  }) => _queue(_Queued(source, volume, onStarted, null));

  @override
  Future<bool> queueMix(
    String source,
    DeckMix mix, {
    required void Function() onStarted,
  }) => _queue(_Queued(source, mix.volume, onStarted, mix));

  Future<bool> _queue(_Queued queued) async {
    if (!canQueueNextSource) return false;
    final token = _token;
    _queued = queued;
    bool stale() =>
        _disposed || token != _token || !identical(_queued, queued) || !_owns;
    try {
      // The other slot: the song playing keeps its own address.
      final input = await _input(queued.source, 1 - _relaySlot);
      if (stale()) return false;
      if (_handle == 0) {
        // The current song ended while this one was being prepared.
        _dropQueued();
        return false;
      }
      queued.input = input;
      _enqueue(queued);
      return true;
    } catch (error) {
      _log.w('Next song not queued: ${error.runtimeType}');
      if (identical(_queued, queued)) _dropQueued();
      return false;
    }
  }

  /// Gives the engine [queued] in place of what it had queued.
  void _enqueue(_Queued queued) {
    _engine.clearQueue();
    final mix = queued.mix;
    if (mix == null) {
      queued.handle = _engine.queue(queued.input);
    } else {
      // The engine times a fade in output time.
      queued.speed = _rate * playbackSpeed.value;
      queued.handle = _engine.queueMix(
        queued.input,
        start: mix.incomingStart,
        fade: mix.duration * (1 / queued.speed),
        limitSum: mix.limitSum,
      );
      if (mix.rate != 1) _engine.setTrackSpeed(queued.handle, mix.rate);
      if (mix.end > Duration.zero) _engine.setTrackEnd(_handle, mix.end);
    }
    _setGain(queued.handle, queued.volume);
  }

  /// A queued fade keeps its length in the song when the speed changes.
  void _requeueFade() {
    final queued = _queued;
    final mix = queued?.mix;
    if (queued == null ||
        mix == null ||
        mix.duration == Duration.zero ||
        queued.handle == 0 ||
        queued.speed == _rate * playbackSpeed.value ||
        _engine.status().handle == queued.handle) {
      return;
    }
    // The track it replaces may be starting all the same.
    _dropped.add(
      _Queued(queued.source, queued.volume, queued.onStarted, mix)
        ..handle = queued.handle
        ..duration = queued.duration,
    );
    _onTrack(() => _enqueue(queued));
  }

  /// Takes back what [queued] changed on the playing song.
  void _restoreCurrent(_Queued queued) {
    final mix = queued.mix;
    if (mix == null || _handle == 0) return;
    final handle = _handle;
    if (mix.end > Duration.zero) {
      _onTrack(() => _engine.setTrackEnd(handle, Duration.zero));
    }
    if (queued.filtered) {
      _onTrack(() => _engine.setTrackFilters(handle, ''));
    }
  }

  @override
  Future<Duration?> probeDuration(String source) async {
    await _engine.start();
    return _engine.probeDuration(await _input(source, 1 - _relaySlot));
  }

  @override
  void setOutgoingFilters(String filters) {
    final queued = _queued;
    if (_disposed || !_owns || _handle == 0 || queued?.mix == null) return;
    queued!.filtered = true;
    final handle = _handle;
    _onTrack(() => _engine.setTrackFilters(handle, filters));
  }

  @override
  void setMixRate(double rate) {
    if (_disposed || !_owns || _handle == 0) return;
    final handle = _handle;
    _onTrack(() => _engine.setTrackSpeed(handle, rate));
  }

  @override
  void finishMix() {
    if (_disposed || !_owns || _handle == 0) return;
    _onTrack(_engine.finishFade);
    setMixRate(1);
  }

  @override
  void catchUp() {
    if (_disposed || !_owns) return;
    for (final next in [..._dropped, ?_queued]) {
      if (_tookOver(next)) return _promote(next);
    }
  }

  /// Whether the engine already plays [next], before its event is read here.
  /// One that follows a song known to be over may still be opening.
  bool _tookOver(_Queued next) {
    if (next.handle == 0) return false;
    final status = _engine.status();
    return status.handle == next.handle &&
        (!_awaitingQueued ||
            (status.position ?? Duration.zero) > Duration.zero);
  }

  @override
  Future<void> clearNextSource() async {
    // A song the engine already plays can not be taken back.
    catchUp();
    final queued = _queued;
    if (queued == null || _disposed || !_owns) return;
    _restoreCurrent(queued);
    // With the current song over, the one taken back may be starting.
    if (_awaitingQueued) {
      _engine.stop();
    } else {
      if (queued.handle != 0) _dropped.add(queued);
      _engine.clearQueue();
    }
    _dropQueued();
  }

  /// No queued song follows. A deck already waiting for it completes, at
  /// once or, when paused, on [resume].
  void _dropQueued() {
    _queued = null;
    if (_awaitingQueued && _state != PlaybackDeckState.paused) _complete();
  }

  /// The engine's own queue joins songs; it has no second player to hand to.
  @override
  Future<bool> setNextDeck(PlaybackDeck? next) async => false;

  void _onEvent(FFaudioEvent event) {
    if (_disposed || !_owns) return;
    final queued = _queued;
    if (queued != null && event.handle == queued.handle) {
      switch (event.type) {
        case FFaudioEventType.opened || FFaudioEventType.duration:
          queued.duration = event.duration;
        case FFaudioEventType.started:
          _promote(queued);
        case FFaudioEventType.ended:
          // It could not be opened: the current song ends on its own, whole.
          // A join keeps the end the playing song had.
          if ((queued.mix?.duration ?? Duration.zero) > Duration.zero) {
            _restoreCurrent(queued);
          }
          _dropQueued();
      }
      return;
    }
    final dropped = _dropped
        .where((song) => song.handle == event.handle)
        .firstOrNull;
    if (dropped != null) {
      switch (event.type) {
        case FFaudioEventType.opened || FFaudioEventType.duration:
          dropped.duration = event.duration;
        case FFaudioEventType.started:
          // The deck completed, and its owner went on: too late for this one.
          if (_state == PlaybackDeckState.completed) {
            _dropped.clear();
            _engine.stop();
          } else {
            _promote(dropped);
          }
        case FFaudioEventType.ended:
          _dropped.remove(dropped);
      }
      return;
    }
    if (event.handle != _handle || _handle == 0) return;
    switch (event.type) {
      case FFaudioEventType.opened || FFaudioEventType.duration:
        final duration = event.duration;
        if (duration != null) {
          _duration = duration;
          _durations.add(duration);
        }
        if (event.type == FFaudioEventType.opened && _loading != null) {
          _finish(_loading!);
        }
      case FFaudioEventType.started:
        break;
      case FFaudioEventType.ended:
        _ended(event);
    }
  }

  void _ended(FFaudioEvent event) {
    _handle = 0;
    final loading = _loading;
    if (event.end == FFaudioEnd.skipped) return;
    if (event.end == FFaudioEnd.failed) {
      final error = FFaudioException(event.error);
      if (loading != null) {
        if (!loading.isCompleted) loading.completeError(error);
        return;
      }
      _failure = (error: error, stackTrace: StackTrace.current);
      _queued = null;
      _dropped.clear();
      _engine.stop();
      _setState(PlaybackDeckState.paused);
      _states.addError(error, StackTrace.current);
      return;
    }
    // Finished, or a file cut short: what was there has played.
    if (event.end == FFaudioEnd.truncated) _log.w('The file is cut short');
    if (loading != null) _finish(loading);
    // A song taken back had already followed this one.
    final started = _dropped.where(_tookOver).firstOrNull;
    if (started != null) return _promote(started);
    if (_queued != null) {
      _position = _duration ?? _position;
      _awaitingQueued = true;
    } else {
      _complete();
    }
  }

  void _promote(_Queued queued) {
    // A song queued since then was to follow the one before.
    if (_queued != null && !identical(_queued, queued)) _engine.clearQueue();
    _queued = null;
    _dropped.clear();
    _awaitingQueued = false;
    _source = queued.source;
    _relaySlot = 1 - _relaySlot;
    _handle = queued.handle;
    _gain = queued.volume;
    _duration = queued.duration;
    _applyVolume();
    queued.onStarted();
    final duration = queued.duration;
    if (duration != null && _handle == queued.handle) _durations.add(duration);
  }

  void _complete() {
    _awaitingQueued = false;
    _handle = 0;
    _position = _duration ?? _position;
    _setState(PlaybackDeckState.completed);
    _completions.add(null);
  }

  Duration _currentPosition() {
    if (_handle == 0 || !_owns) return _position;
    final status = _engine.status();
    final position = status.handle == _handle ? status.position : null;
    if (position == null) return _position;
    final read = _read;
    if (read != null &&
        read.handle == _handle &&
        position < read.position &&
        read.position - position <= _correction) {
      return read.position;
    }
    _read = (handle: _handle, position: position);
    return position;
  }

  @override
  Future<Duration?> getCurrentPosition() async =>
      _disposed ? null : _currentPosition();

  @override
  Future<Duration?> getDuration() async => _duration;

  void _setState(PlaybackDeckState value) {
    if (_state == value || _disposed) return;
    _state = value;
    _syncPositionTimer();
    _states.add(value);
  }

  @override
  Future<void> dispose() async {
    if (_disposed) return;
    _token++;
    if (_owns) {
      if (_handle != 0 || _loading != null || _awaitingQueued) _engine.stop();
      _owners[_engine] = null;
    }
    _reset();
    _setState(PlaybackDeckState.disposed);
    _disposed = true;
    _positionTimer?.cancel();
    playbackOutputVolume.removeListener(_applyVolume);
    playbackSpeed.removeListener(_applySpeed);
    playbackPitch.removeListener(_applySpeed);
    playbackEqualizer.removeListener(_applyEqualizer);
    playbackSkipSilence.removeListener(_applySkipSilence);
    playbackSpatialAudio.removeListener(_applySpatialAudio);
    reportAppliedEqualizer(playerId, null);
    reportEqualizerError(playerId, null);
    await _events?.cancel();
    await _states.close();
    await _durations.close();
    await _positions.close();
    await _completions.close();
  }
}

class _Queued {
  _Queued(this.source, this.volume, this.onStarted, this.mix);

  final DeckMix? mix;
  String input = '';

  /// The speed the queued fade was timed at.
  double speed = 1;

  /// The playing song has filters of this mix.
  bool filtered = false;

  final String source;
  final double volume;
  final void Function() onStarted;
  int handle = 0;
  Duration? duration;
}
