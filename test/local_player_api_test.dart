import 'dart:convert';
import 'dart:io';

import 'package:audio_service/audio_service.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/services/local_player_api.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('returns only a thumbnail of the selected image', () async {
    final cover = File('icon_android.png');
    final image = await LocalPlayerArtwork().read(cover.absolute.uri);
    expect(image, startsWith('data:image/png;base64,'));
    final bytes = base64Decode(image!.split(',').last);
    final header = bytes.buffer.asByteData(bytes.offsetInBytes);
    expect(header.getUint32(16), 144);
    expect(header.getUint32(20), 144);
  });

  test(
    'status returns presentation data without media paths or private URLs',
    () async {
      final snapshot = localPlayerSnapshot(
        MediaItem(
          id: '/private/song',
          title: 'Song',
          artist: 'Artist',
          duration: const Duration(minutes: 4),
          artUri: Uri.file('/private/art.png'),
          extras: const {'source': 'secret'},
        ),
        PlaybackState(
          shuffleMode: AudioServiceShuffleMode.all,
          repeatMode: AudioServiceRepeatMode.one,
          updatePosition: const Duration(seconds: 20),
        ),
        lyrics: true,
        volume: 0.3,
      );
      expect(snapshot['artwork'], hasLength(64));
      expect(snapshot['positionMs'], 20000);
      expect(snapshot['durationMs'], 240000);
      expect(snapshot['shuffle'], true);
      expect(snapshot['repeat'], 'one');
      expect(snapshot['lyrics'], true);
      expect(jsonEncode(snapshot), isNot(contains('private')));
      expect(jsonEncode(snapshot), isNot(contains('secret')));
      expect(
        await LocalPlayerArtwork().read(Uri.parse('file://example.org/art')),
        isNull,
      );
    },
  );
}
