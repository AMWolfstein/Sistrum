import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/models/settings.dart';
import 'package:sistrum/providers/extension_provider.dart';
import 'package:sistrum/providers/local_library_provider.dart';
import 'package:sistrum/providers/podcast_provider.dart';
import 'package:sistrum/providers/settings_provider.dart';
import 'package:sistrum/services/library_database.dart';
import 'package:sistrum/screens/audiobooks/audiobooks_screen.dart';
import 'package:sistrum/screens/podcasts/podcasts_screen.dart';
import 'package:sistrum/screens/settings/playback_settings_page.dart';
import 'package:sistrum/screens/settings/podcasts_settings_page.dart';
import 'package:sistrum/theme/app_theme.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/utils/settings_search_catalog.dart';
import 'package:sistrum/widgets/settings_group.dart';

class _Library extends LocalLibraryNotifier {
  _Library({this.sources = const [], this.late = false});

  final List<LocalLibrarySource> sources;
  final bool late;

  @override
  LocalLibraryState build() =>
      LocalLibraryState(sources: late ? const [] : sources);

  @override
  Future<bool> ensureSourcesLoaded() async {
    if (!late) return true;
    await Future<void>.delayed(Duration.zero);
    state = state.copyWith(sources: sources, isLoading: false);
    return true;
  }
}

class _FailingSourcesDatabase extends Fake implements LibraryDatabase {
  @override
  Future<List<LocalLibrarySource>> getSources() async =>
      throw StateError('sources unavailable');
}

class _Extensions extends ExtensionNotifier {
  @override
  ExtensionState build() => const ExtensionState();
}

Future<ProviderContainer> _pump(
  WidgetTester tester,
  Widget page, {
  bool sistrum = false,
  AppSettings settings = const AppSettings(),
  bool permission = true,
  int downloadsSize = 0,
  List<String>? asked,
  List<({String folder, String label})?>? folders,
  List<LocalLibrarySource> librarySources = const [],
  bool lateLibrarySources = false,
  LibraryDatabase? libraryDatabase,
}) async {
  SharedPreferences.setMockInitialValues({});
  tester.view.physicalSize = const Size(400, 900);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  final container = ProviderContainer(
    overrides: [
      initialSettingsProvider.overrideWithValue(settings),
      if (libraryDatabase == null)
        localLibraryProvider.overrideWith(
          () => _Library(sources: librarySources, late: lateLibrarySources),
        )
      else
        localLibraryProvider.overrideWith(
          () => LocalLibraryNotifier(database: libraryDatabase),
        ),
      extensionProvider.overrideWith(_Extensions.new),
      podcastDownloadsSizeProvider.overrideWith((ref) async => downloadsSize),
      notificationPermissionRequestProvider.overrideWithValue(() async {
        asked?.add('notification');
        return permission;
      }),
      podcastFolderPickerProvider.overrideWithValue(
        (title, current) async => folders?.removeAt(0),
      ),
    ],
  );
  addTearDown(container.dispose);
  await tester.pumpWidget(
    UncontrolledProviderScope(
      container: container,
      child: MaterialApp(
        theme: sistrum ? SistrumTheme.build(Brightness.dark) : AppTheme.light(),
        localizationsDelegates: appLocalizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: page,
      ),
    ),
  );
  await tester.pumpAndSettle();
  return container;
}

Future<void> _tap(WidgetTester tester, String text) async {
  await tester.scrollUntilVisible(
    find.text(text),
    200,
    scrollable: find.byType(Scrollable).first,
  );
  await tester.ensureVisible(find.text(text));
  await tester.pumpAndSettle();
  await tester.tap(find.text(text));
  await tester.pumpAndSettle();
}

Future<AppLocalizations> _l10n(WidgetTester tester) async {
  await tester.pumpWidget(
    MaterialApp(
      localizationsDelegates: appLocalizationsDelegates,
      supportedLocales: AppLocalizations.supportedLocales,
      home: const Scaffold(),
    ),
  );
  return AppLocalizations.of(tester.element(find.byType(Scaffold)));
}

