import 'package:audio_service/audio_service.dart' show MediaItem;
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_riverpod/misc.dart' show Override;
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:sistrum/l10n/app_localizations.dart';
import 'package:sistrum/models/home_layout.dart';
import 'package:sistrum/models/library_database_models.dart';
import 'package:sistrum/models/settings.dart';
import 'package:sistrum/models/track.dart';
import 'package:sistrum/models/unified_library_item.dart';
import 'package:sistrum/providers/download_history_provider.dart';
import 'package:sistrum/providers/explore_provider.dart';
import 'package:sistrum/providers/extension_provider.dart';
import 'package:sistrum/providers/home_recommendations_provider.dart';
import 'package:sistrum/providers/home_top_picks_provider.dart';
import 'package:sistrum/providers/library_collections_provider.dart';
import 'package:sistrum/providers/library_mixes_provider.dart';
import 'package:sistrum/providers/music_player_provider.dart';
import 'package:sistrum/providers/recent_access_provider.dart';
import 'package:sistrum/providers/settings_provider.dart';
import 'package:sistrum/providers/weekly_releases_provider.dart';
import 'package:sistrum/screens/home_tab.dart';
import 'package:sistrum/screens/settings/home_layout_page.dart';
import 'package:sistrum/services/playable_media.dart';
import 'package:sistrum/services/weekly_releases.dart';
import 'package:sistrum/theme/app_theme.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'support/fixed_settings.dart';

UnifiedLibraryItem _song(String name, {String? album, String? artist}) =>
    UnifiedLibraryItem.fromLocalLibrary(
      LocalLibraryItem(
        id: name,
        trackName: name,
        artistName: artist ?? 'Artist of $name',
        albumName: album ?? 'Album of $name',
        filePath: '/music/$name.flac',
        scannedAt: DateTime.utc(2026, 10, 1),
      ),
    );

final _nine = [for (var index = 1; index <= 9; index++) _song('Quick $index')];

const _noFeed = AppSettings(homeFeedProvider: AppSettings.homeFeedProviderOff);

List<Override> _overrides(
  AppSettings settings, {
  required bool player,
  required bool saved,
  List<UnifiedLibraryItem>? recentlyAdded,
  Stream<List<WeeklyRelease>>? newReleases,
  List<Track>? recommendations,
}) => [
  homeRecommendationsProvider.overrideWith(
    (ref) async => recommendations ?? const <Track>[],
  ),
  homeNewReleasesProvider.overrideWith(
    (ref) => newReleases ?? Stream.value(const <WeeklyRelease>[]),
  ),
  settingsProvider.overrideWith(() => FixedSettingsNotifier(settings)),
  extensionProvider.overrideWith(_Extensions.new),
  exploreProvider.overrideWith(_Explore.new),
  downloadHistoryProvider.overrideWith(_History.new),
  recentAccessProvider.overrideWith(_Recent.new),
  libraryCollectionsProvider.overrideWith(_Collections.new),
  libraryMixesProvider.overrideWith((ref) async => const []),
  homeTopPicksProvider.overrideWith((ref) async => const <ExploreItem>[]),
  homeRecentlyAddedProvider.overrideWith(
    (ref) async => (
      items: recentlyAdded ?? [_song('Newest')],
      trackCount: recentlyAdded?.length ?? 10,
    ),
  ),
  homeRecentlyPlayedProvider.overrideWith((ref) async => const []),
  homeOnRepeatProvider.overrideWith((ref) async => const []),
  homeLibraryAlbumsProvider.overrideWith((ref) async => const []),
  playerUiEnabledProvider.overrideWithValue(player),
  currentMediaItemProvider.overrideWithBuild(
    (ref, notifier) => Stream<MediaItem?>.value(null),
  ),
  playbackResumeProvider.overrideWith(
    (ref) async => saved
        ? (
            media: const PlayableMedia(
              id: '/music/Album/song.flac',
              source: '/music/Album/song.flac',
              title: 'Saved song',
              artist: 'Artist',
            ),
            position: const Duration(seconds: 23),
          )
        : null,
  ),
];

Future<void> _settle(WidgetTester tester) async {
  for (var frame = 0; frame < 8; frame++) {
    await tester.pump(const Duration(milliseconds: 100));
  }
}

