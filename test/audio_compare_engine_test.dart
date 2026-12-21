import 'dart:async';
import 'dart:io';
import 'dart:typed_data';

import 'package:ffmpeg_kit_flutter_new_audio/media_information.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/services/audio_analysis_ffmpeg.dart';
import 'package:mornye/services/audio_analysis_jobs.dart';
import 'package:mornye/services/audio_compare_engine.dart';
import 'package:mornye/services/ffmpeg_models.dart';

MediaInformation _media({
  String codec = 'flac',
  int sampleRate = 44100,
  int channels = 2,
  double duration = 60,
}) => MediaInformation({
  'streams': [
    {
      'codec_type': 'audio',
      'codec_name': codec,
      'sample_rate': '$sampleRate',
      'channels': channels,
      'duration': '$duration',
      'bits_per_raw_sample': codec == 'flac' ? '24' : '0',
    },
  ],
  'format': {'format_name': codec, 'duration': '$duration'},
});

/// FFmpeg stand-in: writes the files a command names, then waits for the
/// test to finish or cancel it.
class _FakeFFmpeg {
  final started = <List<String>>[];
  final sessions = <int, Completer<FFmpegSessionResult>>{};
  final startedSignal = StreamController<int>.broadcast();
  int _next = 1;
  bool autoComplete = false;
  int returnCode = 0;

  Future<({int id, Future<FFmpegSessionResult> completed})> start(
    List<String> arguments,
  ) async {
    started.add(arguments);
    for (final argument in arguments) {
      if (argument.endsWith('.f32') || argument.endsWith('.rgba')) {
        await File(argument).writeAsBytes(Uint8List(64));
      }
    }
    final id = _next++;
    final completer = Completer<FFmpegSessionResult>();
    sessions[id] = completer;
    if (autoComplete) {
      completer.complete(
        FFmpegSessionResult(
          returnCode: returnCode,
          logs: () async => 'fake log',
        ),
      );
    }
    startedSignal.add(id);
    return (id: id, completed: completer.future);
  }