void main() {
  for (final sistrum in [false, true]) {
    final style = sistrum ? 'Sistrum' : 'Material';

    testWidgets('the podcast switches write their settings ($style)', (
      tester,
    ) async {
      final container = await _pump(
        tester,
        const PodcastsSettingsPage(),
        sistrum: sistrum,
      );
      AppSettings settings() => container.read(settingsProvider);
      expect(settings().podcastAutoRefresh, isTrue);
      expect(settings().podcastAutoDownload, isFalse);
      expect(settings().podcastRemovePlayedDownloads, isTrue);

      await _tap(tester, 'Check for new episodes');
      await _tap(tester, 'Download new episodes');
      await _tap(tester, 'Remove downloads after listening');
      expect(settings().podcastAutoRefresh, isFalse);
      expect(settings().podcastAutoDownload, isTrue);
      expect(settings().podcastRemovePlayedDownloads, isFalse);
      expect(find.text('No episodes downloaded'), findsOneWidget);
      expect(tester.takeException(), isNull);
    });

    testWidgets('the episode folder keeps out of the library ($style)', (
      tester,
    ) async {
      final container = await _pump(
        tester,
        const PodcastsSettingsPage(),
        sistrum: sistrum,
        librarySources: const [
          LocalLibrarySource(
            id: 'music',
            path: '/music',
            displayName: 'Music',
            trackCount: 1,
            available: true,
          ),
        ],
        folders: [
          (folder: '/music/shows', label: '/music/shows'),
          (folder: '/files/podcasts', label: 'Podcasts'),
        ],
      );
      AppSettings settings() => container.read(settingsProvider);
      expect(
        find.text('Inside the app, where only Sistrum plays them'),
        findsOne,
      );

      await _tap(tester, 'Episode folder');
      expect(find.textContaining('part of your library'), findsOneWidget);
      expect(settings().podcastFolder, isEmpty);

      await _tap(tester, 'Episode folder');
      expect(settings().podcastFolder, '/files/podcasts');
      expect(settings().podcastFolderLabel, 'Podcasts');
      expect(find.text('Podcasts'), findsOneWidget);

      await _tap(tester, 'Keep new episodes in the app');
      expect(settings().podcastFolder, isEmpty);
      expect(settings().podcastFolderLabel, isEmpty);
      expect(find.text('Keep new episodes in the app'), findsNothing);
      expect(tester.takeException(), isNull);
    });

    testWidgets('a late-loading library source still rejects the folder '
        '($style)', (tester) async {
      final container = await _pump(
        tester,
        const PodcastsSettingsPage(),
        sistrum: sistrum,
        lateLibrarySources: true,
        librarySources: const [
          LocalLibrarySource(
            id: 'music',
            path: '/music',
            displayName: 'Music',
            trackCount: 1,
            available: true,
          ),
        ],
        folders: [
          (folder: '/music/shows', label: '/music/shows'),
          (folder: '/files/podcasts', label: 'Podcasts'),
        ],
      );
      AppSettings settings() => container.read(settingsProvider);

      await _tap(tester, 'Episode folder');
      expect(find.textContaining('part of your library'), findsOneWidget);
      expect(settings().podcastFolder, isEmpty);

      await _tap(tester, 'Episode folder');
      expect(settings().podcastFolder, '/files/podcasts');
      expect(settings().podcastFolderLabel, 'Podcasts');
      expect(tester.takeException(), isNull);
    });

    testWidgets('a failed library read keeps the current folder ($style)', (
      tester,
    ) async {
      const current = 'content://storage/tree/primary%3AOld';
      final container = await _pump(
        tester,
        const PodcastsSettingsPage(),
        sistrum: sistrum,
        settings: const AppSettings(
          podcastFolder: current,
          podcastFolderLabel: 'Old',
        ),
        libraryDatabase: _FailingSourcesDatabase(),
        folders: [(folder: '/files/podcasts', label: 'Podcasts')],
      );
      AppSettings settings() => container.read(settingsProvider);
      expect(settings().podcastFolder, current);

      await _tap(tester, 'Episode folder');
      expect(find.textContaining('part of your library'), findsOneWidget);
      expect(settings().podcastFolder, current);
      expect(settings().podcastFolderLabel, 'Old');
      expect(tester.takeException(), isNull);
    });

    testWidgets('the Radio tab is off until switched on ($style)', (
      tester,
    ) async {
      final container = await _pump(
        tester,
        const PodcastsSettingsPage(),
        sistrum: sistrum,
      );
      AppSettings settings() => container.read(settingsProvider);
      expect(settings().showsRadioTab, isFalse);
      // Only a Material phone gives the tab Settings' place in the bar.
      expect(
        find.textContaining('profile button'),
        sistrum ? findsNothing : findsOneWidget,
      );

      await _tap(tester, 'Radio tab');
      expect(settings().showsRadioTab, isTrue);
      // Another app playing the music leaves nothing for the tab to play.
      expect(
        settings().copyWith(playerMode: 'external').showsRadioTab,
        isFalse,
      );
      expect(tester.takeException(), isNull);
    });

    testWidgets('notices ask for the permission first ($style)', (
      tester,
    ) async {
      final asked = <String>[];
      final container = await _pump(
        tester,
        const PodcastsSettingsPage(),
        sistrum: sistrum,
        permission: false,
        asked: asked,
      );
      await _tap(tester, 'Notify about new episodes');
      expect(asked, ['notification']);
      expect(container.read(settingsProvider).podcastNewEpisodeNotice, isFalse);
      expect(find.textContaining('Notifications are off'), findsOneWidget);
      expect(tester.takeException(), isNull);
    });
  }

  testWidgets('notices turn on once allowed, and off without asking', (
    tester,
  ) async {
    final asked = <String>[];
    final container = await _pump(
      tester,
      const PodcastsSettingsPage(),
      asked: asked,
    );
    await _tap(tester, 'Notify about new episodes');
    expect(container.read(settingsProvider).podcastNewEpisodeNotice, isTrue);
    await _tap(tester, 'Notify about new episodes');
    expect(container.read(settingsProvider).podcastNewEpisodeNotice, isFalse);
    expect(asked, ['notification']);
  });

  testWidgets('the downloads row shows the space and opens Podcasts', (
    tester,
  ) async {
    await _pump(
      tester,
      const PodcastsSettingsPage(),
      downloadsSize: 3 * 1024 * 1024,
    );
    expect(find.textContaining('used'), findsOneWidget);
    await _tap(tester, 'Episode downloads');
    expect(find.byType(PodcastsScreen), findsOneWidget);
  });

  testWidgets('Audiobook folders opens Audiobooks', (tester) async {
    await _pump(tester, const PodcastsSettingsPage());
    await _tap(tester, 'Audiobook folders');
    expect(find.byType(AudiobooksScreen), findsOneWidget);
  });

  for (final sistrum in [false, true]) {
    testWidgets('Playback sets the skips and the resume rewind '
        '(${sistrum ? 'Sistrum' : 'Material'})', (tester) async {
      final container = await _pump(
        tester,
        const PlaybackSettingsPage(),
        sistrum: sistrum,
      );
      AppSettings settings() => container.read(settingsProvider);
      expect(settings().skipBackSeconds, 15);

      await _tap(tester, 'Skip back');
      await tester.tap(find.text('5 seconds').last);
      await tester.pumpAndSettle();
      expect(settings().skipBackSeconds, 5);

      await _tap(tester, 'Skip forward');
      await tester.tap(find.text('60 seconds').last);
      await tester.pumpAndSettle();
      expect(settings().skipForwardSeconds, 60);

      expect(settings().resumeRewind, isTrue);
      await _tap(tester, 'Rewind a little when resuming');
      expect(settings().resumeRewind, isFalse);
      expect(tester.takeException(), isNull);
    });
  }

  testWidgets('every new row is in the settings search', (tester) async {
    final l10n = await _l10n(tester);
    final catalog = SettingsSearchCatalog(l10n);
    Map<String, String> targets(List<SettingsSearchEntry> entries) => {
      for (final entry in entries) entry.title: entry.targetLabel,
    };
    final spoken = targets(catalog.spoken);
    for (final title in [
      'Check for new episodes',
      'Notify about new episodes',
      'Download new episodes',
      'Remove downloads after listening',
      'Episode folder',
      'Episode downloads',
      'Audiobook folders',
    ]) {
      expect(spoken[title], title);
    }
    final playback = targets(catalog.playback);
    for (final title in [
      'Skip back',
      'Skip forward',
      'Rewind a little when resuming',
    ]) {
      expect(playback[title], title);
    }
    final external = SettingsSearchCatalog(l10n, builtInPlayer: false);
    expect(targets(external.playback), isNot(contains('Skip back')));
    expect(
      find.byType(SettingsItem),
      findsNothing,
      reason: 'the catalog is data only',
    );
  });
}
