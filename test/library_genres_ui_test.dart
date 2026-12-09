import 'package:material_ui/material_ui.dart';
import 'dart:io';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/l10n/app_localizations.dart';
import 'package:sistrum/models/library_database_models.dart';
import 'package:sistrum/models/settings.dart';
import 'package:sistrum/models/unified_library_item.dart';
import 'package:sistrum/providers/download_queue_provider.dart';
import 'package:sistrum/providers/library_browse_provider.dart';
import 'package:sistrum/providers/library_genres_provider.dart';
import 'package:sistrum/providers/library_song_reads.dart';
import 'package:sistrum/providers/music_player_provider.dart';
import 'package:sistrum/providers/settings_provider.dart';
import 'package:sistrum/screens/library_mix_screen.dart';
import 'package:sistrum/screens/sistrum_library_screen.dart';
import 'package:sistrum/services/playable_media.dart' show PlayableMedia;
import 'package:sistrum/theme/app_theme.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/track_card.dart';

import 'support/fixed_settings.dart';
import 'support/tooltip_finder.dart';

const _rock = LibraryBrowseEntry(
  source: '',
  key: 'rock',
  name: 'Rock',
  artist: '',
  samplePath: '',
  trackCount: 3,
);

const _jazz = LibraryBrowseEntry(
  source: '',
  key: 'jazz',
  name: 'Jazz',
  artist: '',
  samplePath: '',
  trackCount: 1,
);

UnifiedLibraryItem _song(String id) {
  final path = '${_music.path}/$id.flac';
  File(path)
    ..createSync(recursive: true)
    ..writeAsBytesSync(const [0]);
  return UnifiedLibraryItem.fromLocalLibrary(
    LocalLibraryItem(
      id: id,
      trackName: 'Song $id',
      artistName: 'Artist $id',
      albumName: 'Album $id',
      filePath: path,
      scannedAt: DateTime(2026, 11, 16),
      duration: 200,
    ),
  );
}

final _music = Directory.systemTemp.createTempSync('genre-ui');

final _songs = {
  'rock': [_song('r1'), _song('r2'), _song('r3')],
  'jazz': [_song('j1')],
};

class _History extends DownloadHistoryNotifier {
  @override
  DownloadHistoryState build() => DownloadHistoryState();
}

class _Player implements MusicPlayerController {
  final queues = <List<String>>[];
  final starts = <int>[];
  final shuffles = <bool>[];

  @override
  Future<void> playAll(
    List<PlayableMedia> items, {
    int initialIndex = 0,
    Duration? initialPosition,
  }) async {
    queues.add([for (final media in items) media.source]);
    starts.add(initialIndex);
  }

