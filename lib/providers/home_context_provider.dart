import 'package:connectivity_plus/connectivity_plus.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mornye/models/library_database_models.dart';
import 'package:mornye/providers/library_counts_provider.dart';
import 'package:mornye/services/connectivity_monitor.dart';
import 'package:mornye/services/lyrics_output.dart';

/// The Library's own Hi-Res quality filter: 24-bit and up.
const homeHiResQuality = 'hires';

/// Albums the Hi-Res shelf shows at most.
const homeHiResShelfLimit = 12;

/// The Library albums that pass the Library's Hi-Res filter, [limit] of
/// them from [offset] in title order.
QueueLibraryDbQuery homeHiResAlbumQuery({
  required bool includeLocal,
  required int limit,
  int offset = 0,
}) => QueueLibraryDbQuery(
  includeLocal: includeLocal,
  quality: homeHiResQuality,
  sortMode: 'a-z',
  limit: limit,
  offset: offset,
);

/// Counts the albums [homeHiResAlbumQuery] lists.
LibraryCountsRequest homeHiResCountsRequest({required bool includeLocal}) =>
    LibraryCountsRequest(
      searchQuery: '',
      filterSource: null,
      filterQuality: homeHiResQuality,
      filterFormat: null,
      filterMetadata: null,
      localLibraryEnabled: includeLocal,
    );

/// The output music plays on, as the Home screen follows it.
final homeOutputWatcherProvider = Provider<LyricsOutputWatcher>(
  (ref) => LyricsOutputWatcher.instance,
);

/// Whether Android plays through a USB audio device. Nothing is known before
/// the first answer, and other platforms never say so.
final homeHiResOutputProvider = NotifierProvider<HomeHiResOutput, bool>(
  HomeHiResOutput.new,
);

class HomeHiResOutput extends Notifier<bool> {
  @override
  bool build() {
    final output = ref.watch(homeOutputWatcherProvider)..start();
    bool read() =>
        const {'usb', 'usb_headset'}.contains(output.current.value?.type);

    void changed() => state = read();
    output.current.addListener(changed);
    ref.onDispose(() => output.current.removeListener(changed));
    return read();
  }
}

/// Whether [results] say the device has no network at all.
@visibleForTesting
bool homeIsOffline(List<ConnectivityResult> results) =>
    results.isNotEmpty &&
    results.every((result) => result == ConnectivityResult.none);

/// Whether the device has no network. Unknown counts as online, so Home
/// keeps its shelves when connectivity cannot be read.
final homeOfflineProvider = StreamProvider.autoDispose<bool>((ref) async* {
  final monitor = ConnectivityMonitor.instance;
  try {
    yield homeIsOffline(await monitor.check());
  } on Object {
    // No connectivity reading here: never offline.
    yield false;
    return;
  }
  yield* monitor.changes.map(homeIsOffline).handleError((Object _) {});
});
