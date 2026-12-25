import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math' as math;
import 'dart:typed_data';

import 'package:audio_service/audio_service.dart';
import 'package:audioplayers/audioplayers.dart';
import 'package:ffmpeg_kit_flutter_new_audio/ffaudio.dart';
import 'package:ffmpeg_kit_flutter_new_audio/ffmpeg_kit.dart';
import 'package:ffmpeg_kit_flutter_new_audio/return_code.dart';
import 'package:flutter/widgets.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:path_provider/path_provider.dart';
import 'package:mornye/models/settings.dart';
import 'package:mornye/providers/music_player_provider.dart';
import 'package:mornye/providers/preview_player_provider.dart';
import 'package:mornye/services/media_kind.dart';
import 'package:mornye/services/music_player_service.dart';
import 'package:mornye/services/platform_bridge.dart';
import 'package:mornye/services/playback_deck.dart';

const _rate = 44100;

/// Set for the two runs around a killed process, see README.
const _killRestore = bool.fromEnvironment('FFAUDIO_KILL_RESTORE');

/// Stereo 16-bit sine, quiet enough for a phone on a desk.
Uint8List _wav(int seconds, {int hertz = 440}) {
  final frames = _rate * seconds;
  final wav = Uint8List(44 + frames * 4);
  final data = ByteData.sublistView(wav);
  wav.setRange(0, 4, 'RIFF'.codeUnits);
  data.setUint32(4, wav.length - 8, Endian.little);
  wav.setRange(8, 16, 'WAVEfmt '.codeUnits);
  data.setUint32(16, 16, Endian.little);
  data.setUint16(20, 1, Endian.little);
  data.setUint16(22, 2, Endian.little);
  data.setUint32(24, _rate, Endian.little);
  data.setUint32(28, _rate * 4, Endian.little);
  data.setUint16(32, 4, Endian.little);
  data.setUint16(34, 16, Endian.little);
  wav.setRange(36, 40, 'data'.codeUnits);
  data.setUint32(40, frames * 4, Endian.little);
  for (var i = 0; i < frames; i++) {
    final value = (1000 * math.sin(2 * math.pi * hertz * i / _rate)).round();
    data.setInt16(44 + i * 4, value, Endian.little);
    data.setInt16(46 + i * 4, value, Endian.little);
  }
  return wav;
}

/// Files with range requests, an endless station at about real time and a
/// download that stops after its first seconds.
Future<HttpServer> _serve(
  Map<String, Uint8List> files,
  Uint8List station,
) async {
  final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
  server.listen((request) async {
    final response = request.response;
    final name = request.uri.pathSegments.last;
    try {
      if (name == 'station.mp3') {
        response.headers.contentType = ContentType('audio', 'mpeg');
        // A burst first, as stations send, then the rate of the sound.
        for (var i = 0; i < 4; i++) {
          response.add(station);
        }
        while (true) {
          response.add(station);
          await response.flush();
          await Future<void>.delayed(const Duration(seconds: 1));
        }
      }
      // Never answered: a decoder waits in its open.
      if (name == 'hang.wav') return;
      final body = files[name == 'stall.wav' ? 'song.wav' : name];
      if (body == null) {
        response.statusCode = HttpStatus.notFound;
        return await response.close();
      }
      final range = RegExp(
        r'bytes=(\d+)-',
      ).firstMatch(request.headers.value(HttpHeaders.rangeHeader) ?? '');
      final from = range == null ? 0 : int.parse(range.group(1)!);
      if (range != null) {
        response.statusCode = HttpStatus.partialContent;
        response.headers.set(
          HttpHeaders.contentRangeHeader,
          'bytes $from-${body.length - 1}/${body.length}',
        );
      }
      response.contentLength = body.length - from;
      if (name == 'stall.wav') {
        response.add(Uint8List.sublistView(body, from, from + _rate * 8));
        await response.flush();
        return;
      }
      response.add(Uint8List.sublistView(body, from));
      await response.close();
    } on Object {
      // The player hung up.
    }
  });
  return server;
}

