import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/services/ffmpeg_support.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const ffmpeg = MethodChannel('flutter.arthenica.com/ffmpeg_kit');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  tearDown(() => messenger.setMockMethodCallHandler(ffmpeg, null));

  test(
    'FFmpegExecution.command reaches the Android FFmpegKit channel',
    () async {
      List<String>? arguments;
      messenger.setMockMethodCallHandler(ffmpeg, (call) async {
        if (call.method == 'ffmpegSession') {
          arguments = List<String>.from(
            (call.arguments as Map)['arguments'] as List,
          );
          throw PlatformException(code: 'fixture_stop');
        }
        return null;
      });

      final result = await FFmpegExecution.command(
        '-i in.flac -c:a flac out.flac',
      );

      expect(arguments, ['-i', 'in.flac', '-c:a', 'flac', 'out.flac']);
      expect(result.success, isFalse);
    },
  );

  test('FFmpegExecution.cancel sends the session id to FFmpegKit', () async {
    Object? cancelled;
    messenger.setMockMethodCallHandler(ffmpeg, (call) async {
      if (call.method == 'cancelSession') {
        cancelled = (call.arguments as Map)['sessionId'];
      }
      return null;
    });

    await FFmpegExecution.cancel(42);

    expect(cancelled, 42);
  });
}
