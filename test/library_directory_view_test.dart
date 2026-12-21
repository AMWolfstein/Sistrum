import 'dart:async';

import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/models/download_history.dart';
import 'package:mornye/models/settings.dart';
import 'package:mornye/models/unified_library_item.dart';
import 'package:mornye/providers/library_directory_provider.dart';
import 'package:mornye/providers/music_player_provider.dart';
import 'package:mornye/providers/playback_provider.dart';
import 'package:mornye/providers/settings_provider.dart';
import 'package:mornye/screens/library_directory_screen.dart';
import 'package:mornye/services/library_directory_index.dart';
import 'package:mornye/services/playable_media.dart';
import 'package:mornye/theme/app_theme.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/app_sliver_header.dart';
import 'package:mornye/widgets/library_directory_view.dart';
import 'package:mornye/widgets/library_track_selection_bar.dart';
import 'package:mornye/widgets/track_card.dart';

import 'support/fixed_settings.dart';
import 'support/tooltip_finder.dart';

class _Playback extends PlaybackController {
  final queues = <List<String>>[];
  final starts = <int>[];

  @override
  Future<void> playMediaQueue(
    Iterable<PlayableMedia> queue, {
    required int startIndex,
    required String externalPath,
  }) async {
    queues.add([for (final media in queue) media.source]);
    starts.add(startIndex);
  }
}

const _root = '/storage/emulated/0/Music';

/// Two album folders, a song beside them and a CUE sheet in one of them.
final _paths = {
  'a1': '$_root/Artist A/Album A/01 First.flac',
  'a2': '$_root/Artist A/Album A/02 Second.flac',
  'cue': '$_root/Artist A/Album A/sheet.cue#track1',
  'b1': '$_root/Artist B/Album B/01 Other.flac',
  'loose': '$_root/Loose.flac',
};

UnifiedLibraryItem _item(String id) => UnifiedLibraryItem.fromDownloadHistory(
  DownloadHistoryItem(
    id: id,
    trackName: 'Song $id',
    artistName: 'Artist',
    albumName: 'Album',
    filePath: _paths[id]!,
    service: 'example-provider',
    downloadedAt: DateTime(2026, 10, 24),
  ),
);

LibraryDirectoryIndex _index([Map<String, String>? paths]) =>
    LibraryDirectoryIndex.build([
      for (final MapEntry(key: id, value: path) in (paths ?? _paths).entries)
        LibraryDirectoryEntry(source: 'downloaded', id: id, path: path),
    ]);

Future<_Playback> _pump(
  WidgetTester tester, {
  LibraryDirectoryIndex? index,
  UnifiedLibraryItem Function(String id) song = _item,
  Widget? home,
  bool mornye = false,
  bool desktop = false,
}) async {
  tester.view.physicalSize = const Size(1000, 1600);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  final playback = _Playback();
  await tester.pumpWidget(
    ProviderScope(
      overrides: [
        // These tests play songs with a tap on the row.
        settingsProvider.overrideWith(
          () => FixedSettingsNotifier(
            const AppSettings(librarySongTap: AppSettings.librarySongTapPlay),
          ),
        ),
        libraryDirectoryIndexProvider.overrideWith(
          (ref) async => index ?? _index(),
        ),
        libraryDirectoryItemsLoaderProvider.overrideWithValue(
          (tracks) async => [for (final track in tracks) song(track.id)],
        ),
        currentMediaItemProvider.overrideWithBuild(
          (ref, notifier) => Stream.value(null),
        ),
        playbackProvider.overrideWith(() => playback),
      ],
      child: MaterialApp(
        theme: mornye ? MornyeTheme.build(Brightness.light) : AppTheme.light(),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: home ?? const LibraryDirectoryScreen(),
      ),
    ),
  );
  await tester.pumpAndSettle();
  return playback;
}