  Future<void> cancel(int id) async {
    final completer = sessions[id];
    if (completer != null && !completer.isCompleted) {
      completer.complete(
        FFmpegSessionResult(returnCode: 255, logs: () async => 'cancelled'),
      );
    }
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  late Directory temp;
  setUp(() async {
    temp = await Directory.systemTemp.createTemp('audio-compare-test-');
  });
  tearDown(() async {
    if (await temp.exists()) await temp.delete(recursive: true);
  });

  Future<List<String>> leftovers() async => [
    await for (final entity in temp.list())
      if (entity.path.contains('audio-compare-')) entity.path,
  ];

  AudioCompareEngine engine(
    _FakeFFmpeg ffmpeg, {
    Map<String, MediaInformation?> probes = const {},
  }) => AudioCompareEngine(
    start: ffmpeg.start,
    cancel: ffmpeg.cancel,
    probe: (path) async => probes.containsKey(path) ? probes[path] : _media(),
    temporaryDirectory: () async => temp,
  );

  test('cancelling mid-run stops FFmpeg and removes temporary files', () async {
    final ffmpeg = _FakeFFmpeg();
    final compare = engine(ffmpeg);
    final stages = <AudioCompareStage>[];
    final firstStart = ffmpeg.startedSignal.stream.first;
    final result = compare.compare(
      referencePath: '/music/a.flac',
      otherPath: '/music/a.mp3',
      onStage: stages.add,
    );
    await firstStart;
    // The excerpt pass has written its outputs into the run directory.
    expect(await leftovers(), hasLength(1));
    compare.cancel();
    await expectLater(result, throwsA(isA<AudioAnalysisCancelled>()));
    expect(await leftovers(), isEmpty);
    expect(stages, [AudioCompareStage.preparing, AudioCompareStage.aligning]);
    expect(ffmpeg.started, hasLength(1));
  });

  test('disposing the engine also cancels and cleans up', () async {
    final ffmpeg = _FakeFFmpeg();
    final compare = engine(ffmpeg);
    final firstStart = ffmpeg.startedSignal.stream.first;
    final result = compare.compare(
      referencePath: '/music/a.flac',
      otherPath: '/music/a.mp3',
    );
    await firstStart;
    compare.dispose();
    await expectLater(result, throwsA(isA<AudioAnalysisCancelled>()));
    expect(await leftovers(), isEmpty);
  });

  test('a failed decode is an error and still cleans up', () async {
    final ffmpeg = _FakeFFmpeg()
      ..autoComplete = true
      ..returnCode = 1;
    await expectLater(
      engine(
        ffmpeg,
      ).compare(referencePath: '/music/a.flac', otherPath: '/music/b.mp3'),
      throwsA(
        isA<AudioCompareException>().having(
          (e) => e.failure,
          'failure',
          AudioCompareFailure.decodeFailed,
        ),
      ),
    );
    expect(await leftovers(), isEmpty);
  });

  test('AC-4 is refused before any decode', () async {
    final ffmpeg = _FakeFFmpeg();
    await expectLater(
      engine(
        ffmpeg,
        probes: {'/music/b.m4a': _media(codec: 'ac4')},
      ).compare(referencePath: '/music/a.flac', otherPath: '/music/b.m4a'),
      throwsA(
        isA<UnsupportedAudioAnalysisCodecException>().having(
          (e) => e.codecLabel,
          'codec',
          'AC-4',
        ),
      ),
    );
    expect(ffmpeg.started, isEmpty);
  });

  test('an unreadable file names the file', () async {
    final ffmpeg = _FakeFFmpeg();
    await expectLater(
      engine(
        ffmpeg,
        probes: {'/music/broken.mp3': null},
      ).compare(referencePath: '/music/a.flac', otherPath: '/music/broken.mp3'),
      throwsA(
        isA<AudioCompareException>()
            .having((e) => e.failure, 'failure', AudioCompareFailure.unreadable)
            .having((e) => e.fileName, 'file', 'broken.mp3'),
      ),
    );
  });

  test('files shorter than two seconds are refused', () async {
    final ffmpeg = _FakeFFmpeg();
    await expectLater(
      engine(
        ffmpeg,
        probes: {'/music/short.mp3': _media(duration: 1.5)},
      ).compare(referencePath: '/music/a.flac', otherPath: '/music/short.mp3'),
      throwsA(
        isA<AudioCompareException>().having(
          (e) => e.failure,
          'failure',
          AudioCompareFailure.tooShort,
        ),
      ),
    );
    expect(ffmpeg.started, isEmpty);
  });

  test('a content URI reference is copied and the copy deleted', () async {
    final ffmpeg = _FakeFFmpeg()
      ..autoComplete = true
      ..returnCode = 1;
    final copy = File('${temp.path}/saf-copy.flac');
    final compare = AudioCompareEngine(
      start: ffmpeg.start,
      cancel: ffmpeg.cancel,
      probe: (path) async => _media(),
      temporaryDirectory: () async => temp,
      copyContentUri: (uri) async {
        await copy.writeAsBytes([1, 2, 3]);
        return copy.path;
      },
    );
    await expectLater(
      compare.compare(
        referencePath: 'content://provider/tree/primary%3AMusic%2Fsong.flac',
        otherPath: '/music/b.mp3',
      ),
      throwsA(isA<AudioCompareException>()),
    );
    expect(ffmpeg.started.first, contains(copy.path));
    expect(await copy.exists(), isFalse);
  });

  test('display names of paths and URIs', () {
    expect(audioCompareDisplayName('/music/Artist/Song.flac'), 'Song.flac');
    expect(audioCompareDisplayName(r'C:\Music\Song.mp3'), 'Song.mp3');
    expect(
      audioCompareDisplayName(
        'content://provider/document/primary%3AMusic%2FSong.m4a',
      ),
      'Song.m4a',
    );
    expect(
      audioCompareDisplayName('network://nas/Music/Song.flac'),
      'Song.flac',
    );
  });
}
