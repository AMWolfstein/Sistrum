import 'dart:io';

import 'package:audio_service/audio_service.dart' show MediaItem;
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/utils/cover_references.dart';
import 'package:path/path.dart' as p;

void main() {
  test('a track artwork cache copy is not a durable cover', () {
    final cache = p.join(
      Directory.systemTemp.path,
      'track_artwork',
      'poster.png',
    );
    expect(durableCoverReference(cache), isNull);
    expect(
      durableCoverReference(
        p.join('/data/user/0/app/cache', 'track_artwork', 'poster.png'),
      ),
      isNull,
    );
  });

  test('a track artwork cover falls back to the song\'s own cover', () {
    const original = 'https://img.example.test/song.jpg';
    final item = MediaItem(
      id: '/music/song.flac',
      title: 'Song',
      artUri: Uri.file(
        p.join(Directory.systemTemp.path, 'track_artwork', 'poster.png'),
      ),
      extras: const {'originalArtUri': original},
    );
    expect(durableMediaCover(item), original);
  });

  test('a library cover and a remote cover stay durable', () {
    final cover = p.join('/data/user/0/app/files', 'library_covers', 'a.jpg');
    expect(durableCoverReference(cover), cover);
    const remote = 'https://img.example.test/cover.jpg';
    expect(durableCoverReference(remote), remote);
  });
}