/// Opens [page] in a [width] wide window with [songs] as the Quick play
/// picks. [reads] counts how often Home asked for them.
Future<void> _open(
  WidgetTester tester,
  Widget page, {
  List<UnifiedLibraryItem>? songs,
  AppSettings settings = _noFeed,
  bool sistrum = false,
  bool player = true,
  bool saved = true,
  bool desktop = false,
  double width = 400,
  double height = 2000,
  List<int>? reads,
  List<Override> overrides = const [],
  List<UnifiedLibraryItem>? recentlyAdded,
  Stream<List<WeeklyRelease>>? newReleases,
  List<Track>? recommendations,
}) async {
  SharedPreferences.setMockInitialValues({});
  tester.view.physicalSize = Size(width, height);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  if (desktop) {}
  await tester.pumpWidget(
    ProviderScope(
      overrides: [
        ..._overrides(
          settings,
          player: player,
          saved: saved,
          recentlyAdded: recentlyAdded,
          newReleases: newReleases,
          recommendations: recommendations,
        ),
        homeQuickSongsProvider.overrideWith((ref) async {
          reads?.add(1);
          return songs ?? _nine;
        }),
        ...overrides,
      ],
      child: MaterialApp(
        theme: sistrum ? SistrumTheme.build(Brightness.dark) : AppTheme.dark(),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: page,
      ),
    ),
  );
  await _settle(tester);
}

double _top(WidgetTester tester, String text) =>
    tester.getTopLeft(find.text(text)).dy;

