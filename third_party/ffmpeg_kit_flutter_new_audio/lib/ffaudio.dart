/// The typed Dart API of the FFaudio engine (`libmornye_engine.so`).
///
/// No native code calls into Dart: events are read by polling, so nothing
/// reaches a listener that was cancelled, also after a hot restart. No
/// error or event carries a path, address or document id.
library;

import 'dart:async';
import 'dart:ffi';
import 'dart:isolate';
import 'dart:typed_data';

import 'package:ffi/ffi.dart';

import 'ffaudio/bindings.g.dart';

const _library = 'libmornye_engine.so';

// AU_RESULT and AU_END of ffaudio.h.
const _alreadyInitialized = -3;
const _cancelled = -10;
const _unsupported = -11;
const _endSkipped = 1;
const _endError = 2;
// AU_EVENT of ffaudio.h.
const _eventOpened = 3;
const _eventStarted = 4;
const _eventEnded = 5;
const _eventDuration = 7;

class FFaudioException implements Exception {
  const FFaudioException(this.code);

  /// A negative `AU_RESULT`.
  final int code;

  /// No decoder or container support for this audio.
  bool get unsupported => code == _unsupported;

  /// Interrupted by the caller.
  bool get cancelled => code == _cancelled;

  @override
  String toString() => 'FFaudioException($code)';
}

enum FFaudioEventType { opened, started, ended, duration }

enum FFaudioEnd {
  finished,

  /// Skipped, stopped or replaced.
  skipped,
  failed,

  /// The file ended well before its declared length; what was there played.
  truncated,
}

class FFaudioEvent {
  const FFaudioEvent(
    this.type,
    this.handle, {
    this.end,
    this.error = 0,
    this.duration,
  });

  final FFaudioEventType type;
  final int handle;
  final FFaudioEnd? end;
  final int error;

  /// Of [FFaudioEventType.opened] and [FFaudioEventType.duration]; null when
  /// unknown.
  final Duration? duration;
}

class FFaudioStatus {
  const FFaudioStatus({
    this.handle = 0,
    this.position,
    this.duration,
    this.paused = false,
  });

  /// The audible track, 0 when none is.
  final int handle;
  final Duration? position;
  final Duration? duration;
  final bool paused;
}

class FFaudioOutput {
  const FFaudioOutput({
    required this.open,
    required this.sampleRate,
    required this.channels,
    required this.deviceId,
    required this.underruns,
    required this.latencyMs,
    required this.reopenCount,
    required this.callbacks,
    required this.soundFrames,
    required this.shortfallFrames,
    required this.startFrames,
    required this.networkFrames,
  });

  final bool open;
  final int sampleRate, channels, deviceId, underruns, latencyMs;
  final int reopenCount, callbacks, soundFrames;

  /// Missing frames: decoder behind, start or seek, network refill.
  final int shortfallFrames, startFrames, networkFrames;
}

Duration? _seconds(double value) => value < 0
    ? null
    : Duration(microseconds: (value * Duration.microsecondsPerSecond).round());

/// The player, one per process. A track is named by the handle [play] and
/// [queue] return; its events arrive on [events].
abstract class FFaudioEngine {
  static final FFaudioEngine instance = _NativeEngine();

  /// The engine form of an app path: a `/proc/self/fd` lease is read through
  /// the engine's own duplicate and is never opened again by number.
  static String source(String path) {
    final descriptor = RegExp(r'^/proc/self/fd/(\d+)$').firstMatch(path);
    return descriptor == null ? path : 'fdsource:${descriptor.group(1)}';
  }

  /// Loads the libraries and opens the output off the calling isolate. Safe
  /// to call before every load. An engine left by an earlier isolate (hot
  /// restart) is shut down first.
  Future<void> start();

  /// Ends every track and closes the output.
  Future<void> shutdown();

  Stream<FFaudioEvent> get events;

  /// Replaces what plays. Does not wait for the source to open.
  int play(String source);
  int queue(String source);

  /// [queue] for a planned mix: the track enters at [start] of its file and
  /// fades in with equal power over [fade] of output time, while the current
  /// one fades out and ends where [setTrackEnd] put it. [limitSum] keeps the
  /// two gains together at 1 or below.
  int queueMix(
    String source, {
    required Duration start,
    required Duration fade,
    bool limitSum = false,
  });

