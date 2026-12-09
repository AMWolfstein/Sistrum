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
import 'package:sistrum/providers/playback_provider.dart';
import 'package:sistrum/providers/recent_access_provider.dart';
import 'package:sistrum/providers/settings_provider.dart';
import 'package:sistrum/providers/weekly_releases_provider.dart';
import 'package:sistrum/screens/home_tab.dart';
import 'package:sistrum/screens/settings/home_layout_page.dart';
import 'package:sistrum/services/weekly_releases.dart';
import 'package:sistrum/theme/app_theme.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'support/fixed_settings.dart';

final _song = UnifiedLibraryItem.fromLocalLibrary(
  LocalLibraryItem(
    id: 'song',
    trackName: 'Example song',
    artistName: 'Artist',
    albumName: 'Album',
    filePath: '/music/example.flac',
    scannedAt: DateTime.utc(2026, 10, 1),
  ),
);

List<Override> _overrides(
  AppSettings settings, {
  List<UnifiedLibraryItem>? songs,
}) => [
  homeRecommendationsProvider.overrideWith((ref) async => const <Track>[]),
  homeNewReleasesProvider.overrideWith(
    (ref) => Stream.value(const <WeeklyRelease>[]),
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
    (ref) async => (items: songs ?? [_song], trackCount: songs?.length ?? 1),
  ),
  homeRecentlyPlayedProvider.overrideWith((ref) async => const []),
  homeOnRepeatProvider.overrideWith((ref) async => const []),
  homeQuickSongsProvider.overrideWith((ref) async => const []),
  homeLibraryAlbumsProvider.overrideWith((ref) async => const []),
  playerUiEnabledProvider.overrideWithValue(true),
  currentMediaItemProvider.overrideWithBuild(
    (ref, notifier) => Stream<MediaItem?>.value(null),
  ),
  playbackResumeProvider.overrideWith((ref) async => null),
];

Widget _app(
  Widget page, {
  required AppSettings settings,
  bool sistrum = false,
  List<Override> overrides = const [],
  List<UnifiedLibraryItem>? songs,
}) => ProviderScope(
  overrides: [
    ..._overrides(settings, songs: songs),
    ...overrides,
  ],
  child: MaterialApp(
    theme: sistrum ? SistrumTheme.build(Brightness.dark) : AppTheme.dark(),
    localizationsDelegates: AppLocalizations.localizationsDelegates,
    supportedLocales: AppLocalizations.supportedLocales,
    home: page,
  ),
);

Future<void> _settle(WidgetTester tester) async {
  for (var frame = 0; frame < 8; frame++) {
    await tester.pump(const Duration(milliseconds: 100));
  }
}

Future<void> _open(
  WidgetTester tester,
  Widget page, {
  AppSettings settings = const AppSettings(
    homeFeedProvider: AppSettings.homeFeedProviderOff,
  ),
  bool sistrum = false,
  List<Override> overrides = const [],
  List<UnifiedLibraryItem>? songs,
}) async {
  SharedPreferences.setMockInitialValues({});
  tester.view.physicalSize = const Size(400, 1600);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  await tester.pumpWidget(
    _app(
      page,
      settings: settings,
      sistrum: sistrum,
      overrides: overrides,
      songs: songs,
    ),
  );
  await _settle(tester);
}

double _top(WidgetTester tester, String text) =>
    tester.getTopLeft(find.text(text)).dy;

const _home = HomeTab(mode: HomeTabMode.browse);

