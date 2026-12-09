import 'dart:convert';

import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/models/settings.dart';
import 'package:sistrum/models/theme_settings.dart';
import 'package:sistrum/providers/settings_provider.dart';
import 'package:sistrum/screens/settings/playback_settings_page.dart';
import 'package:sistrum/theme/app_theme.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/utils/settings_search_catalog.dart';
import 'package:sistrum/widgets/sistrum_chrome.dart';
import 'package:sistrum/widgets/settings_group.dart';

const _title = 'Play when headphones or a car connect';

Future<ProviderContainer> _pumpPage(
  WidgetTester tester, {
  bool sistrum = false,
  AppSettings settings = const AppSettings(),
  String locale = 'en',
}) async {
  SharedPreferences.setMockInitialValues({});
  // A phone width, so the three choices must share one row.
  tester.view.physicalSize = const Size(360, 800);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  final container = ProviderContainer(
    overrides: [initialSettingsProvider.overrideWithValue(settings)],
  );
  addTearDown(container.dispose);
  await tester.pumpWidget(
    UncontrolledProviderScope(
      container: container,
      child: MaterialApp(
        theme: sistrum
            ? SistrumTheme.build(Brightness.dark, accent: SistrumAccent.blue)
            : AppTheme.light(),
        locale: Locale(locale),
        localizationsDelegates: appLocalizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: const PlaybackSettingsPage(),
      ),
    ),
  );
  await tester.pumpAndSettle();
  return container;
}

Future<void> _scrollToChoice(WidgetTester tester) async {
  await tester.scrollUntilVisible(
    find.text(_title),
    200,
    scrollable: find.byType(Scrollable).first,
  );
  await tester.ensureVisible(_option('Always'));
  await tester.pumpAndSettle();
}

/// The connected button group lays a label out more than once; any copy
/// sits on the same segment.
Finder _option(String label) => find.text(label).first;

Future<Set<String>> _searchTitles(WidgetTester tester) async {
  await tester.pumpWidget(
    MaterialApp(
      locale: const Locale('en'),
      localizationsDelegates: appLocalizationsDelegates,
      supportedLocales: AppLocalizations.supportedLocales,
      home: const Scaffold(),
    ),
  );
  final l10n = AppLocalizations.of(tester.element(find.byType(Scaffold)));
  return {
    for (final entry in SettingsSearchCatalog(l10n).playback) entry.title,
  };
}

void main() {
  tearDown(() {});

  for (final sistrum in [false, true]) {
    testWidgets('one three-way choice, off by default ($sistrum)', (
      tester,
    ) async {
      final container = await _pumpPage(tester, sistrum: sistrum);
      await _scrollToChoice(tester);
      // The page has other choices of this kind: this is the one with Always.
      expect(
        find.ancestor(
          of: _option('Always'),
          matching: sistrum
              ? find.byType(SistrumSegmentedControl)
              : find.byType(SettingsSegmentedChoice<String>),
        ),
        findsOneWidget,
      );
      expect(find.text(_title), findsOneWidget);
      expect(
        find.text('Connecting headphones or a car does not start playback.'),
        findsOneWidget,
      );
      expect(find.text('Resume when headphones reconnect'), findsNothing);

      await tester.tap(_option('Reconnect'));
      await tester.pumpAndSettle();
      expect(
        container.read(settingsProvider).headphoneResume,
        'after_disconnect',
      );
      expect(find.textContaining('within 30 minutes'), findsOneWidget);

      await tester.tap(_option('Always'));
      await tester.pumpAndSettle();
      expect(container.read(settingsProvider).headphoneResume, 'always');
      expect(find.textContaining('Disconnecting pauses'), findsOneWidget);
      final prefs = await SharedPreferences.getInstance();
      final saved = jsonDecode(prefs.getString('app_settings')!) as Map;
      expect(saved['headphoneResume'], 'always');

      await tester.tap(_option('Off'));
      await tester.pumpAndSettle();
      expect(container.read(settingsProvider).headphoneResume, 'off');
      expect(tester.takeException(), isNull);
    });

    testWidgets('French shows its own choices ($sistrum)', (tester) async {
      await _pumpPage(tester, sistrum: sistrum, locale: 'fr');
      // By its title: the page holds other segmented controls above it.
      await tester.scrollUntilVisible(
        find.text('Play when headphones connect'),
        200,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      for (final label in ['Désactivé', 'Reconnecter', 'Toujours']) {
        expect(find.text(label), findsWidgets, reason: label);
      }
      expect(tester.takeException(), isNull);
    });

    testWidgets('the external player hides the choice ($sistrum)', (
      tester,
    ) async {
      await _pumpPage(
        tester,
        sistrum: sistrum,
        settings: const AppSettings(playerMode: 'external'),
      );
      expect(find.text(_title), findsNothing);
    });
  }

  for (final (name, backup, expected) in [
    (
      'a new backup',
      const AppSettings(headphoneResume: 'after_disconnect').toJson(),
      'after_disconnect',
    ),
  ]) {
    testWidgets('restoring $name keeps the choice', (tester) async {
      SharedPreferences.setMockInitialValues({});
      final container = ProviderContainer(
        overrides: [
          initialSettingsProvider.overrideWithValue(const AppSettings()),
        ],
      );
      addTearDown(container.dispose);
      // A backup archive stores the settings as JSON text.
      final json = jsonDecode(jsonEncode(backup)) as Map<String, dynamic>;
      await tester.runAsync(
        () => container.read(settingsProvider.notifier).restoreFromBackup(json),
      );
      expect(container.read(settingsProvider).headphoneResume, expected);
      final prefs = await SharedPreferences.getInstance();
      final saved = jsonDecode(prefs.getString('app_settings')!) as Map;
      expect(saved['headphoneResume'], expected);
    });
  }

  testWidgets('settings search finds it on a phone', (tester) async {
    final titles = await _searchTitles(tester);
    expect(titles, contains(_title));
    expect(titles, isNot(contains('Resume when headphones reconnect')));
  });
}