  /// Ends the current or queued track at [position] of its file; zero means
  /// the whole file.
  void setTrackEnd(int handle, Duration position);

  /// The level of one current or queued track, 0 to 4, on top of [setVolume].
  /// Above 1 is a boost in front of the equalizer, held below full scale.
  void setTrackGain(int handle, double gain);

  /// The tempo of one current or queued track, on top of [setSpeed].
  void setTrackSpeed(int handle, double speed);

  /// An FFmpeg audio filter graph over one current or queued track; an empty
  /// string removes it.
  void setTrackFilters(int handle, String filters);

  /// Ends a running crossfade now: the outgoing track stops and the current one
  /// has its full level.
  void finishFade();

  /// The length of [source] as its decoder reads it; throws when it can not be
  /// opened in time.
  Future<Duration?> probeDuration(String source);

  void clearQueue();
  void pause(bool paused);
  void seek(Duration position);
  void stop();

  /// Linear, 0 to 1.
  void setVolume(double volume);
  void setSpeed(double speed, {required bool keepPitch});

  /// The equalizer, compressor and limiter, as `me_set_equalizer()` lists them.
  void setEqualizer(List<double> values);

  /// A pitch factor, 0.5 to 2, on top of [setSpeed].
  void setPitch(double factor);

  void setSkipSilence(bool skip);

  /// Whether the system may spatialize the output.
  void setSpatial(bool spatial);

  FFaudioStatus status();
  FFaudioOutput output();
}

class _NativeEngine implements FFaudioEngine {
  static const _pollInterval = Duration(milliseconds: 40);

  late final FFaudioBindings _native = FFaudioBindings(
    DynamicLibrary.open(_library),
  );
  final _events = StreamController<FFaudioEvent>.broadcast();

  /// Tracks that have not ended; events are polled while there is one.
  final _live = <int>{};
  Timer? _poll;
  Future<void>? _started;

  @override
  Stream<FFaudioEvent> get events => _events.stream;

  @override
  Future<void> start() => _started ??= _start();

  Future<void> _start() async {
    try {
      await Isolate.run(_initialize);
    } on Object {
      _started = null;
      rethrow;
    }
  }

  static void _initialize() {
    final native = FFaudioBindings(DynamicLibrary.open(_library));
    var result = native.me_init(ME_CHANNELS_DEVICE);
    if (result == _alreadyInitialized) {
      native.me_shutdown();
      result = native.me_init(ME_CHANNELS_DEVICE);
    }
    _check(result);
  }

  static void _shutdown() {
    FFaudioBindings(DynamicLibrary.open(_library)).me_shutdown();
  }

  @override
  Future<void> shutdown() async {
    if (_started == null) return;
    _started = null;
    _poll?.cancel();
    _poll = null;
    _live.clear();
    await Isolate.run(_shutdown);
  }

  static int _check(int result) {
    if (result < 0) throw FFaudioException(result);
    return result;
  }

  int _track(String source, int Function(Pointer<Char>) add) {
    final path = source.toNativeUtf8();
    try {
      final handle = _check(add(path.cast()));
      _live.add(handle);
      _poll ??= Timer.periodic(_pollInterval, (_) => _drain());
      return handle;
    } finally {
      malloc.free(path);
    }
  }

  void _drain() {
    final event = calloc<me_event_t>();
    try {
      while (_native.me_poll_event(event) == 1) {
        final value = event.ref;
        final type = switch (value.type) {
          _eventOpened => FFaudioEventType.opened,
          _eventStarted => FFaudioEventType.started,
          _eventEnded => FFaudioEventType.ended,
          _eventDuration => FFaudioEventType.duration,
          _ => null,
        };
        if (type == null) continue;
        FFaudioEnd? end;
        if (type == FFaudioEventType.ended) {
          _live.remove(value.handle);
          end = switch (value.reason) {
            _endSkipped => FFaudioEnd.skipped,
            _endError when value.error == ME_ERR_TRUNCATED =>
              FFaudioEnd.truncated,
            _endError => FFaudioEnd.failed,
            _ => FFaudioEnd.finished,
          };
        }
        _events.add(
          FFaudioEvent(
            type,
            value.handle,
            end: end,
            error: value.error,
            duration:
                type == FFaudioEventType.opened ||
                    type == FFaudioEventType.duration
                ? _seconds(value.duration)
                : null,
          ),
        );
      }
    } finally {
      calloc.free(event);
    }
    if (_live.isEmpty) {
      _poll?.cancel();
      _poll = null;
    }
  }