void main() {
  testWidgets('opens where the music starts and walks into a folder', (
    tester,
  ) async {
    final playback = await _pump(tester);

    expect(find.text('Folders'), findsWidgets);
    expect(find.text(_root), findsOneWidget);
    expect(find.text('2 folders · 5 tracks'), findsOneWidget);
    expect(find.widgetWithText(TrackCard, 'Artist A'), findsOneWidget);
    expect(find.widgetWithText(TrackCard, 'Artist B'), findsOneWidget);
    expect(find.widgetWithText(TrackCard, 'Song loose'), findsOneWidget);

    await tester.tap(find.widgetWithText(TrackCard, 'Artist A'));
    await tester.pumpAndSettle();
    await tester.tap(find.widgetWithText(TrackCard, 'Album A'));
    await tester.pumpAndSettle();
    expect(find.text('$_root/Artist A/Album A'), findsOneWidget);
    expect(find.text('3 tracks'), findsOneWidget);

    // A tap on a song queues the folder's songs from it, the CUE track
    // among them, and its button opens the details instead.
    final song = find.widgetWithText(TrackCard, 'Song a2');
    expect(
      find.descendant(of: song, matching: findByTooltip('Show details')),
      findsOneWidget,
    );
    await tester.tap(song);
    await tester.pumpAndSettle();
    expect(playback.queues.single, [_paths['a1'], _paths['a2'], _paths['cue']]);
    expect(playback.starts.single, 1);
  });

  testWidgets('Play queues every song under the folder in order', (
    tester,
  ) async {
    final playback = await _pump(tester);

    await tester.tap(find.text('Play').first);
    await tester.pumpAndSettle();
    expect(playback.queues.single, [
      _paths['loose'],
      _paths['a1'],
      _paths['a2'],
      _paths['cue'],
      _paths['b1'],
    ]);
    expect(playback.starts.single, 0);
  });

  testWidgets('Play on a folder of CUE tracks alone plays them', (
    tester,
  ) async {
    final playback = await _pump(
      tester,
      index: _index({'cue': _paths['cue']!}),
    );

    await tester.tap(find.text('Play').first);
    await tester.pumpAndSettle();
    expect(playback.queues.single, [_paths['cue']]);
    expect(
      find.text(
        'This track is part of a CUE sheet. Use Split into Tracks first.',
      ),
      findsNothing,
    );
  });

  testWidgets('a long press selects songs for the Library actions', (
    tester,
  ) async {
    await _pump(tester);

    await tester.longPress(find.widgetWithText(TrackCard, 'Song loose'));
    await tester.pumpAndSettle();
    expect(find.byType(LibraryTrackSelectionBar), findsOneWidget);
    expect(
      tester
          .widget<TrackCard>(find.widgetWithText(TrackCard, 'Song loose'))
          .isSelected,
      isTrue,
    );

    // Back ends the selection before it leaves the page.
    final navigator = tester.state<NavigatorState>(find.byType(Navigator));
    await navigator.maybePop();
    await tester.pumpAndSettle();
    expect(find.byType(LibraryTrackSelectionBar), findsNothing);
    expect(find.byType(LibraryDirectoryView), findsOneWidget);
  });

  testWidgets('a held finger slides over songs to select them', (tester) async {
    await _pump(tester);
    await tester.tap(find.widgetWithText(TrackCard, 'Artist A'));
    await tester.pumpAndSettle();
    await tester.tap(find.widgetWithText(TrackCard, 'Album A'));
    await tester.pumpAndSettle();
    bool selected(String title) => tester
        .widget<TrackCard>(find.widgetWithText(TrackCard, title))
        .isSelected;

    final rows = find.byType(TrackCard);
    final gesture = await tester.startGesture(tester.getCenter(rows.at(0)));
    await tester.pump(const Duration(milliseconds: 600));
    expect(
      [for (var i = 0; i < 3; i++) i].where((i) {
        return tester.widget<TrackCard>(rows.at(i)).isSelected;
      }),
      [0],
    );

    await gesture.moveTo(tester.getCenter(rows.at(2)));
    await tester.pump();
    expect(selected('Song a1'), isTrue);
    expect(selected('Song a2'), isTrue);
    expect(selected('Song cue'), isTrue);

    // Sliding back releases the songs it had passed.
    await gesture.moveTo(tester.getCenter(rows.at(1)));
    await tester.pump();
    expect(
      [
        for (var i = 0; i < 3; i++) tester.widget<TrackCard>(rows.at(i)),
      ].where((row) => row.isSelected).length,
      2,
    );
    await gesture.up();
    await tester.pumpAndSettle();
    expect(find.byType(LibraryTrackSelectionBar), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('lists each volume by its path', (tester) async {
    await _pump(
      tester,
      index: _index({
        'a1': '$_root/Album/1.flac',
        'b1': 'SD Card/Music/Album/1.flac',
      }),
    );

    expect(find.widgetWithText(TrackCard, '$_root/Album'), findsOneWidget);
    expect(
      find.widgetWithText(TrackCard, 'SD Card/Music/Album'),
      findsOneWidget,
    );
  });

  testWidgets('an empty Library names the next step', (tester) async {
    await _pump(tester, index: _index(const {}));

    expect(find.text('No folders yet'), findsOneWidget);
    expect(find.textContaining('Local Library settings'), findsOneWidget);
    expect(find.text('Play'), findsNothing);
  });

  testWidgets('a folder that is gone says so', (tester) async {
    await _pump(tester, home: const LibraryDirectoryScreen(folderKey: 'gone'));

    expect(find.text('This folder is no longer in your Library'), findsOne);
  });

  for (final mornye in [false, true]) {
    testWidgets('songs that fail to load say so (Mornye: $mornye)', (
      tester,
    ) async {
      var fail = true;
      await _pump(
        tester,
        mornye: mornye,
        song: (id) => fail ? throw StateError('unreadable') : _item(id),
      );

      expect(find.text("Couldn't read the songs in this folder"), findsOne);
      expect(find.widgetWithText(TrackCard, 'Song loose'), findsNothing);
      fail = false;
      await tester.tap(find.text('Retry'));
      await tester.pumpAndSettle();
      expect(find.text("Couldn't read the songs in this folder"), findsNothing);
      expect(find.widgetWithText(TrackCard, 'Song loose'), findsOneWidget);
    });
  }

  testWidgets('Mornye lists folders and songs as flat rows', (tester) async {
    await _pump(tester, mornye: true);

    final rows = tester.widgetList<TrackCard>(find.byType(TrackCard));
    expect(rows, isNotEmpty);
    expect(rows.every((row) => row.style == TrackCardStyle.flat), isTrue);
    await tester.tap(find.widgetWithText(TrackCard, 'Artist B'));
    await tester.pumpAndSettle();
    expect(find.widgetWithText(TrackCard, 'Album B'), findsOneWidget);
  });

  testWidgets('Mornye on a computer shows no back button on a sidebar root', (
    tester,
  ) async {
    await _pump(tester, mornye: true, desktop: true, home: const SizedBox());
    final navigator = tester.state<NavigatorState>(find.byType(Navigator));
    unawaited(
      navigator.push(
        MaterialPageRoute<void>(
          builder: (_) =>
              const SidebarRootPage(child: LibraryDirectoryScreen()),
        ),
      ),
    );
    await tester.pumpAndSettle();
    expect(findByTooltip('Back'), findsNothing);

    unawaited(
      navigator.push(
        MaterialPageRoute<void>(builder: (_) => const LibraryDirectoryScreen()),
      ),
    );
    await tester.pumpAndSettle();
    expect(findByTooltip('Back'), findsOneWidget);
  });

  test('Folders is a default Library view', () {
    final container = ProviderContainer(
      overrides: [
        // These tests play songs with a tap on the row.
        settingsProvider.overrideWith(
          () => FixedSettingsNotifier(
            const AppSettings(librarySongTap: AppSettings.librarySongTapPlay),
          ),
        ),
      ],
    );
    addTearDown(container.dispose);

    container.read(settingsProvider.notifier).setDefaultLibraryView('folders');
    expect(container.read(settingsProvider).defaultLibraryView, 'folders');
  });
}
