import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/services/playback_deck.dart';
import 'package:mornye/services/playback_output_volume.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() => playbackOutputVolume.value = 1);
  tearDown(() => playbackOutputVolume.value = 1);

  test(
    'fine gain restores its exact percentage and disabling returns unity',
    () async {
      SharedPreferences.setMockInitialValues({});
      final volume = FinePlayerVolume();
      await volume.restore();
      expect(volume.value, isNull);
      await volume.setPercent(53);
      final reopened = FinePlayerVolume();
      await reopened.restore();
      expect(reopened.value, 53);
      expect(playbackOutputVolume.value, 0.53);
      await reopened.setPercent(null);
      expect(playbackOutputVolume.value, 1);
      expect(
        (await SharedPreferences.getInstance()).containsKey(
          FinePlayerVolume.storageKey,
        ),
        isFalse,
      );
    },
  );
}
