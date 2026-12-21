import 'dart:async';
import 'dart:io';

import 'package:material_ui/material_ui.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_riverpod/misc.dart' show Override;
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/models/download_item.dart';
import 'package:mornye/models/settings.dart';
import 'package:mornye/models/track.dart';
import 'package:mornye/providers/download_queue_provider.dart';
import 'package:mornye/providers/playback_provider.dart';
import 'package:mornye/providers/settings_provider.dart';
import 'package:mornye/providers/track_provider.dart';
import 'package:mornye/screens/artist_screen.dart';
import 'package:mornye/theme/app_theme.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/artist_featured_album_card.dart';
import 'package:mornye/widgets/in_library_badge.dart';
import 'package:mornye/widgets/settings_group.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'support/fixed_settings.dart';

class _Queue extends DownloadQueueNotifier {
  @override
  DownloadQueueState build() => const DownloadQueueState();

  void publish(DownloadItem? item) => state = state.copyWith(items: [?item]);
}

class _History extends DownloadHistoryNotifier {
  _History(this.filePath);

  final String filePath;

  @override
  DownloadHistoryState build() => DownloadHistoryState();

  void finish(DownloadItem item) {
    state = DownloadHistoryState(
      items: [
        DownloadHistoryItem(
          id: item.id,
          spotifyId: item.track.id,
          trackName: item.track.name,
          artistName: item.track.artistName,
          albumName: item.track.albumName,
          filePath: filePath,
          service: item.service,
          downloadedAt: item.createdAt,
        ),
      ],
    );
  }
}

