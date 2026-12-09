import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/models/settings.dart';
import 'package:sistrum/providers/library_collections_provider.dart';
import 'package:sistrum/providers/settings_provider.dart';
import 'package:sistrum/providers/weekly_releases_provider.dart';
import 'package:sistrum/screens/listening_statistics_screen.dart';
import 'package:sistrum/screens/weekly_releases_screen.dart';
import 'package:sistrum/services/listening_statistics.dart';
import 'package:sistrum/services/weekly_releases.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/player_artwork.dart';

import 'support/fixed_settings.dart';

void main() {
  for (final sistrum in [false, true]) {
    Widget app(Widget page) => MaterialApp(
      theme: sistrum ? SistrumTheme.build(Brightness.dark) : ThemeData(),
      localizationsDelegates: AppLocalizations.localizationsDelegates,
      supportedLocales: AppLocalizations.supportedLocales,
      home: page,
    );
    testWidgets(
      'listening recap shows totals and supports annual view ($sistrum)',
      (tester) async {
        final requested = <({int days, int year})>[];
        await tester.pumpWidget(
          ProviderScope(
            overrides: [
              settingsProvider.overrideWith(FixedSettingsNotifier.new),
              listeningSummaryProvider.overrideWith((ref, period) async {
                requested.add(period);
                return ListeningSummary.fromRows([
                  {
                    'day': '2026-10-01',
                    'track_key': 'one',
                    'title': 'One',
                    'artist': 'Artist',
                    'album': 'Album',
                    'milliseconds': 120000,
                    'plays': 1,
                    'artwork': '/covers/album.jpg',
                  },
                ]);
              }),
            ],
            child: app(const ListeningStatisticsScreen()),
          ),
        );
        await tester.pumpAndSettle();
        expect(find.text('1 play · 1 track · 1 active day'), findsOneWidget);
        // The expressive segmented group also lays out a measuring copy.
        await tester.tap(find.text('${DateTime.now().year}').first);
        await tester.pumpAndSettle();
        expect(requested.last.days, 0);
        expect(requested.last.year, DateTime.now().year);
        final artistTile = find.byWidgetPredicate(
          (widget) =>
              widget is ListTile &&
              widget.title is Text &&
              (widget.title! as Text).data == 'Artist',
        );
        await tester.scrollUntilVisible(artistTile, 150);
        await tester.pumpAndSettle();
        final artistArtwork = find.descendant(
          of: artistTile,
          matching: find.byType(PlayerArtwork),
        );
        expect(artistArtwork, findsOneWidget);
        expect(
          tester.widget<PlayerArtwork>(artistArtwork).artUri,
          '/covers/album.jpg',
        );
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'a period with no listening shows no empty top lists ($sistrum)',
      (tester) async {
        await tester.pumpWidget(
          ProviderScope(
            overrides: [
              settingsProvider.overrideWith(FixedSettingsNotifier.new),
              listeningSummaryProvider.overrideWith(
                (ref, period) async => const ListeningSummary(),
              ),
            ],
            child: app(const ListeningStatisticsScreen()),
          ),
        );
        await tester.pumpAndSettle();
        expect(
          find.textContaining('Play music with the built-in player'),
          findsOneWidget,
        );
        expect(find.text('Top artists'), findsNothing);
        expect(find.text('Top tracks'), findsNothing);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'a period with no listening says when recording is off ($sistrum)',
      (tester) async {
        await tester.pumpWidget(
          ProviderScope(
            overrides: [
              settingsProvider.overrideWith(
                () => FixedSettingsNotifier(
                  const AppSettings(listeningStatisticsEnabled: false),
                ),
              ),
              listeningSummaryProvider.overrideWith(
                (ref, period) async => const ListeningSummary(),
              ),
            ],
            child: app(const ListeningStatisticsScreen()),
          ),
        );
        await tester.pumpAndSettle();
        expect(find.textContaining('Record listening is off'), findsOneWidget);
        expect(
          find.textContaining('Play music with the built-in player'),
          findsNothing,
        );
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'new releases supports week/month and explains incomplete providers ($sistrum)',
      (tester) async {
        final now = DateTime.now();
        await tester.pumpWidget(
          ProviderScope(
            overrides: [
              weeklyReleasesProvider.overrideWith(
                (ref, refresh) async => WeeklyReleaseFeed(
                  [
                    for (final days in [1, 10])
                      WeeklyRelease(
                        id: '$days',
                        name: 'Release $days',
                        artist: 'Artist',
                        providerId: 'provider-a',
                        date: now.subtract(Duration(days: days)),
                      ),
                  ],
                  unavailableArtists: ['Other Artist'],
                ),
              ),
            ],
            child: app(const WeeklyReleasesScreen()),
          ),
        );
        await tester.pumpAndSettle();
        expect(find.text('Release 1'), findsOneWidget);
        expect(find.text('Release 10'), findsNothing);
        // The expressive segmented group also lays out a measuring copy.
        await tester.tap(find.text('30 days').first);
        await tester.pumpAndSettle();
        expect(find.text('Release 10'), findsOneWidget);
        expect(find.textContaining('Other Artist'), findsOneWidget);
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets(
      'new releases without favorite artists says how to add one ($sistrum)',
      (tester) async {
        await tester.pumpWidget(
          ProviderScope(
            overrides: [
              weeklyReleasesProvider.overrideWith(
                (ref, refresh) async => const WeeklyReleaseFeed([]),
              ),
              libraryCollectionsProvider.overrideWith(_NoFavorites.new),
            ],
            child: app(const WeeklyReleasesScreen()),
          ),
        );
        await tester.pumpAndSettle();
        expect(find.text('No favorite artists yet'), findsOneWidget);
        expect(find.textContaining('Tap the heart'), findsOneWidget);
        expect(find.textContaining('try a longer period'), findsNothing);
        expect(tester.takeException(), isNull);
      },
    );
  }
}

class _NoFavorites extends LibraryCollectionsNotifier {
  @override
  LibraryCollectionsState build() => LibraryCollectionsState(isLoaded: true);
}