void main() {
  group('the day\'s stretches', () {
    test('a small Library is read whole', () {
      expect(homeQuickSongStretches(0, '2026-11-23'), [(offset: 0, limit: 90)]);
      expect(homeQuickSongStretches(90, '2026-11-23'), [
        (offset: 0, limit: 90),
      ]);
    });

    test('a large one gives three stretches that move with the day', () {
      final today = homeQuickSongStretches(5000, '2026-11-23');
      expect(today, hasLength(3));
      for (final (:offset, :limit) in today) {
        expect(limit, 30);
        expect(offset, inInclusiveRange(0, 5000 - 30));
      }
      expect(homeQuickSongStretches(5000, '2026-11-23'), today);
      expect(homeQuickSongStretches(5000, '2026-11-24'), isNot(today));
    });
  });

  group('the picks', () {
    List<String> names(List<UnifiedLibraryItem> songs) => [
      for (final song in songs) song.trackName,
    ];

    final pool = [for (var index = 1; index <= 40; index++) _song('P$index')];

    test('played songs lead in their order, the pool fills to nine', () {
      final played = [_song('A'), _song('B'), _song('C')];
      final picks = homeQuickSongPicks(
        played: played,
        pool: pool,
        day: '2026-11-23',
      );
      expect(picks, hasLength(9));
      expect(names(picks).take(3), ['A', 'B', 'C']);
      expect(names(picks).toSet(), hasLength(9));
    });

    test('nine played songs need no pool, more are cut', () {
      final played = [
        for (var index = 1; index <= 12; index++) _song('$index'),
      ];
      expect(names(homeQuickSongPicks(played: played, pool: pool, day: 'd')), [
        for (var index = 1; index <= 9; index++) '$index',
      ]);
    });

    test('a song is never shown twice', () {
      final picks = homeQuickSongPicks(
        played: [pool[3], pool[3], pool[7]],
        pool: pool.take(9).toList(),
        day: '2026-11-23',
      );
      expect(names(picks).take(2), ['P4', 'P8']);
      expect(names(picks).toSet(), hasLength(picks.length));
      expect(picks, hasLength(9));
    });

    test('the day sets the order, not how the Library was read', () {
      List<String> on(String day, List<UnifiedLibraryItem> pool) =>
          names(homeQuickSongPicks(played: const [], pool: pool, day: day));
      expect(on('2026-11-23', pool), on('2026-11-23', pool.reversed.toList()));
      expect(on('2026-11-23', pool), isNot(on('2026-11-24', pool)));
    });

    test('other albums come before a second song of one', () {
      final picks = homeQuickSongPicks(
        played: const [],
        pool: [
          for (var index = 1; index <= 20; index++)
            _song('Same $index', album: 'One album', artist: 'One artist'),
          for (var index = 1; index <= 8; index++) _song('Other $index'),
        ],
        day: '2026-11-23',
      );
      expect(picks, hasLength(9));
      expect(
        names(picks).where((name) => name.startsWith('Other')),
        hasLength(8),
      );
    });

    test('a small Library gives what it has', () {
      final picks = homeQuickSongPicks(
        played: const [],
        pool: [_song('Only'), _song('Two')],
        day: '2026-11-23',
      );
      expect(names(picks).toSet(), {'Only', 'Two'});
    });
  });

  group('Home shelves', () {
    testWidgets(
      'phone shelves build near the viewport and restore their scroll',
      (tester) async {
        final firstSections = [
          HomeSection.recentlyAdded,
          HomeSection.quickPlay,
          HomeSection.recommended,
          HomeSection.newReleases,
        ];
        final order = [
          ...firstSections,
          ...HomeSection.values.where(
            (section) => !firstSections.contains(section),
          ),
        ];
        final layout = const HomeLayout()
            .withOrder(order)
            .withVisible(HomeSection.topPicks, false);
        await _open(
          tester,
          const HomeTab(mode: HomeTabMode.browse),
          sistrum: true,
          saved: false,
          width: 393,
          height: 640,
          settings: _noFeed.copyWith(homeLayout: layout),
          recentlyAdded: _nine,
          recommendations: [for (final song in _nine) song.toTrack()],
          newReleases: Stream.value([
            WeeklyRelease(
              id: 'release',
              name: 'Last shelf album',
              artist: 'Artist',
              providerId: 'example',
              date: DateTime(2026, 11),
            ),
          ]),
        );
        const headings = [
          'Recently added',
          'Quick play',
          'Recommended for you',
          'New releases',
        ];
        expect(
          headings.where((title) => find.text(title).evaluate().isNotEmpty),
          ['Recently added', 'Quick play'],
        );
        expect(find.text('Last shelf album'), findsNothing);

        final recent = find.byKey(
          const PageStorageKey(HomeSection.recentlyAdded),
        );
        ScrollPosition recentPosition() => tester
            .state<ScrollableState>(
              find.descendant(of: recent, matching: find.byType(Scrollable)),
            )
            .position;
        final vertical = Scrollable.of(
          tester.element(find.text('Recently added')),
          axis: Axis.vertical,
        ).position;
        recentPosition().jumpTo(180);
        await tester.pump();
        await tester.scrollUntilVisible(
          find.text('Last shelf album'),
          260,
          scrollable: find.byWidget(vertical.context.storageContext.widget),
        );
        expect(find.text('Recently added'), findsNothing);
        vertical.jumpTo(0);
        await _settle(tester);
        expect(recentPosition().pixels, 180);

        final settings = ProviderScope.containerOf(
          tester.element(find.byType(HomeTab)),
        ).read(settingsProvider.notifier);
        settings.setHomeLayout(
          layout.withOrder([order[1], order[0], ...order.skip(2)]),
        );
        await _settle(tester);
        expect(
          _top(tester, 'Quick play'),
          lessThan(_top(tester, 'Recently added')),
        );
        expect(recentPosition().pixels, 180);
        final originalHeight = tester.getSize(recent).height;
        settings.setHomeSectionVisible(HomeSection.recentlyAdded, false);
        await tester.pump();
        await tester.pump(const Duration(milliseconds: 80));
        final shrinkingHeight = tester.getSize(recent).height;
        expect(shrinkingHeight, greaterThan(0));
        expect(shrinkingHeight, lessThan(originalHeight));
        await _settle(tester);
        expect(find.text('Recently added'), findsNothing);
        settings.setHomeSectionVisible(HomeSection.recentlyAdded, true);
        await _settle(tester);
        expect(recentPosition().pixels, 180);
        expect(tester.takeException(), isNull);
      },
    );
  });

  group('Edit Home', () {
    testWidgets('lists Quick play after Shortcuts', (tester) async {
      await _open(tester, const HomeLayoutPage());
      expect(tester.takeException(), isNull);
      expect(
        find.text(
          'Songs you play most and the day\'s picks from your Library, one '
          'tap from playing',
        ),
        findsOneWidget,
      );
      expect(
        _top(tester, 'Continue listening'),
        lessThan(_top(tester, 'Shortcuts')),
      );
      expect(_top(tester, 'Shortcuts'), lessThan(_top(tester, 'Quick play')));
    });

    testWidgets('leaves it out while another app is the player', (
      tester,
    ) async {
      await _open(tester, const HomeLayoutPage(), player: false);
      expect(tester.takeException(), isNull);
      expect(find.text('Quick play'), findsNothing);
      expect(find.text('Shortcuts'), findsOneWidget);
    });
  });
}

class _Extensions extends ExtensionNotifier {
  @override
  ExtensionState build() => const ExtensionState();
}

class _Explore extends ExploreNotifier {
  @override
  ExploreState build() => const ExploreState();

  @override
  Future<void> fetchHomeFeed({bool forceRefresh = false}) async {}
}

class _History extends DownloadHistoryNotifier {
  @override
  DownloadHistoryState build() => DownloadHistoryState();
}

class _Recent extends RecentAccessNotifier {
  @override
  RecentAccessState build() => const RecentAccessState(isLoaded: true);
}

class _Collections extends LibraryCollectionsNotifier {
  @override
  LibraryCollectionsState build() => LibraryCollectionsState(isLoaded: true);
}
