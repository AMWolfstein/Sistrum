import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/providers/settings_provider.dart';
import 'package:mornye/screens/listening_statistics_screen.dart';
import 'package:mornye/services/listening_statistics.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/app_content_card.dart';
import 'package:mornye/widgets/settings_group.dart';

import 'support/fixed_settings.dart';

ListeningSummary _summary() => ListeningSummary.fromRows([
  for (var index = 0; index < 3; index++)
    {
      'day': '2026-10-0${index + 1}',
      'track_key': 'song$index',
      'title': 'Song $index',
      'artist': 'Artist $index',
      'album': 'Album',
      'milliseconds': (index + 1) * 120000,
      'plays': 1,
      'artwork': null,
    },
]);

Future<void> _pump(
  WidgetTester tester, {
  required bool mornye,
  required bool desktop,
  ListeningSummary? summary,
}) async {
  tester.view.physicalSize = const Size(1400, 900);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  await tester.pumpWidget(
    ProviderScope(
      overrides: [
        settingsProvider.overrideWith(FixedSettingsNotifier.new),
        listeningSummaryProvider.overrideWith(
          (ref, period) async => summary ?? _summary(),
        ),
      ],
      child: MaterialApp(
        theme: mornye ? MornyeTheme.build(Brightness.dark) : ThemeData(),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: const ListeningStatisticsScreen(),
      ),
    ),
  );
  await tester.pumpAndSettle();
}

void main() {
  for (final (mornye, desktop) in [(true, false), (false, false)]) {
    testWidgets('mornye $mornye on desktop $desktop keeps the list tiles', (
      tester,
    ) async {
      await _pump(tester, mornye: mornye, desktop: desktop);
      expect(find.byType(AppContentCard), findsOneWidget);
      expect(find.byType(SettingsSwitchItem), findsOneWidget);
      expect(tester.takeException(), isNull);
    });
  }
}
