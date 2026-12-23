import 'dart:async';

import 'package:ffmpeg_kit_flutter_new_audio/ffaudio.dart';
import 'package:mornye/services/playback_deck.dart';
import 'package:mornye/utils/logger.dart';

final _log = AppLogger('FFaudioDeck');

/// Gives the loopback address of an https source, which the engine can not
/// open itself. A [slot] keeps one address at a time.
typedef HttpsRelay = Future<Uri> Function(String slot, Uri url);

/// A [PlaybackDeck] on the FFaudio engine, which plays one track at a time.
///
/// The engine belongs to the deck that loaded last. The deck that loses it is
/// parked: it keeps its position, reports a pause and sets
/// [needsSourceReload], so its owner loads it again, from a fresh lease,
/// before it plays. Nothing is reopened from a remembered descriptor number.
class FFaudioPlaybackDeck implements QueuedPlaybackDeck {
  FFaudioPlaybackDeck({
    required this.playerId,
    FFaudioEngine? engine,
    this.relay,
    this.secondary = false,
  }) : _engine = engine ?? FFaudioEngine.instance {
    playbackOutputVolume.addListener(_applyVolume);
    playbackSpeed.addListener(_applySpeed);
    playbackPitch.addListener(_applySpeed);
  }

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

  /// A queued track that was taken back and may already be starting.
  int _dropped = 0;

  /// The current track ended and the queued one has not started yet.
  bool _awaitingQueued = false;
  Duration? _duration;

  /// The position while the engine holds no track of this deck.
  Duration _position = Duration.zero;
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
  PlaybackTempoSupport get tempoSupport => PlaybackTempoSupport.speedOnly;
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

  void _applyVolume() {
    if (_disposed || !_owns || _handle == 0) return;
    _engine.setVolume((_gain * playbackOutputVolume.value).clamp(0.0, 1.0));
  }

  void _applySpeed() {
    if (_disposed || !_owns || _handle == 0) return;
    _engine.setSpeed(
      _rate * playbackSpeed.value,
      keepPitch: !playbackPitch.value.followsRate,
    );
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
    _dropped = 0;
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
  }) async {
    if (!canQueueNextSource) return false;
    final token = _token;
    final queued = _queued = _Queued(source, volume, onStarted);
    bool stale() =>
        _disposed || token != _token || !identical(_queued, queued) || !_owns;
    try {
      // The other slot: the song playing keeps its own address.
      final input = await _input(source, 1 - _relaySlot);
      if (stale()) return false;
      if (_handle == 0) {
        // The current song ended while this one was being prepared.
        _dropQueued();
        return false;
      }
      _engine.clearQueue();
      queued.handle = _engine.queue(input);
      return true;
    } catch (error) {
      _log.w('Next song not queued: ${error.runtimeType}');
      if (identical(_queued, queued)) _dropQueued();
      return false;
    }
  }

  @override
  Future<void> clearNextSource() async {
    final queued = _queued;
    if (queued == null || _disposed || !_owns) return;
    // With the current song over, the one taken back may be starting.
    if (_awaitingQueued) {
      _engine.stop();
    } else {
      _dropped = queued.handle;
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
          // It could not be opened: the current song ends on its own.
          _dropQueued();
      }
      return;
    }
    if (event.type == FFaudioEventType.started && event.handle == _dropped) {
      _dropped = 0;
      _engine.stop();
      // The current song's end may have completed the deck already.
      if (_state != PlaybackDeckState.completed) _complete();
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
      _engine.stop();
      _setState(PlaybackDeckState.paused);
      _states.addError(error, StackTrace.current);
      return;
    }
    // Finished, or a file cut short: what was there has played.
    if (event.end == FFaudioEnd.truncated) _log.w('The file is cut short');
    if (loading != null) _finish(loading);
    if (_queued != null) {
      _position = _duration ?? _position;
      _awaitingQueued = true;
    } else {
      _complete();
    }
  }

  void _promote(_Queued queued) {
    _queued = null;
    _awaitingQueued = false;
    _source = queued.source;
    _relaySlot = 1 - _relaySlot;
    _handle = queued.handle;
    _gain = queued.volume;
    _duration = queued.duration;
    _applyVolume();
    queued.onStarted();
    final duration = queued.duration;
    if (duration != null) _durations.add(duration);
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
    return status.handle == _handle ? status.position ?? _position : _position;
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
    await _events?.cancel();
    await _states.close();
    await _durations.close();
    await _positions.close();
    await _completions.close();
  }
}

class _Queued {
  _Queued(this.source, this.volume, this.onStarted);

  final String source;
  final double volume;
  final void Function() onStarted;
  int handle = 0;
  Duration? duration;
}