void _result(String text) {
  debugPrint('RESULT $text');
}

/// A result the host waits for: also in the device log, which the test
/// runner's own output does not reach.
void _tellHost(String text) {
  _result(text);
  Zone.root.print('RESULT $text');
}

/// Production playback on the FFaudio engine, on a phone:
/// `flutter test --dart-define=FFAUDIO_ENGINE=true
/// integration_test/ffaudio_playback_test.dart -d DEVICE`.
///
/// At MEDIA_KEYS the host must send MEDIA_PAUSE then MEDIA_PLAY, and at
/// SCREEN_OFF turn the screen off and on again, or the test fails.
void main() {
  final binding = IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  testWidgets(
    'the app plays every kind of source on the FFaudio engine',
    (tester) async {
      expect(playbackFFaudioEngine.value, isTrue, reason: 'FFAUDIO_ENGINE');
      await tester.pumpWidget(const SizedBox.shrink());
      final cache = await getTemporaryDirectory();
      final folder = await cache.createTemp('ffaudio-app-');
      // /data/user/0/<package>/cache
      final package = cache.parent.path.split('/').last;
      final song = _wav(30);
      final file = File('${folder.path}/song.wav')..writeAsBytesSync(song);
      File('${folder.path}/album.wav').writeAsBytesSync(_wav(30, hertz: 550));
      File('${folder.path}/album.cue').writeAsStringSync(
        'FILE "album.wav" WAVE\n'
        '  TRACK 01 AUDIO\n    INDEX 01 00:00:00\n'
        '  TRACK 02 AUDIO\n    INDEX 01 00:10:00\n'
        '  TRACK 03 AUDIO\n    INDEX 01 00:20:00\n',
      );
      // The CUE sheet is read by the app's backend, as at app start.
      // Its storage may not lie inside a directory it may write to.
      final backend = await cache.createTemp('ffaudio-backend-');
      final data = await Directory('${backend.path}/data').create();
      final extensions = await Directory('${backend.path}/extensions').create();
      await PlatformBridge.initExtensionSystem(
        extensions.path,
        data.path,
        masterKey: base64Encode(List<int>.filled(32, 1)),
        lyricsProviders: const [],
        lyricsFetchOptions: const {},
        allowedDirectories: [folder.path],
      );
      final stationFile = '${folder.path}/second.mp3';
      final session = await FFmpegKit.execute(
        '-f lavfi -i sine=frequency=330:sample_rate=44100 -t 1 '
        '-c:a libmp3lame -b:a 128k -write_xing 0 -id3v2_version 0 '
        '"$stationFile"',
      );
      expect(ReturnCode.isSuccess(await session.getReturnCode()), isTrue);
      final server = await _serve({
        'song.wav': song,
      }, File(stationFile).readAsBytesSync());
      String url(String name) => 'http://127.0.0.1:${server.port}/$name';
      final document =
          'content://$package.fileProvider/cache/'
          '${folder.path.split('/').last}/song.wav';

      late PlaybackDeck deck;
      final runtime = MusicPlayerRuntime(
        settings: const AppSettings(
          pauseOnMute: false,
          autoplayPersonalization: false,
        ),
        dependencies: PlaybackDependencies(
          createDeck: (id) {
            final created = const PlaybackDependencies().createDeck(id);
            if (id.startsWith('music-player')) deck = created;
            return created;
          },
        ),
      );
      ProviderContainer? container;
      try {
        final handler = await runtime.initialize();
        final engine = FFaudioEngine.instance;

        Future<void> wait(double seconds) => Future<void>.delayed(
          Duration(milliseconds: (seconds * 1000).round()),
        );

        Future<double> position() async =>
            (await deck.getCurrentPosition())!.inMilliseconds / 1000;

        Future<void> until(String what, FutureOr<bool> Function() holds) async {
          final watch = Stopwatch()..start();
          while (!await holds()) {
            if (watch.elapsed > const Duration(seconds: 20)) {
              fail(
                'Timed out waiting for $what: '
                '${handler.playbackState.value.processingState} '
                '${handler.playbackState.value.errorMessage}',
              );
            }
            await wait(0.05);
          }
        }

        PlayableMedia media(
          String id,
          String source, {
          MediaKind kind = MediaKind.song,
        }) => PlayableMedia(
          id: id,
          source: source,
          title: id,
          artist: 'Test fixture',
          kind: kind,
          collectionId: kind == MediaKind.song ? null : 'ffaudio-test',
        );

        Future<double> plays(String what, PlayableMedia item) async {
          final watch = Stopwatch()..start();
          await handler.setQueueAndPlay([item]);
          await until(
            what,
            () async => engine.status().handle != 0 && await position() > 0,
          );
          final started = watch.elapsedMilliseconds;
          final from = await position();
          await wait(1.5);
          final to = await position();
          expect(to - from, greaterThan(1), reason: what);
          expect(handler.playbackState.value.playing, isTrue, reason: what);
          _result(
            '$what: started in $started ms, position $to, '
            'duration ${(await deck.getDuration())?.inMilliseconds} ms',
          );
          return to;
        }

        await plays('local file', media('local', file.path));
        await handler.pause();
        // What the output already holds is still heard.
        await wait(0.5);
        final paused = await position();
        await wait(1);
        expect(await position(), closeTo(paused, 0.05));
        await handler.seek(const Duration(seconds: 12));
        await handler.play();
        await until('seek', () async => await position() > 12.5);

        _tellHost('MEDIA_KEYS');
        var sawPause = false;
        var sawPlayAgain = false;
        for (var i = 0; i < 80; i++) {
          final playing = handler.playbackState.value.playing;
          if (!playing) sawPause = true;
          if (sawPause && playing) sawPlayAgain = true;
          await wait(0.1);
        }
        _result('media keys: paused=$sawPause playing again=$sawPlayAgain');
        expect(sawPause, isTrue, reason: 'no MEDIA_PAUSE arrived');
        expect(sawPlayAgain, isTrue, reason: 'no MEDIA_PLAY arrived');
        await handler.play();

        final before = await position();
        _tellHost('SCREEN_OFF');
        final states = <AppLifecycleState?>{};
        for (var i = 0; i < 10; i++) {
          await wait(1);
          states.add(binding.lifecycleState);
        }
        final after = await position();
        expect(after - before, greaterThan(8));
        _result(
          'screen off window: advanced ${after - before} s, '
          'lifecycle ${states.map((state) => state?.name).toList()}',
        );
        expect(
          states,
          anyOf(
            contains(AppLifecycleState.hidden),
            contains(AppLifecycleState.paused),
          ),
          reason: 'the screen never went off',
        );
        await until(
          'screen on again',
          () => binding.lifecycleState == AppLifecycleState.resumed,
        );

        // Another player takes the audio focus for a while, then gives it
        // back: the music pauses and returns by itself.
        await handler.seek(const Duration(seconds: 3));
        await wait(1);
        final other = AudioPlayer();
        try {
          await other.setAudioContext(
            AudioContext(
              android: const AudioContextAndroid(
                audioFocus: AndroidAudioFocus.gainTransient,
              ),
            ),
          );
          await other.play(DeviceFileSource(file.path), volume: 0);
          await until('focus loss', () => !handler.playbackState.value.playing);
          await wait(0.5);
          final held = await position();
          await wait(1.5);
          expect(await position(), closeTo(held, 0.05));
          await other.stop();
          await until(
            'focus return',
            () async =>
                handler.playbackState.value.playing &&
                await position() > held + 0.5,
          );
          _result('focus: paused at $held s, playing again by itself');
        } finally {
          await other.dispose();
        }

        // A preview takes the engine; the song is loaded again where it was.
        container = ProviderContainer(
          overrides: [musicPlayerRuntimeProvider.overrideWithValue(runtime)],
        );
        final previews = container.read(previewPlayerProvider.notifier);
        // Far from the end, however long the steps above took.
        await handler.seek(const Duration(seconds: 5));
        await wait(1);
        final kept = await position();
        for (var round = 0; round < 3; round++) {
          await previews.play(url('song.wav'));
          if (round < 2) await previews.stop();
        }
        await until(
          'preview',
          () =>
              container!.read(previewPlayerProvider).status ==
              PreviewStatus.playing,
        );
        await wait(1.5);
        expect(handler.playbackState.value.playing, isFalse);
        await previews.stop();
        await handler.play();
        await until('music again', () async => await position() > kept + 0.5);
        expect(await position(), lessThan(kept + 4));
        _result('preview: music back at ${await position()} s from $kept s');

        await plays('SAF document', media('document', document));

        // The deck reads the whole file: the clip is 10 s to 20 s of it.
        final inClip = await plays(
          'CUE clip',
          media('cue', '${folder.path}/album.cue#track02'),
        );
        expect(inClip, inInclusiveRange(10, 14));
        await until(
          'CUE clip length',
          () => handler.mediaItem.value?.duration?.inSeconds == 10,
        );
        await handler.seek(const Duration(seconds: 9));
        await until(
          'CUE clip end',
          () =>
              handler.playbackState.value.processingState ==
              AudioProcessingState.completed,
        );
        expect(await position(), closeTo(20, 0.5));
        _result('CUE clip: ended at its own end');

        // Cancelled while opening, then another song.
        unawaited(handler.setQueueAndPlay([media('stall', url('stall.wav'))]));
        await wait(0.3);
        final stopping = Stopwatch()..start();
        await handler.stop();
        expect(stopping.elapsed, lessThan(const Duration(seconds: 2)));
        _result('stop while loading: ${stopping.elapsedMilliseconds} ms');

        await plays('loopback http', media('http', url('song.wav')));
        await plays(
          'podcast',
          media('episode', url('song.wav'), kind: MediaKind.episode),
        );

        final book = media('book', file.path, kind: MediaKind.book);
        await plays('audiobook', book);
        await handler.seek(const Duration(seconds: 20));
        await wait(1.5);
        await handler.pause();
        final left = await position();
        await plays('between', media('between', file.path));
        await handler.setQueueAndPlay([book]);
        await until('resume', () async => await position() > 10);
        expect(await position(), closeTo(left, 3));
        _result('audiobook: left at $left s, resumed at ${await position()} s');

        await handler.setQueueAndPlay([
          media('radio', url('station.mp3'), kind: MediaKind.radio),
        ]);
        await until(
          'radio',
          () async => engine.status().handle != 0 && await position() > 5,
        );
        expect(handler.playbackState.value.playing, isTrue);
        expect(handler.mediaItem.value?.duration, isNull);
        _result('radio: playing at ${await position()} s, no duration');

        await handler.stop();
        await handler.restoreSession(
          items: [media('restored', file.path)],
          index: 0,
          position: const Duration(seconds: 8),
          shuffle: false,
          replaceStoppedQueue: true,
        );
        await handler.play();
        await until('restore', () async => await position() > 8.5);
        _result('restored session (same process): at ${await position()} s');

        // The typed PCM API beside the playing song, which must outlast it.
        final long = File('${folder.path}/long.wav')
          ..writeAsBytesSync(_wav(180));
        await plays('beside the PCM decoder', media('long', long.path));
        final songAt = await position();
        final beside = Stopwatch()..start();
        Future<int> count(FFaudioDecoder decoder) async {
          var frames = 0;
          while (true) {
            final block = await decoder.read(4096);
            if (block.isEmpty) return frames;
            frames += block.length ~/ decoder.channels;
          }
        }

        final lease = (await PlatformBridge.openContentUriPlaybackLease(
          document,
        ))!;
        try {
          for (final source in [file.path, lease.path]) {
            for (final rate in [0, 48000]) {
              final decoder = await FFaudioDecoder.open(
                source,
                sampleRate: rate,
              );
              final frames = await count(decoder);
              expect(decoder.channels, 2);
              expect(decoder.sampleRate, rate == 0 ? _rate : rate);
              expect(frames, rate == 0 ? 30 * _rate : closeTo(30 * rate, 1));
              await decoder.seek(const Duration(seconds: 29));
              expect(
                await count(decoder),
                closeTo(decoder.sampleRate, rate == 0 ? 0 : 64),
              );
              await decoder.close();
              await expectLater(
                decoder.read(1),
                throwsA(isA<FFaudioException>()),
              );
              _result(
                'PCM ${source == file.path ? 'file' : 'descriptor'} at '
                '${decoder.sampleRate} Hz: $frames frames',
              );
            }
          }
        } finally {
          await PlatformBridge.closeContentUriPlaybackLease(lease.token);
        }
        // An open the server never answers ends when it is cancelled, also
        // when it was cancelled before it started.
        for (final delay in [Duration.zero, const Duration(seconds: 1)]) {
          final opening = Stopwatch()..start();
          await expectLater(
            FFaudioDecoder.open(
              url('hang.wav'),
              cancel: Future<void>.delayed(delay),
            ),
            throwsA(
              isA<FFaudioException>().having(
                (error) => error.cancelled,
                'cancelled',
                isTrue,
              ),
            ),
          );
          final waited = opening.elapsed - delay;
          expect(waited, lessThan(const Duration(seconds: 2)));
          _result('PCM cancelled open: ${waited.inMilliseconds} ms');
        }
        final blocked = await FFaudioDecoder.open(url('stall.wav'));
        final waiting = expectLater(
          count(blocked),
          throwsA(
            isA<FFaudioException>().having(
              (error) => error.cancelled,
              'cancelled',
              isTrue,
            ),
          ),
        );
        await wait(1);
        final cancelling = Stopwatch()..start();
        blocked.interrupt();
        await waiting;
        await blocked.close();
        expect(cancelling.elapsed, lessThan(const Duration(seconds: 2)));
        _result('PCM blocked read: ${cancelling.elapsedMilliseconds} ms');
        // The song played on, in real time, through all of it.
        expect(
          await position() - songAt,
          closeTo(beside.elapsedMilliseconds / 1000, 1),
        );
        expect(handler.playbackState.value.playing, isTrue);
        _result('PCM decoding took ${beside.elapsedMilliseconds} ms');

        await handler.setQueueAndPlay([media('gone', url('missing.wav'))]);
        await until(
          'error',
          () =>
              handler.playbackState.value.processingState ==
              AudioProcessingState.error,
        );
        _result('missing source: error shown');
        await plays('after an error', media('again', file.path));

        // The next song is queued in the engine and follows without a gap.
        final album = File('${folder.path}/album.wav').path;
        await handler.setQueueAndPlay([
          media('first', file.path),
          media('second', album),
        ]);
        await until('the first song', () async => await position() > 0.5);
        await handler.seek(const Duration(seconds: 24));
        await wait(2);
        final missing = engine.output().shortfallFrames;
        final phases = <AudioProcessingState>{};
        final watching = handler.playbackState.listen(
          (state) => phases.add(state.processingState),
        );
        await until(
          'the gapless join',
          () => handler.mediaItem.value?.id == 'second',
        );
        await wait(1);
        await watching.cancel();
        expect(phases, {AudioProcessingState.ready});
        expect(engine.output().shortfallFrames, missing, reason: 'a gap');
        expect(await position(), inInclusiveRange(0.3, 3));
        _result('gapless join: no missing frames, ${phases.single.name}');

        // A queued song that can not be opened never cuts the current one.
        final broken = File('${folder.path}/broken.flac')
          ..writeAsStringSync('not audio');
        await handler.setQueueAndPlay([
          media('whole', file.path),
          media('broken', broken.path),
          media('good', album),
        ]);
        await until('the whole song', () async => await position() > 0.5);
        await handler.seek(const Duration(seconds: 24));
        final unplayable = <UnplayableSong>[];
        final listening = runtime.unplayableSongs.listen(unplayable.add);
        var reached = 0.0;
        await until('the broken song', () async {
          if (handler.mediaItem.value?.id != 'whole') return true;
          // The position falls back to 0 when the song completes.
          reached = math.max(reached, await position());
          return false;
        });
        expect(reached, greaterThan(29.5), reason: 'the song was cut');
        // Only then is it reported, as when it is played by itself: a file
        // the engine can not decode gives way to the next song.
        await until(
          'the good song',
          () async =>
              handler.mediaItem.value?.id == 'good' &&
              handler.playbackState.value.playing &&
              await position() > 0.5,
        );
        await listening.cancel();
        expect(unplayable, [(format: 'FLAC', skipped: true)]);
        _result('broken queued song: whole song heard to $reached s');

        // Dispose while playing: nothing reaches the deck afterwards.
        container.dispose();
        container = null;
        await handler.stop();
        await AudioService.synchronizePlaybackState();
      } finally {
        container?.dispose();
        await runtime.dispose();
        await FFaudioEngine.instance.shutdown();
        await server.close(force: true);
        await folder.delete(recursive: true);
        await backend.delete(recursive: true);
      }
      await Future<void>.delayed(const Duration(seconds: 1));
      expect(tester.takeException(), isNull);
      _result('disposed');
    },
    skip: !Platform.isAndroid || _killRestore,
    timeout: const Timeout(Duration(minutes: 8)),
  );

  // The first launch saves a session and asks to be killed; the next launch
  // of the same install restores it.
  testWidgets(
    'a killed app restores its session on the FFaudio engine',
    (tester) async {
      expect(playbackFFaudioEngine.value, isTrue, reason: 'FFAUDIO_ENGINE');
      await tester.pumpWidget(const SizedBox.shrink());
      final folder = await getApplicationSupportDirectory();
      final file = File('${folder.path}/ffaudio-kill-restore.wav');
      final saved = File('${folder.path}/ffaudio-kill-restore.saved');
      late PlaybackDeck deck;
      final runtime = MusicPlayerRuntime(
        settings: const AppSettings(
          pauseOnMute: false,
          autoplayPersonalization: false,
        ),
        dependencies: PlaybackDependencies(
          createDeck: (id) {
            final created = const PlaybackDependencies().createDeck(id);
            if (id.startsWith('music-player')) deck = created;
            return created;
          },
        ),
      );
      final handler = await runtime.initialize();
      Future<double> position() async =>
          (await deck.getCurrentPosition())!.inMilliseconds / 1000;

      if (!saved.existsSync()) {
        file.writeAsBytesSync(_wav(60));
        await handler.setQueueAndPlay([
          PlayableMedia(
            id: 'killed',
            source: file.path,
            title: 'killed',
            artist: 'Test fixture',
          ),
        ]);
        await Future<void>.delayed(const Duration(seconds: 2));
        await handler.seek(const Duration(seconds: 20));
        await Future<void>.delayed(const Duration(seconds: 1));
        await handler.pause();
        await Future<void>.delayed(const Duration(seconds: 2));
        saved.writeAsStringSync('${await position()}');
        _tellHost('KILL_ME saved at ${saved.readAsStringSync()} s');
        await Future<void>.delayed(const Duration(minutes: 2));
        fail('the host did not kill the app');
      }

      final left = double.parse(saved.readAsStringSync());
      try {
        await runtime.restoreSession();
        expect(handler.mediaItem.value?.title, 'killed');
        expect(handler.playbackState.value.playing, isFalse);
        await handler.play();
        await Future<void>.delayed(const Duration(seconds: 2));
        expect(await position(), inInclusiveRange(left, left + 4));
        _tellHost(
          'restored after a killed process: left at $left s, '
          'playing at ${await position()} s',
        );
      } finally {
        await handler.stop();
        await runtime.dispose();
        await FFaudioEngine.instance.shutdown();
        saved.deleteSync();
        file.deleteSync();
      }
    },
    skip: !Platform.isAndroid || !_killRestore,
    timeout: const Timeout(Duration(minutes: 5)),
  );
}
