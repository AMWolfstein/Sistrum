import 'dart:convert';

import 'package:flutter/foundation.dart' show SynchronousFuture;
import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:mornye/l10n/app_localizations_en.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/models/settings.dart';
import 'package:mornye/models/theme_settings.dart';
import 'package:mornye/providers/settings_provider.dart';
import 'package:mornye/screens/settings/playback_settings_page.dart';
import 'package:mornye/theme/app_theme.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/utils/settings_search_catalog.dart';
import 'package:mornye/widgets/mornye_chrome.dart';
import 'package:mornye/widgets/settings_group.dart';

const _title = 'Play when headphones or a car connect';

Future<ProviderContainer> _pumpPage(
  WidgetTester tester, {
  bool mornye = false,
  AppSettings settings = const AppSettings(),
  String locale = 'en',
  List<LocalizationsDelegate<dynamic>>? delegates,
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
        theme: mornye
            ? MornyeTheme.build(Brightness.dark, accent: MornyeAccent.blue)
            : AppTheme.light(),
        locale: Locale(locale),
        localizationsDelegates: delegates ?? appLocalizationsDelegates,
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

class _FixtureLocalizations extends AppLocalizationsEn {
  @override
  String get playbackOnHeadphonesConnected => 'Fixture headphones title';

  @override
  String get playbackHeadphonesOff => 'Fixture off';

  @override
  String get playbackHeadphonesAfterDisconnect => 'Fixture reconnect';

  @override
  String get playbackHeadphonesAlways => 'Fixture always';

  @override
  String get playbackHeadphonesOffDescription => 'Fixture off description';

  @override
  String get playbackOnHeadphonesConnectedDescription =>
      'Fixture always description';

  @override
  String get playbackResumeOnReconnectDescription =>
      'Fixture reconnect description';
}

class _FixtureDelegate extends LocalizationsDelegate<AppLocalizations> {
  const _FixtureDelegate();

  @override
  bool isSupported(Locale locale) => true;

  @override
  Future<AppLocalizations> load(Locale locale) =>
      SynchronousFuture(_FixtureLocalizations());

  @override
  bool shouldReload(covariant LocalizationsDelegate<AppLocalizations> old) =>
      false;
}

final _fixtureDelegates = <LocalizationsDelegate<dynamic>>[
  const _FixtureDelegate(),
  ...appLocalizationsDelegates.where((d) => d != AppLocalizations.delegate),
];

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

  for (final mornye in [false, true]) {
    testWidgets('one three-way choice, off by default ($mornye)', (
      tester,
    ) async {
      final container = await _pumpPage(tester, mornye: mornye);
      await _scrollToChoice(tester);
      // The page has other choices of this kind: this is the one with Always.
      expect(
        find.ancestor(
          of: _option('Always'),
          matching: mornye
              ? find.byType(MornyeSegmentedControl)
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
      expect(saved['playOnHeadphonesConnected'], isTrue);

      await tester.tap(_option('Off'));
      await tester.pumpAndSettle();
      expect(container.read(settingsProvider).headphoneResume, 'off');
      expect(tester.takeException(), isNull);
    });

    testWidgets('French resolves the headphones choices ($mornye)', (
      tester,
    ) async {
      await _pumpPage(tester, mornye: mornye, locale: 'fr');
      // By its title: the page holds other segmented controls above it.
      final title = find.text('Play when headphones connect');
      await tester.scrollUntilVisible(
        title,
        200,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      final row = find.ancestor(
        of: title,
        matching: find.byType(SettingsSegmentedRow),
      );
      expect(row, findsOneWidget);
      for (final label in ['Off', 'Reconnect', 'Always']) {
        expect(
          find.descendant(of: row, matching: find.text(label)),
          findsWidgets,
          reason: label,
        );
      }
      expect(tester.takeException(), isNull);
    });

    testWidgets('the external player hides the choice ($mornye)', (
      tester,
    ) async {
      await _pumpPage(
        tester,
        mornye: mornye,
        settings: const AppSettings(playerMode: 'external'),
      );
      expect(find.text(_title), findsNothing);
    });
  }

  testWidgets('headphones control uses the supplied localization', (
    tester,
  ) async {
    await _pumpPage(tester, locale: 'fr', delegates: _fixtureDelegates);
    final title = find.text('Fixture headphones title');
    await tester.scrollUntilVisible(
      title,
      200,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.pumpAndSettle();
    final row = find.ancestor(
      of: title,
      matching: find.byType(SettingsSegmentedRow),
    );
    expect(row, findsOneWidget);
    for (final label in [
      'Fixture off',
      'Fixture reconnect',
      'Fixture always',
    ]) {
      expect(
        find.descendant(of: row, matching: find.text(label)),
        findsWidgets,
        reason: label,
      );
    }
    expect(find.text('Play when headphones connect'), findsNothing);
    expect(find.text('Play when headphones or a car connect'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('a saved old switch shows as Always', (tester) async {
    await _pumpPage(
      tester,
      settings: AppSettings.fromJson(const {'playOnHeadphonesConnected': true}),
    );
    await _scrollToChoice(tester);
    expect(find.textContaining('Disconnecting pauses'), findsOneWidget);
  });

  for (final (name, backup, expected) in [
    (
      'a new backup',
      const AppSettings(headphoneResume: 'after_disconnect').toJson(),
      'after_disconnect',
    ),
    (
      'an old backup',
      <String, dynamic>{'playOnHeadphonesConnected': true},
      'always',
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
