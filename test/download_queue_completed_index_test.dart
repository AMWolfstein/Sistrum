import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:sistrum/models/download_item.dart';
import 'package:sistrum/models/settings.dart';
import 'package:sistrum/models/track.dart';
import 'package:sistrum/providers/download_queue_provider.dart';
import 'package:sistrum/providers/local_library_provider.dart';
import 'package:sistrum/providers/settings_provider.dart';

import 'support/fixed_settings.dart';

const _track = Track(
  id: 'example:track',
  name: 'Downloaded song',
  artistName: 'Artist',
  albumName: 'Album',
  duration: 180,
);

final _item = DownloadItem(
  id: 'queue-item',
  track: _track,
  service: 'example',
  createdAt: DateTime.utc(2026),
);

class _Queue extends DownloadQueueNotifier {
  @override
  DownloadQueueState build() => DownloadQueueState(
    items: [_item],
    lookup: DownloadQueueLookup.fromItems([_item]),
  );
}

class _Library extends LocalLibraryNotifier {
  final indexed = <String>[];

  @override
  LocalLibraryState build() => LocalLibraryState();

  @override
  Future<void> indexDownloadedDocument(String path) async => indexed.add(path);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('a completed download is indexed when history is off', () async {
    SharedPreferences.setMockInitialValues({});
    final library = _Library();
    final container = ProviderContainer(
      overrides: [
        settingsProvider.overrideWith(
          () => FixedSettingsNotifier(
            const AppSettings(
              localLibraryEnabled: true,
              saveDownloadHistory: false,
            ),
          ),
        ),
        downloadQueueProvider.overrideWith(_Queue.new),
        localLibraryProvider.overrideWith(() => library),
      ],
    );
    addTearDown(container.dispose);
    container
        .read(downloadQueueProvider.notifier)
        .updateItemStatus(
          _item.id,
          DownloadStatus.completed,
          filePath: 'content://com.android.externalstorage.documents/song.flac',
        );
    await Future<void>.delayed(Duration.zero);
    expect(library.indexed, [
      'content://com.android.externalstorage.documents/song.flac',
    ]);
  });
}
