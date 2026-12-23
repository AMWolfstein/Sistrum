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
    final handle = current = ++_handles;
    sources[handle] = source;
    queued = 0;
    paused = false;
    position = Duration.zero;
    final error = failures[source];
    if (error != null) {
      scheduleMicrotask(() => fail(handle, error));
    } else if (opens) {
      scheduleMicrotask(() => open(handle));
    }
    return handle;
  }

  @override
  int queue(String source) {
    calls.add('queue');
    queued = ++_handles;
    sources[queued] = source;
    return queued;
  }

  @override
  void clearQueue() {
    calls.add('clearQueue');
    queued = 0;
  }

  @override
  void pause(bool paused) {
    calls.add(paused ? 'pause' : 'unpause');
    this.paused = paused;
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
    current = queued;
    queued = 0;
    position = Duration.zero;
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
