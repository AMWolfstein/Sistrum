import 'package:connectivity_plus/connectivity_plus.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:sistrum/models/library_database_models.dart';
import 'package:sistrum/providers/library_counts_provider.dart';
import 'package:sistrum/providers/settings_provider.dart';
import 'package:sistrum/services/connectivity_monitor.dart';
import 'package:sistrum/services/music_playback_deck.dart';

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

/// Direct USB reasons that mean the DAC is no longer the output. Others
/// (preparing, a song the DAC refused) leave it as it was.
const _usbOutputLost = {
  'route_changed',
  'no_usb',
  'unsupported',
  'permission_denied',
  'permission_declined',
  'dac_unsupported',
  'dac_open_failed',
  'android_version',
  'exclusive_unavailable',
};

/// Whether the Android direct output (a USB DAC, or a player's own DAC in
/// exclusive mode) is still the output after [status], given [previous].
/// A song change passes through idle and preparing without ending it.
@visibleForTesting
bool homeUsbHiResOutput(
  bool previous,
  UsbAudioStatus status, {
  required bool enabled,
}) {
  if (!enabled) return false;
  if (status.reason == 'active') return true;
  if (_usbOutputLost.contains(status.reason)) return false;
  return previous;
}

/// Whether a DAC is the player's output: the Android direct USB output, since
/// it last opened. Nothing is known before the first song plays through it.
final homeHiResOutputProvider = NotifierProvider<HomeHiResOutput, bool>(
  HomeHiResOutput.new,
);

class HomeHiResOutput extends Notifier<bool> {
  @override
  bool build() {
    final usbEnabled = ref.watch(
      settingsProvider.select((s) => s.usbBitPerfect),
    );

    var usb = false;
    bool read() {
      usb = homeUsbHiResOutput(usb, usbAudioStatus.value, enabled: usbEnabled);
      return usb;
    }

    void changed() => state = read();
    usbAudioStatus.addListener(changed);
    ref.onDispose(() {
      usbAudioStatus.removeListener(changed);
    });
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
