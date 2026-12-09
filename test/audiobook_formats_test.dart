import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/services/cast_playback_deck.dart';

void main() {
  test('an .m4b book file is MP4 audio to cast', () {
    expect(CastPlaybackDeck.mimeType('m4b'), 'audio/mp4');
  });
}
