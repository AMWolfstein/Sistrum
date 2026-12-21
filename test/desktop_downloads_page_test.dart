import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/models/download_item.dart';
import 'package:mornye/models/track.dart';
import 'package:mornye/providers/download_queue_provider.dart';
import 'package:mornye/providers/extension_provider.dart';
import 'package:mornye/providers/settings_provider.dart';
import 'package:mornye/screens/queue_tab.dart';
import 'package:mornye/theme/app_theme.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/track_card.dart';

import 'support/fixed_settings.dart';

class _History extends DownloadHistoryNotifier {
  @override
  DownloadHistoryState build() => DownloadHistoryState();
}

class _Extensions extends ExtensionNotifier {
  @override
  ExtensionState build() => const ExtensionState();
}

class _Queue extends DownloadQueueNotifier {
  _Queue(this.statuses);

  final List<DownloadStatus> statuses;

  @override
  DownloadQueueState build() => const DownloadQueueState().copyWith(
    items: [
      for (final (index, status) in statuses.indexed)
        DownloadItem(
          id: 'download-$index',
          track: Track(
            id: 'example:song-$index',
            name: 'Song $index',
            artistName: 'Artist',
            albumName: 'Album',
            duration: 180,
          ),
          service: 'example-provider',
          status: status,
          error: status == DownloadStatus.failed ? 'Track not found' : null,
          createdAt: DateTime.utc(2026),
        ),
    ],
  );
}

Future<void> _pump(
  WidgetTester tester,
  List<DownloadStatus> statuses, {
  required bool mornye,
  required bool desktop,
}) async {
  tester.view.physicalSize = const Size(1200, 800);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  await tester.pumpWidget(
    ProviderScope(
      overrides: [
        settingsProvider.overrideWith(FixedSettingsNotifier.new),
        downloadHistoryProvider.overrideWith(_History.new),
        downloadQueueProvider.overrideWith(() => _Queue(statuses)),
        extensionProvider.overrideWith(_Extensions.new),
      ],
      child: MaterialApp(
        theme: mornye ? MornyeTheme.build(Brightness.dark) : AppTheme.dark(),
        localizationsDelegates: appLocalizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: const Scaffold(body: QueueTab(librarySection: 'downloads')),
      ),
    ),
  );
  await tester.pump();
  await tester.pump(const Duration(milliseconds: 600));
}

void main() {
  const busy = [
    DownloadStatus.queued,
    DownloadStatus.queued,
    DownloadStatus.failed,
  ];

  for (final (mornye, desktop) in [(false, false), (true, false)]) {
    testWidgets('Mornye $mornye, desktop $desktop keeps the track cards', (
      tester,
    ) async {
      await _pump(tester, busy, mornye: mornye, desktop: desktop);
      expect(find.byType(TrackCard), findsNWidgets(3));
      expect(find.byKey(const ValueKey('downloads-pause')), findsNothing);
      expect(
        find.byKey(const ValueKey('downloads-desktop-heading')),
        findsNothing,
      );
    });
  }
}