  @override
  Future<void> setShuffle(bool enabled) async => shuffles.add(enabled);

  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

Future<_Player> _pump(
  WidgetTester tester,
  Widget home, {
  required bool sistrum,
  bool desktop = false,
  List<LibraryBrowseEntry> genres = const [_rock, _jazz],
  List<UnifiedLibraryItem> albumSongs = const [],
}) async {
  tester.view.physicalSize = desktop
      ? const Size(1280, 900)
      : const Size(390, 844);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  final player = _Player();
  await tester.pumpWidget(
    ProviderScope(
      overrides: [
        settingsProvider.overrideWith(
          () => FixedSettingsNotifier(
            const AppSettings(listeningStatisticsEnabled: false),
          ),
        ),
        downloadHistoryProvider.overrideWith(_History.new),
        libraryBrowsePageLoaderProvider.overrideWithValue(
          (_) async => const LibraryBrowsePage([]),
        ),
        libraryGenresProvider.overrideWith((ref) async => genres),
        libraryGenreSongsProvider.overrideWith(
          (ref, genre) async => _songs[genre] ?? const [],
        ),
        libraryAlbumSongsProvider.overrideWith((ref, key) async => albumSongs),
        musicPlayerControllerProvider.overrideWithValue(player),
      ],
      child: MaterialApp(
        theme: sistrum ? SistrumTheme.build(Brightness.dark) : AppTheme.dark(),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: home,
      ),
    ),
  );
  await tester.pump();
  await tester.pump();
  return player;
}

Future<void> _settle(WidgetTester tester) async {
  for (var i = 0; i < 12; i++) {
    await tester.pump(const Duration(milliseconds: 100));
  }
}

void main() {
  tearDownAll(() => _music.deleteSync(recursive: true));
  testWidgets(
    'a mixed album plays the downloaded and scanned songs in displayed order',
    (tester) async {
      const album = LibraryBrowseEntry(
        source: 'mixed',
        key: 'release|artist',
        name: 'Release',
        artist: 'Artist',
        samplePath: '',
        trackCount: 2,
      );
      final downloadPath = '${_music.path}/download.flac';
      File(downloadPath)
        ..createSync(recursive: true)
        ..writeAsBytesSync(const [0]);
      final download = UnifiedLibraryItem.fromDownloadHistory(
        DownloadHistoryItem(
          id: 'd1',
          trackName: 'First song',
          artistName: album.artist,
          albumName: album.name,
          filePath: downloadPath,
          service: 'example',
          downloadedAt: DateTime(2026),
        ),
      );
      final items = [download, _song('second')];
      final player = await _pump(
        tester,
        const LibraryMixScreen.album(album: album),
        sistrum: true,
        albumSongs: items,
      );
      await _settle(tester);
      expect(find.text('Release'), findsWidgets);
      expect(find.text('2 tracks'), findsOneWidget);
      await tester.tap(find.text('Play'));
      await tester.runAsync(
        () => Future<void>.delayed(const Duration(milliseconds: 100)),
      );
      await _settle(tester);
      expect(player.queues.single, [for (final item in items) item.filePath]);
      expect(tester.takeException(), isNull);
    },
  );
  testWidgets('a phone genre refreshes its cached song order', (tester) async {
    final previous = _songs[_rock.key]!;
    addTearDown(() => _songs[_rock.key] = previous);
    _songs[_rock.key] = [_song('old-a'), _song('old-b')];
    await _pump(
      tester,
      const LibraryMixScreen.genre(genre: _rock),
      sistrum: true,
    );
    await _settle(tester);
    expect(find.text('Song old-a'), findsOneWidget);
    expect(find.text('Song new-a'), findsNothing);

    _songs[_rock.key] = [_song('new-a'), _song('new-b')];
    ProviderScope.containerOf(
      tester.element(find.byType(LibraryMixScreen)),
    ).invalidate(libraryGenreSongsProvider(_rock.key));
    await _settle(tester);
    expect(find.text('Song old-a'), findsNothing);
    expect(
      tester.getTopLeft(find.text('Song new-a')).dy,
      lessThan(tester.getTopLeft(find.text('Song new-b')).dy),
    );
    expect(tester.takeException(), isNull);
  });

  for (final desktop in [false]) {
    testWidgets('the Sistrum Library lists genres and opens one '
        '(desktop: $desktop)', (tester) async {
      await _pump(
        tester,
        Scaffold(body: SistrumLibraryScreen(onOpenSection: (_) {})),
        sistrum: true,
        desktop: desktop,
      );
      final row = find.widgetWithText(ListTile, 'Genres');
      expect(row, findsOneWidget);

      await tester.tap(row);
      await _settle(tester);
      expect(find.text('Rock'), findsOneWidget);
      // Desktop rows carry the name only.
      expect(find.text('3 tracks'), desktop ? findsNothing : findsOneWidget);
      expect(find.text('Jazz'), findsOneWidget);
      // The page keeps the order the query sorts them in.
      expect(
        tester.getTopLeft(find.text('Rock')).dy,
        lessThan(tester.getTopLeft(find.text('Jazz')).dy),
      );

      await tester.tap(find.text('Jazz'));
      await _settle(tester);
      expect(find.byType(LibraryMixScreen), findsOneWidget);
      expect(find.text('Song j1'), findsOneWidget);
      expect(find.text('Song r1'), findsNothing);
      expect(tester.takeException(), isNull);
    });
  }

  testWidgets('the Sistrum Genres page explains an empty Library', (
    tester,
  ) async {
    await _pump(
      tester,
      Scaffold(
        body: SistrumLibraryScreen(
          page: SistrumLibraryPage.genres,
          onOpenSection: (_) {},
        ),
      ),
      sistrum: true,
      genres: const [],
    );
    await _settle(tester);
    expect(find.text('Your music will appear here'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  for (final desktop in [false]) {
    for (final sistrum in [false, true]) {
      testWidgets('a genre lists exactly its songs, and Play and Shuffle '
          'queue them (desktop: $desktop, Sistrum: $sistrum)', (tester) async {
        final player = await _pump(
          tester,
          const LibraryMixScreen.genre(genre: _rock),
          sistrum: sistrum,
          desktop: desktop,
        );
        await _settle(tester);

        expect(find.text('Rock'), findsWidgets);
        expect(find.text('3 tracks'), findsOneWidget);
        // A genre is not a mix: no artists line or daily refresh.
        expect(find.text('Updated daily'), findsNothing);
        for (final id in ['r1', 'r2', 'r3']) {
          expect(find.text('Song $id'), findsOneWidget);
        }
        expect(find.text('Song j1'), findsNothing);
        expect(find.byType(TrackCard), findsNWidgets(3));

        await tester.tap(find.text('Play'));
        await tester.runAsync(
          () => Future<void>.delayed(const Duration(milliseconds: 100)),
        );
        await _settle(tester);
        final queue = [
          '${_music.path}/r1.flac',
          '${_music.path}/r2.flac',
          '${_music.path}/r3.flac',
        ];
        expect(player.queues.single, queue);
        expect(player.starts.single, 0);
        expect(player.shuffles, [false]);

        await tester.tap(findByTooltip('Shuffle').hitTestable().first);
        await tester.runAsync(
          () => Future<void>.delayed(const Duration(milliseconds: 100)),
        );
        await _settle(tester);
        expect(player.queues.last, queue);
        expect(player.shuffles.last, isTrue);
        expect(tester.takeException(), isNull);
      });
    }
  }
}