  @override
  int play(String source) => _track(source, _native.me_play);

  @override
  int queue(String source) => _track(source, _native.me_queue);

  @override
  int queueMix(
    String source, {
    required Duration start,
    required Duration fade,
    bool limitSum = false,
  }) => _track(
    source,
    (path) => _native.me_queue_mix(
      path,
      start.inMicroseconds / Duration.microsecondsPerSecond,
      fade.inMicroseconds / Duration.microsecondsPerSecond,
      limitSum ? 1 : 0,
    ),
  );

  @override
  void setTrackEnd(int handle, Duration position) => _check(
    _native.me_set_track_end(
      handle,
      position.inMicroseconds / Duration.microsecondsPerSecond,
    ),
  );

  @override
  void setTrackGain(int handle, double gain) =>
      _check(_native.me_set_track_gain(handle, gain.clamp(0.0, 4.0)));

  @override
  void setTrackSpeed(int handle, double speed) =>
      _check(_native.me_set_track_speed(handle, speed.clamp(0.25, 4.0)));

  @override
  void setTrackFilters(int handle, String filters) {
    final graph = filters.toNativeUtf8();
    try {
      _check(_native.me_set_track_filters(handle, graph.cast()));
    } finally {
      malloc.free(graph);
    }
  }

  @override
  void finishFade() => _check(_native.me_finish_fade());

  @override
  Future<Duration?> probeDuration(String source) async {
    final cancel = Completer<void>();
    final limit = Timer(const Duration(seconds: 10), cancel.complete);
    try {
      final decoder = await FFaudioDecoder.open(source, cancel: cancel.future);
      final duration = decoder.duration;
      await decoder.close();
      return duration;
    } finally {
      limit.cancel();
    }
  }

  @override
  void clearQueue() => _check(_native.me_clear_queue());

  @override
  void pause(bool paused) => _check(_native.me_pause(paused ? 1 : 0));

  @override
  void seek(Duration position) => _check(
    _native.me_seek(
      position.isNegative
          ? 0
          : position.inMicroseconds / Duration.microsecondsPerSecond,
    ),
  );

  @override
  void stop() => _check(_native.me_stop());

  @override
  void setVolume(double volume) =>
      _check(_native.me_set_volume(volume.clamp(0.0, 1.0)));

  @override
  void setSpeed(double speed, {required bool keepPitch}) =>
      _check(_native.me_set_speed(speed.clamp(0.25, 4.0), keepPitch ? 1 : 0));

  @override
  void setEqualizer(List<double> values) {
    final copy = malloc<Double>(values.length);
    try {
      copy.asTypedList(values.length).setAll(0, values);
      _check(_native.me_set_equalizer(copy, values.length));
    } finally {
      malloc.free(copy);
    }
  }

  @override
  void setPitch(double factor) =>
      _check(_native.me_set_pitch(factor.clamp(0.5, 2.0)));

  @override
  void setSkipSilence(bool skip) =>
      _check(_native.me_set_skip_silence(skip ? 1 : 0));

  @override
  void setSpatial(bool spatial) =>
      _check(_native.me_set_spatial(spatial ? 1 : 0));

  @override
  FFaudioStatus status() {
    final out = calloc<me_status_t>();
    try {
      _check(_native.me_get_status(out));
      return FFaudioStatus(
        handle: out.ref.handle,
        position: _seconds(out.ref.position),
        duration: _seconds(out.ref.duration),
        paused: out.ref.paused != 0,
      );
    } finally {
      calloc.free(out);
    }
  }

  @override
  FFaudioOutput output() {
    final out = calloc<me_output_t>();
    try {
      _check(_native.me_get_output(out));
      final value = out.ref;
      return FFaudioOutput(
        open: value.open != 0,
        sampleRate: value.sample_rate,
        channels: value.channels,
        deviceId: value.device_id,
        underruns: value.underruns,
        latencyMs: value.latency_ms,
        reopenCount: value.reopen_count,
        callbacks: value.callbacks,
        soundFrames: value.sound_frames,
        shortfallFrames: value.shortfall_frames,
        startFrames: value.start_frames,
        networkFrames: value.network_frames,
      );
    } finally {
      calloc.free(out);
    }
  }
}

