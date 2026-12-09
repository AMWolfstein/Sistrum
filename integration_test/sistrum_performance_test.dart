import 'sistrum_artwork_performance_test.dart' as artwork;
import 'sistrum_lyrics_performance_test.dart' as lyrics;
import 'sistrum_rendering_performance_test.dart' as rendering;
import 'sistrum_screens_performance_test.dart' as screens;
import 'performance_probe.dart';

void main() {
  PerformanceTestBinding.ensureInitialized();
  rendering.main();
  screens.main();
  artwork.main();
  lyrics.main();
}