void main() {
  Future<void> pumpArtist(
    WidgetTester tester, {
    bool mornye = true,
    List<Override> overrides = const [],
  }) async {
    SharedPreferences.setMockInitialValues({});
    await tester.binding.setSurfaceSize(const Size(430, 1200));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    const channel = MethodChannel('com.zarz.mornye/backend');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(channel, (_) async => null);
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    await tester.pumpWidget(
      ProviderScope(
        overrides: overrides,
        child: MaterialApp(
          theme: mornye ? MornyeTheme.build(Brightness.dark) : AppTheme.dark(),
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: ArtistScreen(
            artistId: 'example-artist',
            artistName: 'Example Artist',
            albums: [
              for (var i = 0; i < 6; i++)
                ArtistAlbum(
                  id: 'album-$i',
                  name: 'Album $i',
                  releaseDate: '2024-03-0${i + 1}',
                  totalTracks: 4,
                  albumType: 'album',
                  artists: 'Example Artist',
                ),
            ],
            topTracks: [
              for (var i = 0; i < 7; i++)
                Track(
                  id: 'song-$i',
                  name: 'Song $i',
                  artistName: 'Example Artist',
                  albumName: 'Example Album',
                  duration: 180,
                ),
            ],
          ),
        ),
      ),
    );
    await tester.pump(const Duration(seconds: 1));
  }

  Future<void> dispose(WidgetTester tester) async {
    await tester.pumpWidget(const SizedBox());
    await tester.pump(const Duration(seconds: 1));
  }

  Future<void> waitFor(WidgetTester tester, Completer<void> done) async {
    for (var attempt = 0; attempt < 500 && !done.isCompleted; attempt++) {
      await tester.runAsync(
        () => Future<void>.delayed(const Duration(milliseconds: 10)),
      );
      await tester.pump();
    }
    expect(done.isCompleted, isTrue);
  }

  testWidgets('only the downloaded popular song rebuilds', (tester) async {
    final directory = Directory.systemTemp.createTempSync('artist-highlight-');
    addTearDown(() => directory.deleteSync(recursive: true));
    final file = File('${directory.path}/song.flac')
      ..writeAsBytesSync(const []);
    final queue = _Queue();
    final history = _History(file.path);
    final played = <String>[];
    final opened = Completer<void>();
    await pumpArtist(
      tester,
      overrides: [
        settingsProvider.overrideWith(
          () =>
              FixedSettingsNotifier(const AppSettings(playerMode: 'external')),
        ),
        downloadQueueProvider.overrideWith(() => queue),
        downloadHistoryProvider.overrideWith(() => history),
        downloadHistoryBatchExistsProvider.overrideWith(
          (ref, request) async => const <String>{},
        ),
        playbackProvider.overrideWith(
          () => PlaybackController(
            openExternal: (path) async {
              played.add(path);
              opened.complete();
            },
          ),
        ),
      ],
    );
    final artist = tester.widget<ArtistScreen>(find.byType(ArtistScreen));
    final item = DownloadItem(
      id: 'download',
      track: artist.topTracks![1],
      service: 'example',
      status: DownloadStatus.downloading,
      createdAt: DateTime(2026),
    );
    queue.publish(item);
    await tester.pumpAndSettle();
    final rebuilt = <String>[];
    final previous = debugOnRebuildDirtyWidget;
    debugOnRebuildDirtyWidget = (element, builtOnce) {
      previous?.call(element, builtOnce);
      final widget = element.widget;
      if (widget is Text && (widget.data?.startsWith('Song ') ?? false)) {
        rebuilt.add(widget.data!);
      }
    };
    try {
      for (var i = 1; i <= 5; i++) {
        queue.publish(item.copyWith(progress: i / 5));
        await tester.pump();
      }
      expect(rebuilt, isEmpty);
      history.finish(item);
      await tester.pumpAndSettle();
    } finally {
      debugOnRebuildDirtyWidget = previous;
    }
    expect(rebuilt, ['Song 1']);
    expect(find.byType(InLibraryBadge), findsOneWidget);
    await tester.tap(find.text('Song 1'));
    await tester.pumpAndSettle();
    expect(played, isEmpty);
    queue.publish(null);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Song 1'));
    await waitFor(tester, opened);
    await tester.pumpAndSettle();
    expect(played, [file.path]);
    await dispose(tester);
  });

  testWidgets('phones keep the stacked Mornye artist layout', (tester) async {
    await pumpArtist(tester);
    final featured = find.byType(ArtistFeaturedAlbumCard);
    expect(featured, findsOneWidget);
    expect(find.text('Latest Release'), findsOneWidget);
    expect(find.text('Top Songs'), findsNothing);
    expect(find.byKey(const ValueKey('artist-highlights')), findsNothing);
    expect(
      find.descendant(of: featured, matching: find.text('Album 5')),
      findsOneWidget,
    );

    // The newest album precedes Popular vertically, and songs remain a list.
    final card = tester.getRect(featured);
    final popular = tester.getRect(find.text('Popular'));
    final firstSong = tester.getRect(find.text('Song 0'));
    final secondSong = tester.getRect(find.text('Song 1'));
    expect(popular.top, greaterThanOrEqualTo(card.bottom));
    expect(firstSong.top, greaterThan(popular.bottom));
    expect(secondSong.top, greaterThan(firstSong.bottom));
    expect(secondSong.left, closeTo(firstSong.left, 0.01));
    expect(tester.takeException(), isNull);
    await dispose(tester);
  });

  testWidgets('Material joins a page of popular songs into one list', (
    tester,
  ) async {
    await pumpArtist(tester, mornye: false);
    Finder row(int song) => find
        .ancestor(of: find.text('Song $song'), matching: find.byType(Material))
        .first;
    BorderRadius corners(int song) =>
        (tester.widget<Material>(row(song)).shape! as RoundedRectangleBorder)
                .borderRadius
            as BorderRadius;
    final fill = settingsGroupColor(tester.element(find.text('Popular')));
    for (final song in [0, 1, 4]) {
      expect(tester.widget<Material>(row(song)).color, fill);
    }
    // Large corners close the run, small ones sit between its rows.
    expect(corners(0).topLeft.x, greaterThan(corners(0).bottomLeft.x));
    expect(corners(1).topLeft, corners(1).bottomLeft);
    expect(corners(4).bottomLeft, corners(0).topLeft);
    expect(
      tester.getRect(row(1)).top - tester.getRect(row(0)).bottom,
      closeTo(2, 0.01),
    );
    expect(tester.getRect(row(0)).left, 16);
    expect(tester.takeException(), isNull);
    await dispose(tester);
  });
}
