import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/services/media3_playback_deck.dart';
import 'package:mornye/services/music_playback_deck.dart';
import 'package:mornye/services/music_player_runtime.dart';
import 'package:mornye/services/playback_deck.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  setUp(() {
    for (final name in [
      'xyz.luan/audioplayers',
      'xyz.luan/audioplayers.global',
      'xyz.luan/audioplayers.global/events',
    ]) {
      messenger.setMockMethodCallHandler(MethodChannel(name), (call) async {
        final arguments = call.arguments;
        if (call.method == 'create' && arguments is Map) {
          messenger.setMockMethodCallHandler(
            MethodChannel(
              'xyz.luan/audioplayers/events/${arguments['playerId']}',
            ),
            (_) async => null,
          );
        }
        return null;
      });
    }
  });

  tearDown(() {
    debugDefaultTargetPlatformOverride = null;
  });

  test('the runtime creates the Android decks', () async {
    const dependencies = PlaybackDependencies();
    final created = <PlaybackDeck>[];
    debugDefaultTargetPlatformOverride = TargetPlatform.android;
    try {
      // The main deck plays through media3 with audioplayers as its first
      // engine. Previews stay on audioplayers.
      created
        ..add(dependencies.createDeck('main'))
        ..add(dependencies.createPreviewDeck('preview'));
      expect(
        created.first,
        isA<Media3EngineDeck>().having(
          (deck) => deck.activeDeck,
          'activeDeck',
          isA<AudioplayersPlaybackDeck>(),
        ),
      );
      expect(created.last, isA<AudioplayersPlaybackDeck>());
    } finally {
      for (final deck in created) {
        await deck.dispose();
      }
    }
  });
}