/// PCM of one file or descriptor path, beside playback and independent of the
/// player. Every call runs on the decoder's own isolate, one at a time.
class FFaudioDecoder {
  FFaudioDecoder._(
    this._commands,
    this._address,
    this.channels,
    this.sampleRate,
    this.duration,
  );

  final SendPort _commands;
  final int _address;
  final int channels;
  final int sampleRate;
  final Duration? duration;

  final _interrupted = Completer<void>();
  Future<void>? _closed;

  /// [sampleRate] 0 keeps the source's own rate. When [cancel] completes while
  /// the source is still opening, the open fails with a cancelled error.
  static Future<FFaudioDecoder> open(
    String source, {
    int sampleRate = 0,
    Future<void>? cancel,
  }) async {
    final native = FFaudioBindings(DynamicLibrary.open(_library));
    final ticket = native.me_decoder_ticket();
    unawaited(cancel?.then((_) => native.me_decoder_cancel_open(ticket)));
    final ready = ReceivePort();
    final isolate = await Isolate.spawn(_work, (
      ready.sendPort,
      FFaudioEngine.source(source),
      sampleRate,
      ticket,
    ), onExit: ready.sendPort);
    final reply = await ready.first;
    if (reply case (
      final SendPort commands,
      final int address,
      final int channels,
      final int rate,
      final double seconds,
    )) {
      return FFaudioDecoder._(
        commands,
        address,
        channels,
        rate,
        _seconds(seconds),
      );
    }
    isolate.kill();
    throw FFaudioException(reply is int ? reply : -9);
  }

  /// Up to [frames] frames of interleaved samples, empty at the end.
  Future<Float32List> read(int frames) async {
    final reply = await _call(frames);
    if (reply is Float32List) return reply;
    throw FFaudioException(reply as int);
  }

  Future<void> seek(Duration position) async {
    final reply = await _call(position);
    if (reply != 0) throw FFaudioException(reply as int);
  }

  /// Ends a waiting [read] and every later one with a cancelled error.
  void interrupt() {
    if (_closed != null || _interrupted.isCompleted) return;
    FFaudioBindings(
      DynamicLibrary.open(_library),
    ).me_decoder_interrupt(Pointer.fromAddress(_address));
    _interrupted.complete();
  }

  Future<void> close() {
    if (_closed != null) return _closed!;
    interrupt();
    final done = ReceivePort();
    _commands.send((done.sendPort, null));
    return _closed = done.first;
  }

  Future<Object?> _call(Object command) {
    if (_closed != null || _interrupted.isCompleted) {
      return Future.value(_cancelled);
    }
    final port = ReceivePort();
    _commands.send((port.sendPort, command));
    // A descriptor read that blocks in the kernel is not waited for.
    return Future.any([
      port.first,
      _interrupted.future.then((_) => _cancelled),
    ]).whenComplete(port.close);
  }

  static void _work((SendPort, String, int, int) arguments) {
    final (ready, source, sampleRate, ticket) = arguments;
    final native = FFaudioBindings(DynamicLibrary.open(_library));
    final path = source.toNativeUtf8();
    final format = calloc<me_pcm_format_t>();
    final error = calloc<Int>();
    final decoder = native.me_decoder_open(
      path.cast(),
      sampleRate,
      format,
      error,
      ticket,
    );
    final channels = format.ref.channels;
    final rate = format.ref.sample_rate;
    final duration = format.ref.duration;
    final code = error.value;
    malloc.free(path);
    calloc.free(format);
    calloc.free(error);
    if (decoder == nullptr) {
      ready.send(code);
      return;
    }
    final commands = ReceivePort();
    commands.listen((message) {
      final (SendPort reply, Object? command) = message as (SendPort, Object?);
      switch (command) {
        case final int frames:
          final buffer = calloc<Float>(frames * channels);
          final got = native.me_decoder_read(decoder, buffer, frames);
          reply.send(
            got < 0
                ? got
                : Float32List.fromList(buffer.asTypedList(got * channels)),
          );
          calloc.free(buffer);
        case final Duration position:
          reply.send(
            native.me_decoder_seek(
              decoder,
              position.inMicroseconds / Duration.microsecondsPerSecond,
            ),
          );
        default:
          native.me_decoder_close(decoder);
          commands.close();
          reply.send(null);
      }
    });
    ready.send((commands.sendPort, decoder.address, channels, rate, duration));
  }
}
