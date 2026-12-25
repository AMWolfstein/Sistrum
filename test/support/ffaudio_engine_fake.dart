import 'dart:async';

import 'package:ffmpeg_kit_flutter_new_audio/ffaudio.dart';

/// The FFaudio engine without its native library: it records what a deck
/// asks for, and a test sends the events the engine would.
class FFaudioEngineFake implements FFaudioEngine {
  final _events = StreamController<FFaudioEvent>.broadcast(sync: true);
  final calls = <String>[];

  /// Every source given to [play] or [queue], by handle.
  final sources = <int, String>{};

  int _handles = 0;
  int current = 0;
  int queued = 0;
  Duration position = Duration.zero;
  bool paused = false;
  double volume = 1;
  double speed = 1;
  bool keepPitch = true;
  int statusReads = 0;

  /// The last song played, the sources resumed in order, and what each song
  /// read from [contents] when it was opened.
  int heard = 0;
  final resumed = <String>[];
  final contents = <String, String>{};
  final opened = <int, String>{};

  /// Sources that stay opening until their completer completes.
  final held = <String, Completer<void>>{};

  /// Sends the opened event right after [play].
  bool opens = true;
  Duration duration = const Duration(minutes: 3);

  /// Sources that end with this error instead of opening.
  final failures = <String, int>{};

  /// Holds [start] open while set.
  Completer<void>? starting;
  Object? startError;

  /// [play] throws this and keeps what was playing, as the engine does for a
  /// source it refuses at once.
  Object? playError;

  int count(String call) => calls.where((name) => name == call).length;

  @override
  Stream<FFaudioEvent> get events => _events.stream;

  @override
  Future<void> start() async {
    await starting?.future;
    final error = startError;
    if (error != null) throw error;
  }

  @override
  Future<void> shutdown() async {}

  @override
  int play(String source) {
    calls.add('play');
    final refused = playError;
    if (refused != null) throw refused;
    final handle = current = heard = ++_handles;
    sources[handle] = source;
    opened[handle] = contents[source] ?? source;
    queued = 0;
    paused = false;
    position = Duration.zero;
    final error = failures[source];
    if (error != null) {
      scheduleMicrotask(() => fail(handle, error));
    } else if (held[source] case final gate?) {
      unawaited(gate.future.then((_) => open(handle)));
    } else if (opens) {
      scheduleMicrotask(() => open(handle));
    }
    return handle;
  }

  @override
  int queue(String source) {
    calls.add('queue');
    final refused = queueError;
    if (refused != null) throw refused;
    queued = ++_handles;
    sources[queued] = source;
    return queued;
  }

  /// [queue] and [queueMix] throw this, as for a source refused at once.
  Object? queueError;

  /// Holds [probeDuration] open while set.
  Completer<void>? probing;

  /// What [queueMix] was last asked for, and the per-track settings.
  ({Duration start, Duration fade, bool limitSum})? mix;
  final trackEnds = <int, Duration>{};
  final trackGains = <int, double>{};
  final trackSpeeds = <int, double>{};

  @override
  int queueMix(
    String source, {
    required Duration start,
    required Duration fade,
    bool limitSum = false,
  }) {
    mix = (start: start, fade: fade, limitSum: limitSum);
    return queue(source);
  }

  @override
  void setTrackEnd(int handle, Duration position) =>
      trackEnds[handle] = position;

  @override
  void setTrackGain(int handle, double gain) {
    if (refusesBoost && gain > 1) throw const FFaudioException(-2);
    trackGains[handle] = gain;
  }

  @override
  void setTrackSpeed(int handle, double speed) => trackSpeeds[handle] = speed;

  /// The effect graph of each track that was given one.
  final trackFilters = <int, String>{};

  /// What [probeDuration] answers per source; [duration] otherwise.
  final durations = <String, Duration>{};

  @override
  void setTrackFilters(int handle, String filters) {
    calls.add('setTrackFilters');
    trackFilters[handle] = filters;
  }

  @override
  void finishFade() => calls.add('finishFade');

  @override
  Future<Duration?> probeDuration(String source) async {
    calls.add('probe');
    await probing?.future;
    final error = failures[source];
    if (error != null) throw FFaudioException(error);
    return durations[source] ?? duration;
  }

  /// The gain the current or a given track is heard at.
  double level([int? handle]) => volume * (trackGains[handle ?? current] ?? 1);

  @override
  void clearQueue() {
    calls.add('clearQueue');
    queued = 0;
  }

  @override
  void pause(bool paused) {
    calls.add(paused ? 'pause' : 'unpause');
    this.paused = paused;
    if (!paused && current != 0) resumed.add(sources[current]!);
  }

  @override
  void seek(Duration position) {
    calls.add('seek');
    this.position = position;
  }

  @override
  void stop() {
    calls.add('stop');
    current = queued = 0;
  }

  @override
  void setVolume(double volume) => this.volume = volume;

  @override
  void setSpeed(double speed, {required bool keepPitch}) {
    this.speed = speed;
    this.keepPitch = keepPitch;
  }

  /// The last equalizer, pitch, skip silence and spatial setting sent.
  List<double>? equalizer;
  double pitch = 1;
  bool skipSilence = false;
  bool spatial = true;

  /// [setEqualizer] throws while set.
  Object? equalizerError;

  /// [setTrackGain] throws for a gain above 1 while set.
  bool refusesBoost = false;

  @override
  void setEqualizer(List<double> values) {
    calls.add('setEqualizer');
    final error = equalizerError;
    if (error != null) throw error;
    equalizer = values;
  }

  @override
  void setPitch(double factor) => pitch = factor;

  @override
  void setSkipSilence(bool skip) => skipSilence = skip;

  @override
  void setSpatial(bool spatial) => this.spatial = spatial;

  @override
  FFaudioStatus status() {
    statusReads++;
    return FFaudioStatus(
      handle: current,
      position: position,
      duration: duration,
      paused: paused,
    );
  }

  @override
  FFaudioOutput output() => throw UnimplementedError();

  void open(int handle, [Duration? length]) => _events.add(
    FFaudioEvent(FFaudioEventType.opened, handle, duration: length ?? duration),
  );

  void reportDuration(int handle, Duration length) => _events.add(
    FFaudioEvent(FFaudioEventType.duration, handle, duration: length),
  );

  /// The queued track became the audible one.
  void startQueued() {
    current = heard = queued;
    queued = 0;
    position = Duration.zero;
    _events.add(FFaudioEvent(FFaudioEventType.started, current));
  }

  /// The engine moves on to [handle], which it had queued. Its events come
  /// with [announce]: a player reads them up to 40 ms later.
  void begin(int handle) {
    _left = current;
    current = heard = handle;
    if (queued == handle) queued = 0;
    position = const Duration(milliseconds: 20);
  }

  int _left = 0;

  /// Sends what the engine reports for a song that [begin] started: a [join]
  /// starts it as the song before ends, a crossfade while that one plays.
  void announce({required bool join}) {
    if (join) end(_left);
    _events.add(FFaudioEvent(FFaudioEventType.started, current));
  }

  /// A track that was taken back and started anyway.
  void startDropped(int handle) =>
      _events.add(FFaudioEvent(FFaudioEventType.started, handle));

  void end(int handle, [FFaudioEnd end = FFaudioEnd.finished, int error = 0]) {
    if (current == handle) current = 0;
    _events.add(
      FFaudioEvent(FFaudioEventType.ended, handle, end: end, error: error),
    );
  }

  void fail(int handle, int error) => end(handle, FFaudioEnd.failed, error);
}