void main() {
  group('the layout', () {
    test('ships in the order of the sections', () {
      const layout = HomeLayout();
      expect(layout.isDefault, isTrue);
      expect(layout.sections, HomeSection.values);
      expect(
        {
          for (final section in HomeSection.values)
            if (!layout.shows(section)) section,
        },
        {HomeSection.unfinished, HomeSection.onRepeat},
      );
    });

    test('a section that ships off shows once turned on', () {
      final on = const HomeLayout().withVisible(HomeSection.onRepeat, true);
      expect(on.shows(HomeSection.onRepeat), isTrue);
      expect(on.shows(HomeSection.unfinished), isFalse);
      expect(on.isDefault, isFalse);
      expect(HomeLayout.fromJson(on.toJson()), on);
      expect(
        on.withOrder([HomeSection.onRepeat]).shows(HomeSection.onRepeat),
        isTrue,
      );

      final off = on.withVisible(HomeSection.onRepeat, false);
      expect(off, const HomeLayout());
      // A layout saved before the section shipped off never named it.
      final older = HomeLayout.fromJson({
        'order': <String>[],
        'hidden': <String>[],
      });
      expect(older.shows(HomeSection.onRepeat), isFalse);
    });

    test('a saved order leads and the rest land where they ship', () {
      final layout = const HomeLayout().withOrder([
        HomeSection.onRepeat,
        HomeSection.shortcuts,
      ]);
      final sections = layout.sections;
      expect(sections.toSet(), HomeSection.values.toSet());
      expect(sections.length, HomeSection.values.length);
      expect(
        sections.indexOf(HomeSection.onRepeat),
        lessThan(sections.indexOf(HomeSection.shortcuts)),
      );
      // What ships right after Shortcuts follows them.
      expect(
        sections.indexOf(HomeSection.values[HomeSection.shortcuts.index + 1]),
        sections.indexOf(HomeSection.shortcuts) + 1,
      );
      // What ships before every named section stays at the front.
      expect(sections.first, HomeSection.values.first);
    });

    test('survives a round trip, unknown names and damaged data', () {
      final layout = const HomeLayout()
          .withOrder([HomeSection.recentlyAdded, HomeSection.shortcuts])
          .withVisible(HomeSection.mixes, false);
      expect(HomeLayout.fromJson(layout.toJson()), layout);
      expect(layout.shows(HomeSection.mixes), isFalse);
      expect(
        layout.withVisible(HomeSection.mixes, true).shows(HomeSection.mixes),
        isTrue,
      );

      final odd = HomeLayout.fromJson({
        'order': ['gone', 3, 'shortcuts', 'shortcuts'],
        'hidden': 'mixes',
      });
      expect(odd.sections.length, HomeSection.values.length);
      expect(odd.hidden, isEmpty);
      expect(homeLayoutFromJson('nonsense'), const HomeLayout());
      expect(
        AppSettings.fromJson(
          AppSettings(homeLayout: layout).toJson(),
        ).homeLayout,
        layout,
      );
    });

    test('the two older switches still decide their sections', () {
      const settings = AppSettings(
        homeContinueListening: false,
        homeRecommendations: false,
      );
      expect(settings.homeShows(HomeSection.continueListening), isFalse);
      expect(settings.homeShows(HomeSection.recommended), isFalse);
      expect(settings.homeShows(HomeSection.shortcuts), isTrue);
    });

    test('Hi-Res is offered only where a DAC or exclusive output plays', () {
      for (final sistrum in [false, true]) {
        expect(HomeSection.hiRes.availableIn(sistrum: sistrum), isTrue);
        expect(
          HomeSection.hiRes.availableIn(sistrum: sistrum, player: false),
          isFalse,
        );
      }
    });
  });

  group('Home follows the layout', () {
    testWidgets('sections keep the shipped order until moved', (tester) async {
      await _open(tester, _home);
      expect(tester.takeException(), isNull);
      expect(
        _top(tester, 'Shortcuts'),
        lessThan(_top(tester, 'Recently added')),
      );
      expect(
        _top(tester, 'Recently added'),
        lessThan(_top(tester, 'Edit Home')),
      );
    });

    testWidgets('a moved section shows in its new place', (tester) async {
      await _open(
        tester,
        _home,
        settings: AppSettings(
          homeFeedProvider: AppSettings.homeFeedProviderOff,
          homeLayout: const HomeLayout().withOrder([
            HomeSection.recentlyAdded,
            HomeSection.shortcuts,
          ]),
        ),
      );
      expect(tester.takeException(), isNull);
      expect(
        _top(tester, 'Recently added'),
        lessThan(_top(tester, 'Shortcuts')),
      );
    });

    testWidgets('hidden sections are gone, and a Library with songs is not '
        'called empty', (tester) async {
      await _open(
        tester,
        _home,
        settings: AppSettings(
          homeFeedProvider: AppSettings.homeFeedProviderOff,
          homeLayout: const HomeLayout()
              .withVisible(HomeSection.recentlyAdded, false)
              .withVisible(HomeSection.shortcuts, false),
        ),
      );
      expect(tester.takeException(), isNull);
      expect(find.text('Recently added'), findsNothing);
      expect(find.text('Shortcuts'), findsNothing);
      expect(find.text('Nothing here yet'), findsNothing);
      expect(find.text('Edit Home'), findsOneWidget);
    });

    testWidgets('Sistrum follows it too', (tester) async {
      await _open(
        tester,
        _home,
        sistrum: true,
        settings: AppSettings(
          homeFeedProvider: AppSettings.homeFeedProviderOff,
          homeLayout: const HomeLayout().withVisible(
            HomeSection.recentlyAdded,
            false,
          ),
        ),
      );
      expect(tester.takeException(), isNull);
      expect(find.text('Recently added'), findsNothing);
      expect(find.text('Edit Home'), findsOneWidget);
    });

    testWidgets('the button under the sections opens Edit Home', (
      tester,
    ) async {
      await _open(tester, _home);
      await tester.tap(find.text('Edit Home'));
      await _settle(tester);
      expect(tester.takeException(), isNull);
      expect(find.byType(HomeLayoutPage), findsOneWidget);
    });
  });

  testWidgets('with an external player a Recently added song opens in the '
      'other app', (tester) async {
    final opened = <String>[];
    await _open(
      tester,
      _home,
      settings: const AppSettings(
        homeFeedProvider: AppSettings.homeFeedProviderOff,
        playerMode: 'external',
      ),
      overrides: [
        playbackProvider.overrideWith(
          () => PlaybackController(
            openExternal: (path) async => opened.add(path),
            recoverExternal: (_) async => null,
          ),
        ),
      ],
    );
    await tester.tap(find.text('Example song'));
    await tester.pump();
    await tester.runAsync(
      () => Future<void>.delayed(const Duration(milliseconds: 100)),
    );
    await _settle(tester);
    expect(opened, ['/music/example.flac']);
    expect(tester.takeException(), isNull);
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
